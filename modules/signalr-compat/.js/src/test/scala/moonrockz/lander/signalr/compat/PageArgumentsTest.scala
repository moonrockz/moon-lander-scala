package moonrockz.lander.signalr.compat

import kyo.test.*
import kyo.test.prop.*

/** The arguments of a page go into the fragment of its URL and come back the same (`R151`). */
class PageArgumentsTest extends PropertyTest[Any]:
  private val genText: Gen[String] =
    Gen.oneOf(
      "invoke",
      "http://127.0.0.1:5000/scenarios",
      "a b",
      "#&=?%",
      "\"quoted\"",
      "ünï",
      "[]",
      ""
    )

  "R151 each list of arguments comes back from its fragment, with and without the mark of a fragment" -
    forAll(Gen.list(genText)) { texts =>
      val arguments = texts.toVector
      val fragment = PageArguments.encode(arguments)
      assert(PageArguments.decode(fragment) == Some(arguments))
      assert(PageArguments.decode("#" + fragment) == Some(arguments))
      // The fragment holds no character that a URL would read as its own.
      assert(fragment.forall(c => c != '#' && c != ' ' && c != '"'))
    }

  "R151 a fragment that is no list of texts gives no arguments" in {
    assert(PageArguments.decode("").isEmpty)
    assert(PageArguments.decode("#").isEmpty)
    assert(PageArguments.decode("%5B1%2C2%5D").isEmpty)
    assert(PageArguments.decode("%7B%7D").isEmpty)
    assert(PageArguments.decode("%E0%A4%A").isEmpty)
    assert(PageArguments.decode("%5B%5D") == Some(Vector.empty))
  }
end PageArgumentsTest
