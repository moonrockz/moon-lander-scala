package moonrockz.lander.programs

import java.io.{InputStream, InputStreamReader}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.util.concurrent.{CompletableFuture, TimeUnit}
import kyo.{Async, Scope, Sync, <}
import moonrockz.lander.logging.tck.OwnershipRule
import moonrockz.lander.testkit.OwnThread
import scala.jdk.CollectionConverters.*

/** The log program of one target, built and ready to start. */
enum Launcher(val label: String, val ownership: OwnershipRule) derives CanEqual:
  case Jvm(classpath: String) extends Launcher("JVM", OwnershipRule.Lock)
  case Node(script: Path) extends Launcher("Node.js", OwnershipRule.Marker)
  case Native(executable: Path) extends Launcher("Scala Native", OwnershipRule.Lock)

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

/** What a program left when it ended. Each text has the line ends of the program. */
final case class Ran(code: Int, out: String, err: String)

/** A started program. */
final class Running private[programs] (process: Process, name: String):
  import Running.*
  private val out = new Output(process.getInputStream)
  private val err = new Output(process.getErrorStream)

  /** The first line of the standard output, or none when the program ended with no line. */
  def firstLine: Option[String] < Async =
    OwnThread.run(out.firstLine.get(LimitSeconds, TimeUnit.SECONDS))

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
    val firstLine = new CompletableFuture[Option[String]]
    private val text = new CompletableFuture[String]
    private val body: Runnable = () =>
      try
        val reader = new InputStreamReader(stream, UTF_8)
        val read = new StringBuilder
        val part = new Array[Char](8192)
        var count = reader.read(part)
        while count >= 0 do
          read.appendAll(part, 0, count)
          if !firstLine.isDone && part.iterator.take(count).contains('\n') then
            val _ = firstLine.complete(read.toString.linesIterator.nextOption())
          count = reader.read(part)
        val _ = firstLine.complete(None)
        val _ = text.complete(read.toString)
      catch
        case error: Throwable =>
          val _ = firstLine.completeExceptionally(error)
          val _ = text.completeExceptionally(error)
    private val thread = new Thread(body, "log-program-output")
    thread.setDaemon(true)
    thread.start()

    def all(): String = text.get(LimitSeconds, TimeUnit.SECONDS)
  end Output
end Running
