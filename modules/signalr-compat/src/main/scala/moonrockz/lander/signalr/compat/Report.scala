package moonrockz.lander.signalr.compat

/** A TCP port that a hub program bound: 1 to 65535. */
opaque type Port = Int

object Port:
  /** Parse a port from its decimal text. */
  def parse(text: String): Option[Port] =
    text.toIntOption.filter(value => value >= 1 && value <= 65535 && value.toString == text)

  extension (port: Port) def number: Int = port
  given CanEqual[Port, Port] = CanEqual.derived

/** A version of three numbers: of a .NET runtime, as `Environment.Version` prints it, or of the
  * official JavaScript client, as the package names it.
  */
final case class RuntimeVersion private (major: Int, minor: Int, patch: Int) derives CanEqual:
  def text: String = s"$major.$minor.$patch"

object RuntimeVersion:
  /** Parse `major.minor.patch`, with each part a number of at most four digits. */
  def parse(text: String): Option[RuntimeVersion] =
    text.split('.') match
      case Array(major, minor, patch) =>
        def part(value: String): Option[Int] =
          if value.nonEmpty && value.length <= 4 && value.forall(c => c >= '0' && c <= '9') then
            Some(value.toInt)
          else None
        for
          a <- part(major)
          b <- part(minor)
          c <- part(patch)
        yield RuntimeVersion(a, b, c)
      case _ => None
end RuntimeVersion

/** One line that a fixture program writes to its standard output. */
enum ReportLine derives CanEqual:
  /** A hub program listens: on `port` for the hub, and on `shortPort` for the hub with the short
    * client timeout.
    */
  case Ready(port: Port, shortPort: Port)

  /** A .NET program says which runtime runs it. */
  case Runtime(version: RuntimeVersion)

  /** The official JavaScript client says which version of its package it loaded. */
  case Package(version: RuntimeVersion)

  /** A client says that a check passed. */
  case Passed(check: RunCheck)

  /** A client says that a check failed, and why. */
  case Failed(check: RunCheck, reason: String)

  /** A line that is none of these, such as a log line of the runtime. */
  case Other(text: String)
end ReportLine

object ReportLine:
  /** Read one line. A line that names no scenario of the list, or a value that is no port or no
    * version, is `Other`.
    */
  def parse(line: String): ReportLine =
    val text = line.stripSuffix("\r")
    def other: ReportLine = Other(text)
    text.split(" ", 2) match
      case Array("ready", rest) =>
        rest.split(' ') match
          case Array(first, second) =>
            (for
              port <- Port.parse(first)
              shortPort <- Port.parse(second)
            yield Ready(port, shortPort)).getOrElse(other)
          case _ => other
      case Array("runtime", rest) => RuntimeVersion.parse(rest).fold(other)(Runtime(_))
      case Array("package", rest) => RuntimeVersion.parse(rest).fold(other)(Package(_))
      case Array("pass", rest) => RunCheck.named(rest).fold(other)(Passed(_))
      case Array("fail", rest) =>
        val colon = rest.indexOf(": ")
        if colon <= 0 then other
        else RunCheck.named(rest.take(colon)).fold(other)(Failed(_, rest.drop(colon + 2)))
      case _ => other
    end match
  end parse

  /** The line that a program of this port writes for `line`. `parse` reads it back. */
  def render(line: ReportLine): String = line match
    case Ready(port, shortPort) => s"ready ${port.number} ${shortPort.number}"
    case Runtime(version) => s"runtime ${version.text}"
    case Package(version) => s"package ${version.text}"
    case Passed(scenario) => s"pass ${scenario.id.text}"
    case Failed(scenario, reason) => s"fail ${scenario.id.text}: ${oneLine(reason)}"
    case Other(text) => oneLine(text)

  /** A reason is one line, so a line break in it cannot look like another result. */
  private def oneLine(text: String): String =
    text.map(c => if c == '\n' || c == '\r' then ' ' else c)
end ReportLine

/** A step of the run of one pair that has a time limit. */
enum Step derives CanEqual:
  case ServerStart, ClientRun, ServerStop

/** A side of a pair. */
enum Side derives CanEqual:
  case Server, Client

