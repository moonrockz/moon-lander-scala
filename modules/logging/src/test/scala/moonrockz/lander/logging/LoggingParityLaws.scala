package moonrockz.lander.logging

import kyo.{Async, Result}
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.testkit.must

/** Laws of the pure logging types. Each expected value comes from a rule written apart from the
  * code under test.
  */
class LoggingParityLaws extends PropertyTest[Any]:
  import LoggingParityLaws.*

  "R306 R322 a filter accepts a level exactly when the level is at or above its minimum" -
    forAll(levelGen, levelGen) { (minimum, level) =>
      val position = levels.indexOf(level) - levels.indexOf(minimum)
      assert(LevelFilter.AtLeast(minimum).allows(level) == (position >= 0))
      assert((level < minimum) == (position < 0) && (level > minimum) == (position > 0))
      assert((level <= minimum) == (position <= 0) && (level >= minimum) == (position >= 0))
      assert(!LevelFilter.Off.allows(level))
    }

  "R323 a prefix parses to itself or to an error that holds the input and the first broken rule" -
    forAll(prefixTextGen) { text =>
      CategoryPrefix.parse(text) match
        case Result.Success(prefix) =>
          assert(firstFault(text).isEmpty, text)
          assert(prefix.value == text)
        case Result.Failure(error @ FilterError.InvalidCategoryPrefix(input, rule)) =>
          assert(firstFault(text) == Some(rule), text)
          assert(input == text)
          assert(error.message.startsWith("Invalid category prefix \""))
          assert(!error.message.exists(_ < ' '), error.message)
        case other => fail(s"unexpected $other")
    }

  "R323 the longest matching prefix decides, and the default decides when none matches" -
    forAll(Gen.list(pathGen), pathGen, levelGen) { (prefixes, category, level) =>
      val filters = prefixes.distinct.zipWithIndex.map((text, index) =>
        text -> (if index % 3 == 0 then LevelFilter.Off
                 else LevelFilter.AtLeast(levels(index % levels.size)))
      )
      val rules = filters.foldLeft(FilterRules.fromLevel(level)) { case (all, (text, filter)) =>
        all.withRule(must(CategoryPrefix.parse(text)), filter)
      }
      val expected = filters
        .filter((text, _) => category == text || category.startsWith(text + "."))
        .sortBy((text, _) => -text.length)
        .headOption
        .fold(LevelFilter.AtLeast(level))(_._2)
      assert(rules.resolve(Some(category)) == expected)
      assert(rules.resolve(None) == LevelFilter.AtLeast(level))
      // Longest first, and prefixes of one length in the order of their text.
      val ordered = filters.map(_._1).sortWith { (left, right) =>
        left.length > right.length || (left.length == right.length && left.compareTo(right) < 0)
      }
      assert(rules.rules.map(_._1.value) == ordered)
    }

  "R310 R311 R321 a template renders as its parts, and a mismatch keeps the event" -
    forAll(Gen.list(partGen), Gen.list(Gen.int)) { (parts, values) =>
      val template = parts.map(_.text).mkString
      val event = LogEvent.bind(Level.Information, None, template, values.map(Arg(_)))
      val (message, properties) = render(parts, values)
      assert(event.message == message, template)
      assert(event.properties.map(p => p.name -> p.value.json) == properties, template)
      assert(event.segments.map(_.text).mkString == message, template)
      assert(event.template == template)
    }

  "R320 a number text reads back as the same number and has one layout" -
    forAll(Gen.int, Gen.int, Gen.int) { (high, low, small) =>
      val wide = java.lang.Double.longBitsToDouble((high.toLong << 32) | (low.toLong & 0xffffffffL))
      Vector(wide, small.toDouble, small / 8.0, small / 1000.0, small * 1.0e15).foreach { number =>
        if number.isFinite && number != 0.0 then
          val text = LogEncoder[Double].encode(number).json
          val magnitude = math.abs(number)
          val exponent = magnitude < 1.0e-3 || magnitude >= 1.0e7
          assert(text.toDouble == number, text)
          assert((if exponent then exponentLayout else plainLayout).matches(text), text)
      }
      assert(true)
    }
end LoggingParityLaws

/** Laws of the logger combinators. */
class LoggingCombinatorLaws extends PropertyTest[Async]:
  import LoggingParityLaws.*

  "R318 the category of the call site names the event" -
    forAll(pathGen, Gen.list(pathGen)) { (first, more) =>
      for
        memory <- Logger.memory
        logger = more.foldLeft(memory.category(first))(_.category(_))
        _ <- logger.info("x")
        events <- memory.events
      yield assert(events.map(_.category) == Vector(Some(more.lastOption.getOrElse(first))))
    }

  "R316 R317 a fan-out gives an event to each logger that enables its level" -
    forAll(levelGen, levelGen, levelGen) { (one, two, level) =>
      for
        first <- Logger.memory
        second <- Logger.memory
        fan = Logger.fanOut(first.minLevel(one), second.minLevel(two))
        enabled <- fan.enabled(level)
        _ <- fan.write(level, "x")
        kept <- first.events
        other <- second.events
      yield
        val reachesFirst = levels.indexOf(level) >= levels.indexOf(one)
        val reachesSecond = levels.indexOf(level) >= levels.indexOf(two)
        assert(enabled == (reachesFirst || reachesSecond))
        assert(kept.size == (if reachesFirst then 1 else 0))
        assert(other.size == (if reachesSecond then 1 else 0))
    }
