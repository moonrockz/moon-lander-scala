package moonrockz.lander.hosting

import kyo.{ExitCode as _, *}
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.testkit.must

class ServiceNameLaws extends PropertyTest[Any]:
  private def name(raw: String) = must(ServiceName.parse(raw))
  private def service(raw: String) = Service[Unit](name(raw), Map.empty)

  "R35 measures Unicode scalar values in UTF-8 bytes" - forAll(Gen.int) { raw =>
    val n = (raw & 127) + 1
    val text = "é" * n
    assert(ServiceName.parse(text).isSuccess == (n <= 64))
    assert(ServiceName.parse("𐐀" * n).isSuccess == (n <= 32))
    assert(ServiceName.parse("a" * n + "b").isSuccess == (n < 128))
  }
  "R35 excludes device basenames and invisible characters" - forAll(Gen.int) { raw =>
    val digit = (raw & Int.MaxValue) % 10
    val invalid = Vector(
      "",
      "9abc",
      "_db",
      ".db",
      "db.",
      "cOn.log",
      "prn",
      "Aux",
      "NUL",
      "com" + digit,
      "LPT" + digit + ".x",
      "a\u034f",
      "a\u115f",
      "a\u17b4",
      "a\u180e",
      "b\u200c",
      "a\u3164",
      "a\ufe0f",
      "a\uffa0",
      "a\udb40\udd00",
      "a\ud800"
    )
    assert(invalid.forall(s => ServiceName.parse(s).isFailure))
    assert(
      Vector("données", "com10", "a-b.c_9", "a\u0301", "𐐀").forall(s =>
        ServiceName.parse(s).isSuccess
      )
    )
  }
  "R35 duplicate rejection leaves the original immutable plan intact" -
    forAll(
      Gen.oneOf(
        ("db.primary", "DB.Primary"),
        ("µ", "μ"),
        ("Σ", "ς"),
        ("Straße", "STRASSE"),
        ("ſ", "s"),
        ("𐐀", "𐐨")
      )
    ) { pair =>
      val first = service(pair._1)
      val second = service(pair._2)
      val plan = ServicePlan.empty[Unit].add(first).getOrElse(fail("first"))
      assert(plan.add(second) == Result.fail(RegistrationError.Duplicate(first.name, second.name)))
      assert(plan.services == Vector(first))
      assert(plan.add(service("é")).flatMap(_.add(service("e\u0301"))).isSuccess)
    }
  "R42 accepts exactly the process status range" - forAll(Gen.int) { n =>
    val i = (n & 511) - 128
    assert(ExitCode.from(i).isSuccess == (i >= 0 && i <= 255))
  }
end ServiceNameLaws
