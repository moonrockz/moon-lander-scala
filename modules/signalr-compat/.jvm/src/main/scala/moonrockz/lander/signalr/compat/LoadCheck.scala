package moonrockz.lander.signalr.compat

import java.io.{BufferedInputStream, EOFException, IOException, InputStream}
import java.net.{InetAddress, Socket}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kyo.*
import scala.jdk.CollectionConverters.*

/** The heap limit of the hub program, in megabytes. */
final case class HeapLimit private (megabytes: Int) derives CanEqual

object HeapLimit:
  /** A limit from 1 to 65536 megabytes. */
  def of(megabytes: Int): Option[HeapLimit] =
    Option.when(megabytes >= 1 && megabytes <= 65536)(HeapLimit(megabytes))

  val Megabytes512: HeapLimit = HeapLimit(512)
  val Megabytes4096: HeapLimit = HeapLimit(4096)

/** How many steps a load makes. */
final case class Steps(count: Int) derives CanEqual

/** How many clients make the steps of a load at once. */
final case class Clients(count: Int) derives CanEqual

/** One load that the hub program of Scala Native has to live through (`R671`, `R672`). Each makes
  * `steps` steps with `clients` clients at once, and the hub has the heap limit `heap`. A hub that
  * keeps something of each step for 15 seconds runs out of memory on the way, when the steps come
  * fast enough: `limit` is the most time that the load may take. A slower load would not show that
  * fault, and a slow hub is one.
  */
enum Load(
    val word: String,
    val steps: Steps,
    val clients: Clients,
    val limit: Duration,
    val heap: HeapLimit
) derives CanEqual:
  /** A step is one client: negotiate, a WebSocket session, and one invocation. */
  case Sessions
      extends Load("sessions", Steps(10000), Clients(16), 100.seconds, HeapLimit.Megabytes512)

  /** A step is a burst of 20 invocations at once, and each client keeps its connection. */
  case Messages
      extends Load("messages", Steps(5000), Clients(50), 80.seconds, HeapLimit.Megabytes512)

  /** A step is one negotiate request that no WebSocket follows. The hub has to hold each of them,
    * so the limit of the heap is wide. A hub that looks at all of them for each request shows that
    * by its time.
    */
  case Negotiations
      extends Load("negotiations", Steps(30000), Clients(16), 30.seconds, HeapLimit.Megabytes4096)
end Load

object Load:
  def named(word: String): Option[Load] = Load.values.find(_.word == word)

/** What a negotiate response gives a client for its WebSocket. */
final private case class ConnectionToken(text: String)

/** What a client of a load sends on its WebSocket. Each one is written by hand here, so the load
  * shares no codec with the server.
  */
private[compat] enum ClientMessage derives CanEqual:
  /** The handshake request of the hub protocol. */
  case Handshake

  /** An invocation of `add` with `number` and 1. `number` is also its ID. */
  case Add(number: Int)

  /** A Close frame with the code 1000. */
  case Leave

  /** The frame of the message, with a mask of four zeros. */
  def frame: Vector[Byte] = this match
    case Handshake => text("""{"protocol":"json","version":1}""")
    case Add(number) =>
      text(s"""{"type":1,"invocationId":"$number","target":"add","arguments":[$number,1]}""")
    case Leave => Vector[Byte](0x88.toByte, 0x82.toByte, 0, 0, 0, 0, 0x03, 0xe8.toByte)

  /** A text frame with one record. Each record of this type is shorter than 126 bytes. */
  private def text(record: String): Vector[Byte] =
    val payload = s"$record\u001e".getBytes(StandardCharsets.US_ASCII).toVector
    Vector[Byte](0x81.toByte, (0x80 | payload.length).toByte, 0, 0, 0, 0) ++ payload
end ClientMessage

/** What a client of a load waits for. */
private enum Answer(val part: String) derives CanEqual:
  /** The handshake response of a hub that accepts the client. */
  case Accepted extends Answer("{}")

  /** The result of `ClientMessage.Add`. */
  case Sum(number: Int) extends Answer(s""""invocationId":"$number","result":${number + 1}""")

