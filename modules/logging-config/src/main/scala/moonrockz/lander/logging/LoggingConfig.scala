package moonrockz.lander.logging

import kyo.Result
import moonrockz.lander.config.{
  ConfigDecoder,
  ConfigError,
  ConfigNode,
  ConfigValue,
  DecodeError,
  DecodePath,
  Located,
  Origin,
  PathStep,
  SecretRef,
  Value,
  Violation
}
import moonrockz.lander.core.{AbsolutePath, Ascii, TimeLimit}
import scala.util.boundary
import scala.util.boundary.break

/** What the binder does with a configured key that the logging schema does not name. */
enum UnknownKeys:
  /** Ignore unknown keys. */
  case Allow

  /** Fail at the first unknown key. */
  case Reject

  /** As `Reject`, but accept each listed path and the keys below it. A path starts at the bound
    * section, so `console.colour` names that key of the bound section. A path with no step accepts
    * every key.
    */
  case RejectExcept(paths: Vector[DecodePath])

/** The settings of a log session from a configuration. */
object LoggingConfig:
  /** The section path that a caller gets when it gives none: `logging`. */
  val defaultPath: DecodePath = DecodePath.field("logging")

  private type Stop = boundary.Label[Result[ConfigError, Nothing]]

  private val RecordAboveQueue =
    "invalid record byte limit: it must not be more than the queue byte limit"

  /** Tab, line feed, carriage return and space go from both ends, and ASCII letters become lower
    * case. These are the defaults of `String::trim` and `String::to_lower` in the MoonBit core
    * library.
    */
  private[logging] def token(text: String): String =
    def outer(c: Char) = c == '\t' || c == '\n' || c == '\r' || c == ' '
    val start = text.indexWhere(c => !outer(c))
    if start < 0 then ""
    else Ascii.lower(text.substring(start, text.lastIndexWhere(c => !outer(c)) + 1))

  /** One key of the section: its path for failures, its path below the section for the unknown key
    * policy, its node when the configuration sets it, and the nearest table that is set.
    */
  final private case class Cursor(
      path: DecodePath,
      relative: Vector[String],
      node: Option[ConfigNode],
      owner: Option[ConfigNode]
  ):
    /** The fields of a table. A table with the one key `env`, `file`, `command` or `keyring` in the
      * shape of a secret reference arrives as that reference. Here it is the table that it was
      * written as, and its one field has no source of its own. The reference is never resolved.
      */
    private def fields: Option[Map[String, ConfigNode]] = node.flatMap { set =>
      set.value match
        case Value.Table(_) => Some(set.fields)
        case Value.Secret(reference) =>
          val (name, written) = reference match
            case SecretRef.Env(variable) => "env" -> ConfigValue.Text(variable)
            case SecretRef.File(file) => "file" -> ConfigValue.Text(file)
            case SecretRef.Command(args) =>
              "command" -> ConfigValue.Sequence(args.map(ConfigValue.Text(_)))
            case SecretRef.Keyring(service, account) =>
              "keyring" -> ConfigValue.Record(
                Map("service" -> ConfigValue.Text(service), "account" -> ConfigValue.Text(account))
              )
          Some(Map(name -> ConfigNode.fromValue(written)))
        case _ => None
    }

    def child(name: String): Cursor =
      Cursor(path.field(name), relative :+ name, fields.flatMap(_.get(name)), node.orElse(owner))

    def present: Boolean = node.isDefined

    private def sources: Vector[Origin] =
      val own = node.toVector.flatMap(_.sources)
      if own.nonEmpty then own else owner.toVector.flatMap(_.sources)

    def origin: Origin = node.flatMap(_.origin).getOrElse(Origin.Explicit)

    def error(reason: DecodeError): ConfigError = path.toKeyPath match
      case Some(key) => ConfigError.Decode(key, reason, sources)
      case None => ConfigError.DecodeAt(path, reason, sources)

    /** Stop the binding. `rule` names the broken rule and never holds the configured value. */
    def fail(rule: String)(using Stop): Nothing = break(Result.fail(error(DecodeError(rule))))

    private def isTable: Boolean = fields.isDefined

    def table(using Stop): Unit = if present && !isTable then fail("expected table")

    /** The names of a table, shorter names first and then by UTF-16 unit. */
    def names: Vector[String] =
      fields.toVector.flatMap(_.keys).sortBy(name => (name.length, name))

    /** The entries of a table whose names are data. */
    def entries(using Stop): Vector[(String, Cursor)] =
      table
      names.map(name => name -> child(name))

    def as[A](using decoder: ConfigDecoder[A], stop: Stop): A = node match
      case None => fail("missing value")
      case Some(set) =>
        decoder.decode(set) match
          case Result.Success(value) => value
          case Result.Failure(reason) => fail(reason.rule)
          case Result.Panic(_) => fail("decode failed")

    def flag(default: Boolean)(using Stop): Boolean = if present then as[Boolean] else default

    def option[A](what: String, expected: String)(choices: (String, A)*)(using Stop): A =
      val chosen = token(as[String])
      choices
        .collectFirst { case (text, value) if text == chosen => value }
        .getOrElse(fail(s"invalid $what: expected $expected"))

    def optionOr[A](default: A, what: String, expected: String)(choices: (String, A)*)(using
        Stop
    ): A = if present then option(what, expected)(choices*) else default

    def level(using Stop): LevelFilter =
      option[LevelFilter](
        "log level",
        "Trace, Debug, Information, Warning, Error, Critical, or Off"
      )(
        "trace" -> LevelFilter.AtLeast(Level.Trace),
        "debug" -> LevelFilter.AtLeast(Level.Debug),
        "information" -> LevelFilter.AtLeast(Level.Information),
        "warning" -> LevelFilter.AtLeast(Level.Warning),
        "error" -> LevelFilter.AtLeast(Level.Error),
        "critical" -> LevelFilter.AtLeast(Level.Critical),
        "off" -> LevelFilter.Off
      )

    /** `base` with one rule for each entry. A configured prefix replaces a rule of `base`. */
    def categories(base: FilterRules)(using Stop): FilterRules =
      entries.foldLeft(base) { case (rules, (name, entry)) =>
        val prefix = CategoryPrefix.parse(name) match
          case Result.Success(parsed) => parsed
          case Result.Failure(error) => entry.fail("invalid category prefix: " + error.reason)
          case Result.Panic(error) => throw error
        rules.withRule(prefix, entry.level)
      }

    /** The rules of a destination, or none when it sets no `level` and no `categories`. The session
      * category rules are not part of them.
      */
    def sinkRules(sessionDefault: LevelFilter)(using Stop): Option[FilterRules] =
      val levelKey = child("level")
      val categoriesKey = child("categories")
      Option.when(levelKey.present || categoriesKey.present) {
        val default = if levelKey.present then levelKey.level else sessionDefault
        categoriesKey.categories(FilterRules(default))
      }

    def known(policy: UnknownKeys, allowed: String*)(using Stop): Unit = policy match
      case UnknownKeys.Allow => ()
      case UnknownKeys.Reject => reject(allowed.toSet, Vector.empty)
      case UnknownKeys.RejectExcept(paths) => reject(allowed.toSet, paths.map(_.steps))

    private def reject(allowed: Set[String], accepted: Vector[Vector[PathStep]])(using
        Stop
    ): Unit =
      names.foreach { name =>
        if !allowed.contains(name) then
          val key = child(name)
          val steps: Vector[PathStep] = key.relative.map(PathStep.Field(_))
          if accepted.exists(listed => steps.startsWith(listed)) then ()
          else if key.isTable && accepted.exists(listed => listed.startsWith(steps)) then
            key.reject(Set.empty, accepted)
          else key.fail("unknown key")
      }

    def positive[A](default: A, rule: String)(using
        decoder: ConfigDecoder[A],
        number: Numeric[A],
        stop: Stop
    ): A =
      if !present then default
      else
        val value = as[A]
        if number.lteq(value, number.zero) then fail(rule) else value

    def console(policy: UnknownKeys, sessionDefault: LevelFilter, context: Boolean)(using
        Stop
    ): Option[ConsoleSettings] =
      table
      known(policy, "enabled", "stream", "level", "categories", "color", "theme", "include_context")
      Option.when(child("enabled").flag(true)) {
        ConsoleSettings(
          child("stream").optionOr(Stream.Stderr, "console stream", "stderr or stdout")(
            "stderr" -> Stream.Stderr,
            "standarderror" -> Stream.Stderr,
            "standard_error" -> Stream.Stderr,
            "stdout" -> Stream.Stdout,
            "standardoutput" -> Stream.Stdout,
            "standard_output" -> Stream.Stdout
          ),
          child("color").optionOr(Color.Auto, "color mode", "auto, always, or never")(
            "auto" -> Color.Auto,
            "always" -> Color.Always,
            "never" -> Color.Never
          ),
          child("theme").optionOr(Theme.Literate, "console theme", "literate or plain")(
            "literate" -> Theme.Literate,
            "plain" -> Theme.Plain
          ),
          child("include_context").flag(context),
          sinkRules(sessionDefault)
        )
      }
    end console

    /** The newest `count` files for a number, all files for the text `all`, and the default with no
      * value.
      */
    def retention(using Stop): Retention = node.map(_.value) match
      case None => Retention.default
      case Some(Value.Text(text)) =>
        if token(text) == "all" then Retention.KeepAll
        else fail("invalid retain_files: expected a positive integer or \"all\"")
      case Some(_) =>
        RetainedFileCount.count(as[Int]) match
          case Result.Success(count) => Retention.KeepNewest(count)
          case _ => fail("invalid retained file count: the value must be greater than zero")

    /** The file byte limit, or the default with no value. */
    def byteLimit(using Stop): FileByteLimit =
      if !present then FileByteLimit.default
      else
        FileByteLimit.bytes(as[Long]) match
          case Result.Success(limit) => limit
          case _ => fail("invalid file byte limit: the value must be greater than zero")

    def limits(policy: UnknownKeys, defaults: Limits)(using Stop): Limits =
      if !present then defaults
      else
        table
        known(policy, "max_events", "max_bytes", "max_record_bytes", "drain_limit")
        val events =
          child("max_events")
            .positive(defaults.events, "invalid queue event limit: it must be 1 or more")
        val bytesKey = child("max_bytes")
        val bytes =
          bytesKey.positive(defaults.bytes, "invalid queue byte limit: it must be 1 or more")
        val recordKey = child("max_record_bytes")
        val record =
          recordKey.positive(defaults.record, "invalid record byte limit: it must be 1 or more")
        val drainKey = child("drain_limit")
        val deadline =
          if drainKey.present then drainKey.as[TimeLimit].toKyoDuration else defaults.deadline
        if record > bytes then
          (recordKey.present, bytesKey.present) match
            case (true, true) => recordKey.conflict(bytesKey)
            case (false, true) => bytesKey.fail(RecordAboveQueue)
            case _ => recordKey.fail(RecordAboveQueue)
        Limits.create(events, bytes, record, deadline).getOrElse(fail("invalid queue limits"))

    /** One failure that names this key and then `other`. A `Violation` holds only `KeyPath` values,
      * so a section path with a name that a `KeyPath` cannot hold names this key alone.
      */
    private def conflict(other: Cursor)(using Stop): Nothing =
      (path.toKeyPath, other.path.toKeyPath) match
        case (Some(first), Some(second)) =>
          break(
            Result.fail(
              ConfigError.Validation(
                Violation(
                  Located(first, origin),
                  Vector(Located(second, other.origin)),
                  RecordAboveQueue
                ),
                Vector.empty
              )
            )
          )
        case _ => fail(RecordAboveQueue)
  end Cursor

  /** The broken stem rule in the words of a binding failure. The text never holds the stem. */
  private def stemRule(rule: StemRule): String = rule match
    case StemRule.Empty | StemRule.TooLong | StemRule.NotLetterStart |
        StemRule.InvalidCharacter(_) =>
      "expected an ASCII letter and then at most 63 ASCII letters, ASCII digits, _ or -"
    case StemRule.NumericSuffix => "the text must not end with _ or - and digits"
    case StemRule.ReservedDeviceName => "the text is a reserved Windows device name"

  /** `defaults` with the configured files in place of its files. */
  private def files[P](
      defaults: LoggingSettings[P],
      key: Cursor,
      base: AbsolutePath,
      policy: UnknownKeys,
      sessionDefault: LevelFilter,
      context: Boolean
  )(locate: LogDirectory => Option[P])(using Stop): LoggingSettings[P] =
    key.table
    val seen = scala.collection.mutable.Set.empty[(LogDirectory, Stem, FileFormat)]
    key.names.foldLeft(defaults.withoutFiles) { (settings, id) =>
      val file = key.child(id)
      file.table
      file.known(
        policy,
        "enabled",
        "directory",
        "stem",
        "format",
        "json_properties",
        "rolling",
        "max_bytes",
        "retain_files",
        "level",
        "categories",
        "include_context"
      )
      if !file.child("enabled").flag(true) then settings
      else
        val name = SinkName
          .parse(id)
          .getOrElse(file.fail("invalid file name: the name is blank or has a control character"))
        val directoryKey = file.child("directory")
        if !directoryKey.present then
          break(Result.fail(file.error(DecodeError.MissingField("directory"))))
        val resolved = LogDirectory.resolve(base, directoryKey.as[String]) match
          case Result.Success(directory) => directory
          case Result.Failure(rule) => directoryKey.fail("invalid log directory: " + rule.text)
          case Result.Panic(error) => throw error
        val directory = locate(resolved).getOrElse(
          directoryKey.fail(
            "invalid log directory: the path is not a valid absolute path on this platform"
          )
        )
        val stemKey = file.child("stem")
        val stem = Stem.parse(if stemKey.present then stemKey.as[String] else id) match
          case Result.Success(parsed) => parsed
          case Result.Failure(error) =>
            (if stemKey.present then stemKey else file)
              .fail("invalid log file stem: " + stemRule(error.rule))
          case Result.Panic(error) => throw error
        val format = file
          .child("format")
          .optionOr(FileFormat.Text, "file format", "text or jsonl")(
            "text" -> FileFormat.Text,
            "jsonl" -> FileFormat.JsonLines,
            "json_lines" -> FileFormat.JsonLines,
            "jsonlines" -> FileFormat.JsonLines
          )
        val properties = file
          .child("json_properties")
          .optionOr(
            JsonProperties.OrderedArray,
            "json_properties",
            "ordered_array or named_object"
          )(
            "ordered_array" -> JsonProperties.OrderedArray,
            "orderedarray" -> JsonProperties.OrderedArray,
            "named_object" -> JsonProperties.NamedObject,
            "namedobject" -> JsonProperties.NamedObject
          )
        // A byte limit that breaks its rule fails for each policy, also for `daily`.
        val limit = file.child("max_bytes").byteLimit
        val daily: FileByteLimit => RollingPolicy = _ => RollingPolicy.Daily
        val size: FileByteLimit => RollingPolicy = RollingPolicy.Size(_)
        val both: FileByteLimit => RollingPolicy = RollingPolicy.DailyAndSize(_)
        val policy = file
          .child("rolling")
          .optionOr(both, "rolling policy", "daily, size, or daily_and_size")(
            "daily" -> daily,
            "size" -> size,
            "daily_and_size" -> both,
            "dailyandsize" -> both
          )(limit)
        val retention = file.child("retain_files").retention
        val fileContext = file.child("include_context").flag(context)
        val rules = file.sinkRules(sessionDefault)
        val made = FileSettings(
          SinkName.file(name),
          directory,
          FileSet(stem, format, policy),
          retention,
          properties,
          fileContext,
          rules
        )
        // `withFiles` compares the handles of the caller. Two handles can be equal for two texts, as
        // two Windows paths that differ only in case, and unequal for one text.
        val fresh = seen.add((resolved, stem, format))
        settings.withFiles(settings.files :+ made) match
          case Result.Success(next) if fresh => next
          case _ => file.fail("duplicate log file set")
      end if
    }
  end files

  /** Bind the logging section. Binding never opens a file.
    *
    * `section` is the node at `path`, which is the start of each failure path. An absent section
    * gives `defaults`. A present section keeps the value of `defaults` for each key that it does
    * not set: the default level, the category rules, the console when there is no `console` table,
    * the files when there is no `files` table, and each queue limit. `include_context` is false
    * unless the section sets it.
    *
    * A relative `directory` resolves below `base`. `locate` gives the caller's handle for a
    * resolved directory, or `None` when the platform cannot use it.
    */
  def bind[P](
      section: Option[ConfigNode],
      base: AbsolutePath,
      path: DecodePath = defaultPath,
      defaults: LoggingSettings[P] = LoggingSettings.standard[P],
      unknown: UnknownKeys = UnknownKeys.Reject
  )(locate: LogDirectory => Option[P]): Result[ConfigError, LoggingSettings[P]] =
    section match
      case None => Result.succeed(defaults)
      case Some(node) =>
        boundary {
          val root = Cursor(path, Vector.empty, Some(node), None)
          root.table
          root.known(unknown, "level", "include_context", "categories", "console", "files", "queue")
          val levelKey = root.child("level")
          val sessionDefault = if levelKey.present then levelKey.level else defaults.rules.default
          val rules = root
            .child("categories")
            .categories(FilterRules(sessionDefault, defaults.rules.categories))
          val contextKey = root.child("include_context")
          val context = contextKey.flag(false)
          val consoleKey = root.child("console")
          val console =
            if consoleKey.present then consoleKey.console(unknown, sessionDefault, context)
            else if contextKey.present then defaults.console.map(_.copy(context = context))
            else defaults.console
          val filesKey = root.child("files")
          val bound =
            if filesKey.present then
              files(defaults, filesKey, base, unknown, sessionDefault, context)(locate)
            else defaults
          val limits = root.child("queue").limits(unknown, defaults.limits)
          Result.succeed(bound.withRules(rules).withLimits(limits).withConsole(console))
        }

  /** Bind only the default level and the category rules of the section. No other key is read, so an
    * unknown key does not fail. An absent section gives rules with `defaultLevel` and no prefix
    * rule.
    */
  def bindRules(
      section: Option[ConfigNode],
      path: DecodePath = defaultPath,
      defaultLevel: LevelFilter = LevelFilter.default
  ): Result[ConfigError, FilterRules] =
    section match
      case None => Result.succeed(FilterRules(defaultLevel))
      case Some(node) =>
        boundary {
          val root = Cursor(path, Vector.empty, Some(node), None)
          root.table
          val levelKey = root.child("level")
          val default = if levelKey.present then levelKey.level else defaultLevel
          Result.succeed(root.child("categories").categories(FilterRules(default)))
        }
end LoggingConfig
