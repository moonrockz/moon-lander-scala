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
  /** The host of this run. `process` is a global of Node.js and Bun, and no module. */
  def find(): ProgramHost =
    if js.typeOf(js.Dynamic.global.process) != "undefined" &&
      js.typeOf(js.Dynamic.global.process.argv) != "undefined"
    then Process(js.Dynamic.global.process)
    else Page(js.Dynamic.global.location)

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

    /** End the program with `code`.
      *
      * A process ends by itself when its last handle closed. `process.exit` right after a `fetch`
      * and a WebSocket aborts Node.js on Windows, so it is called only when a handle is still open
      * after a wait, by a timer that does not hold the process open. A page says its code in a
      * line.
      */
    def end(code: Int): Unit = host match
      case Process(process) =>
        process.exitCode = code
        val timer = js.Dynamic.global.setTimeout(() => process.exit(code), LingerMillis)
        if js.typeOf(timer.unref) == "function" then
          val _ = timer.unref()
      case Page(_) => host.write(s"exit $code")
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
        host.end(2)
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
          Sync.defer(host.end(if failed then 1 else 0))
        }
        import AllowUnsafe.embrace.danger
        val _ = Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(program))
    end match
  end main
end JsClientProgram
