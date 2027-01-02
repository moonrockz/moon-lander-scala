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

  /** The limit of the check. The numbers behind it are in the guide of the compatibility suite. */
  val Default: HeapLimit = HeapLimit(512)

/** One load that the hub program of Scala Native has to live through (`R671`, `R672`). Each makes
  * `count` steps with `clients` clients at once. A hub that keeps something of each step for 15
  * seconds runs out of memory on the way, when the steps come fast enough: `limit` is the most time
  * that the load may take to show that.
  */
enum Load(val word: String, val count: Int, val clients: Int, val limit: Duration) derives CanEqual:
  /** A step is one connection with a complete WebSocket session and one invocation. */
  case Sessions extends Load("sessions", 20000, 16, 100.seconds)

  /** A step is one invocation, and each client keeps its connection. */
  case Messages extends Load("messages", 100000, 50, 60.seconds)

  /** A step is one negotiate request that no WebSocket follows. */
  case Negotiations extends Load("negotiations", 30000, 16, 60.seconds)

object Load:
  def named(word: String): Option[Load] = Load.values.find(_.word == word)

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

  /** Ask for a connection, and never use it. */
  def negotiate(): Unit =
    send(
      "POST /scenarios/negotiate?negotiateVersion=1 HTTP/1.1\r\nHost: load\r\n" +
        "Content-Length: 0\r\n\r\n"
    )
    val (status, body) = response()
    if status != 200 || !body.contains("connectionToken") then
      throw new IOException(s"The negotiate request got $status $body")

  /** A masked frame with a mask of four zeros. */
  private def frame(opcode: Int, payload: Array[Byte]): Unit =
    require(payload.length < 126, "A frame of the load is short.")
    val head = Array[Byte]((0x80 | opcode).toByte, (0x80 | payload.length).toByte, 0, 0, 0, 0)
    socket.getOutputStream.write(head ++ payload)

  private def text(message: String): Unit =
    frame(1, s"$message\u001e".getBytes(StandardCharsets.UTF_8))

  /** Read frames until a text holds `part`. */
  private def await(part: String): Unit =
    var seen = false
    while !seen do
      val opcode = next() & 0x0f
      val length = next() match
        case 126 => (next() << 8) | next()
        case 127 => throw new IOException("The load expects no long frame.")
        case short => short
      val payload = new String(in.readNBytes(length), StandardCharsets.UTF_8)
      if opcode == 8 then throw new EOFException(s"The server closed the WebSocket before $part")
      seen = opcode == 1 && payload.contains(part)

  /** Open the WebSocket and complete the handshake of the hub. */
  def connect(): Unit =
    send(
      "GET /scenarios HTTP/1.1\r\nHost: load\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
        "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"
    )
    val (status, _) = response()
    if status != 101 then throw new IOException(s"The upgrade got $status")
    text("""{"protocol":"json","version":1}""")
    await("{}")

  /** Invoke `add` with numbers of this step, and read its result. */
  def invoke(step: Int): Unit =
    text(s"""{"type":1,"invocationId":"$step","target":"add","arguments":[$step,1]}""")
    await(s""""invocationId":"$step","result":${step + 1}""")

  /** Send a Close frame, and read to the end of the connection. */
  def leave(): Unit =
    frame(8, Array[Byte](0x03, 0xe8.toByte))
    while in.read() >= 0 do ()

  def close(): Unit = socket.close()
end RawPeer

private object RawPeer:
  /** Most time for one read. */
  val ReadLimitMillis = 20000

/** What the clients of a load did. */
final private case class Made(steps: Int, seconds: Double, failures: Vector[String])

/** Loads the linked hub program of Scala Native on Linux, one process for each load:
  * `[--heap <megabytes>] [<load>…]`, and each load when the arguments name none. It writes one line
  * for each load, and ends with 0 when each one passed.
  */
object LoadCheck extends KyoApp:
  private val usage =
    s"Usage: [--heap <megabytes>] [${Load.values.map(_.word).mkString("|")}]…"

  def parse(arguments: Vector[String]): Either[String, (HeapLimit, Vector[Load])] =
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
        yield (heap, asked)
      case words => loads(words).map((HeapLimit.Default, _))

  /** Make the steps of `load`, each client in a thread of its own. It ends at the first failure. */
  private def drive(load: Load, port: Port): Made =
    val taken = new AtomicInteger(0)
    val made = new AtomicInteger(0)
    val failures = new ConcurrentLinkedQueue[String]()
    val from = java.lang.System.nanoTime()

    /** The steps of one client: `one` for each step that it takes. */
    def each(one: Int => Unit): Unit =
      var step = taken.incrementAndGet()
      while step <= load.count && failures.isEmpty do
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
          each(peer.invoke)
          peer.leave()
        }
      case Load.Negotiations => using(peer => each(_ => peer.negotiate()))
    val threads = (1 to load.clients).map { n =>
      val work: Runnable = () =>
        try client()
        catch
          case error: Exception =>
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
  private def settled(pid: ProcessId, before: Int, tries: Int = 100): Int < Async =
    Sync.defer(sockets(pid)).map { now =>
      if now <= before || tries <= 0 then now
      else Async.sleep(100.millis).andThen(settled(pid, before, tries - 1))
    }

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
        else
          settled(hub.pid, before).map { after =>
            val rate = (made.steps / made.seconds).toLong
            val seen = s"${made.steps} steps, $rate each second, memory ${peak(hub.pid)}"
            if after > before then Left(s"${after - before} connections stay open: $seen")
            else if made.seconds > load.limit.toMillis / 1000.0 then
              Left(s"too slow to show a fault, more than ${load.limit.show}: $seen")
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
      case Right(((heap, loads), layout)) =>
        Kyo
          .foreach(loads) { load =>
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
