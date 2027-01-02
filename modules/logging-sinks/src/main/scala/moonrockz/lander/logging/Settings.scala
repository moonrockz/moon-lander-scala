package moonrockz.lander.logging

import kyo.Result
import moonrockz.lander.core.{AbsolutePath, Quoted}

/** The rule of a log directory that a text breaks, with the rule in words. */
enum LogDirectoryRule(val text: String):
  case Empty extends LogDirectoryRule("the path is empty")
  case Nul extends LogDirectoryRule("the path holds a NUL character")
  case Backslash extends LogDirectoryRule("the path holds \\; a portable path uses / separators")
  case DriveRelative
      extends LogDirectoryRule("a drive letter and : must have / after them, for example C:/")
  case IncompleteUnc
      extends LogDirectoryRule("a path that starts with // must name a server and a share")
  case NotAbsolute extends LogDirectoryRule("the path must be absolute")

/** An absolute directory for log files, on every target. The text has `/` separators for a drive or
  * UNC form. Two directories are equal when their texts are equal.
  */
opaque type LogDirectory = AbsolutePath

object LogDirectory:
  import LogDirectoryRule.*

  private enum Root:
    case Posix, Current
    case Drive(letter: Char)
    case Unc(server: String, share: String)

  /** A root and the names below it. Empty names and `.` names are left out, and a `..` name stays,
    * because the parent of a symbolic link on a disk is not its lexical parent.
    */
  final private case class Tree(root: Root, names: Vector[String]):
    def below(base: Tree): Tree = root match
      case Root.Current => Tree(base.root, base.names ++ names)
      case _ => this

    def render: String =
      val joined = names.mkString("/")
      root match
        case Root.Posix => "/" + joined
        case Root.Drive(letter) => s"$letter:/$joined"
        case Root.Unc(server, share) =>
          s"//$server/$share" + (if names.isEmpty then "" else "/" + joined)
        case Root.Current => if names.isEmpty then "." else joined

  private def asciiLetter(c: Char): Boolean = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')

  private def names(text: String): Vector[String] =
    text.split("/", -1).toVector.filter(name => name.nonEmpty && name != ".")

  /** Read a portable path text. It is not empty, has no NUL character and no `\`. A drive letter
    * and `:` have `/` after them, and `//` starts a server name and a share name.
    */
  private def tree(text: String): Result[LogDirectoryRule, Tree] =
    if text.isEmpty then Result.fail(Empty)
    else
      text.find(c => c == '\u0000' || c == '\\') match
        case Some('\u0000') => Result.fail(Nul)
        case Some(_) => Result.fail(Backslash)
        case None =>
          if text.startsWith("//") then
            val parts = text.substring(2).split("/", -1).toVector
            if parts.length >= 2 && parts(0).nonEmpty && parts(1).nonEmpty then
              Result.succeed(
                Tree(
                  Root.Unc(parts(0), parts(1)),
                  parts.drop(2).filter(name => name.nonEmpty && name != ".")
                )
              )
            else Result.fail(IncompleteUnc)
          else if text.startsWith("/") then
            Result.succeed(Tree(Root.Posix, names(text.substring(1))))
          else if text.length >= 2 && asciiLetter(text.charAt(0)) && text.charAt(1) == ':' then
            if text.length >= 3 && text.charAt(2) == '/' then
              Result.succeed(Tree(Root.Drive(text.charAt(0)), names(text.substring(3))))
            else Result.fail(DriveRelative)
          else Result.succeed(Tree(Root.Current, names(text)))

  private def absolute(text: String): Result[LogDirectoryRule, AbsolutePath] =
    AbsolutePath.parse(text).mapFailure(_ => NotAbsolute)

  /** A log directory from an absolute path. The text stays as written. A NUL character fails. */
  def fromAbsolute(path: AbsolutePath): Result[LogDirectoryRule, LogDirectory] =
    if path.value.indexOf('\u0000') >= 0 then Result.fail(Nul) else Result.succeed(path)

  /** The log directory that a configured text names.
    *
    * A text that is an `AbsolutePath` is absolute: when it also reads as a portable path, its empty
    * names and `.` names go away, and when it does not (a POSIX path with `\`), it stays as
    * written. Any other text is relative: it must read as a portable path, and its names go below
    * the names of `base`, which must read as a portable path too.
    */
  def resolve(base: AbsolutePath, text: String): Result[LogDirectoryRule, LogDirectory] =
    AbsolutePath.parse(text) match
      case Result.Success(written) =>
        fromAbsolute(tree(written.value).flatMap(read => absolute(read.render)).getOrElse(written))
      case _ =>
        for
          root <- tree(base.value)
          relative <- tree(text)
          path <- absolute(relative.below(root).render)
          directory <- fromAbsolute(path)
        yield directory

  extension (directory: LogDirectory)
    /** The absolute path of the directory. */
    def path: AbsolutePath = directory

    /** The text of the directory. */
    def value: String = AbsolutePath.value(directory)
