package moonrockz.lander.core

import kyo.Result
import kyo.Frame
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.testkit.must

/** The three pinned tests of `pkgs/core/absolute_path_test.mbt` in `moonrockz/moon-lander`, with
  * the upstream rows.
  */
class AbsolutePathTest extends Test[Any]:
  private def parsed(text: String)(using Frame): AbsolutePath =
    must(AbsolutePath.parse(text))

  private def rejected(text: String)(using AssertScope): AbsolutePathError =
    AbsolutePath.parse(text) match
      case Result.Failure(error) => error
      case other => fail(s"expected a path error for $text, got $other")

  "R331 Absolute path of the base directory" - {
    "Absolute paths accept roots and normalize Windows separators (pinned test)" in {
      val rows = Vector(
        "/tmp/a\\b" -> "/tmp/a\\b",
        "/\\x" -> "/\\x",
        "C:\\w" -> "C:/w",
        "C:/w\\x" -> "C:/w/x",
        "\\\\server\\share\\x" -> "//server/share/x",
        "/w/" -> "/w/",
        "/a/./b" -> "/a/./b",
        "//s/h/" -> "//s/h/",
        "/" -> "/",
        "/w" -> "/w",
        "/a/../b" -> "/a/../b",
        "C:/" -> "C:/",
        "z:/work" -> "z:/work",
        "C:\\work\\repo" -> "C:/work/repo",
        "\\\\server\\share" -> "//server/share"
      )
      rows.foreach { (text, expected) =>
        val path = parsed(text)
        assert(path.value == expected, text)
        assert(path == parsed(expected), text)
      }
      assert(AbsolutePath.root.value == "/")
    }
    "Absolute path rules reject empty and relative paths (pinned test)" in {
      val rows = Vector(
        "",
        "w",
        ".",
        "../w",
        "C:",
        "C:w",
        "1:/w",
        "@:/w",
        "[:/w",
        "`:/w",
        "{:/w",
        "\\work",
        // The pinned source takes an ASCII letter for a drive. No pinned row has another letter.
        "\u00e9:/w",
        "\u03a9:\\w"
      )
      rows.foreach { text =>
        val error = rejected(text)
        assert(error.text == text)
        val expected =
          if text.isEmpty then AbsolutePathRule.Empty else AbsolutePathRule.NotAbsolute
        assert(error.rule == expected, text)
        assert(error.message.contains(Quoted.text(text)), error.message)
      }
      assert(rejected("").message == "Invalid absolute path \"\": the path is empty")
      assert(
        rejected(
          "\\work"
        ).message == "Invalid absolute path \"\\\\work\": the path must be absolute"
      )
    }
    "UNC roots need a server and share (pinned test)" in {
      val rows =
        Vector("//", "\\\\", "//server", "//server/", "//server//x", "///share", "\\\\server")
      rows.foreach { text =>
        val error = rejected(text)
        assert(error.text == text)
        assert(error.rule == AbsolutePathRule.MissingUncServerOrShare, text)
        assert(error.message.contains(Quoted.text(text)), error.message)
      }
      assert(
        rejected("//server").message ==
          "Invalid absolute path \"//server\": a UNC root needs a server and a share"
      )
      Vector("//s/h", "//server/share", "\\\\s\\h").foreach(text =>
        assert(parsed(text).value.nonEmpty)
      )
    }
  }
end AbsolutePathTest

/** Laws of `AbsolutePath`. The expected rule comes from a scan written apart from the parser. */
class AbsolutePathLaws extends PropertyTest[Any]:
  private val chars: Vector[Char] = Vector('/', '\\', ':', 'C', 'z', '1', 'a', '.', ' ', '\u00e9')
  private val textGen: Gen[String] = Gen.list(Gen.oneOf(chars*)).map(_.mkString)

  private def letter(c: Char): Boolean = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')

  /** The rule that `text` breaks, read from the words of the pinned source. */
  private def fault(text: String): Option[AbsolutePathRule] =
    val drive = text.length >= 3 && letter(text(0)) && text(1) == ':' &&
      (text(2) == '/' || text(2) == '\\')
    val unc = text.startsWith("\\\\")
    if text.isEmpty then Some(AbsolutePathRule.Empty)
    else if !(text.startsWith("/") || unc || drive) then Some(AbsolutePathRule.NotAbsolute)
    else
      val slashes = if drive || unc then text.map(c => if c == '\\' then '/' else c) else text
      val parts = slashes.split("/", -1)
      if slashes.startsWith("//") && !(parts.length >= 4 && parts(2).nonEmpty && parts(3).nonEmpty)
      then Some(AbsolutePathRule.MissingUncServerOrShare)
      else None

  "R331 a text parses to a path that parses to itself, or fails with its first broken rule" -
    forAll(textGen) { text =>
      AbsolutePath.parse(text) match
        case Result.Success(path) =>
          assert(fault(text).isEmpty, text)
          assert(AbsolutePath.parse(path.value) == Result.succeed(path), text)
          val windows = text.startsWith("\\\\") ||
            (text.length >= 3 && letter(text(0)) && text(1) == ':')
          assert(path.value.contains('\\') == (!windows && text.contains('\\')), text)
          assert(path.value.length == text.length, text)
        case Result.Failure(error) =>
          assert(fault(text) == Some(error.rule), text)
          assert(error.text == text)
          assert(!error.message.exists(_ < ' '), error.message)
        case other => fail(s"unexpected $other")
    }
end AbsolutePathLaws
