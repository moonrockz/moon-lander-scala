package moonrockz.lander.acceptance

import kyo.Result
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.demo.Gallery.{Pass, Station}
import moonrockz.lander.tui.demo.PassName
import scala.compiletime.testing.typeChecks

class PassNameLaws extends PropertyTest[Any]:
  private val spaces = Gen.list(Gen.oneOf(' ', '\t', '\n', '\u2003')).map(_.mkString)

  "R29 JGallery.try pass names reject empty and whitespace-only drafts" - forAll(spaces) { raw =>
    assert(PassName.parse(raw) == Result.fail(PassName.Blank))
  }

  "R29 JGallery.try one visible cell suffices and surrounding spaces are preserved" -
    forAll(spaces) { padding =>
      val raw = padding + "Q" + padding
      assert(PassName.parse(raw).map(_.value) == Result.succeed(raw))
    }

  "R29 JGallery.try station defaults are valid and a pass cannot store an unchecked string" in {
    assert(PassName.parse("") == Result.fail(PassName.Blank))
    assert(PassName.parse("Q").map(_.value) == Result.succeed("Q"))
    Station.values.foreach { station =>
      val pass = Pass.initial(station)
      assert(PassName.parse(station.toString) == Result.succeed(pass.name))
    }
    assert(
      typeChecks(
        """Pass.initial(Station.Goldstone).copy(name = Pass.initial(Station.Madrid).name)"""
      )
    )
    assert(!typeChecks("""Pass.initial(Station.Goldstone).copy(name = " ")"""))
    assert(!typeChecks("""Pass(Station.Goldstone, "unchecked")"""))
  }
end PassNameLaws
