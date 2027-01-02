package moonrockz.lander

import java.io.File
import java.nio.file.{Files, Path}
import kyo.Result
import kyo.test.*
import moonrockz.lander.config.{ConfigError, ConfigNode, ConfigValue, DecodePath, Origin}
import moonrockz.lander.config.ConfigValue.{Record, Text, Whole}
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must
import scala.util.Using

/** The JVM adapter of the logging binder: the two scenarios of R332 that need `java.nio.file`. The
  * portable rules are in `SettingsParityTest` of `moon-lander-logging-config`.
  */
class JvmLoggingBindTest extends Test[Any]:
  private val windows = File.separatorChar == '\\'

  /** An absolute directory text of this platform and one of the other platform. */
  private val (native, foreign) =
    if windows then ("C:/logs/acme", "/var/log/acme") else ("/var/log/acme", "C:/logs/acme")

  private def section(fields: (String, ConfigValue)*): ConfigNode =
    ConfigNode.fromValue(Record(fields.toMap))

  private def file(directory: String): ConfigNode =
    section("files" -> Record(Map("main" -> Record(Map("directory" -> Text(directory))))))

  private def location(result: Result[ConfigError, Any]): (String, String) = result match
    case Result.Failure(ConfigError.Decode(key, reason, _)) => key.dotted -> reason.rule
    case Result.Failure(ConfigError.DecodeAt(path, reason, _)) => path.render -> reason.rule
    case other => sys.error(s"expected a decode failure, got $other")

  private def entries(dir: Path): Long = Using.resource(Files.list(dir))(_.count())

  "R332 Safe failures and Scala rules" - {
    "JVM adapter rejects a directory that is not absolute on its platform (Scala only)" in {
      val base = Files.createTempDirectory("jvm-logging-bind")
      try
        assert(
          location(JvmLogging.bind(Some(file(foreign)), base)) == (
            "logging.files.main.directory",
            "invalid log directory: the path is not a valid absolute path on this platform"
          )
        )
        // A text that the platform cannot read as a path fails at the same key.
        if windows then
          assert(
            location(JvmLogging.bind(Some(file("logs/what?")), base)) == (
              "logging.files.main.directory",
              "invalid log directory: the path is not a valid absolute path on this platform"
            )
          )
        val inside = base.resolve("inside")
        val absolute = JvmLogging
          .bind(Some(file(inside.toString.replace('\\', '/'))), base)
          .getOrElse(fail("native directory"))
        assert(absolute.files.map(_.directory) == Vector(inside))
        // A relative directory is below the base, with the portable rules and no file system call.
        val relative =
          JvmLogging.bind(Some(file("./logs//diag/")), base).getOrElse(fail("relative directory"))
        assert(relative.files.map(_.directory) == Vector(base.resolve("logs").resolve("diag")))
        assert(relative.files.forall(_.directory.isAbsolute))
        // `..` stays in the directory: the binder does not remove it.
        val sibling = base.getFileName.toString + "-sibling"
        val parent =
          JvmLogging.bind(Some(file("../" + sibling)), base).getOrElse(fail("parent directory"))
        assert(parent.files.map(_.directory) == Vector(base.resolve("..").resolve(sibling)))
        // A base that is not absolute is read from the working directory.
        val working = JvmLogging.bind(Some(file("logs")), Path.of("rel")).getOrElse(fail("working"))
        assert(
          working.files.map(_.directory) == Vector(Path.of("rel").toAbsolutePath.resolve("logs"))
        )
        // Binding makes no directory.
        assert(entries(base) == 0L)
        assert(!Files.exists(base.resolveSibling(sibling)))
        assert(!Files.exists(Path.of("rel")))
      finally Files.delete(base)
      end try
    }
    "JVM adapter takes the section path, the defaults and the policy (Scala only)" in {
      val base = Path.of(native)
      val path = DecodePath.field("services").field("worker").field("logging")
      val limits = must(
        Limits.create(16, Limits.standard.bytes, Limits.standard.record, Limits.standard.deadline)
      )
      val defaults = LoggingSettings
        .standard[Path]
        .withRules(FilterRules.fromLevel(Level.Debug))
        .withLimits(limits)
      val policy = UnknownKeys.RejectExcept(Vector(DecodePath.field("console").field("colour")))
      val console = section(
        "console" -> Record(Map("colour" -> Text("always"), "stream" -> Text("stdout")))
      )

      // No section: the defaults of the caller.
      assert(JvmLogging.bind(None, base, path, defaults, policy) == Result.succeed(defaults))
      // A section: the listed key binds and unset keys keep the defaults.
      val bound =
        JvmLogging.bind(Some(console), base, path, defaults, policy).getOrElse(fail("bound"))
      assert(bound.console.map(_.stream) == Some(Stream.Stdout))
      assert(bound.rules.default == LevelFilter.AtLeast(Level.Debug))
      assert(bound.limits.events == 16)
      // The default policy rejects the key, at a path that starts with the section path.
      assert(
        location(JvmLogging.bind(Some(console), base, path, defaults)) ==
          ("services.worker.logging.console.colour", "unknown key")
      )
      assert(
        location(JvmLogging.bind(Some(console), base)) == ("logging.console.colour", "unknown key")
      )
      // A two-key failure starts with the section path too.
      val queue = section(
        "queue" -> Record(Map("max_bytes" -> Whole(10), "max_record_bytes" -> Whole(11)))
      )
      JvmLogging.bind(Some(queue), base, path) match
        case Result.Failure(ConfigError.Validation(first, rest)) =>
          assert(rest.isEmpty)
          assert(
            (first.first +: first.rest).map(at => at.value.dotted -> at.origin) == Vector(
              "services.worker.logging.queue.max_record_bytes" -> Origin.Explicit,
              "services.worker.logging.queue.max_bytes" -> Origin.Explicit
            )
          )
        case other => fail(s"expected a validation failure, got $other")
    }
  }
end JvmLoggingBindTest
