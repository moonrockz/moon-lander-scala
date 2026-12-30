package moonrockz.standards

import scala.util.matching.Regex

/** A mutable boolean that outlives one method: an atomic flag or a boolean field. */
final case class Flag(path: String, name: String, line: Int, reason: Reason) derives CanEqual:
  def key: Known = Known(path, name)

/** What the source says about a flag. */
enum Reason derives CanEqual:
  case Missing
  case Given(text: String)

/** An entry of the list of flags that existed before the check. */
final case class Known(path: String, name: String) derives CanEqual:
  def render: String = s"$path $name"

/** What is wrong with the flags of a source tree. */
enum Problem derives CanEqual:
  /** A flag that is neither on the list nor explained. */
  case Unexplained(flag: Flag)

  /** A line of the list whose flag is gone or explained. The list only gets shorter. */
  case Stale(entry: Known)

  /** A line of the list that is not a path and a name. */
  case Malformed(line: String)

  def render: String = this match
    case Unexplained(flag) =>
      s"${flag.path}:${flag.line}: mutable boolean state `${flag.name}`"
    case Stale(entry) => s"known-flags.txt: remove `${entry.render}`, its flag is gone or explained"
    case Malformed(line) => s"known-flags.txt: `$line` is not `<path> <name>`"
end Problem

/** Finds mutable boolean state in Scala sources.
  *
  * A `var` inside a method is not state, and the standards permit it. The scan sees the difference
  * by the line that encloses the `var`, which it finds by the indentation that `scalafmt` gives.
  */
object StateFlags:
  /** The comment that explains a flag, on its line or in the comment lines just above it. */
  val Marker: String = "two-state:"

  private val access = """(?:private|protected)(?:\[\w+\])?"""
  private val atomic: Vector[Regex] = Vector(
    """(\w+)\s*(?::[^=<]+)?(?:<-|=)\s*(?:new\s+)?\w*AtomicBoolean\b[\w.]*\(""".r,
    """(\w+)\s*(?::[^=<]+)?(?:<-|=)\s*(?:new\s+)?Atomic(?:Ref|Reference)\b(?:\.init)?(?:\[Boolean\])?\((?:true|false)\)""".r
  )
  private val variable: Regex =
    """\bvar\s+(\w+)\s*(?::\s*Boolean\b|=\s*(?:true|false)\b)""".r
  private val typeHeader: Regex =
    s"""^(?:@\\w+\\s+|$access\\s+|(?:final|sealed|abstract|open|case|implicit)\\s+)*(?:class|object|trait|enum)\\s""".r
  private val anonymousClass: Regex = """\bnew\b.*[:{]\s*$""".r

  private def indent(line: String): Int = line.takeWhile(_ == ' ').length

  /** True when the declaration on line `index` belongs to a type or to the file, and not to a
    * method or to another block of code.
    */
  private def isField(lines: Vector[String], index: Int): Boolean =
    // A line that starts with `)` ends a header, which began at the same indentation.
    @annotation.tailrec
    def loop(at: Int, below: Int): Boolean =
      if at < 0 || below <= 0 then true
      else
        val line = lines(at)
        if line.isBlank || isComment(line) || indent(line) >= below then loop(at - 1, below)
        else if line.trim.startsWith(")") then loop(at - 1, indent(line) + 1)
        else
          typeHeader.findFirstIn(line.trim).isDefined || anonymousClass.findFirstIn(line).isDefined
    loop(index - 1, indent(lines(index)))

  private def isComment(line: String): Boolean =
    val text = line.trim
    text.startsWith("//") || text.startsWith("*") || text.startsWith("/*")

  private def markerIn(line: String): Option[String] =
    line.split(Marker, 2) match
      case Array(before, text) if before.contains("//") || isComment(line) =>
        Some(text.stripSuffix("*/").trim).filter(_.nonEmpty)
      case _ => None

  /** The flags of one source file, in order. */
  def scan(path: String, source: String): Vector[Flag] =
    val lines = source.linesIterator.toVector
    lines.zipWithIndex.flatMap { (line, index) =>
      val code = if isComment(line) then "" else line.split("//", 2).head
      val fields = variable.findAllMatchIn(code).map(_.group(1)).toVector
      val names =
        (atomic.flatMap(_.findAllMatchIn(code).map(_.group(1))) ++
          (if fields.nonEmpty && isField(lines, index) then fields else Vector.empty)).distinct
      val comments = line +: lines.take(index).reverseIterator.takeWhile(isComment).toVector
      val reason = comments.flatMap(markerIn).headOption.fold(Reason.Missing)(Reason.Given(_))
      names.map(Flag(path, _, index + 1, reason))
    }

  /** Compare the flags of a tree with the list of known ones. */
  def check(flags: Vector[Flag], list: String): Vector[Problem] =
    val entries = list.linesIterator
      .map(_.trim)
      .filter(line => line.nonEmpty && !line.startsWith("#"))
      .map(line =>
        line.split("\\s+") match
          case Array(path, name) => Right(Known(path, name))
          case _ => Left(Problem.Malformed(line))
      )
      .toVector
    val (malformed, known) = entries.partitionMap(identity)
    val open = flags.filter(_.reason == Reason.Missing)
    // Each entry stands for one flag, so a second flag with a known name is still a new one.
    val stale = known.diff(open.map(_.key)).map(Problem.Stale(_))
    val (_, unexplained) = open.foldLeft((known, Vector.empty[Problem])) {
      case ((left, found), flag) =>
        if left.contains(flag.key) then (left.diff(Vector(flag.key)), found)
        else (left, found :+ Problem.Unexplained(flag))
    }
    malformed ++ unexplained ++ stale
  end check
end StateFlags