end LoggingCombinatorLaws

private object LoggingParityLaws:
  val levels: Vector[Level] =
    Vector(Level.Trace, Level.Debug, Level.Information, Level.Warning, Level.Error, Level.Critical)
  val levelGen: Gen[Level] = Gen.oneOf(levels*)

  /** Prefix texts and near misses: letters, dots, the range ends, characters out of range, a
    * character outside the Basic Multilingual Plane, half of one, and texts at the length limit.
    */
  val prefixTextGen: Gen[String] =
    val pieces = Gen.oneOf(
      "a",
      "b",
      ".",
      ".",
      "-",
      "!",
      "~",
      " ",
      "\n",
      "\u007f",
      "\u00e9",
      "\ud83d\ude00",
      "\ud83d"
    )
    val short = Gen.list(pieces).map(_.mkString)
    val long =
      for
        size <- Gen.oneOf(255, 256, 257)
        unit <- Gen.oneOf("a", "\ud83d\ude00")
        tail <- Gen.oneOf("", ".", "a.b", " ")
      yield unit * size + tail
    Gen.frequency(5 -> short, 1 -> long)
  end prefixTextGen

  /** The Unicode characters of a text. Half of a surrogate pair counts as one. */
  def codePoints(text: String): Vector[Int] =
    Vector.unfold(0) { index =>
      if index >= text.length then None
      else
        val point = text.codePointAt(index)
        Some((point, index + Character.charCount(point)))
    }

  /** The first broken rule of a prefix, written apart from the parser. */
  def firstFault(text: String): Option[CategoryPrefixRule] =
    val points = codePoints(text)
    if points.isEmpty then Some(CategoryPrefixRule.Empty)
    else if points.size > 256 then Some(CategoryPrefixRule.TooLong)
    else if points.head == 0x2e then Some(CategoryPrefixRule.LeadingDot)
    else if points.last == 0x2e then Some(CategoryPrefixRule.TrailingDot)
    else
      // Each character with the one before it.
      points.zip(0 +: points).collectFirst {
        case (point, _) if point < 0x21 || point > 0x7e =>
          CategoryPrefixRule.InvalidCharacter(point)
        case (0x2e, 0x2e) => CategoryPrefixRule.EmptySegment
      }

  /** A category of one to three segments from a small set, so prefixes often match. */
  val pathGen: Gen[String] =
    for
      head <- Gen.oneOf("a", "b", "ab")
      more <- Gen.list(Gen.oneOf("a", "b", "ab"))
    yield (head +: more.take(2)).mkString(".")

  /** One part of a template. */
  enum Part(val text: String):
    case Literal(value: String) extends Part(value)
    case Hole(name: String) extends Part(s"{$name}")
    case Open extends Part("{{")
    case Close extends Part("}}")

  val partGen: Gen[Part] = Gen.frequency(
    3 -> Gen.oneOf(" ", "a", "text ", ":", "\n", "\u00e9").map(Part.Literal(_)),
    4 -> Gen.oneOf("A", "B", "Count", "n_1").map(Part.Hole(_)),
    1 -> Gen.const(Part.Open),
    1 -> Gen.const(Part.Close)
  )

  /** The message and the properties that the template rules give, written apart from `bind`. */
  def render(parts: Seq[Part], values: Seq[Int]): (String, Vector[(String, String)]) =
    val (message, properties, _, _) =
      parts.foldLeft(
        (new StringBuilder, Vector.empty[(String, String)], Map.empty[String, Int], values)
      ) { case ((out, bound, first, rest), part) =>
        part match
          case Part.Literal(value) => (out.append(value), bound, first, rest)
          case Part.Open => (out.append('{'), bound, first, rest)
          case Part.Close => (out.append('}'), bound, first, rest)
          case Part.Hole(name) =>
            val (taken, left) = (rest.headOption, rest.drop(1))
            val shown = first.get(name).orElse(taken)
            val text = shown.fold(part.text)(_.toString)
            (
              out.append(text),
              bound ++ taken.map(value => name -> value.toString),
              if first.contains(name) then first else first ++ taken.map(name -> _),
              left
            )
      }
    (message.toString, properties)
  end render

  /** A decimal point with digits on each side, no zero before a digit and none at the end. */
  val plainLayout: scala.util.matching.Regex = """-?(0|[1-9][0-9]*)\.(0|[0-9]*[1-9])""".r

  /** One digit that is not zero, a decimal point, digits, `E` and a power of ten. */
  val exponentLayout: scala.util.matching.Regex =
    """-?[1-9]\.(0|[0-9]*[1-9])E-?[1-9][0-9]*""".r
end LoggingParityLaws
