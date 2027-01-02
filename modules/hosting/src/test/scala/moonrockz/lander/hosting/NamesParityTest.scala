package moonrockz.lander.hosting

import kyo.{ExitCode as _, *}
import kyo.test.*
import moonrockz.lander.core.{AppName, AppNameError, AppNameRule, CodePoint, Quoted}
import moonrockz.lander.testkit.must

/** The scenarios of the pinned `host-lifecycle` specification about names and exit codes, and the
  * rows of `names_test.mbt` and of the service part of `host_test.mbt`.
  */
class NamesParityTest extends Test[Any]:
  private def refused(text: String): ServiceNameError =
    ServiceName.parse(text).failure.getOrElse(sys.error(s"accepted: $text"))
  private def point(value: Int): CodePoint = must(CodePoint.from(value))
  private def message(text: String): String = refused(text).message
  private def one(text: String): ServicePlan[Unit] =
    must(ServicePlan.empty[Unit].add(text, Map.empty))
  private def names(plan: ServicePlan[Unit]) = plan.services.map(_.name.value)

  "R644 Parsed names and exit codes" - {
    "Application name with a space" in
      assert(
        AppName.parse("my tool") ==
          Result.fail(AppNameError("my tool", AppNameRule.CharNotAllowed(' ')))
      )

    "Service name as text" in {
      val first = one("db")
      val second = first.add("my db", Map.empty)
      assert(names(first) == Vector("db"))
      val error = ServiceNameError("my db", ServiceNameRule.CharNotAllowed(point(' ')))
      assert(second == Result.fail(RegistrationError.InvalidName(error)))
      assert(second.failure.map(_.message) == Maybe(error.message))
    }

    "Service name with surrounding whitespace" in
      assert(refused(" db") == ServiceNameError(" db", ServiceNameRule.FirstNotLetter))

    "Invisible character" in {
      assert(refused("d\u200db").rule == ServiceNameRule.Invisible(point(0x200d)))
      for text <- List(
          "d\u200cb",
          "d\u200db",
          "db\ufe0f",
          "a\u034f",
          "a\u3164",
          "a\uffa0",
          "a\u180b",
          "a\u17b4",
          "a\udb40\udd00"
        )
      do assert(message(text).endsWith("is not allowed; it is invisible"), text)
    }

    "Windows device name" in {
      for text <- List(
          "nul.log",
          "con",
          "CON",
          "Prn",
          "aux",
          "nul",
          "NUL.log",
          "com0",
          "com9",
          "COM1",
          "lpt0",
          "LPT9",
          "con.d.e"
        )
      do
        assert(
          message(text) == s"Invalid service name \"$text\": the name is a Windows device name"
        )
    }

    "Exit code out of range" in {
      for code <- List(256, -1, 999) do
        assert(ExitCode.from(code) == Result.fail(ExitCode.OutOfRange(code)))
      assert(
        ExitCode.OutOfRange(256).message ==
          "Invalid exit code 256: an exit code is in the range 0 to 255"
      )
      assert(List(0, 1, 255).map(n => must(ExitCode.from(n)).value) == List(0, 1, 255))
    }

    "service names accept Unicode letters, marks, digits, _, - and . (pinned test)" in {
      for text <- List(
          "a",
          "Z",
          "db",
          "db.primary",
          "telemetry-flush",
          "cache_2",
          "données",
          "数据库",
          "डेटा",
          "Ωmega",
          "cafe\u0301",
          "console",
          "com10",
          "lpt",
          "con2",
          "a\u00b7b",
          "a\u203fb",
          "a\uff3fb",
          "a\u30fbb",
          "\u216b",
          "\u2118x",
          "db.log"
        )
      do assert(ServiceName.parse(text).map(_.value) == Result.succeed(text), text)
    }

    "service names must start with a letter (pinned test)" in {
      assert(message("") == "Invalid service name \"\": the name is empty")
      for text <- List(
          " db",
          "\tdb",
          "\u00a0db",
          ".db",
          "1db",
          "_db",
          "-db",
          "\u0301db",
          "\u3164",
          "\u3164db",
          "\u200ddb"
        )
      do
        assert(
          message(text) ==
            s"Invalid service name ${Quoted.text(text)}: the name must start with a letter"
        )
      end for
    }

    "service names have no character that a path cannot hold (pinned test)" in {
      for text <- List(
          "a b",
          "a/b",
          "a\\b",
          "a:b",
          "a*b",
          "a?b",
          "a\"b",
          "a<b",
          "a>b",
          "a|b",
          "db\u00a0",
          "db\u3000",
          "d\nb",
          "d\u2028b",
          "d\u202eb",
          "d\u007f",
          "d\u0000b",
          "com\u00b9",
          "lpt\u00b3"
        )
      do assert(refused(text).rule.isInstanceOf[ServiceNameRule.CharNotAllowed], text)
      end for
      assert(
        message("d\nb") == "Invalid service name \"d\\nb\": the character \"\\n\" is not " +
          "allowed; use letters, combining marks, digits, '_', '-' and '.'"
      )
    }

    "service names do not end with a dot (pinned test)" in
      assert(message("db.") == "Invalid service name \"db.\": the name must not end with '.'")

    "service names are at most 128 bytes in UTF-8 (pinned test)" in {
      val longest = "a" + "b" * 127
      assert(ServiceName.parse(longest).isSuccess)
      assert(
        message(longest + "c") ==
          s"Invalid service name \"${longest}c\": the name is 129 bytes in UTF-8; the limit is 128"
      )
      assert(List("é" * 64, "𠀀" * 32).forall(ServiceName.parse(_).isSuccess))
      assert(
        List("é" * 65, "数" * 43, "𠀀" * 33).map(refused(_).rule) ==
          List(130, 129, 132).map(ServiceNameRule.TooLong(_))
      )
    }
  }

  "R645 Unique service names" - {
    def twice(first: String, second: String) =
      val plan = one(first)
      val result = plan.add(second, Map.empty)
      val error = RegistrationError.Duplicate(
        existing = must(ServiceName.parse(first)),
        attempted = must(ServiceName.parse(second))
      )
      (names(plan) == Vector(first) && result == Result.fail(error), error.message)

    "Two services with one name" in
      assert(twice("db", "db") == (true, "The host already has a service named \"db\""))

    "Names that differ only in letter case" in {
      for second <- List("données", "DONNÉES") do
        assert(
          twice("Données", second) == (
            true,
            s"The host already has a service named \"Données\"; \"$second\" differs from it " +
              "only in letter case"
          )
        )
      assert(one("Données").add("donnees", Map.empty).isSuccess)
    }

    "Case pairs that are not symmetric" in {
      for (first, second) <- List(
          ("ΟΔΟΣ", "οδος"),
          ("\u00b5s", "\u03bcs"),
          ("\u017fvc", "svc"),
          ("Straße", "STRASSE")
        )
      do assert(twice(first, second)._1, first)
    }
  }
end NamesParityTest