/** A client on a plain socket. It shares no code with the server that it loads. */
final private class RawPeer(port: Port) extends AutoCloseable:
  private val socket = new Socket(InetAddress.getLoopbackAddress, port.number)
  socket.setTcpNoDelay(true)
  socket.setSoTimeout(RawPeer.ReadLimitMillis)
  private val in: InputStream = new BufferedInputStream(socket.getInputStream)

  private def next(): Int =
    val value = in.read()
    if value < 0 then throw new EOFException("The server ended the connection.")
    value

  private def send(text: String): Unit =
    socket.getOutputStream.write(text.getBytes(StandardCharsets.US_ASCII))

  /** Read one response: its status and its body. */
  private def response(): (Int, String) =
    val head = new StringBuilder
    while !head.endsWith("\r\n\r\n") do
      val _ = head.append(next().toChar)
    val lines = head.toString.split("\r\n").toVector
    val length = lines
      .map(_.toLowerCase(java.util.Locale.ROOT))
      .collectFirst { case s"content-length: $value" => value.toInt }
      .getOrElse(0)
    val body = new String(in.readNBytes(length), StandardCharsets.UTF_8)
    (lines.head.split(' ')(1).toInt, body)

  /** Ask for a connection. */
  def negotiate(): ConnectionToken =
    send(
      "POST /scenarios/negotiate?negotiateVersion=1 HTTP/1.1\r\nHost: load\r\n" +
        "Content-Length: 0\r\n\r\n"
    )
    val (status, body) = response()
    body match
      case s"""$_"connectionToken":"$token"$_""" if status == 200 => ConnectionToken(token)
      case _ => throw new IOException(s"The negotiate request got $status $body")

  /** Send each message in a frame of its own, all in one write. */
  private def put(messages: Vector[ClientMessage]): Unit =
    socket.getOutputStream.write(messages.flatMap(_.frame).toArray)

  /** Read frames until a text holds `answer`. */
  private def await(answer: Answer): Unit =
    var seen = false
    while !seen do
      val opcode = next() & 0x0f
      val length = next() match
        case 126 => (next() << 8) | next()
        case 127 => throw new IOException("The load expects no long frame.")
        case short => short
      val payload = new String(in.readNBytes(length), StandardCharsets.UTF_8)
      if opcode == 8 then throw new EOFException(s"The server closed the WebSocket before $answer")
      seen = opcode == 1 && payload.contains(answer.part)

  /** Negotiate, open the WebSocket and complete the handshake of the hub, as the clients of
    * Microsoft do.
    */
  def connect(): Unit =
    val token = negotiate()
    send(
      s"GET /scenarios?id=${token.text} HTTP/1.1\r\nHost: load\r\n" +
        "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
        "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"
    )
    val (status, _) = response()
    if status != 101 then throw new IOException(s"The upgrade got $status")
    put(Vector(ClientMessage.Handshake))
    await(Answer.Accepted)

  private def invokeAll(numbers: Vector[Int]): Unit =
    put(numbers.map(ClientMessage.Add(_)))
    numbers.foreach(n => await(Answer.Sum(n)))

  /** Invoke `add` with numbers of this step, and read its result. */
  def invoke(step: Int): Unit = invokeAll(Vector(step))

  /** Invoke `add` `RawPeer.Burst` times without a wait, and read the results in their order. */
  def burst(step: Int): Unit =
    invokeAll(Vector.tabulate(RawPeer.Burst)(n => step * RawPeer.Burst + n))

  /** Send a Close frame, and read to the end of the connection. */
  def leave(): Unit =
    put(Vector(ClientMessage.Leave))
    while in.read() >= 0 do ()

  def close(): Unit = socket.close()
end RawPeer

private object RawPeer:
  /** Most time for one read. */
  val ReadLimitMillis = 20000

  /** Invocations of one burst. */
  val Burst = 20

/** What the clients of a load did. */
final private case class Made(steps: Int, seconds: Double, failures: Vector[String])

/** Loads the linked hub program of Scala Native on Linux, one process for each load:
  * `[--heap <megabytes>] [<load>…]`, and each load when the arguments name none. `--heap` takes the
  * place of the limit of each load. It writes one line for each load, and ends with 0 when each one
  * passed.
  */
