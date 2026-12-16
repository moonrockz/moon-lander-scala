package moonrockz.lander.diagnostics

import kyo.Result
import kyo.test.*
import kyo.test.prop.*

class DiagnosticLaws extends PropertyTest[Any]:
  private val base = Diagnostic(
    Code.parse("server.worker-01").getOrElse(sys.error("code")),
    Severity.Danger,
    "bad\nvalue\u001b"
  )
  "R27 namespace boundaries and R28 round trips" - forAll(Gen.int) { i =>
    val name = "runtime_" + (i & Int.MaxValue)
    val code = Code.parse(name + ".bind-port").getOrElse(fail("valid"))
    assert(code.matchesPrefix(Code.parse(name).getOrElse(fail("prefix"))))
    assert(!code.matchesPrefix(Code.parse("runtime").getOrElse(fail("sibling"))))
    val d = base.copy(code = code, notes = Vector(name), help = Vector("fix me"))
    assert(Canonical.decode(Canonical.encode(d)) == Result.succeed(d))
  }
  "R27 and R29" - {
    "rejects malformed identifiers and bounds" in {
      assert(List("", ".a", "a.", "a..b", "-c", "a- b", "x-.", "é").forall(Code.parse(_).isFailure))
      assert(DiagnosticBag.limited(0).isFailure)
      val bag = DiagnosticBag
        .limited(1)
        .getOrElse(fail("limit"))
        .add(base.copy(severity = Severity.Info))
        .add(base)
      assert(!bag.complete && bag.droppedCount == 1 && bag.hasErrors && bag.items.size == 1)
      assert(Canonical.decodeLines(Canonical.lines(bag)) == Result.succeed(bag.items))
      assert(!Render.compact(base).exists(_.isControl))
    }
    "a title preserves the explanation in compact and block reports" in {
      val titled =
        base.copy(title = "Invalid configuration", message = "Port outside allowed range")
      val heading = Render.compact(titled)
      assert(heading.contains(titled.title) && heading.contains(titled.message))
      assert(Render.blocks(titled).head == Block.Heading(heading))
    }
    "reads upstream suppression without overwriting severity" in {
      val json =
        """{"schema_version":1,"code":"server.bind","severity":"danger","message":"bad","primary":{"kind":"logical","scheme":"config","path":["a","b"]},"suppression":{"rule":"server.*","origin":"config"}}"""
      val d = Canonical.decode(json).getOrElse(fail("fixture"))
      assert(!Canonical.decode(json.replace("danger", "error")).getOrElse(fail("error")).failing)
      assert(Canonical.decode(json.replace("config", "1 bad")).isFailure)
      val badLabel = ujson.read(json)
      badLabel("labels") = ujson.Arr(
        ujson.Obj(
          "style" -> "secondary",
          "location" -> ujson.Obj("kind" -> "logical", "scheme" -> "1", "path" -> ujson.Arr("a"))
        )
      )
      assert(Canonical.decode(ujson.write(badLabel)).isFailure)
      assert(d.severity == Severity.Danger && d.suppression.nonEmpty)
      assert(Render.blocks(d, showSuppressed = false).isEmpty)
      assert(ujson.read(Canonical.encode(d)) == ujson.read(json))
      assert(Canonical.decode(json.replace("server.bind", "bad..code")).isFailure)
      assert(Canonical.decode(json.replace(":1,", ":2,")).isFailure)
      assert(Canonical.decode(json.replace("logical", "entry")).isFailure)
      assert(Canonical.decodeLines(json + "\n{").isFailure)
    }
  }
end DiagnosticLaws
