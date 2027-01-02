package moonrockz.lander.programs

import java.io.{InputStream, InputStreamReader}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.util.concurrent.{CompletableFuture, TimeUnit}
import kyo.{Async, Scope, Sync, <}
import moonrockz.lander.hosting.SignalKind
import moonrockz.lander.logging.tck.OwnershipRule
import moonrockz.lander.testkit.OwnThread
import scala.jdk.CollectionConverters.*

/** The log program of one target, built and ready to start. */
enum Launcher(val label: String, val ownership: OwnershipRule) derives CanEqual:
  case Jvm(classpath: String) extends Launcher("JVM", OwnershipRule.Lock)
  case Node(script: Path) extends Launcher("Node.js", OwnershipRule.Marker)
  case Native(executable: Path) extends Launcher("Scala Native", OwnershipRule.Lock)

  /** The program in a worker thread, whose parent thread has the signals of the process. */
  case NodeWorker(script: Path) extends Launcher("Node.js worker", OwnershipRule.Marker)

  private def command: Vector[String] = this match
    case Jvm(classpath) =>
      val java = Path.of(sys.props("java.home"), "bin", "java").toString
      // Kyo RC7 makes the JVM write a warning to standard error without this option.
      val kyo = "--sun-misc-unsafe-memory-access=allow"
      // The tests start many programs at once. By default each one takes a part of the memory of
      // the machine when it starts, and Windows then refuses the last ones.
      val memory = Vector("-Xms16m", "-Xmx256m", "-XX:+UseSerialGC")
      (java +: memory) ++ Vector(kyo, "-cp", classpath, "moonrockz.lander.programs.LogProgram")
    case Node(script) => Vector("node", script.toString)
    case Native(executable) => Vector(executable.toString)
    case NodeWorker(script) => Vector("node", "-e", Launcher.WorkerParent, script.toString)

  /** Start `program` in a process of its own, which ends with the scope at the latest. */
  def start(program: Program): Running < (Sync & Scope) =
    Scope.acquireRelease(Sync.defer {
      val builder = new ProcessBuilder((command ++ program.arguments)*)
      // The styles of a console must not depend on the environment of the test run.
      Vector("NO_COLOR", "FORCE_COLOR").foreach(builder.environment().remove)
      // A Scala Native program takes its heap from here. A build sets a large one, which the many
      // programs of a test run must not inherit.
      val _ = builder.environment().put("GC_MAXIMUM_HEAP_SIZE", "256M")
      new Running(builder.start(), s"$label ${program.arguments.mkString(" ")}")
    })(_.kill.unit)

  /** Run `program` to its end. */
  def run(program: Program): Ran < Async = Scope.run(start(program).map(_.ended))
end Launcher

object Launcher:
  /** Puts each signal into the shared memory of the worker, and prints at the end if its listeners
    * are still the only ones.
    */
  private val WorkerParent = """
    const {Worker} = require("node:worker_threads");
    const [program, ...argv] = process.argv.slice(1);
    const signal = new Int32Array(new SharedArrayBuffer(4));
    const owners = {
      SIGINT: () => Atomics.store(signal, 0, 1),
      SIGTERM: () => Atomics.store(signal, 0, 2)
    };
    for (const [name, listener] of Object.entries(owners)) process.on(name, listener);
    const worker = new Worker(program, {argv, workerData: {signal}});
    worker.on("error", error => { throw error; });
    worker.on("message", line => console.log(line));
    worker.on("exit", code => {
      const intact = Object.entries(owners).every(([name, listener]) =>
        process.listeners(name).length === 1 && process.listeners(name)[0] === listener);
      if (intact) console.log("owner-listeners=intact");
      process.exitCode = code;
    });
  """

/** What a program left when it ended. Each text has the line ends of the program. */
final case class Ran(code: Int, out: String, err: String)

