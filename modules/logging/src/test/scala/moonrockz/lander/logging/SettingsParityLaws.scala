package moonrockz.lander.logging

import kyo.Result
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.config.{ConfigNode, ConfigValue, DecodePath}
import moonrockz.lander.config.ConfigValue.{Record, Text, Whole}

/** Laws of the logging binder. Each expected value comes from a rule written apart from the code
  * under test.
  */
class SettingsParityLaws extends PropertyTest[Any]:
  import SettingsParityLaws.*
  import SettingsParityTest.{absolute, bind, blame, paths}

  "R328 an option text binds exactly when its trimmed ASCII lower case form is in the list" -
    forAll(Gen.list(outerGen), wordGen, Gen.list(outerGen), Gen.list(Gen.oneOf(true, false))) {
      (before, word, after, flips) =>
        val written = before.mkString + flipped(word, flips) + after.mkString
        val expected = levelOf(written)
        val bound = bind(Some(section("level" -> Text(written))))
        expected match
          case Some(filter) => assert(bound.map(_.rules.default) == Result.succeed(filter), written)
          case None => assert(paths(bound) == Vector("logging.level"), written)
        // The rules-only form reads the same text in the same way.
        val rules = LoggingSettings.bindRules(Some(section("level" -> Text(written)))) match
          case Result.Success(found) => Some(found.default)
          case _ => None
        assert(rules == expected, written)
    }

  "R329 a directory is its root and its names with no empty name and no dot name" -
    forAll(startGen, Gen.list(nameGen), Gen.oneOf(true, false), baseGen) {
      (start, names, trailing, below) =>
        val (baseRoot, baseNames) = below
        val base = absolute(text(baseRoot, baseNames))
        val plain = text(start, names)
        // `//` starts a server name, so the root alone takes no second `/`.
        val written = if trailing && plain != "/" then plain + "/" else plain
        val expected =
          if isRoot(start) then joined(start, kept(names))
          // The first name of a relative text is in `start`.
          else joined(baseRoot, kept(baseNames) ++ kept(start.dropRight(1) +: names))
        val resolved = LogDirectory.resolve(base, written).getOrElse(fail(s"$written below $base"))
        assert(resolved.value == expected, s"$written below ${base.value}")
        // A resolved directory is absolute and resolves to itself below any base.
        assert(LogDirectory.resolve(absolute("/other"), resolved.value) == Result.succeed(resolved))
        assert(LogDirectory.fromAbsolute(resolved.path) == Result.succeed(resolved))
    }

  "R330 R332 the first unknown key that no exception path accepts fails, shorter names first" -
    forAll(Gen.list(keyGen), Gen.list(keyGen), policyGen) { (keys, excepted, kind) =>
      val names = keys.distinct
      val console = Record(names.map(_ -> Whole(1)).toMap)
      val policy = kind match
        case 0 => UnknownKeys.Allow
        case 1 => UnknownKeys.Reject
        case _ =>
          UnknownKeys.RejectExcept(excepted.map(DecodePath.field("console").field(_)).toVector)
      val refused = kind match
        case 0 => Vector.empty
        case 1 => names.toVector
        case _ => names.toVector.filterNot(excepted.contains)
      // Shorter first, and names of one length by their UTF-16 units.
      val first = refused.sortWith { (left, right) =>
        left.length < right.length || (left.length == right.length && left.compareTo(right) < 0)
      }.headOption
      val bound = bind(Some(section("console" -> console)), unknown = policy)
      first match
        case None => assert(bound.isSuccess, names.toString)
        case Some(name) =>
          assert(
            paths(bound) == Vector(DecodePath.field("logging").field("console").field(name).render)
          )
          assert(blame(bound).map(_.rule) == Vector("unknown key"))
    }

  "R330 a queue binds exactly when each set limit is positive and a record fits the queue" -
    forAll(limitGen, limitGen, limitGen) { (events, bytes, record) =>
      val fields =
        Vector("max_events" -> events, "max_bytes" -> bytes, "max_record_bytes" -> record)
          .collect { case (name, Some(value)) => name -> Whole(value) }
      val bound = bind(Some(section("queue" -> Record(fields.toMap))))
      val standard = Limits.standard
      val queue = "logging.queue."
      val expected: Either[Vector[String], (Int, Long, Long)] =
        if events.exists(_ <= 0) then Left(Vector(queue + "max_events"))
        else if bytes.exists(_ <= 0) then Left(Vector(queue + "max_bytes"))
        else if record.exists(_ <= 0) then Left(Vector(queue + "max_record_bytes"))
        else
          val size = bytes.fold(standard.bytes)(_.toLong)
          val one = record.fold(standard.record)(_.toLong)
          if one <= size then Right((events.fold(standard.events)(_.toInt), size, one))
          else if bytes.isEmpty then Left(Vector(queue + "max_record_bytes"))
          else if record.isEmpty then Left(Vector(queue + "max_bytes"))
          else Left(Vector(queue + "max_record_bytes", queue + "max_bytes"))
      expected match
        case Left(at) => assert(paths(bound) == at, fields.toString)
        case Right(limits) =>
          val found = bound.getOrElse(fail(s"expected limits for $fields"))
          assert((found.limits.events, found.limits.bytes, found.limits.record) == limits)
          assert(found.limits.deadline == standard.deadline)
    }