end LogDirectory

enum Stream:
  case Stderr, Stdout
final case class ConsoleSettings(
    stream: Stream = Stream.Stderr,
    color: Color = Color.Auto,
    theme: Theme = Theme.Literate,
    context: Boolean = false,
    filter: Option[FilterRules] = None
):
  /** The default level of the console rules: `Critical` for `Off`, and `Information` for a console
    * that uses the session rules.
    */
  def minimum: Level = LoggingSettings.floor(filter)

  /** The theme to render with: the theme of the console when the color mode, the terminal and the
    * environment permit styles, else `Plain`.
    */
  def renderTheme(terminal: TerminalCapability, hint: ColorHint): Theme =
    if color.styles(terminal, hint) then theme else Theme.Plain
end ConsoleSettings

/** One log file destination. Each field is valid by construction, so a caller can make the settings
  * in code or bind them from configuration.
  *
  * @param name
  *   the sink name, for example `SinkName.file` of the configured name
  * @param directory
  *   the caller's handle for the log directory
  * @param files
  *   the stem, the format and the rolling policy of the files
  * @param retention
  *   which old files stay after a roll
  * @param properties
  *   the property layout of a JSON Lines record
  * @param context
  *   true when a text line includes the context properties
  * @param filter
  *   the rules of this file, or none to use the session rules
  */
final case class FileSettings[P](
    name: SinkName,
    directory: P,
    files: FileSet,
    retention: Retention = Retention.default,
    properties: JsonProperties = JsonProperties.OrderedArray,
    context: Boolean = false,
    filter: Option[FilterRules] = None
):
  /** The stem of the file names. */
  def stem: Stem = files.stem

  /** The format of the records. */
  def format: FileFormat = files.format

  /** The default level of the file rules: `Critical` for `Off`, and `Information` for a file that
    * uses the session rules.
    */
  def minimum: Level = LoggingSettings.floor(filter)

  /** The text of one record for this file: a text line, with the context properties when the file
    * includes them, or a JSON Lines record with the property policy of the file. The policy does
    * not change a text line.
    */
  def render(record: LogRecord): String = format match
    case FileFormat.Text => Format.text(record, context)
    case FileFormat.JsonLines => Format.json(record, properties)
end FileSettings

/** Two file destinations of one session that use the same file set. A file set has one writer.
  *
  * @param files
  *   the file set of the second destination. Its ownership marker is the one that both would take
  */
final case class DuplicateFileSet(first: SinkName, second: SinkName, files: FileSet)
    derives CanEqual:
  /** Text for people. */
  def message: String =
    s"The destinations ${Quoted.text(first.value)} and ${Quoted.text(second.value)} " +
      s"use the file set ${Quoted.text(files.markerName)} in one directory"

final case class LoggingSettings[P] private (
    rules: FilterRules,
    limits: Limits,
    console: Option[ConsoleSettings],
    files: Vector[FileSettings[P]]
):
  def withRules(rules: FilterRules): LoggingSettings[P] = copy(rules = rules)
  def withLimits(limits: Limits): LoggingSettings[P] = copy(limits = limits)
  def withConsole(console: Option[ConsoleSettings]): LoggingSettings[P] = copy(console = console)

  /** These settings with `files` in place of their files. Two destinations can share a directory,
    * and not the directory, the stem and the format together.
    */
  def withFiles(files: Vector[FileSettings[P]]): Result[DuplicateFileSet, LoggingSettings[P]] =
    def set(file: FileSettings[P]) = (file.directory, file.files.markerName)
    files.zipWithIndex
      .flatMap((file, i) => files.take(i).find(set(_) == set(file)).map(_ -> file))
      .headOption match
      case Some((first, second)) =>
        Result.fail(DuplicateFileSet(first.name, second.name, second.files))
      case None => Result.succeed(copy(files = files))

  /** These settings with no file destination. */
  private[logging] def withoutFiles: LoggingSettings[P] = copy(files = Vector.empty)

  /** Whether a destination with the rules `filter` accepts an event. A destination with no rules
    * uses the session rules.
    */
  def allows(filter: Option[FilterRules], category: Option[String], level: Level): Boolean =
    filter.getOrElse(rules).allows(category, level)

  /** Whether the console accepts an event. False with no console. */
  def consoleAllows(category: Option[String], level: Level): Boolean =
    console.exists(c => allows(c.filter, category, level))
end LoggingSettings

object LoggingSettings:
  /** A console on standard error, no file, the default rules and the standard limits. */
  def standard[P]: LoggingSettings[P] =
    new LoggingSettings(FilterRules(), Limits.standard, Some(ConsoleSettings()), Vector.empty)

  private[logging] def floor(filter: Option[FilterRules]): Level =
    filter.map(_.default) match
      case None => Level.Information
      case Some(LevelFilter.AtLeast(level)) => level
      case Some(LevelFilter.Off) => Level.Critical
