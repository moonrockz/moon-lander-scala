package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Result, Sync, <}
import moonrockz.lander.logging.*

/** Steps of the J1.14 journey: a developer writes and routes log events on the JVM. */
final class LogEventSteps extends ScalaDsl with EN:
  import kyo.AllowUnsafe.embrace.danger

  /** An error whose text is exactly `text`. */
  final private class Fault(text: String) extends Exception(text):
    override def toString: String = text

  private def run[A](body: A < Sync): A = Sync.Unsafe.evalOrThrow(body)
  private val memory = run(Logger.memory)
  private var logger: Logger = memory
  private var switch = Option.empty[LevelSwitch]
  private var fault = Option.empty[Fault]
  private var prefix = Option.empty[Result[FilterError, CategoryPrefix]]

  private def events: Vector[LogEvent] = run(memory.events)
  private def event: LogEvent = events match
    case Vector(only) => only
    case other => sys.error(s"expected one log event, found ${other.size}")
  private def filter(text: String): LevelFilter =
    if text == "Off" then LevelFilter.Off else LevelFilter.AtLeast(Level.valueOf(text))

  Given(
    "a logger with the category {string} that a library wraps with the category {string}"
  ) { (receiver: String, callSite: String) =>
    logger = memory.category(receiver).category(callSite)
  }
  Given("a logger behind a level switch at {word}") { (level: String) =>
    val made = run(LevelSwitch.init(filter(level)))
    switch = Some(made)
    logger = memory.minLevel(made)
  }
  When("I log {string} at {word}") { (message: String, level: String) =>
    run(logger.write(Level.valueOf(level), message))
  }
  When("I log the error {string} with the message {string}") { (text: String, message: String) =>
    val made = Fault(text)
    fault = Some(made)
    run(logger.error(made, message))
  }
  When("I log the template {string} with the text {string}") { (template: String, text: String) =>
    run(logger.info(template, Arg(text)))
  }
  When("I set the level switch to {word}") { (level: String) =>
    run(switch.getOrElse(sys.error("no level switch")).set(filter(level)))
  }
  When("I parse the category prefix {string}") { (text: String) =>
    prefix = Some(CategoryPrefix.parse(text))
  }
  Then("the log event keeps the error value") { () =>
    assert(event.error.map(_.value) == fault)
  }
  Then("the log event line is:") { (line: String) =>
    assert(Format.line(event) == line.replace("\r\n", "\n"))
  }
  Then("the log event message is {string}") { (message: String) =>
    assert(event.message == message)
  }
  Then("the log event has {int} template property") { (count: Int) =>
    assert(event.properties.size == count)
  }
  Then("the log event category is {string}") { (category: String) =>
    assert(event.category == Some(category))
  }
  Then("the kept log messages are {string}") { (messages: String) =>
    assert(events.map(_.message) == messages.split(", ").toVector)
  }
  Then("the category prefix error message is:") { (message: String) =>
    prefix match
      case Some(Result.Failure(error)) => assert(error.message == message)
      case other => sys.error(s"expected a category prefix error, found $other")
  }
end LogEventSteps
