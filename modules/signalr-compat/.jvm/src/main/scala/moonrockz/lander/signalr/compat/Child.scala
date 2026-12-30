package moonrockz.lander.signalr.compat

import java.io.{BufferedReader, InputStreamReader}
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.{ConcurrentLinkedDeque, LinkedBlockingQueue, TimeUnit}
import kyo.*

/** What a child process gave on its standard output. */
enum Output derives CanEqual:
  case Line(text: String)

  /** The process closed its standard output, which a process does when it ends. */
  case End

/** One process to start: a program, which every launch has, and its arguments. */
final case class Launch(
    program: String,
    arguments: Vector[String],
    directory: Path,
    environment: Map[String, String]
):
  def command: Vector[String] = program +: arguments

/** A program that the system did not start, such as a runtime that is not installed. */
final case class NotStarted(program: String, reason: String) derives CanEqual

/** A fixture process that the runner started. Its release ends the process and every process it
  * started, whatever the run met, so a failed pair leaves nothing behind.
  */
final class Child private (
    process: java.lang.Process,
    output: LinkedBlockingQueue[Output],
    recent: ConcurrentLinkedDeque[String]
):
  /** The process ID. */
  def pid: Long = process.pid()

  /** The next line of the standard output, or `Absent` when none came within `limit`. */
  def next(limit: Duration): Maybe[Output] < Sync =
    Sync.defer(Maybe(output.poll(limit.toMillis, TimeUnit.MILLISECONDS)))

  /** The exit code, or `Absent` when the process did not end within `limit`. */
  def exitCode(limit: Duration): Maybe[Int] < Sync =
    Sync.defer {
      if process.waitFor(limit.toMillis, TimeUnit.MILLISECONDS) then Present(process.exitValue())
      else Absent
    }

  /** End the standard input of the process. A hub program of the suite ends when it sees that. */
  def closeInput: Unit < Sync =
    Sync.defer {
      try process.getOutputStream.close()
      catch case _: java.io.IOException => ()
    }

  /** The last lines of both outputs, for the text of a failure. */
  def tail: String < Sync =
    Sync.defer {
      val lines = recent.toArray(Array.empty[String])
      if lines.isEmpty then "it wrote nothing" else lines.mkString(" | ")
    }

  /** End the process and each process below it, and wait for the end. */
  private def end(): Unit =
    process.descendants().forEach { below =>
      val _ = below.destroyForcibly()
    }
    val _ = process.destroyForcibly()
    val _ = process.waitFor(Child.EndWaitSeconds, TimeUnit.SECONDS)
end Child

object Child:
  private val EndWaitSeconds = 10L

  /** Lines of each output that are kept for the text of a failure. */
  private val RecentLines = 12

  private def pump(name: String, stream: java.io.InputStream)(each: Maybe[String] => Unit): Unit =
    val work: Runnable = () =>
      val reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
      try
        var line = reader.readLine()
        while line != null do
          each(Present(line))
          line = reader.readLine()
      catch case _: java.io.IOException => ()
      finally each(Absent)
    val thread = new Thread(work, name)
    thread.setDaemon(true)
    thread.start()

  /** Start `launch`, with its environment added to the environment of the runner. The process lives
    * until the scope ends. A program that the system cannot start is a value and no fault, so one
    * missing runtime fails its pair and not the run.
    */
  def start(launch: Launch): Either[NotStarted, Child] < (Scope & Sync) =
    Scope.acquireRelease {
      Sync.defer {
        val builder = new ProcessBuilder(launch.command*)
        val _ = builder.directory(launch.directory.toFile)
        launch.environment.foreach { case (name, value) =>
          val _ = builder.environment().put(name, value)
        }
        try
          val process = builder.start()
          val output = new LinkedBlockingQueue[Output]()
          val recent = new ConcurrentLinkedDeque[String]()
          def remember(line: String): Unit =
            recent.addLast(line)
            while recent.size() > RecentLines do
              val _ = recent.pollFirst()
          pump(s"${launch.program}-out", process.getInputStream) {
            case Present(line) =>
              remember(line)
              output.put(Output.Line(line))
            case Absent => output.put(Output.End)
          }
          pump(s"${launch.program}-err", process.getErrorStream) {
            case Present(line) => remember(line)
            case Absent => ()
          }
          Right(new Child(process, output, recent))
        catch
          case error: java.io.IOException =>
            val reason = Option(error.getMessage).getOrElse(error.getClass.getSimpleName)
            Left(NotStarted(launch.program, reason))
        end try
      }
    }(started => Sync.defer(started.foreach(_.end())))
end Child
