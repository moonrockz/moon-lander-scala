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

/** A step of a run that has a time limit. `ClientConnect` is the step of a signal run in which its
  * client has to say that it holds a connection.
  */
enum Step derives CanEqual:
  case ServerStart, ClientConnect, ClientRun, ServerStop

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

/** Why the system did not start a program, as one line of text. Only `of` makes one, so no text of
  * the system can add a line to a report.
  */
final case class StartReason private (text: String) derives CanEqual

object StartReason:
  /** The text on one line: each line break becomes a space. */
  def of(text: String): StartReason = new StartReason(ClientTail.of(text).text)

/** Why the program that sends a signal did not send it. */
enum SendFault derives CanEqual:
  /** The system could not start the program. `reason` is the text of the system. */
  case NotStarted(program: Program, reason: StartReason)

  /** The program ended with another exit code than 0, such as for a process that is gone. */
  case Refused(code: FaultCode)

  /** The program did not end within its time limit. */
  case Slow

  def text: String = this match
    case NotStarted(program, reason) =>
      s"the program '${program.name}' did not start: ${reason.text}"
    case Refused(code) => s"the program that sends it ended with the exit code ${code.value}"
    case Slow => "the program that sends it did not end within its time limit"
end SendFault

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
  case NotStarted(side: Side, program: Program, reason: StartReason)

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

  /** The signal of a signal run did not reach the server. */
  case SignalNotSent(fault: SendFault)

  /** The server still ran, and its client still held its connection, when the time limit after the
    * signal ended: the server did not stop on the signal.
    */
  case SignalIgnored(signal: StopSignal)

  /** The text of the failure in a report. */
  def text: String = this match
    case ScenarioFailed(scenario, reason) => s"${scenario.id.text}: $reason"
    case NoResult(check) =>
      check match
        case _: Scenario => s"${check.id.text}: the scenario did not run"
        case _: SilentCheck => s"${check.id.text}: the silent check did not run"
        case _: SignalCheck => s"${check.id.text}: the client did not report this"
    case NotExpected(check) =>
      check match
        case _: Scenario => s"${check.id.text}: the pair does not run this scenario"
        case _: SilentCheck => s"${check.id.text}: the run was not asked for this silent check"
        case _: SignalCheck => s"${check.id.text}: the server of this run gives another result"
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
      s"the $name program '${program.name}' did not start: ${reason.text}"
    case ServerNotReady(detail) => s"the server did not start: $detail"
    case ServerExit(code) =>
      s"the server ended with the exit code ${code.value} after it was stopped"
    case ClientExit(code, said) =>
      s"the client ended with the exit code ${code.value} and reported no scenario that failed; " +
        s"its last lines: ${said.text}"
    case TimedOut(step) =>
      step match
        case Step.ServerStart => "the server did not start within its time limit"
        case Step.ClientConnect => "the client did not connect within its time limit"
        case Step.ClientRun => "the client did not end within its time limit"
        case Step.ServerStop => "the server did not end within its time limit"
    case SignalNotSent(fault) => s"the signal was not sent: ${fault.text}"
    case SignalIgnored(signal) =>
      s"the server did not stop on SIG${signal.flag}: it still ran at the time limit"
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

/** A system with runs of its own: signal runs, and on Linux the runs of the Scala Native program.
  * `word` names it for `--require-runs`, and `title` in a sentence of a report.
  */
enum SuiteSystem(val word: String, val title: String) derives CanEqual:
  case Linux extends SuiteSystem("linux", "Linux")
  case MacOs extends SuiteSystem("macos", "macOS")
  case Windows extends SuiteSystem("windows", "Windows")

object SuiteSystem:
  /** The system with this word. */
  def named(word: String): Option[SuiteSystem] = SuiteSystem.values.find(_.word == word)

/** The system that runs the suite, as far as a run needs to know it. */
enum SuiteHost derives CanEqual:
  case Known(system: SuiteSystem)
  case Other

  /** The name in a sentence of a report. */
  def title: String = this match
    case Known(system) => system.title
    case Other => "a system that the suite does not know"

object SuiteHost:
  /** The host whose system property `os.name` has the value `name`, as a JVM reports it. */
  def named(name: String): SuiteHost =
    if name == "Linux" then Known(SuiteSystem.Linux)
    else if name == "Mac OS X" then Known(SuiteSystem.MacOs)
    else if name.startsWith("Windows") then Known(SuiteSystem.Windows)
    else Other

