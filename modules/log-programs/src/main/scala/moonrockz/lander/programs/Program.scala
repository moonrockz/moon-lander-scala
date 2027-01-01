package moonrockz.lander.programs

import kyo.Result
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.LogDirectory

/** What a log program does with one session. The names are those of the pinned programs of
  * `moonrockz/moon-lander`.
  */
enum Scenario(val name: String) derives CanEqual:
  /** Three events to the console, a text file and a JSON Lines file. */
  case Standalone extends Scenario("standalone")

  /** A console with styles and two file formats, a clock that goes to the next day, a small size
    * limit, retention, and a burst that is larger than the queue.
    */
  case Fanout extends Scenario("fanout")

  /** A file for errors only and no error, in the log directory `never`. */
  case Quiet extends Scenario("quiet")

  /** More console text than a pipe can hold, and the same records in a file. */
  case Volume extends Scenario("volume")

  /** One event goes to the destinations by its category, and a live switch changes that. */
  case Routing extends Scenario("routing")

  /** The context properties in the console, in text files and in a JSON Lines file. */
  case Context extends Scenario("context")
end Scenario

/** What an owner of the file set `acme` does after its first record. */
enum OwnerMode(val name: String) derives CanEqual:
  /** Write records until somebody ends the process. */
  case Hold extends OwnerMode("hold")

  /** Let a second session of this process try the file set, and then do the same as `Hold`. */
  case Contest extends OwnerMode("contest")

  /** Close the session. */
  case Once extends OwnerMode("once")

/** One run of the program, as its arguments say it. */
enum Program derives CanEqual:
  case Show(scenario: Scenario, directory: LogDirectory)

  /** Write `message` as the first record, and print how that went. */
  case Own(mode: OwnerMode, directory: LogDirectory, message: String)

  /** The arguments that `Program.parse` reads as this program. */
  def arguments: Vector[String] = this match
    case Show(scenario, directory) => Vector(scenario.name, directory.value)
    case Own(mode, directory, message) => Vector(mode.name, directory.value, message)

object Program:
  /** Why arguments are no program. */
  enum Invalid derives CanEqual:
    case Shape
    case Directory(text: String)

  private def directory(text: String): Result[Invalid, LogDirectory] =
    AbsolutePath
      .parse(text)
      .mapFailure(_ => Invalid.Directory(text))
      .flatMap(path => LogDirectory.fromAbsolute(path).mapFailure(_ => Invalid.Directory(text)))

  def parse(arguments: Vector[String]): Result[Invalid, Program] = arguments match
    case Vector(name, path) =>
      Scenario.values.find(_.name == name) match
        case Some(scenario) => directory(path).map(Show(scenario, _))
        case None => Result.fail(Invalid.Shape)
    case Vector(name, path, message) =>
      OwnerMode.values.find(_.name == name) match
        case Some(mode) => directory(path).map(Own(mode, _, message))
        case None => Result.fail(Invalid.Shape)
    case _ => Result.fail(Invalid.Shape)
end Program