/** A started program. */
final class Running private[programs] (process: Process, name: String):
  import Running.*
  private val out = new Output(process.getInputStream)
  private val err = new Output(process.getErrorStream)

  /** The first line of the standard output, or none when the program ended with no line. */
  def firstLine: Option[String] < Async = OwnThread.run(out.line(_ => true))

  /** Wait for a line of the standard output that ends with `end`. */
  def await(end: String): Unit < Async = OwnThread.run {
    if out.line(_.endsWith(end)).isEmpty then
      throw new IllegalStateException(s"$name ended with no line $end: ${out.all()}${err.all()}")
  }

  /** Send a signal of the system to the program. Windows cannot send one to a single process. */
  def signal(kind: SignalKind): Unit < Async = OwnThread.run {
    val option = kind match
      case SignalKind.Interrupt => "-INT"
      case SignalKind.Terminate => "-TERM"
      case SignalKind.Quit => "-QUIT"
    val sender = new ProcessBuilder("kill", option, process.pid.toString).start()
    try
      if !sender.waitFor(LimitSeconds, TimeUnit.SECONDS) || sender.exitValue() != 0 then
        throw new IllegalStateException(s"kill $option did not reach $name")
    finally
      val _ = sender.destroyForcibly()
  }

  /** Send a signal again and again until the program ends. Two signals of one kind that come close
    * together are one for the system, so a fixed number of them proves nothing.
    */
  def signalUntilEnd(kind: SignalKind): Unit < Async =
    OwnThread.run(process.waitFor(200, TimeUnit.MILLISECONDS)).map {
      case true => ()
      case false => signal(kind).andThen(signalUntilEnd(kind))
    }

  /** Wait for the end of the program. */
  def ended: Ran < Async = OwnThread.run {
    val inTime = process.waitFor(LimitSeconds, TimeUnit.SECONDS)
    if !inTime then end()
    val ran = Ran(code = process.exitValue(), out = out.all(), err = err.all())
    if inTime then ran else throw new IllegalStateException(s"$name did not end in time: $ran")
  }

  /** End the program at once, in the middle of its work. False when it ended before. */
  def kill: Boolean < Async = OwnThread.run {
    val alive = process.isAlive
    end()
    alive
  }

  /** End the process and each process that it started, and wait until the system says so. */
  private def end(): Unit =
    val all = process.descendants().toList.asScala.toVector :+ process.toHandle
    all.foreach(_.destroyForcibly())
    all.foreach(_.onExit().get(LimitSeconds, TimeUnit.SECONDS))
end Running

object Running:
  private val LimitSeconds = 60L

  /** One output of a process. A thread of its own reads it, so a full pipe never stops the program
    * for long.
    */
  final private class Output(stream: InputStream):
    // The monitor of `read` guards it, and tells about each new part and about the end.
    private val read = new StringBuilder
    private val text = new CompletableFuture[String]
    private val body: Runnable = () =>
      try
        val reader = new InputStreamReader(stream, UTF_8)
        val part = new Array[Char](8192)
        var count = reader.read(part)
        while count >= 0 do
          read.synchronized {
            read.appendAll(part, 0, count)
            read.notifyAll()
          }
          count = reader.read(part)
        read.synchronized {
          val _ = text.complete(read.toString)
          read.notifyAll()
        }
      catch
        case error: Throwable =>
          read.synchronized {
            val _ = text.completeExceptionally(error)
            read.notifyAll()
          }
    private val thread = new Thread(body, "log-program-output")
    thread.setDaemon(true)
    thread.start()

    /** The first complete line that `wanted` accepts, or none when the output ended without it. */
    def line(wanted: String => Boolean): Option[String] =
      val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(LimitSeconds)
      @scala.annotation.tailrec
      def search(): Option[String] =
        val complete = read.take(read.lastIndexOf("\n") + 1).toString
        val found = complete.linesIterator.find(wanted)
        if found.isDefined || text.isDone then found
        else
          val rest = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime())
          if rest <= 0 then throw new IllegalStateException(s"no such line in time: $read")
          read.wait(rest)
          search()
      read.synchronized(search())

    def all(): String = text.get(LimitSeconds, TimeUnit.SECONDS)
  end Output
end Running