object LoadCheck extends KyoApp:
  private val usage =
    s"Usage: [--heap <megabytes>] [${Load.values.map(_.word).mkString("|")}]…"

  /** The loads that the arguments name, each with its heap limit. */
  def parse(arguments: Vector[String]): Either[String, Vector[(Load, HeapLimit)]] =
    def loads(words: Vector[String]): Either[String, Vector[Load]] =
      if words.isEmpty then Right(Load.values.toVector)
      else
        val found = words.flatMap(Load.named)
        if found.length == words.length then Right(found.distinct) else Left(usage)
    arguments match
      case "--heap" +: megabytes +: rest =>
        for
          heap <- megabytes.toIntOption.flatMap(HeapLimit.of).toRight(usage)
          asked <- loads(rest)
        yield asked.map(_ -> heap)
      case words => loads(words).map(_.map(load => load -> load.heap))

  /** Make the steps of `load`, each client in a thread of its own. It ends at the first failure. */
  private def drive(load: Load, port: Port): Made =
    val taken = new AtomicInteger(0)
    val made = new AtomicInteger(0)
    val failures = new ConcurrentLinkedQueue[String]()
    val from = java.lang.System.nanoTime()

    /** The steps of one client: `one` for each step that it takes. */
    def each(one: Int => Unit): Unit =
      var step = taken.incrementAndGet()
      while step <= load.steps.count && failures.isEmpty do
        one(step)
        val _ = made.incrementAndGet()
        step = taken.incrementAndGet()
    def using(work: RawPeer => Unit): Unit =
      val peer = new RawPeer(port)
      try work(peer)
      finally peer.close()
    def client(): Unit = load match
      case Load.Sessions =>
        each { step =>
          using { peer =>
            peer.connect()
            peer.invoke(step)
            peer.leave()
          }
        }
      case Load.Messages =>
        using { peer =>
          peer.connect()
          each(peer.burst)
          peer.leave()
        }
      case Load.Negotiations =>
        using { peer =>
          each { _ =>
            val _ = peer.negotiate()
          }
        }
    val threads = (1 to load.clients.count).map { n =>
      val work: Runnable = () =>
        try client()
        catch
          // An error ends the thread as well, and its steps must not look made.
          case error: Throwable =>
            val _ = failures.add(error.toString)
      val thread = new Thread(work, s"load-$n")
      thread.start()
      thread
    }
    threads.foreach(_.join())
    Made(
      made.get(),
      (java.lang.System.nanoTime() - from) / 1e9,
      failures.iterator().asScala.toVector
    )
  end drive

  /** The sockets that the process holds, as the system counts them. */
  private def sockets(pid: ProcessId): Int =
    val entries = Files.list(Path.of(s"/proc/${pid.number}/fd"))
    try
      entries.iterator().asScala.count { entry =>
        try Files.readSymbolicLink(entry).toString.startsWith("socket:")
        catch case _: IOException => false
      }
    finally entries.close()

  /** The most memory that the process had, as the system writes it. */
  private def peak(pid: ProcessId): String =
    try
      Files
        .readAllLines(Path.of(s"/proc/${pid.number}/status"))
        .asScala
        .collectFirst { case s"VmHWM:$value" => value.trim }
        .getOrElse("not known")
    catch case _: IOException => "not known"

  /** Wait until the process holds no more sockets than `before`, for about ten seconds. */
  private def settled(pid: ProcessId, before: Int): Int < Async =
    def look(left: Int): Int < Async =
      Sync.defer(sockets(pid)).map { now =>
        if now <= before || left <= 0 then now
        else Async.sleep(100.millis).andThen(look(left - 1))
      }
    look(100)

  private def loaded(load: Load, hub: Child, port: Port): Either[String, String] < Async =
    for
      before <- Sync.defer(sockets(hub.pid))
      made <- Sync.defer(drive(load, port))
      running <- hub.running
      result <- (
        if !running then
          hub.tail.map(tail => Left(s"the hub ended after ${made.steps} steps: $tail"))
        else if made.failures.nonEmpty then
          Left(s"a client failed after ${made.steps} steps: ${made.failures.head}")
        else if made.steps != load.steps.count then
          Left(s"the clients made ${made.steps} of ${load.steps.count} steps")
        else
          settled(hub.pid, before).map { after =>
            val rate = (made.steps / made.seconds).toLong
            val seen = s"${made.steps} steps, $rate each second, memory ${peak(hub.pid)}"
            if after > before then Left(s"${after - before} connections stay open: $seen")
            else if made.seconds > load.limit.toMillis / 1000.0 then
              Left(s"it took more than ${load.limit.show}: $seen")
            else Right(seen)
          }
      ) : Either[String, String] < Async
    yield result

  private def check(load: Load, heap: HeapLimit, layout: Layout): Either[String, String] < Async =
    val hub = Launches.native(layout, NativeRole.Hub, Vector.empty)
    val limited =
      hub.copy(environment = Map("GC_MAXIMUM_HEAP_SIZE" -> s"${heap.megabytes}M"))
    Scope.run {
      Child.start(limited).map {
        case Left(fault) => Left(s"the hub did not start: ${fault.reason.text}")
        case Right(child) =>
          child.next(Runner.ServerStartLimit).map {
            case Present(Output.Line(text)) =>
              ReportLine.parse(text) match
                case ReportLine.Ready(port, _) => loaded(load, child, port)
                case _ => Left(s"the hub wrote '$text' and not its ports")
            case _ => child.tail.map(tail => Left(s"the hub did not start: $tail"))
          }
      }
    }
  end check

  run {
    val asked =
      for
        read <- parse(args.toVector)
        layout <- Layout.fromProperties
      yield (read, layout)
    asked match
      case Left(problem) =>
        Sync
          .defer(java.lang.System.err.println(problem))
          .andThen(Lines.exit(ProgramEnd.BadArguments))
      case Right((loads, layout)) =>
        Kyo
          .foreach(loads) { (load, heap) =>
            check(load, heap, layout).map { result =>
              val clue = s"load ${load.word} with a heap of ${heap.megabytes} MB"
              Sync.defer {
                java.lang.System.out.println(
                  result.fold(problem => s"FAIL $clue: $problem", seen => s"pass $clue: $seen")
                )
                result.isRight
              }
            }
          }
          .map(results =>
            Lines.exit(if results.forall(identity) then ProgramEnd.Passed else ProgramEnd.Failed)
          )
    end match
  }
end LoadCheck
