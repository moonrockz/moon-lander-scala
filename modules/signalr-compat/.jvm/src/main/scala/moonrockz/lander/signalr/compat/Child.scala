package moonrockz.lander.signalr.compat

import java.io.{BufferedReader, InputStreamReader}
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.{
  CompletableFuture,
  ConcurrentLinkedDeque,
  LinkedBlockingQueue,
  TimeUnit,
  TimeoutException
}
import kyo.*
import scala.jdk.CollectionConverters.*

/** The number that the system gave a process. Only this package makes one: a `Child` for the
  * process that it started, and a test that reads a launch. So no caller outside of the suite can
  * send a signal to a process that the runner did not start.
  */
opaque type ProcessId = Long

object ProcessId:
  private[compat] def of(number: Long): ProcessId = number
  extension (id: ProcessId) def number: Long = id

/** What a child process gave on its standard output. */
enum Output derives CanEqual:
  case Line(text: String)

  /** The process closed its standard output, which a process does when it ends. */
  case End

/** One process to start: a program, which every launch has, and its arguments. */
final case class Launch(
    program: Program,
    arguments: Vector[String],
    directory: Path,
    environment: Map[String, String]
):
  def command: Vector[String] = program.name +: arguments

/** A program that the system did not start, such as a runtime that is not installed. `reason` is
  * the text of the system.
  */
final case class NotStarted(program: Program, reason: StartReason) derives CanEqual

/** A fixture process that the runner started. Its release ends the process and every process it
  * started, whatever the run met, so a failed pair leaves nothing behind.
  */
final class Child private (
    process: java.lang.Process,
    output: LinkedBlockingQueue[Output],
    recent: ConcurrentLinkedDeque[String],
    // Counted down by each of the two readers of the outputs when its output ended.
    read: java.util.concurrent.CountDownLatch
):
  /** Ends the process when the JVM of the runner ends before the scope does, such as after an
    * interrupt from the keyboard.
    */
  private val atExit: Thread = new Thread(() => end(), s"end-${process.pid()}")

  /** The process ID. */
  def pid: ProcessId = ProcessId.of(process.pid())

  /** True while the process has not ended. */
  def running: Boolean < Sync = Sync.defer(process.isAlive)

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

  /** The last lines of both outputs, for the text of a failure. It waits a moment for the two
    * readers to reach the end, so the last words of a process that just ended are there.
    */
  def tail: String < Sync =
    Sync.defer {
      val _ = read.await(Child.TailWaitSeconds, TimeUnit.SECONDS)
      val lines = recent.toArray(Array.empty[String])
      if lines.isEmpty then "it wrote nothing" else lines.mkString(" | ")
    }

  /** End the process and each process below it, and wait for the end of all of them. The system
    * ends a process some time after the request, so the end of the first process says nothing about
    * the others.
    */
  private def end(): Unit =
    val below = process.descendants().toList.asScala.toVector
    below.foreach { handle =>
      val _ = handle.destroyForcibly()
    }
    val _ = process.destroyForcibly()
    val ends = process.onExit() +: below.map(_.onExit())
    try
      val _ = CompletableFuture.allOf(ends*).get(Child.EndWaitSeconds, TimeUnit.SECONDS)
    catch case _: TimeoutException => ()

  private def watched(): Child =
    // The JVM takes no hook while it ends, and nothing would end the process then. So it ends
    // now, and the step that waits for it fails.
    try Runtime.getRuntime.addShutdownHook(atExit)
    catch case _: IllegalStateException => end()
    this

  /** The release of the scope: end the process, and forget the hook of the JVM. */
  private def release(): Unit =
    end()
    // The JVM refuses the change while it ends. The hook runs then, and ends the process again.
    try
      val _ = Runtime.getRuntime.removeShutdownHook(atExit)
    catch case _: IllegalStateException => ()
end Child

object Child:
  private val EndWaitSeconds = 10L

  /** Most time that `tail` waits for the readers of the two outputs. */
  private val TailWaitSeconds = 2L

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
          val read = new java.util.concurrent.CountDownLatch(2)
          def remember(line: String): Unit =
            recent.addLast(line)
            while recent.size() > RecentLines do
              val _ = recent.pollFirst()
          pump(s"${launch.program.name}-out", process.getInputStream) {
            case Present(line) =>
              remember(line)
              output.put(Output.Line(line))
            case Absent =>
              read.countDown()
              output.put(Output.End)
          }
          pump(s"${launch.program.name}-err", process.getErrorStream) {
            case Present(line) => remember(line)
            case Absent => read.countDown()
          }
          Right(new Child(process, output, recent, read).watched())
        catch
          case error: java.io.IOException =>
            val reason = Option(error.getMessage).getOrElse(error.getClass.getSimpleName)
            Left(NotStarted(launch.program, StartReason.of(reason)))
        end try
      }
    }(started => Sync.defer(started.foreach(_.release())))
end Child