end SettingsParityLaws

private object SettingsParityLaws:
  def section(fields: (String, ConfigValue)*): ConfigNode =
    ConfigNode.fromValue(Record(fields.toMap))

  /** Characters around an option text: the four that the rule removes, and others that stay. */
  val outerGen: Gen[String] =
    Gen.oneOf(" ", "\t", "\n", "\r", "\u000b", "\f", "\u00a0", "\u2003", "x", "")

  /** Level names and near misses, with a letter that only Unicode case rules change. */
  val wordGen: Gen[String] = Gen.oneOf(
    "trace",
    "debug",
    "information",
    "warning",
    "error",
    "critical",
    "off",
    "warn",
    "info",
    "of f",
    "",
    "tra\u212ae",
    "\u0131nformation",
    "o\ufb00",
    "debug\u0000"
  )

  /** `word` with an upper case letter at each index where `flips` holds true. */
  def flipped(word: String, flips: Seq[Boolean]): String =
    word.zipWithIndex.map { (c, index) =>
      if flips.lift(index).contains(true) && c >= 'a' && c <= 'z' then (c - 32).toChar else c
    }.mkString

  private val levelNames: Map[String, LevelFilter] =
    Map(
      "trace" -> LevelFilter.AtLeast(Level.Trace),
      "debug" -> LevelFilter.AtLeast(Level.Debug),
      "information" -> LevelFilter.AtLeast(Level.Information),
      "warning" -> LevelFilter.AtLeast(Level.Warning),
      "error" -> LevelFilter.AtLeast(Level.Error),
      "critical" -> LevelFilter.AtLeast(Level.Critical),
      "off" -> LevelFilter.Off
    )

  /** The level that a text names, written apart from the binder: tab, line feed, carriage return
    * and space go from both ends, and the letters `A` to `Z` become lower case.
    */
  def levelOf(written: String): Option[LevelFilter] =
    val outer = Set('\t', '\n', '\r', ' ')
    val inner = written.dropWhile(outer).reverse.dropWhile(outer).reverse
    levelNames.get(inner.map(c => if c >= 'A' && c <= 'Z' then (c + 32).toChar else c))

  /** The start of an absolute text. */
  val rootGen: Gen[String] = Gen.oneOf("/", "C:/", "z:/", "//server/share/")

  /** The root and the names of a base directory. */
  val baseGen: Gen[(String, Seq[String])] =
    for
      root <- rootGen
      names <- Gen.list(nameGen)
    yield (root, names.toSeq)

  /** The start of a text: a root, or the first name of a relative text. */
  val startGen: Gen[String] =
    Gen.oneOf("/", "C:/", "z:/", "//server/share/", "r/", "./", "../", "a.b/", "r/", "./")

  val nameGen: Gen[String] = Gen.oneOf("a", "logs", ".", "..", "", "a.b", "...", " ")

  def isRoot(start: String): Boolean = start.startsWith("/") || start.charAt(1) == ':'

  /** A path text. An empty first name after `/` would start a server name, so it is left out. */
  def text(start: String, names: Seq[String]): String =
    start + (if start == "/" then names.dropWhile(_.isEmpty) else names).mkString("/")

  def kept(names: Seq[String]): Seq[String] = names.filter(name => name.nonEmpty && name != ".")

  def joined(root: String, names: Seq[String]): String =
    if root.startsWith("//") && names.isEmpty then root.dropRight(1) else root + names.mkString("/")

  val keyGen: Gen[String] =
    Gen.oneOf("a", "b", "zz", "ab", "colour", "Stream", "level2", "\u00e9", "~")

  /** 0 allows each key, 1 rejects each unknown key, 2 rejects with exception paths. */
  val policyGen: Gen[Int] = Gen.oneOf(0, 1, 2, 2)

  /** A limit that is not set, or a value around zero, around a small size or above the default. */
  val limitGen: Gen[Option[Long]] =
    Gen.oneOf(
      None,
      None,
      Some(-1L),
      Some(0L),
      Some(1L),
      Some(100L),
      Some(200L),
      Some(1048576L),
      Some(1048577L),
      Some(8388608L),
      Some(8388609L)
    )
end SettingsParityLaws