/** Whether the task told the runner its system. */
enum RequiredRuns derives CanEqual:
  /** The runner trusts what it reads. A run that the system has no way for is not run. */
  case WhereSupported

  /** The task read this system, and the runner has to read the same. A runner that takes its system
    * for another one then fails, and cannot skip a run of CI.
    */
  case Required(system: SuiteSystem)

  /** The system that the task read, when the runner reads another one. */
  def otherThan(host: SuiteHost): Option[SuiteSystem] = this match
    case WhereSupported => None
    case Required(system) => Option.when(host != SuiteHost.Known(system))(system)

/** A signal run that started no process, and why. Each case names the runs that it can be about.
  * Only `SignalPlan.of` makes one outside this package.
  */
enum NotRun derives CanEqual:
  /** The suite has no way to send a signal on the system of the runner. */
  case UnknownSystem private[compat] (run: Asked.Signal)

  /** A terminate run on Windows: the suite has no way to send the event of SIGTERM there. It holds
    * no signal, so it cannot name an interrupt run.
    */
  case NoTerminateOnWindows private[compat] (server: SignalServer)

  /** The task read `expected`, and the runner read `found`. This one is a failure. */
  case OtherSystem private[compat] (run: Asked.Signal, expected: SuiteSystem, found: SuiteHost)

  /** The run that did not run. */
  def asked: Asked.Signal = this match
    case UnknownSystem(run) => run
    case NoTerminateOnWindows(server) => Asked.Signal(server, StopSignal.Terminate)
    case OtherSystem(run, _, _) => run

  /** The reason, for a line of the report. */
  def text: String = this match
    case UnknownSystem(_) => "the suite sends signals on Linux, macOS and Windows only"
    case NoTerminateOnWindows(_) =>
      "the suite has no way to send the event of SIGTERM on Windows"
    case OtherSystem(_, expected, found) =>
      s"the task read ${expected.title}, and the runner read ${found.title}"
end NotRun

/** A signal run that its system runs, with the way of its signal. Only `SignalPlan.of` makes one,
  * so a run cannot go with the way of another run.
  */
final case class SignalPlan private (asked: Asked.Signal, way: SignalWay) derives CanEqual

object SignalPlan:
  /** The plan of the run `asked` on `host`, or why the run starts no process. A server of Scala
    * Native comes first: where it has no network, no way of a signal matters. Pure.
    */
  def of(
      host: SuiteHost,
      rule: RequiredRuns,
      asked: Asked.Signal
  ): Either[NotRun | NativeNotRun, SignalPlan] =
    NativeNotRun.of(host, rule, asked) match
      case Some(notRun) => Left(notRun)
      case None =>
        rule.otherThan(host) match
          case Some(system) => Left(NotRun.OtherSystem(asked, system, host))
          case None =>
            host match
              case SuiteHost.Other => Left(NotRun.UnknownSystem(asked))
              case SuiteHost.Known(SuiteSystem.Linux | SuiteSystem.MacOs) =>
                Right(SignalPlan(asked, SignalWay.Kill(asked.signal)))
              case SuiteHost.Known(SuiteSystem.Windows) =>
                asked.signal match
                  case StopSignal.Interrupt =>
                    Right(SignalPlan(asked, SignalWay.Console(ConsoleEvent.CtrlC)))
                  case StopSignal.Terminate => Left(NotRun.NoTerminateOnWindows(asked.server))
end SignalPlan

/** A run with a side that is the program of Scala Native: its client, its server, or both. Only
  * `NativeRun.of` makes one, so no other run can be refused for a reason of that program.
  */
final case class NativeRun private (asked: Asked) derives CanEqual

object NativeRun:
  /** `asked` when a side of it is the program of Scala Native. */
  def of(asked: Asked): Option[NativeRun] =
    def sides(server: Option[OurServer], client: Option[OurClient]): Boolean =
      server.contains(OurServer.Native) || client.contains(OurClient.Native)
    val native = asked match
      case Asked.OfPair(pair, _) =>
        pair match
          case Pair.Ours(server, client) => sides(Some(server), Some(client))
          case Pair.OurClientWith(client, _) => sides(None, Some(client))
          case Pair.OurServerWith(server, _) => sides(Some(server), None)
          case Pair.OursInChromium(server) => sides(Some(server), None)
      case Asked.Silent(client, _) => sides(None, Some(client))
      case Asked.Signal(SignalServer.Ours(server), _) => sides(Some(server), None)
      case Asked.Signal(SignalServer.AspNet(_), _) => false
    Option.when(native)(NativeRun(asked))
