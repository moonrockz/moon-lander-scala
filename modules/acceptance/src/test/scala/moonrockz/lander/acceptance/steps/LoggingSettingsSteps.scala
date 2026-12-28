package moonrockz.lander.acceptance.steps

import io.cucumber.datatable.DataTable
import io.cucumber.scala.{EN, ScalaDsl}
import kyo.Result
import moonrockz.lander.config.{ConfigError, DecodePath, MixedConfig, RawLayer}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.*
import scala.jdk.CollectionConverters.*

/** Steps of the J1.15 journey: an operator configures logging in layers and reads a failure. The
  * steps use the portable binder, so a base directory of either platform reads the same on each
  * machine that runs them.
  */
final class LoggingSettingsSteps extends ScalaDsl with EN:
  private var layers = Vector.empty[RawLayer]
  private var env = Map.empty[String, String]
  private var bound = Option.empty[Result[ConfigError, LoggingSettings[LogDirectory]]]

  private def settings: LoggingSettings[LogDirectory] = bound match
    case Some(Result.Success(made)) => made
    case other => sys.error(s"expected logging settings, found $other")
  private def failure: ConfigError = bound match
    case Some(Result.Failure(error)) => error
    case other => sys.error(s"expected a logging settings failure, found $other")
  private def console: ConsoleSettings =
    settings.console.getOrElse(sys.error("expected a console"))

  /** The rule and each `path -> source` of a failure. */
  private def locations(error: ConfigError): (String, Vector[(String, String)]) = error match
    case ConfigError.Decode(key, reason, sources) =>
      reason.rule -> sources.map(source => key.dotted -> source.label)
    case ConfigError.DecodeAt(path, reason, sources) =>
      reason.rule -> sources.map(source => path.render -> source.label)
    case ConfigError.Validation(first, rest) if rest.isEmpty =>
      first.rule -> (first.first +: first.rest).map(at => at.value.dotted -> at.origin.label)
    case other => sys.error(s"expected a logging settings failure with a path, found $other")

  private def bind(base: String, unknown: UnknownKeys): Unit =
    val root = AbsolutePath.parse(base).getOrElse(sys.error(s"not an absolute path: $base"))
    val config = MixedConfig
      .load(layers, envPrefix = Option.when(env.nonEmpty)("ACME"), env = env)
      .getOrElse(sys.error("the logging files did not load"))
    val section = config.root.section(LoggingSettings.defaultPath)
    bound = Some(LoggingSettings.bind(section, root, unknown = unknown)(Some(_)))

  Given("no logging configuration") { () =>
    layers = Vector.empty
    env = Map.empty
  }
  Given("the logging file {string}:") { (name: String, text: String) =>
    layers :+= RawLayer(name, text.replace("\r\n", "\n"))
  }
  Given("the environment variable {string} is {string}") { (name: String, value: String) =>
    env += name -> value
  }
  When("I bind the logging settings below {string}") { (base: String) =>
    bind(base, UnknownKeys.Reject)
  }
  When("I bind the logging settings below {string} and accept the key {string}") {
    (base: String, key: String) =>
      val path = key.split('.').foldLeft(DecodePath.root)((path, name) => path.field(name))
      bind(base, UnknownKeys.RejectExcept(Vector(path)))
  }
  Then("the console writes to {word} from {word}") { (stream: String, level: String) =>
    val expected = if stream == "stdout" then Stream.Stdout else Stream.Stderr
    assert(console.stream == expected, s"stream ${console.stream}")
    val minimum = Level.valueOf(level)
    assert(settings.consoleAllows(None, minimum), s"$level is not allowed")
    assert(
      Level.values
        .filter(_.ordinal < minimum.ordinal)
        .forall(l => !settings.consoleAllows(None, l)),
      s"a level below $level is allowed"
    )
  }
  Then("the console allows {string} at {word}") { (category: String, level: String) =>
    assert(settings.consoleAllows(Some(category), Level.valueOf(level)))
  }
  Then("the console does not allow {string} at {word}") { (category: String, level: String) =>
    assert(!settings.consoleAllows(Some(category), Level.valueOf(level)))
  }
  Then("the queue holds {int} events") { (count: Int) =>
    assert(settings.limits.events == count)
  }
  Then("there are no log files") { () =>
    assert(settings.files.isEmpty)
  }
  Then("the log file {string} is in {string} with the stem {string}") {
    (name: String, directory: String, stem: String) =>
      val file = settings.files
        .find(_.name.value == name)
        .getOrElse(sys.error(s"no log file $name in ${settings.files.map(_.name.value)}"))
      assert(file.directory.value == directory, file.directory.value)
      assert(file.stem.value == stem, file.stem.value)
  }
  Then("the logging settings fail with {string} at:") { (rule: String, table: DataTable) =>
    val expected =
      table.asMaps().asScala.toVector.map(row => row.get("path") -> row.get("source"))
    val (found, at) = locations(failure)
    assert(found == rule, found)
    assert(at == expected, at.toString)
  }
  Then("the logging failure does not hold {string}") { (value: String) =>
    assert(!failure.toString.contains(value) && !failure.message.contains(value))
  }
end LoggingSettingsSteps
