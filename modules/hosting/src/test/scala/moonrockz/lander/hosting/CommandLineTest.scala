package moonrockz.lander.hosting

import kyo.Result
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.testkit.must

/** The grammar of a command line, with the rows of the pinned tests of `pkgs/hosting`. */
class CommandLineTest extends PropertyTest[Any]:
  private val app = must(AppName.parse("acme"))
  private def key(text: String) = must(KeyPath.parse(text))
  private def option(text: String) = must(OverrideOption.parse(text))
  private def program[A](text: String): Target[A] = Target.Program(must(OptionName.parse(text)))
  private def command(text: String) = must(CommandName.parse(text))
  private def long(text: String) = Spelling.Long(must(OptionName.parse(text)))
  private def short(character: Char) = must(ShortName.parse(character))
  private def variable(text: String) = Some(must(VariableName.parse(text)))

  private val level =
    CliOption.Single(Reader.text, Target.key(option("log-level"), key("log.level")))
  private val port = CliOption.Single(
    Reader.whole,
    Target.key(option("port"), key("server.port")),
    Details(short = Some(short('p')), variable = variable("PORT"))
  )
  private val cache = CliOption.Flag(
    Target.key(option("cache"), key("cache")),
    Details(short = Some(short('c')), variable = variable("CACHE")),
    Negation.Allowed
  )
  private val verbose = CliOption.Count(
    Target.key(option("verbose"), key("verbosity")),
    Details(short = Some(short('v')), variable = variable("VERBOSE"))
  )
  private val items = CliOption.Repeated(
    Reader.text,
    Target.key(option("item"), key("items")),
    Details(variable = variable("ITEM"))
  )
  private val spec = CommandSpec(options = Vector(level, port, cache, verbose, items))

  private def select(
      args: Vector[String],
      spec: CommandSpec = spec,
      variables: Map[String, String] = Map.empty,
      options: DiscoveryOptions = DiscoveryOptions()
  ): Either[Exit, Selected] =
    Host.select(app, Invocation(args, variables), options, must(CommandLine.of(spec)))

  private def values(result: Either[Exit, Selected]): Either[Exit, Vector[(String, Value)]] =
    result.map(_.options.overrides.map(one => one.key.dotted -> one.value))

  private def problem(result: Either[Exit, Selected]): Option[UsageProblem] = result match
    case Left(Exit.Usage(error)) => Some(error.problem)
    case _ => None

  private def only(name: String, value: Value) = Right(Vector(name -> value))

  "R626 each form of an option gives its key a value, in the order of the description" in {
    val debug = only("log.level", Value.Text("Debug"))
    assert(values(select(Vector("--log-level", "Debug"))) == debug)
    assert(values(select(Vector("--log-level=Debug"))) == debug)
    assert(values(select(Vector("--log-level="))) == only("log.level", Value.Text("")))
    assert(values(select(Vector("--log-level", ""))) == only("log.level", Value.Text("")))
    assert(values(select(Vector("--log-level", "-"))) == only("log.level", Value.Text("-")))
    assert(values(select(Vector("--log-level=a=b"))) == only("log.level", Value.Text("a=b")))
    assert(values(select(Vector("--log-level", "8080"))) == only("log.level", Value.Text("8080")))
    for args <- Vector(
        Vector("--port=-1"),
        Vector("-p-1"),
        Vector("-p=-1")
      )
    do assert(values(select(args)) == only("server.port", Value.Whole(-1)), args.toString)
    assert(
      values(select(Vector("--port=1", "--config", "x.toml", "--log-level=Debug"))) ==
        Right(Vector("log.level" -> Value.Text("Debug"), "server.port" -> Value.Whole(1)))
    )
    assert(values(select(Vector.empty)) == Right(Vector.empty))
  }

  "R626 an option with no value, a second value or no declaration is wrong usage" in {
    val level = long("log-level")
    for (args, expected) <- Vector(
        Vector("--log-level") -> UsageProblem.MissingValue(level),
        Vector("--log-level", "--port", "1") -> UsageProblem.MissingValue(level),
        Vector("--log-level", "-1") -> UsageProblem.MissingValue(level),
        Vector("-p") -> UsageProblem.MissingValue(Spelling.Short(short('p'))),
        Vector("--log-level", "a", "--log-level", "b") -> UsageProblem.GivenTwice(level),
        Vector("--log-level=a", "--log-level=a") -> UsageProblem.GivenTwice(level),
        Vector("--log-levels", "a") -> UsageProblem.UnknownOption(long("log-levels")),
        Vector("--no-port") -> UsageProblem.UnknownOption(long("no-port")),
        Vector("--version") -> UsageProblem.UnknownOption(long("version")),
        Vector("-vx") -> UsageProblem.UnknownOption(Spelling.Short(short('x'))),
        Vector("--cache=true") -> UsageProblem.UnexpectedValue(long("cache")),
        Vector("--help=x") -> UsageProblem.UnexpectedValue(long("help"))
      )
    do assert(problem(select(args)).contains(expected), s"$args ${select(args)}")
    end for
  }

  "R626 the command line comes after the values that the application gives itself" in {
    val own = Override(option("port"), key("server.port"), Value.Whole(1))
    assert(
      values(select(Vector("--port=2"), options = DiscoveryOptions(overrides = Vector(own)))) ==
        Right(Vector("server.port" -> Value.Whole(1), "server.port" -> Value.Whole(2)))
    )
  }

  "R658 no message has a value that the user wrote" in {
    for args <- Vector(
        Vector("s3cret"),
        Vector("--", "s3cret"),
        Vector("--S3cret=s3cret"),
        Vector("--unknown=s3cret"),
        Vector("--cache=s3cret"),
        Vector("--port", "s3cret"),
        Vector("-vé3cret")
      )
    do
      val found = problem(select(args)).getOrElse(fail(args.toString))
      assert(!found.message.contains("3cret") && !found.toString.contains("3cret"), found.message)
    val last = problem(select(Vector("--port", "1", "s3cret"))).map(_.message)
    assert(last.contains("argument 3 is neither an option nor a command"))
    val after = problem(select(Vector("--", "s3cret"))).map(_.message)
    assert(after.contains("argument 2 is neither an option nor a command"))
  }

  "R658 nothing after two hyphens is an option" in {
    assert(values(select(Vector("--port=1", "--"))) == only("server.port", Value.Whole(1)))
    for args <- Vector(Vector("--", "--port=1"), Vector("--", "--help"), Vector("--", "-v")) do
      problem(select(args)) match
        case Some(UsageProblem.UnexpectedArgument(position)) => assert(position.value == 2)
        case other => fail(s"$args $other")
  }

  "R658 an empty command uses the application name and rejects extra arguments (pinned test)" in {
    val bare = must(AppName.parse("bare"))
    def parsed(args: String*) =
      Host.select(bare, Invocation(args.toVector, Map.empty), DiscoveryOptions())
    assert(parsed().exists(_.arguments.path.isEmpty))
    parsed("extra") match
      case Left(Exit.Usage(error)) => assert(error.page.usage == "Usage: bare [options]")
      case other => fail(other.toString)
  }

  "R658 help comes at once, so it does not matter what follows it" in {
    for args <- Vector(Vector("--help", "--bad"), Vector("-vh"), Vector("--port=x", "-h")) do
      assert(select(args).swap.exists { case Exit.Help(_) => true; case _ => false }, args.toString)
    assert(problem(select(Vector("--bad", "--help"))).nonEmpty)
  }

  "R657 mapped flags counts set and append preserve their types (pinned test)" in {
    assert(
      values(
        select(
          Vector("--cache", "-vvv", "--log-level", "text", "--item", "one", "--item", "two")
        )
      ) == Right(
        Vector(
          "log.level" -> Value.Text("text"),
          "cache" -> Value.Flag(true),
          "verbosity" -> Value.Whole(3),
          "items" -> Value.Elements(Vector(Value.Text("one"), Value.Text("two")))
        )
      )
    )
    assert(
      values(select(Vector("--no-cache", "--item", "one"))) == Right(
        Vector("cache" -> Value.Flag(false), "items" -> Value.Elements(Vector(Value.Text("one"))))
      )
    )
    assert(values(select(Vector("-c", "--no-cache"))) == only("cache", Value.Flag(false)))
    assert(
      values(select(Vector("-cvp80"))).map(_.toMap) == Right(
        Map(
          "server.port" -> Value.Whole(80),
          "cache" -> Value.Flag(true),
          "verbosity" -> Value.Whole(1)
        )
      )
    )
  }

  "R657 custom parsers convert each append text and scalar text with typed configuration values (pinned test)" in {
    val sizes = CliOption.Repeated(Reader.whole, Target.key(option("sizes"), key("sizes")))
    val spec = CommandSpec(options = Vector(port, sizes))
    assert(
      values(select(Vector("--port", "8080", "--sizes", "1", "--sizes", "2"), spec)) == Right(
        Vector(
          "server.port" -> Value.Whole(8080),
          "sizes" -> Value.Elements(Vector(Value.Whole(1), Value.Whole(2)))
        )
      )
    )
    assert(problem(select(Vector("--sizes", "1", "--sizes", "x"), spec)).nonEmpty)
  }

  "R657 Env values count as explicit with the same flag count set and append types (pinned test)" in {
    val variables = Map("CACHE" -> "false", "VERBOSE" -> "2", "PORT" -> "80", "ITEM" -> "one")
    assert(
      values(select(Vector.empty, variables = variables)) == Right(
        Vector(
          "server.port" -> Value.Whole(80),
          "cache" -> Value.Flag(false),
          "verbosity" -> Value.Whole(2),
          "items" -> Value.Elements(Vector(Value.Text("one")))
        )
      )
    )
    for (text, on) <- Vector("1", "true", "yes", "on").map(_ -> true) ++
        Vector("0", "false", "no", "off").map(_ -> false)
    do
      assert(
        values(select(Vector.empty, variables = Map("CACHE" -> text))) ==
          only("cache", Value.Flag(on)),
        text
      )
    val both = select(Vector("--port=1", "-v"), variables = variables)
    assert(both.exists(_.arguments.find(port) == Found.Argument(1L)))
    assert(both.exists(_.arguments.find(verbose) == Found.Argument(must(Occurrences.from(1)))))
    assert(
      both.exists(
        _.arguments.find(items) == Found.Variable(must(VariableName.parse("ITEM")), Vector("one"))
      )
    )
  }

  "R657 a variable with a wrong value is wrong usage that names the variable" in {
    for (name, text, rule) <- Vector(
        ("CACHE", "TRUE", "expected one of: 1, 0, true, false, yes, no, on, off"),
        ("VERBOSE", "-1", "expected a non-negative integer"),
        ("VERBOSE", "x", "expected a non-negative integer"),
        ("PORT", "x", "expected a whole number")
      )
    do
      val found = problem(select(Vector.empty, variables = Map(name -> text)))
      assert(found.map(_.message).contains(s"Cannot read the variable $name: $rule"))
  }

  "R657 a key refuses a value with the name of the option and the key" in {
    val positive = CliOption.Count(
      Target.Key(
        option("verbose"),
        key("log.verbosity"),
        count =>
          if count != Occurrences.none then Result.succeed(Value.Whole(count.value))
          else Result.fail(PublicText("positive count required"))
      ),
      Details(variable = variable("VERBOSE"))
    )
    val found = problem(
      select(Vector.empty, CommandSpec(options = Vector(positive)), Map("VERBOSE" -> "0"))
    )
    assert(
      found
        .map(_.message)
        .contains(
          "Cannot map the variable VERBOSE to log.verbosity: positive count required"
        )
    )
  }

  "R655 deeper explicit values win while subcommand defaults keep the explicit ancestor (pinned test)" in {
    val root = CliOption.Single(Reader.text, Target.key(option("format"), key("log.format")))
    val inner = CliOption.Single(
      Reader.text,
      Target.key(option("format"), key("log.format")),
      default = Some("text")
    )
    val nested = CommandSpec(
      options = Vector(root),
      subcommands = Subcommands.Optional(
        Vector(Subcommand(command("build"), CommandSpec(options = Vector(inner))))
      )
    )
    def last(args: String*) =
      values(select(args.toVector, nested)).map(_.lastOption.map(_._2))
    assert(last("--format", "yaml", "build") == Right(Some(Value.Text("yaml"))))
    assert(
      last("--format", "yaml", "build", "--format", "json") == Right(Some(Value.Text("json")))
    )
  }

  "R655 an option of one command is unknown in another one" in {
    val output = CliOption.Single(Reader.text, program("output"))
    val nested = CommandSpec(
      options = Vector(level),
      subcommands = Subcommands.Required(
        Subcommand(command("build"), CommandSpec(Some("Build it."), options = Vector(output))),
        Vector(Subcommand(command("clean"), CommandSpec()))
      )
    )
    assert(problem(select(Vector.empty, nested)).contains(UsageProblem.MissingCommand))
    assert(
      problem(select(Vector("clean", "--output", "x"), nested))
        .contains(UsageProblem.UnknownOption(long("output")))
    )
    assert(
      problem(select(Vector("build", "--log-level", "x"), nested))
        .contains(UsageProblem.UnknownOption(long("log-level")))
    )
    assert(problem(select(Vector("build", "clean"), nested)).nonEmpty)
    select(Vector("--help"), nested) match
      case Left(Exit.Help(page)) =>
        assert(
          page.text.startsWith("""Usage: acme [options] <command>
          |
          |Commands:
          |  build  Build it.
          |  clean
          |
          |Options:
          |  -h, --help""".stripMargin),
          page.text
        )
      case other => fail(other.toString)
    select(Vector("build", "--help"), nested) match
      case Left(Exit.Help(page)) =>
        assert(page.text.startsWith("Usage: acme build [options]\n\nBuild it.\n\nOptions:\n"))
        assert(page.text.contains("--output <output>") && !page.text.contains("--log-level"))
      case other => fail(other.toString)
  }

  "R658 help shows each name, the variable and the negation of an option" in
    select(Vector("-h")).swap.foreach {
      case Exit.Help(page) =>
        for line <- Vector(
            "  -p, --port <port>            [env: PORT]",
            "  -c, --[no-]cache             [env: CACHE]",
            "  -v, --verbose                [env: VERBOSE]",
            "  --item <item>                [env: ITEM]"
          )
        do assert(page.text.linesIterator.contains(line), page.text)
      case other => fail(other.toString)
    }

  "R655 all standard flags are global through nested subcommands (pinned test)" in {
    val nested = CommandSpec(subcommands =
      Subcommands.Optional(
        Vector(
          Subcommand(
            command("build"),
            CommandSpec(subcommands =
              Subcommands.Optional(Vector(Subcommand(command("release"), CommandSpec())))
            )
          )
        )
      )
    )
    val args = Vector(
      "build",
      "--profiles=a",
      "release",
      "--environment",
      "Staging",
      "--config",
      "app.toml",
      "--profiles=b"
    )
    val enabled = DiscoveryOptions(profiles = Some(ProfilePolicy()))
    select(args, nested, options = enabled) match
      case Right(selected) =>
        assert(selected.options.environment.map(_.value).contains("Staging"))
        assert(selected.options.primary == Selection.ExplicitFile("app.toml"))
        val names = Vector("a", "b").map(text => must(ProfileName.parse(text)))
        assert(selected.options.selection == SelectionMode.Selected(names))
        assert(selected.arguments.path == Vector(command("build"), command("release")))
        assert(selected.arguments.selects(command("build")))
        assert(!selected.arguments.selects(command("release")) && !selected.arguments.selects())
      case other => fail(other.toString)
  }

  "R655 each standard flag fills only its discovery field (pinned test)" in {
    val own = DiscoveryOptions(
      profiles = Some(ProfilePolicy()),
      environment = Some(must(EnvironmentName.parse("Production")))
    )
    val staging = must(EnvironmentName.parse("Staging"))
    for (args, expected) <- Vector(
        Vector.empty[String] -> own,
        Vector("--environment", "Staging") -> own.copy(environment = Some(staging)),
        Vector("--config", "../configs/project.yaml") ->
          own.copy(primary = Selection.ExplicitFile("../configs/project.yaml")),
        Vector("--no-profiles") -> own.copy(selection = SelectionMode.Disabled)
      )
    do assert(select(args, options = own).map(_.options) == Right(expected), args.toString)
  }

  "R655 each empty or missing standard value is a usage error (pinned test)" in {
    for
      flag <- Vector("--environment", "--config")
      args <- Vector(Vector(flag + "="), Vector(flag, ""), Vector(flag))
    do assert(problem(select(args)).exists(_.message.contains(flag)), args.toString)
    val conflict = problem(select(Vector("--no-profiles", "--profiles", "a")))
    assert(conflict.map(_.message).contains("--no-profiles conflicts with --profiles"))
  }

  "R655 StandardFlags is immutable and omits only the requested flag (pinned test)" in {
    val all = StandardFlags.all
    for flag <- StandardFlag.values do
      val fewer = all.without(flag)
      assert(all.contains(flag) && !fewer.contains(flag) && !StandardFlags.none.contains(flag))
      assert(StandardFlag.values.filter(_ != flag).forall(fewer.contains))
      assert(all.options.diff(fewer.options).nonEmpty && fewer.options.diff(all.options).isEmpty)
    assert(StandardFlags.none.options.isEmpty)
  }

  "R659 a description with two options or commands of one name is refused" in {
    val root = Vector.empty[CommandName]
    val build = command("build")
    def own(text: String, details: Details = Details()) = CliOption.Flag(program(text), details)
    def under(specs: CommandSpec*) =
      Subcommands.Optional(specs.toVector.map(Subcommand(build, _)))
    def repeated(path: Vector[CommandName], name: Spelling) =
      CommandLine.Invalid.RepeatedOption(path, name)
    for (spec, expected) <- Vector(
        CommandSpec(options = Vector(own("a"), own("a"))) -> repeated(root, long("a")),
        CommandSpec(options = Vector(own("config"))) -> repeated(root, long("config")),
        CommandSpec(options = Vector(own("help"))) -> repeated(root, long("help")),
        CommandSpec(options = Vector(own("version"))) -> repeated(root, long("version")),
        CommandSpec(options = Vector(own("a", Details(short = Some(short('h')))))) ->
          repeated(root, Spelling.Short(short('h'))),
        CommandSpec(options = Vector(own("no-cache"), cache)) -> repeated(root, long("no-cache")),
        CommandSpec(
          options = Vector(port, own("other", Details(short = Some(short('p')))))
        ) -> repeated(root, Spelling.Short(short('p'))),
        CommandSpec(
          shared = Vector(port),
          subcommands = under(CommandSpec(options = Vector(own("port"))))
        ) -> repeated(Vector(build), long("port")),
        CommandSpec(
          options = Vector(port),
          subcommands = under(CommandSpec(options = Vector(port)))
        ) -> repeated(Vector(build), long("port")),
        CommandSpec(subcommands = under(CommandSpec(), CommandSpec())) ->
          CommandLine.Invalid.RepeatedCommand(root, build)
      )
    do assert(CommandLine.of(spec).failure.contains(expected), CommandLine.of(spec).toString)
    end for
    assert(
      CommandLine
        .of(CommandSpec(options = Vector(own("config"))), StandardFlags.none)
        .isSuccess
    )
  }

  "R658 a wrong standard option shows the help of the selected command" in {
    val nested = CommandSpec(subcommands =
      Subcommands.Optional(
        Vector(
          Subcommand(command("build"), CommandSpec(Some("Build it."), options = Vector(level)))
        )
      )
    )
    for args <- Vector(
        Vector("build", "--environment=Local"),
        Vector("--environment=Local", "build"),
        Vector("build", "--profiles=a", "--no-profiles")
      )
    do
      select(args, nested) match
        case Left(Exit.Usage(error)) =>
          assert(error.page.usage == "Usage: acme build [options]", args.toString)
          assert(error.page.text.contains("Build it.") && error.page.text.contains("--log-level"))
        case other => fail(s"$args $other")
  }

  "R657 a count is never below zero" -
    forAll(Gen.int) { number =>
      val count = Occurrences.from(number)
      if number < 0 then assert(count == Result.fail(Occurrences.Negative(number)))
      else
        assert(count.map(_.value) == Result.succeed(number))
        assert(count.map(_.next.value >= number) == Result.succeed(true))
    }

  "R657 the largest count stays the largest" in {
    val largest = must(Occurrences.from(Int.MaxValue))
    assert(largest.next == largest)
  }

  "R657 the count of an option is how often it is written" -
    forAll(Gen.list(Gen.oneOf("--verbose", "-v", "-vv", "-vvv"))) { words =>
      val args = words.toVector
      val written = args.map(word => if word == "--verbose" then 1 else word.length - 1).sum
      val expected =
        if written == 0 then Found.Absent
        else Found.Argument(must(Occurrences.from(written)))
      assert(select(args).map(_.arguments.find(verbose)) == Right(expected))
    }

  "R659 a name that no user can write is refused" in {
    for character <- Vector('-', '=', ' ', 'é', '_', '[', '@', '{', '/', ':') do
      assert(ShortName.parse(character) == Result.fail(ShortName.Invalid(character)))
    for text <- Vector("", "A=B", "A\u0000") do
      assert(VariableName.parse(text) == Result.fail(VariableName.Invalid(text)))
    for text <- Vector("", "Build", "--build", "build-") do
      assert(CommandName.parse(text) == Result.fail(OptionName.Invalid(text)))
  }
end CommandLineTest