end NativeRun

/** A run of the Scala Native program that started no process, and why. Only `NativeNotRun.of` makes
  * one outside this package.
  */
enum NativeNotRun derives CanEqual:
  /** `kyo-net` has no Scala Native backend for the system of the runner. */
  case NoBackend private[compat] (run: NativeRun)

  /** macOS: the published `kyo-net` 1.0.0-RC7 holds stubs in the place of its `kqueue` bindings, so
    * no Scala Native program opens a connection there. A Kyo release has to end this case.
    */
  case BlockedByKyo private[compat] (run: NativeRun)

  /** The task read `expected`, and the runner read `found`. This one is a failure. */
  case OtherSystem private[compat] (run: NativeRun, expected: SuiteSystem, found: SuiteHost)

  /** The run that did not run. */
  def asked: Asked = this match
    case NoBackend(run) => run.asked
    case BlockedByKyo(run) => run.asked
    case OtherSystem(run, _, _) => run.asked

  /** The reason, for a line of the report. */
  def text: String = this match
    case NoBackend(_) => "Kyo has no network backend for Scala Native on this system"
    case BlockedByKyo(_) =>
      "Kyo opens no connection from Scala Native on macOS yet (getkyo/kyo#2283)"
    case OtherSystem(_, expected, found) =>
      s"the task read ${expected.title}, and the runner read ${found.title}"
end NativeNotRun

object NativeNotRun:
  /** Why the run `asked` starts no process on `host`, when it has a side of Scala Native and that
    * side does not run there. Pure.
    */
  def of(host: SuiteHost, rule: RequiredRuns, asked: Asked): Option[NativeNotRun] =
    NativeRun.of(asked).flatMap { run =>
      rule.otherThan(host) match
        case Some(system) => Some(OtherSystem(run, system, host))
        case None =>
          host match
            case SuiteHost.Known(SuiteSystem.Linux) => None
            case SuiteHost.Known(SuiteSystem.MacOs) => Some(BlockedByKyo(run))
            case SuiteHost.Known(SuiteSystem.Windows) | SuiteHost.Other => Some(NoBackend(run))
    }

/** A pair or a silent run that its system runs. Only `ClientPlan.of` makes one, and the suite takes
  * a plan for each run of this kind that it starts.
  */
final case class ClientPlan private (asked: Asked.Listed) derives CanEqual

object ClientPlan:
  /** The plan of the run `asked` on `host`, or why the run starts no process. Pure. */
  def of(
      host: SuiteHost,
      rule: RequiredRuns,
      asked: Asked.Listed
  ): Either[NativeNotRun, ClientPlan] =
    NativeNotRun.of(host, rule, asked).toLeft(ClientPlan(asked))

/** The result of one run of the suite. A run that started no process has no verdict, so no report
  * can count it as a pass.
  */
