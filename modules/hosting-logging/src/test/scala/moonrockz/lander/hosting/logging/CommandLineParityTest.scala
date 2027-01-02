package moonrockz.lander.hosting.logging

import kyo.*
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.hosting.*
import moonrockz.lander.testkit.must

/** The scenarios of the pinned `host-lifecycle` specification about the command line, with their
  * source names. Each one runs a whole host, whose variables and files are values.
  */
class CommandLineParityTest extends Test[Async]:
  import HostParity.*

  private def command(text: String) = must(CommandName.parse(text))
  private def line(spec: CommandSpec, standard: StandardFlags = StandardFlags.all) =
    must(CommandLine.of(spec, standard))
  private def below(name: String, spec: CommandSpec = CommandSpec()) =
    Subcommands.Optional(Vector(Subcommand(command(name), spec)))
  private def short(character: Char) = Some(must(ShortName.parse(character)))
  private def variable(text: String) =
    Details(variable = Some(must(VariableName.parse(text))))
  private def environment(ran: Ran) = ran.snapshot.flatMap(_.environment).map(_.value)
  private def fromLine(value: Value): Found = Some((value, Some("overrides")))

  "R682 Subcommands and standard flags" - {
    "Command reads its subcommand" in {
      val build = command("build")
      Acme(args = Vector("build"), line = line(CommandSpec(subcommands = below("build"))))
        .observed()
        .map { ran =>
          assert(ran.code == 0 && ran.steps.contains("command"), ran.toString)
          assert(ran.arguments.exists(parsed => parsed.path == Vector(build)), ran.toString)
          assert(ran.arguments.exists(parsed => parsed.selects(build)), ran.toString)
        }
    }

    "Version in an embedded run" in
      Kyo
        .foreach(Vector("--version", "-V"))(argument =>
          Acme(
            args = Vector(argument, "--bad"),
            line = line(CommandSpec(version = Some("acme 1.2.3")))
          ).observed()
        )
        .map { runs =>
          for ran <- runs do
            assert(ran.code == 0 && ran.steps.isEmpty && ran.faults.isEmpty, ran.toString)
            assert(ran.out == "acme 1.2.3\n" && ran.err.isEmpty, ran.toString)
        }

    "Environment flag after a subcommand" in
      Acme(
        args = Vector("build", "--environment", "Staging"),
        line = line(CommandSpec(subcommands = below("build")))
      ).observed().map { ran =>
        assert(ran.code == 0 && environment(ran).contains("Staging"), ran.toString)
        assert(ran.snapshot.nonEmpty && ran.at("environment").isEmpty, ran.toString)
      }

    "Custom command composes active standard flags" in {
      val own = CliOption.Single(Reader.whole, Target.Program(optionName("environment")))
      val spec = CommandSpec(options = Vector(own))
      val standard = StandardFlags.all.without(StandardFlag.Environment)
      Acme(args = Vector("--environment", "7"), line = line(spec, standard)).observed().map { ran =>
        assert(ran.code == 0 && environment(ran).isEmpty, ran.toString)
        assert(ran.arguments.flatMap(_.value(own)).contains(7L), ran.toString)
        assert(StandardFlags.none.options.isEmpty)
      }
    }
  }

  "R683 Arguments above the other sources" - {
    "Argparse default does not hide a file value" in {
      val format =
        CliOption.Single(Reader.text, sets("log-format", "log.format"), default = Some("text"))
      Acme(
        files = Map("acme.toml" -> "log.format = \"json\"\n"),
        line = line(CommandSpec(options = Vector(format)))
      ).observed().map { ran =>
        assert(ran.found.contains((Value.Text("json"), Some("acme.toml"))), ran.toString)
        assert(ran.arguments.map(_.find(format)).contains(Found.Default("text")), ran.toString)
      }
    }

    "Unmapped option" in {
      val dry = CliOption.Flag(Target.Program(optionName("dry-run")))
      Acme(args = Vector("--dry-run"), line = line(CommandSpec(options = Vector(dry))))
        .observed()
        .map { ran =>
          assert(ran.arguments.flatMap(_.value(dry)).contains(true), ran.toString)
          assert(ran.snapshot.exists(_.root.fields.isEmpty), ran.toString)
        }
    }
  }

  "R684 Types of the values" - {
    val verbose = CliOption.Count(sets("verbose", "log.verbosity"), Details(short = short('v')))

    "Count flag" in
      Acme(args = Vector("-vvv"), line = line(CommandSpec(options = Vector(verbose))))
        .observed()
        .map(ran => assert(ran.at("log.verbosity") == fromLine(Value.Whole(3)), ran.toString))

    "Append with one value and a custom parser" in {
      val sizes = CliOption.Repeated(Reader.whole, sets("sizes", "sizes"))
      Acme(args = Vector("--sizes", "42"), line = line(CommandSpec(options = Vector(sizes))))
        .observed()
        .map { ran =>
          val list = Value.Elements(Vector(Value.Whole(42)))
          assert(ran.at("sizes") == fromLine(list), ran.toString)
        }
    }

    "Explicit variable value" in {
      val single = CliOption.Single(Reader.text, sets("single", "single"), variable("SINGLE"))
      Acme(
        env = Map("SINGLE" -> "yaml"),
        files = Map("acme.toml" -> "single = \"file\"\n"),
        line = line(CommandSpec(options = Vector(single)))
      ).observed()
        .map(ran => assert(ran.at("single") == fromLine(Value.Text("yaml")), ran.toString))
    }

    "Zero count from a variable" in {
      val env = Map("ENABLED" -> "false", "VERBOSE" -> "0")
      val counts = Vector.newBuilder[Int]
      val enabled = CliOption.Flag(sets("enabled", "enabled"), variable("ENABLED"))
      for
        plain <- Acme(
          env = env,
          line = line(
            CommandSpec(options =
              Vector(
                enabled,
                CliOption.Count(sets("verbose", "verbosity"), variable("VERBOSE"))
              )
            )
          )
        ).observed()
        custom <- Acme(
          env = env,
          line = line(
            CommandSpec(options =
              Vector(
                CliOption.Count(
                  Target.Key(
                    must(OverrideOption.parse("verbose")),
                    key("verbosity"),
                    count =>
                      counts += count.value
                      Result.succeed(Value.Text(s"level ${count.value}"))
                  ),
                  variable("VERBOSE")
                )
              )
            )
          )
        ).observed()
      yield
        assert(plain.at("verbosity") == fromLine(Value.Whole(0)), plain.toString)
        assert(plain.at("enabled") == fromLine(Value.Flag(false)), plain.toString)
        assert(custom.at("verbosity") == fromLine(Value.Text("level 0")), custom.toString)
        assert(counts.result() == Vector(0))
      end for
    }

    "Global and selected subcommand mappings" in {
      val reads = Vector.newBuilder[String]
      val format = CliOption.Single(
        text =>
          reads += text
          Result.succeed(text)
        ,
        sets[String]("format", "log.format")
      )
      val output = CliOption.Single(Reader.text, sets("output", "output"))
      val unused =
        CliOption.Single(Reader.text, sets("output", "output"), default = Some("unused"))
      val spec = CommandSpec(
        shared = Vector(format),
        subcommands = Subcommands.Optional(
          Vector(
            Subcommand(
              command("build"),
              CommandSpec(subcommands = below("release", CommandSpec(options = Vector(output))))
            ),
            Subcommand(command("unused"), CommandSpec(options = Vector(unused)))
          )
        )
      )
      Kyo
        .foreach(
          Vector(
            Vector("--format", "json", "build", "release", "--output", "dist"),
            Vector("build", "release", "--format", "json", "--output", "dist")
          )
        )(args => Acme(args = args, line = line(spec)).observed())
        .map { runs =>
          for ran <- runs do
            assert(ran.found == fromLine(Value.Text("json")), ran.toString)
            assert(ran.at("output") == fromLine(Value.Text("dist")), ran.toString)
            assert(ran.arguments.map(_.find(unused)).contains(Found.Absent), ran.toString)
          assert(reads.result() == Vector("json", "json"))
        }
    }

    "Custom parser failure" in {
      val port = CliOption.Single(Reader.whole, sets("port", "server.port"))
      Acme(
        args = Vector("--port", "s3cret"),
        line = line(CommandSpec(options = Vector(port)))
      ).observed().map { ran =>
        val message = "Cannot read --port: expected a whole number"
        assert(ran.code == 2 && ran.steps.isEmpty, ran.toString)
        assert(ran.faults == Vector(Fault.Usage(Some(PublicText(message)))), ran.toString)
        assert(ran.err.startsWith(s"error: $message\n") && !ran.err.contains("s3cret"))
      }
    }
  }
end CommandLineParityTest
