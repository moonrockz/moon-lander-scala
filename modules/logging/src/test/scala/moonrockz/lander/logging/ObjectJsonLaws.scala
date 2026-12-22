package moonrockz.lander.logging

import kyo.{Async, Sync, <}
import kyo.test.*
import kyo.test.prop.*

/** Laws of the named JSON properties. Each expected value comes from a model that reads the ordered
  * list by index, written apart from the code under test.
  */
class ObjectJsonLaws extends PropertyTest[Async]:
  import ObjectJsonLaws.*
  import ObjectJsonParityTest.at

  "R334 R337 each name holds its last value, and each repeated name holds all its values" -
    forAll(Gen.list(entryGen), Gen.list(entryGen), Gen.list(entryGen)) { (outer, inner, template) =>
      written(outer.toVector, inner.toVector, template.toVector).map { event =>
        val all = (outer ++ inner ++ template).toVector
        val (winners, history) = model(all)
        val record = ujson.read(Format.json(at(event), JsonProperties.NamedObject))
        assert(
          record("schemaVersion") == ujson.Num(2) && record("level") == ujson.Str("Information")
        )
        assert(record("properties").obj.toVector == winners, all.toString)
        assert(histories(record) == Option.when(history.nonEmpty)(history), all.toString)
        // The value that both writers read holds the same rule.
        val named = NamedProperties.of(event)
        assert(named.winners.map(p => p.name -> ujson.read(p.value.json)) == winners)
        assert(
          named.history.map((name, values) =>
            name -> values.map(v => ujson.read(v.json))
          ) == history
        )
        // The browser console payload has the same winners and the same history.
        val data = ConsolePayload.split(ConsolePayload.render(at(event), context = true))._2
        assert(data.isDefined == all.nonEmpty)
        data.map(ujson.read(_)).foreach { payload =>
          if history.isEmpty then assert(payload.obj.toVector == winners, all.toString)
          else
            assert(payload("properties").obj.toVector == winners, all.toString)
            assert(histories(payload) == Some(history), all.toString)
        }
      }
    }

  "R333 R334 the two schemas hold the same values in the same order for each name" -
    forAll(Gen.list(entryGen), Gen.list(entryGen), Gen.list(entryGen)) { (outer, inner, template) =>
      written(outer.toVector, inner.toVector, template.toVector).map { event =>
        val all = (outer ++ inner ++ template).toVector
        val legacy = ujson.read(Format.json(at(event)))
        val named = ujson.read(Format.json(at(event), JsonProperties.NamedObject))
        val pairs = legacy("properties").arr.toVector.map(pair => pair("name").str -> pair("value"))
        assert(
          legacy("schemaVersion") == ujson.Num(1) && !legacy.obj.contains("duplicateProperties")
        )
        assert(pairs == all.map((name, value) => name -> values(value)._2), all.toString)
        // Each name of the object format gives back its values of the ordered array.
        val history = histories(named).getOrElse(Vector.empty).toMap
        named("properties").obj.foreach { (name, winner) =>
          val expected = pairs.collect { case (`name`, value) => value }
          assert(history.getOrElse(name, Vector(winner)) == expected, s"$name in $all")
          assert(history.contains(name) == (expected.size > 1), s"$name in $all")
        }
        assert(named("properties").obj.keySet == pairs.map(_._1).toSet)
        assert(history.keySet.subsetOf(named("properties").obj.keySet))
        // The policy changes the schema version and the two property keys, and no other key.
        val shared = Vector("timestamp", "level", "category", "messageTemplate", "message", "error")
        assert(shared.map(legacy(_)) == shared.map(named(_)))
      }
    }
end ObjectJsonLaws

private object ObjectJsonLaws:
  /** JSON values of each type with the value that a reader must find: a number, a text, null, an
    * array with null, a flag, an object, and a text that looks like an array.
    */
  val values: Vector[(LogValue, ujson.Value)] = Vector(
    LogEncoder[Int].encode(1) -> ujson.Num(1),
    LogEncoder[String].encode("x") -> ujson.Str("x"),
    LogValue.empty -> ujson.Null,
    LogValue.encode(Vector[Option[Int]](Some(1), None)) -> ujson.Arr(ujson.Num(1), ujson.Null),
    LogEncoder[Boolean].encode(false) -> ujson.False,
    LogValue.encode(NestedJson(Vector(true, 2))) ->
      ujson.Obj("nested" -> ujson.Arr(ujson.True, ujson.Num(2))),
    LogEncoder[String].encode("[1,2]") -> ujson.Str("[1,2]")
  )

  /** A property: a name from a small list, so that names repeat, and the index of a value. The list
    * has the names of record keys.
    */
  val entryGen: Gen[(String, Int)] =
    for
      name <- Gen.oneOf("a", "b", "path", "level", "duplicateProperties", "properties")
      value <- Gen.oneOf(values.indices*)
    yield (name, value)

  def properties(entries: Vector[(String, Int)]): Vector[Property] =
    entries.map((name, value) => Property(name, values(value)._1))

  /** The event of a logger with an outer and an inner scope and one hole for each template entry.
    */
  def written(
      outer: Vector[(String, Int)],
      inner: Vector[(String, Int)],
      template: Vector[(String, Int)]
  ): LogEvent < Sync =
    for
      memory <- Logger.memory
      logger = memory.withProperties(properties(outer)).withProperties(properties(inner))
      _ <- logger.info(
        template.map((name, _) => s"{$name}").mkString(" "),
        template.map((_, value) => Arg(values(value)._1))*
      )
      events <- memory.events
    yield events.headOption.getOrElse(sys.error("no event"))

  /** The winners and the history of an ordered list, read by index: a name is at the place of its
    * first index and has the value of its last index, and a name with two indexes or more has each
    * of its values.
    */
  def model(
      all: Vector[(String, Int)]
  ): (Vector[(String, ujson.Value)], Vector[(String, Vector[ujson.Value])]) =
    val firsts = all.indices.filter(index => all.indexWhere(_._1 == all(index)._1) == index)
    val winners = firsts.map { index =>
      val name = all(index)._1
      name -> values(all(all.lastIndexWhere(_._1 == name))._2)._2
    }
    val history = firsts.collect {
      case index if all.count(_._1 == all(index)._1) > 1 =>
        val name = all(index)._1
        name -> all.collect { case (`name`, value) => values(value)._2 }
    }
    (winners.toVector, history.toVector)

  /** `duplicateProperties` of a decoded record, in the order of the text, or none. */
  def histories(record: ujson.Value): Option[Vector[(String, Vector[ujson.Value])]] =
    record.obj
      .get("duplicateProperties")
      .map(_.obj.toVector.map((name, all) => name -> all.arr.toVector))
end ObjectJsonLaws