/** The program of a process: its name on the search path of the system, or its path. */
final case class Program(name: String) derives CanEqual

/** The exit code of a process that did not end well: each code but 0. */
final case class FaultCode private (value: Int) derives CanEqual

object FaultCode:
  /** The fault of an exit code, and none for the code 0. */
  def of(code: Int): Option[FaultCode] = if code == 0 then None else Some(new FaultCode(code))

/** The last lines that a client wrote to its two outputs, as one line of text. Only `of` makes one,
  * so no text of a client can add a line to a report.
  */
final case class ClientTail private (text: String) derives CanEqual

object ClientTail:
  /** The text on one line: each line break becomes a space. */
  def of(text: String): ClientTail =
    new ClientTail(text.map(c => if c == '\n' || c == '\r' then ' ' else c))

/** Why the run of a pair is not a pass. */
enum Failure derives CanEqual:
  /** The client said that the scenario failed. */
  case ScenarioFailed(scenario: RunCheck, reason: String)

  /** The client gave no result line for a scenario that the pair runs. */
  case NoResult(scenario: RunCheck)

  /** The client gave a result for a scenario that the pair does not run. */
  case NotExpected(scenario: RunCheck)

  /** The pair runs no scenario at all. */
  case NoScenario

  /** A .NET program of the pair runs on a runtime of another major version. */
  case WrongRuntime(expected: DotNet, found: RuntimeVersion)

  /** A .NET program of the pair did not say which runtime runs it. */
  case NoRuntime(expected: DotNet)

  /** The official JavaScript client of the pair loaded a package of another major version. */
  case WrongPackage(expected: DotNet, found: RuntimeVersion)

  /** The official JavaScript client of the pair did not say which package it loaded. */
  case NoPackage(expected: DotNet)

  /** The program of a side could not be started, such as a runtime that is not installed. */
  case NotStarted(side: Side, program: Program, reason: String)

  /** The server did not say that it listens. `detail` is the end of what it wrote. */
  case ServerNotReady(detail: String)

  /** The server ended with another exit code than 0 after the scenario that stops it passed. */
  case ServerExit(code: FaultCode)

  /** The client ended with another exit code than 0 and said of no scenario that it failed. `said`
    * holds the last lines that it wrote, which can name the reason.
    */
  case ClientExit(code: FaultCode, said: ClientTail)

  /** A step did not end within its time limit. */
  case TimedOut(step: Step)

  /** The text of the failure in a report. */
  def text: String = this match
    case ScenarioFailed(scenario, reason) => s"${scenario.id.text}: $reason"
    case NoResult(check) =>
      check match
        case _: Scenario => s"${check.id.text}: the scenario did not run"
        case _: SilentCheck => s"${check.id.text}: the silent check did not run"
    case NotExpected(check) =>
      check match
        case _: Scenario => s"${check.id.text}: the pair does not run this scenario"
        case _: SilentCheck => s"${check.id.text}: the run was not asked for this silent check"
    case NoScenario => "the pair ran no scenario"
    case WrongRuntime(expected, found) =>
      s"a .NET ${expected.major} program ran on the runtime ${found.text}"
    case NoRuntime(expected) => s"a .NET ${expected.major} program did not report its runtime"
    case WrongPackage(expected, found) =>
      s"the official JavaScript client ${expected.major} loaded the package ${found.text}"
    case NoPackage(expected) =>
      s"the official JavaScript client ${expected.major} did not report its package"
    case NotStarted(side, program, reason) =>
      val name = side match
        case Side.Server => "server"
        case Side.Client => "client"
      s"the $name program '${program.name}' did not start: $reason"
    case ServerNotReady(detail) => s"the server did not start: $detail"
    case ServerExit(code) =>
      s"the server ended with the exit code ${code.value} after it was stopped"
    case ClientExit(code, said) =>
      s"the client ended with the exit code ${code.value} and reported no scenario that failed; " +
        s"its last lines: ${said.text}"
    case TimedOut(step) =>
      step match
        case Step.ServerStart => "the server did not start within its time limit"
        case Step.ClientRun => "the client did not end within its time limit"
        case Step.ServerStop => "the server did not end within its time limit"