enum SuiteResult derives CanEqual:
  case Ran(asked: Asked, verdict: Verdict)
  case SignalNotRun(notRun: NotRun)
  case NativeDidNotRun(notRun: NativeNotRun)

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
      case Pair.Ours(_, _) | Pair.OursInChromium(_) => Vector.empty
      case Pair.OurServerWith(_, Partner.DotNetClient(version)) =>
        runtime(version, clientLines).toVector
      case Pair.OurServerWith(_, Partner.OfficialJs(version, _)) =>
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
      case Asked.Signal(server, _) =>
        // Each partner says what it is, as in a pair.
        val hub = server match
          case SignalServer.Ours(_) => Vector.empty
          case SignalServer.AspNet(version) => runtime(version, serverLines).toVector
        val client = clientPackage(HoldingClient, clientLines).toVector
        Verdict.of(asked.run, hub ++ client ++ scenarios(asked.checks, clientLines))

  /** The version of the official JavaScript client that holds the connection of a signal run. */
  val HoldingClient: DotNet = DotNet.V11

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
          case Asked.Signal(_, _) => "signal checks"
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

  /** The report lines for one result of the suite. A run that did not run says so. It is a failure
    * when the runner reads another system than the task.
    */
  def reportOf(result: SuiteResult): Vector[String] =
    result match
      case SuiteResult.Ran(asked, verdict) => report(asked, verdict)
      case SuiteResult.SignalNotRun(notRun) =>
        val name = notRun.asked.run.name
        notRun match
          case NotRun.UnknownSystem(_) | NotRun.NoTerminateOnWindows(_) =>
            Vector(s"not run $name: ${notRun.text}")
          case NotRun.OtherSystem(_, _, _) =>
            Vector(s"FAIL $name: the signal run did not run: ${notRun.text}")
      case SuiteResult.NativeDidNotRun(notRun) =>
        val name = notRun.asked.run.name
        notRun match
          case NativeNotRun.NoBackend(_) | NativeNotRun.BlockedByKyo(_) =>
            Vector(s"not run $name: ${notRun.text}")
          case NativeNotRun.OtherSystem(_, _, _) =>
            Vector(s"FAIL $name: the native run did not run: ${notRun.text}")

  /** How a run ended for the summary and the exit code, when it started no process. */
  private enum Missed derives CanEqual:
    /** The system has no way for the run. */
    case NotRun

    /** The runner refused the run, because it read another system than the task. */
    case Refused

  private def missedSignal(result: SuiteResult): Option[Missed] = result match
    case SuiteResult.SignalNotRun(notRun) =>
      notRun match
        case NotRun.OtherSystem(_, _, _) => Some(Missed.Refused)
        case NotRun.UnknownSystem(_) | NotRun.NoTerminateOnWindows(_) => Some(Missed.NotRun)
    case SuiteResult.NativeDidNotRun(_) | SuiteResult.Ran(_, _) => None

  private def missedNative(result: SuiteResult): Option[Missed] = result match
    case SuiteResult.NativeDidNotRun(notRun) =>
      notRun match
        case NativeNotRun.OtherSystem(_, _, _) => Some(Missed.Refused)
        case NativeNotRun.NoBackend(_) | NativeNotRun.BlockedByKyo(_) => Some(Missed.NotRun)
    case SuiteResult.SignalNotRun(_) | SuiteResult.Ran(_, _) => None

  /** The last line of a report with the pairs, the silent runs and the signal runs of `results`,
    * each kind counted by itself. A run that did not run is counted as that, and never as one that
    * passed. One that the runner refused, because it read another system than the task, is counted
    * as failed, so the line agrees with the exit code. The runs of the Scala Native program that
    * did not run are counted together, as native runs.
    */
  def summaryOf(results: Vector[SuiteResult]): String =
    val ran = results.collect { case SuiteResult.Ran(asked, verdict) => asked -> verdict }
    val only = limitOf(ran.map(_._1))
    val ofPairs = ran.collect { case (Asked.OfPair(_, _), verdict) => verdict }
    val ofSilent = ran.collect { case (Asked.Silent(_, _), verdict) => verdict }
    val ofSignal = ran.collect { case (Asked.Signal(_, _), verdict) => verdict }
    def missed(
        of: SuiteResult => Option[Missed],
        as: Missed,
        kind: String,
        ended: String
    ): Option[String] =
      val count = results.count(of(_).contains(as))
      val runs = if count == 1 then "run" else "runs"
      Option.when(count > 0)(s"$count $kind $runs $ended")
    def passed(verdicts: Vector[Verdict], noun: String): Option[String] =
      Option.when(verdicts.nonEmpty)(
        s"${verdicts.count(_.failures.isEmpty)} of ${verdicts.length} $noun passed"
      )
    val parts = Vector(
      Option.when(ofPairs.nonEmpty)(summary(ofPairs, only)),
      passed(ofSilent, "silent runs"),
      passed(ofSignal, "signal runs"),
      missed(missedSignal, Missed.Refused, "signal", "failed"),
      missed(missedSignal, Missed.NotRun, "signal", "not run"),
      missed(missedNative, Missed.Refused, "native", "failed"),
      missed(missedNative, Missed.NotRun, "native", "not run")
    ).flatten
    if parts.isEmpty then summary(ofPairs, only) else parts.mkString(", ")
  end summaryOf

  /** The exit code of the task for the verdicts of a run. */
  def exitCode(verdicts: Vector[Verdict]): Int =
    if verdicts.nonEmpty && verdicts.forall(_.failures.isEmpty) then 0 else 1

  /** The exit code of the task for the results of the suite: 0 only when at least one run ran and
    * none failed. A run that did not run because the runner reads another system than the task
    * fails the task.
    */
  def exitOf(results: Vector[SuiteResult]): Int =
    val verdicts = results.collect { case SuiteResult.Ran(_, verdict) => verdict }
    val refused = results.exists(result =>
      (missedSignal(result) ++ missedNative(result)).exists(_ == Missed.Refused)
    )
    if refused then 1 else exitCode(verdicts)
end Judge
