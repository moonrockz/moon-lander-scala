package moonrockz.lander.signalr.compat

import kyo.*
import moonrockz.lander.signalr.client.{ClientTransport, FetchTransport}
import scala.scalajs.js

/** The arguments of a page: the fragment of its URL holds them as one JSON array of texts,
  * percent-encoded. `chromium.mjs` makes the fragment with the same two functions of JavaScript.
  */
object PageArguments:
  /** The fragment for `arguments`, with no `#`. */
  def encode(arguments: Vector[String]): String =
    js.URIUtils.encodeURIComponent(js.JSON.stringify(js.Array(arguments*)))

  /** The arguments of a fragment, with or without its `#`. None when it is no array of texts. */
  def decode(fragment: String): Option[Vector[String]] =
    try
      val text = js.URIUtils.decodeURIComponent(fragment.stripPrefix("#"))
      val parsed = js.JSON.parse(text)
      if !js.Array.isArray(parsed) then None
      else
        val items = parsed.asInstanceOf[js.Array[js.Any]].toVector
        if items.forall(item => js.typeOf(item) == "string") then
          Some(items.map(_.asInstanceOf[String]))
        else None
    catch case _: Throwable => None
end PageArguments

/** How a client program ends, with the exit code of a process. */
enum ProgramEnd(val code: Int) derives CanEqual:
  /** Each check passed. */
  case Passed extends ProgramEnd(0)

  /** A check failed, or the program met a defect. */
  case Failed extends ProgramEnd(1)

  /** The arguments cannot be read. */
  case BadArguments extends ProgramEnd(2)

/** Where the linked client program runs. */
enum ProgramHost:
  /** Node.js or Bun: the arguments come from `process.argv`, and the lines go to the standard
    * output.
    */
  case Process(process: js.Dynamic)

  /** A page: the arguments come from the fragment of its URL, and the lines go to the console,
    * where the program that started the browser reads them.
    */
  case Page(location: js.Dynamic)

object ProgramHost:
  /** The host of this run. A page has a `document`, also when a script of it defines `process`.
    * Elsewhere `process` is a global of Node.js and Bun, and no module.
    */
  def find(): ProgramHost =
    if js.typeOf(js.Dynamic.global.document) != "undefined" then Page(js.Dynamic.global.location)
    else Process(js.Dynamic.global.process)

  /** Most time that a process stays after its last line when a handle is still open. */
  private val LingerMillis = 2000

  extension (host: ProgramHost)
    /** The arguments of the program, or none when the host gives none that can be read. */
    def arguments: Option[Vector[String]] = host match
      case Process(process) => Some(process.argv.asInstanceOf[js.Array[String]].toVector.drop(2))
      case Page(location) => PageArguments.decode(location.hash.asInstanceOf[String])

    def write(text: String): Unit = host match
      case Process(process) =>
        val _ = process.stdout.write(text + "\n")
      case Page(_) =>
        val _ = js.Dynamic.global.console.log(text)

    /** End the program.
      *
      * A process ends by itself when its last handle closed. `process.exit` right after a `fetch`
      * and a WebSocket aborts Node.js on Windows, so it is called only when a handle is still open
      * after a wait, by a timer that does not hold the process open. A page says its code in a
      * line.
      */
    def end(how: ProgramEnd): Unit = host match
      case Process(process) =>
        process.exitCode = how.code
        val timer = js.Dynamic.global.setTimeout(() => process.exit(how.code), LingerMillis)
        if js.typeOf(timer.unref) == "function" then
          val _ = timer.unref()
      case Page(_) => host.write(s"exit ${how.code}")
  end extension
end ProgramHost

/** The client of this port on Scala.js as a program: one linked script for Node.js, Bun and a page.
  * Its arguments and its lines are those of each client of the suite.
  */
object JsClientProgram:
  def main(args: Array[String]): Unit =
    val host = ProgramHost.find()
    host.arguments.toRight("The arguments cannot be read.").flatMap(ClientArguments.parse) match
      case Left(problem) =>
        host.write(problem)
        host.end(ProgramEnd.BadArguments)
      case Right(task) =>
        given ClientTransport = new FetchTransport()
        val write: ReportLine => Unit < Sync = line =>
          Sync.defer(host.write(ReportLine.render(line)))
        val lines = task match
          case ClientTask.Scenarios(target, scenarios) => Driver.runAll(scenarios, target)(write)
          case ClientTask.Silent(mute, quiet, checks) =>
            Driver.runSilent(checks, mute, quiet)(write)
        val program = lines.map { written =>
          val failed = written.exists {
            case _: ReportLine.Failed => true
            case _ => false
          }
          Sync.defer(host.end(if failed then ProgramEnd.Failed else ProgramEnd.Passed))
        }
        import AllowUnsafe.embrace.danger
        val fiber = Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(program))
        // A defect of the program itself gives no line of a check. The host still learns the end,
        // so a page does not wait for the limit of its browser.
        fiber.unsafe.onComplete {
          case Result.Panic(defect) =>
            host.write(s"defect ${defect.getClass.getName}")
            host.end(ProgramEnd.Failed)
          case _ => ()
        }
    end match
  end main
end JsClientProgram