end Failure

/** The result of one pair. */
enum Verdict derives CanEqual:
  /** Every scenario that the pair runs passed. `skipped` holds the others, each with its reason.
    */
  case Passed(skipped: Vector[(Scenario, SkipReason)])

  /** At least one failure. */
  case Failed(first: Failure, rest: Vector[Failure])

  def failures: Vector[Failure] = this match
    case Passed(_) => Vector.empty
    case Failed(first, rest) => first +: rest

object Verdict:
  /** `Failed` when there is a failure, and `Passed` with the skipped scenarios of the pair when
    * there is none.
    */
  def of(run: Run, failures: Vector[Failure]): Verdict =
    failures match
      case first +: rest => Failed(first, rest)
      case _ => Passed(run.skipped)

  def of(pair: Pair, failures: Vector[Failure]): Verdict = of(Run.OfPair(pair), failures)

/** The rules that turn the lines of a pair into its verdict. Pure. */
object Judge:
  /** The failure of a client that wrote `lines` and ended with the exit code `code`. A client ends
    * with 0 when each scenario passed and with another code when one failed. Another code with no
    * scenario that failed is a fault that no line names, such as one after the last scenario.
    */
  def clientExit(lines: Vector[ReportLine], code: Int, said: ClientTail): Option[Failure] =
    val saidSo = lines.exists {
      case ReportLine.Failed(_, _) => true
      case _ => false
    }
    if saidSo then None else FaultCode.of(code).map(Failure.ClientExit(_, said))

  /** The failure of a server that a scenario stopped and that ended with `code`. */
  def serverExit(code: Int): Option[Failure] = FaultCode.of(code).map(Failure.ServerExit(_))

  /** The failures in the result lines of a client that was asked for `expected`: a scenario that
    * failed, one with no result, and a result for a scenario that was not asked for. A scenario
    * that failed one time failed, also when another line says that it passed.
    */
  def scenarios(expected: Vector[RunCheck], lines: Vector[ReportLine]): Vector[Failure] =
    val failed = lines.collect { case ReportLine.Failed(scenario, reason) => scenario -> reason }
    val passed = lines.collect { case ReportLine.Passed(scenario) => scenario }.toSet
    val asked = expected.flatMap { scenario =>
      failed.find(_._1 == scenario) match
        case Some((_, reason)) => Some(Failure.ScenarioFailed(scenario, reason))
        case None => if passed.contains(scenario) then None else Some(Failure.NoResult(scenario))
    }
    val named = lines.collect {
      case ReportLine.Passed(scenario) => scenario
      case ReportLine.Failed(scenario, _) => scenario
    }
    asked ++ named.distinct.filterNot(expected.contains).map(Failure.NotExpected(_))

  /** The failure in the runtime line of a .NET program that must run on `expected`. */
  def runtime(expected: DotNet, lines: Vector[ReportLine]): Option[Failure] =
    lines.collectFirst { case ReportLine.Runtime(version) => version } match
      case None => Some(Failure.NoRuntime(expected))
      case Some(found) if found.major != expected.major =>
        Some(Failure.WrongRuntime(expected, found))
      case Some(_) => None

  /** The failure in the package line of an official JavaScript client that must be `expected`. */
  def clientPackage(expected: DotNet, lines: Vector[ReportLine]): Option[Failure] =
    lines.collectFirst { case ReportLine.Package(version) => version } match
      case None => Some(Failure.NoPackage(expected))
      case Some(found) if found.major != expected.major =>
        Some(Failure.WrongPackage(expected, found))
      case Some(_) => None

  /** The verdict of `pair` from the lines of its server and of its client, for a client that was
    * asked for the scenarios `asked`. A pair that runs no scenario fails.
    */
  def verdict(
      pair: Pair,
      asked: Vector[Scenario],
      serverLines: Vector[ReportLine],
      clientLines: Vector[ReportLine]
  ): Verdict =
    val none = if asked.isEmpty then Vector(Failure.NoScenario) else Vector.empty
    // The partner says what it is, so a build that took another version cannot pass in its name.
    val partner = pair match
      case Pair.Ours(_) | Pair.OursInChromium => Vector.empty
      case Pair.OurServerWith(Partner.DotNetClient(version)) =>
        runtime(version, clientLines).toVector
      case Pair.OurServerWith(Partner.OfficialJs(version, _)) =>
        clientPackage(version, clientLines).toVector
      case Pair.OurClientWith(_, hub) => runtime(hub, serverLines).toVector
    Verdict.of(pair, none ++ partner ++ scenarios(asked, clientLines))
  end verdict

  /** The verdict of the run that asked for `asked`. A silent run has no partner that says what it
    * is: both of its programs are of this port.
    */
  def verdict(
      asked: Asked,
      serverLines: Vector[ReportLine],
      clientLines: Vector[ReportLine]
  ): Verdict =
    asked match
      case Asked.OfPair(pair, scenarios) => verdict(pair, scenarios, serverLines, clientLines)
      case Asked.Silent(_, silent) =>
        val none = if silent.isEmpty then Vector(Failure.NoScenario) else Vector.empty
        Verdict.of(asked.run, none ++ scenarios(silent, clientLines))

  /** The report lines for the result of the run that asked for `asked`. A pass of a part of what
    * the run runs says so.
    */
  def report(asked: Asked, verdict: Verdict): Vector[String] =
    val run = asked.run
    verdict match
      case Verdict.Passed(skipped) =>
        val all = run.expected.length
        val part = asked.checks.length
        val count = if part == all then s"$all" else s"$part of $all"
        val noun = asked match
          case Asked.OfPair(_, _) => "scenarios"
          case Asked.Silent(_, _) => "silent checks"
        s"pass ${run.name}: $count $noun" +: skipped.map { case (scenario, reason) =>
          s"  not run ${scenario.id.text}: ${reason.text}"
        }
      case failed: Verdict.Failed =>
        failed.failures.map(failure => s"FAIL ${run.name}: ${failure.text}")
  end report

  def report(pair: Pair, asked: Vector[Scenario], verdict: Verdict): Vector[String] =
    report(Asked.OfPair(pair, asked), verdict)

  /** The last line of a report. A run that `only` limited to some scenarios names them, so its line
    * is not taken for the line of a whole run.
    */
  def summary(verdicts: Vector[Verdict], only: Option[Vector[Scenario]]): String =
    val passed = verdicts.count(_.failures.isEmpty)
    val limit = only.fold("")(scenarios =>
      s", with only the scenarios ${scenarios.map(_.id.text).mkString(", ")}"
    )
    s"$passed of ${verdicts.length} pairs passed$limit"

  /** The scenarios that a run was limited to, and none when each pair was asked for all that it
    * runs. It comes from what was asked, so the last line of a report cannot disagree with it.
    */
  def limitOf(asked: Vector[Asked]): Option[Vector[Scenario]] =
    val ofPairs = asked.collect { case Asked.OfPair(pair, scenarios) => pair -> scenarios }
    if ofPairs.forall((pair, scenarios) => scenarios == Support.expected(pair)) then None
    else
      val named = ofPairs.flatMap(_._2).toSet
      Some(Scenario.values.toVector.filter(named.contains))

  /** The last line of a report with the pairs and the silent runs of `results`, each kind counted
    * by itself.
    */
  def summaryOf(results: Vector[(Asked, Verdict)]): String =
    val only = limitOf(results.map(_._1))
    val ofPairs = results.collect { case (Asked.OfPair(_, _), verdict) => verdict }
    val ofSilent = results.collect { case (Asked.Silent(_, _), verdict) => verdict }
    val silent =
      s"${ofSilent.count(_.failures.isEmpty)} of ${ofSilent.length} silent runs passed"
    if ofSilent.isEmpty then summary(ofPairs, only)
    else if ofPairs.isEmpty then silent
    else s"${summary(ofPairs, only)}, $silent"

  /** The exit code of the task for the verdicts of a run. */
  def exitCode(verdicts: Vector[Verdict]): Int =
    if verdicts.nonEmpty && verdicts.forall(_.failures.isEmpty) then 0 else 1
end Judge
