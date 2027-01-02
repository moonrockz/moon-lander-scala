package moonrockz.lander.signalr.compat

/** A major version of .NET, and of the official JavaScript client that ships with it. */
enum DotNet(val major: Int) derives CanEqual:
  case V10 extends DotNet(10)
  case V11 extends DotNet(11)

/** A JavaScript runtime outside a browser. */
enum JsHost(val command: String) derives CanEqual:
  case Node extends JsHost("node")
  case Bun extends JsHost("bun")

/** A client of this port. */
enum OurClient derives CanEqual:
  case Jvm

  /** The linked program of Scala Native. It runs on Linux only. */
  case Native
  case Js(host: JsHost)

  /** The name in the name of a run. */
  def name: String = this match
    case Jvm => "jvm"
    case Native => "native"
    case Js(host) => host.command

object OurClient:
  /** Every client of this port that is a process: four. */
  val all: Vector[OurClient] = Vector(Jvm, Native) ++ JsHost.values.toVector.map(Js(_))

/** The server of this port in a run: the hub program of one target. `prefix` starts the name of a
  * run whose server is not the one of the JVM.
  */
enum OurServer(val prefix: String) derives CanEqual:
  case Jvm extends OurServer("")

  /** The linked program of Scala Native. It runs on Linux only. */
  case Native extends OurServer("native-hub-")

/** A client of Microsoft. */
enum Partner derives CanEqual:
  case DotNetClient(version: DotNet)
  case OfficialJs(version: DotNet, host: JsHost)

/** One server and one client that run the scenario list together. Each pair has a side of this
  * port, because a pair of two partners has no case.
  */
enum Pair derives CanEqual:
  /** Our server and our client. */
  case Ours(server: OurServer, client: OurClient)

  /** Our server and a client of Microsoft. */
  case OurServerWith(server: OurServer, partner: Partner)

  /** An ASP.NET Core hub and our client. */
  case OurClientWith(client: OurClient, hub: DotNet)

  /** Our server and our Scala.js client in a page of Chromium. A case of its own, because a page
    * runs against our server only: the hub program gives it its origin.
    */
  case OursInChromium(server: OurServer)

  /** The name that the report and `--pair` use. */
  def name: String = this match
    case Ours(server, client) => s"${server.prefix}ours-${client.name}"
    case OurServerWith(server, Partner.DotNetClient(version)) =>
      s"${server.prefix}dotnet${version.major}-client"
    case OurServerWith(server, Partner.OfficialJs(version, host)) =>
      s"${server.prefix}official${version.major}-${host.command}"
    case OurClientWith(client, hub) => s"aspnet${hub.major}-${client.name}"
    case OursInChromium(server) => s"${server.prefix}ours-chromium"

  /** The server of the pair, when it is ours. */
  def ourServer: Option[OurServer] = this match
    case OurClientWith(_, _) => None
    case Ours(server, _) => Some(server)
    case OurServerWith(server, _) => Some(server)
    case OursInChromium(server) => Some(server)

  /** The .NET version of the partner. A pair of two sides of ours has none. */
  def partnerVersion: Option[DotNet] = this match
    case Ours(_, _) | OursInChromium(_) => None
    case OurServerWith(_, Partner.DotNetClient(version)) => Some(version)
    case OurServerWith(_, Partner.OfficialJs(version, _)) => Some(version)
    case OurClientWith(_, hub) => Some(hub)

  /** True when the client is the official JavaScript client. */
  def officialJsClient: Boolean = this match
    case OurServerWith(_, Partner.OfficialJs(_, _)) => true
    case OurServerWith(_, Partner.DotNetClient(_)) | Ours(_, _) | OurClientWith(_, _) |
        OursInChromium(_) =>
      false

  /** True when the client can reach the hub with the short client timeout. That hub listens on a
    * port of its own, so it has another origin than a page, and the server sends no CORS header.
    */
  def reachesShortHub: Boolean = this match
    case OursInChromium(_) => false
    case Ours(_, _) | OurServerWith(_, _) | OurClientWith(_, _) => true
end Pair

object Pair:
  private val partners: Vector[Partner] =
    DotNet.values.toVector.map(Partner.DotNetClient(_)) ++
      (for
        version <- DotNet.values.toVector
        host <- JsHost.values.toVector
      yield Partner.OfficialJs(version, host))

  /** The pairs of one server of this port: eleven. */
  private def withServer(server: OurServer): Vector[Pair] =
    (OurClient.all.map(Ours(server, _)) :+ OursInChromium(server)) ++
      partners.map(OurServerWith(server, _))

  /** Every pair of the matrix: thirty. */
  val all: Vector[Pair] =
    OurServer.values.toVector.flatMap(withServer) ++
      (for
        hub <- DotNet.values.toVector
        client <- OurClient.all
      yield OurClientWith(client, hub))

  /** The pair with this name. */
  def named(name: String): Option[Pair] = all.find(_.name == name)
end Pair

/** What a scenario needs of a pair. */
enum Needs derives CanEqual:
  /** Every pair runs it. */
  case Baseline

  /** No side is .NET 10, and the client is not the official JavaScript client, which has no call
    * for it.
    */
  case RegularCancel

  /** The server is ours. */
  case OurServer

  /** The client reaches the hub with the short client timeout. */
  case ShortHub

/** The name of a scenario in a report. Only the scenario list makes one. */
opaque type ScenarioId = String

object ScenarioId:
  private[compat] def of(text: String): ScenarioId = text
  extension (id: ScenarioId) def text: String = id
  given CanEqual[ScenarioId, ScenarioId] = CanEqual.derived

/** What a client program is asked to do, and reports with one line: a scenario of the list, a check
  * of the silent leg, or a check of the signal leg.
  */
sealed trait RunCheck:
  /** The name that a client program gets and reports. */
  def id: ScenarioId

object RunCheck:
  given CanEqual[RunCheck, RunCheck] = CanEqual.derived

  /** The check with this name in a report. */
  def named(text: String): Option[RunCheck] =
    Scenario.named(text).orElse(SilentCheck.named(text)).orElse(SignalCheck.named(text))

/** One scenario of the list, described one time. The order is the order of a run. */
enum Scenario(name: String, val needs: Needs) extends RunCheck derives CanEqual:
  case Invoke extends Scenario("invoke", Needs.Baseline)
  case Send extends Scenario("send", Needs.Baseline)
  case ServerStream extends Scenario("server-stream", Needs.Baseline)
  case UploadStream extends Scenario("upload-stream", Needs.Baseline)
  case StreamCancel extends Scenario("stream-cancel", Needs.Baseline)
  case RegularCancel extends Scenario("regular-cancel", Needs.RegularCancel)
  case Others extends Scenario("others", Needs.Baseline)
  case Group extends Scenario("group", Needs.Baseline)
  case OthersInGroup extends Scenario("others-in-group", Needs.Baseline)
  case User extends Scenario("user", Needs.Baseline)
  case ClientResult extends Scenario("client-result", Needs.Baseline)
  case PayloadRoundTrip extends Scenario("payload-round-trip", Needs.Baseline)
  case PayloadFromServer extends Scenario("payload-from-server", Needs.Baseline)
  case InvalidArguments extends Scenario("invalid-arguments", Needs.Baseline)
  case UnknownMethod extends Scenario("unknown-method", Needs.Baseline)
  case Fragments extends Scenario("fragments", Needs.Baseline)
  case KeepAliveTimeout extends Scenario("keep-alive-timeout", Needs.ShortHub)
  case CloseReconnect extends Scenario("close-reconnect", Needs.ShortHub)

  /** The last one, because it ends the server. */
  case ServerStop extends Scenario("server-stop", Needs.OurServer)

  /** The name that a client program gets and reports. */
  val id: ScenarioId = ScenarioId.of(name)
end Scenario

object Scenario:
  /** The scenario with this name in a report. */
  def named(text: String): Option[Scenario] = Scenario.values.find(_.id.text == text)

/** One check of the silent leg: what a client of this port does toward a server that stays silent.
  * The order is the order of a run.
  */
enum SilentCheck(name: String) extends RunCheck derives CanEqual:
  /** The server sends nothing after the WebSocket opened: the start fails at the handshake timeout.
    */
  case MuteStart extends SilentCheck("silent-mute-start")

  /** The server sends nothing after its handshake response: the connection ends at the server
    * timeout.
    */
  case QuietTimeout extends SilentCheck("silent-quiet-timeout")

  /** An invocation that gets no answer ends when the program cancels it, and the connection stops.
    */
  case QuietCancel extends SilentCheck("silent-quiet-cancel")

  val id: ScenarioId = ScenarioId.of(name)
end SilentCheck

object SilentCheck:
  /** The check with this name in a report. */
  def named(text: String): Option[SilentCheck] = SilentCheck.values.find(_.id.text == text)

/** A signal that asks a server program to stop. `flag` is its name for the `kill` program, and in
  * the name of a run on each system.
  */
enum StopSignal(val flag: String) derives CanEqual:
  case Interrupt extends StopSignal("INT")
  case Terminate extends StopSignal("TERM")

/** The console event of Windows that stands for a stop signal. `word` names it for the console
  * program. Ctrl+C is the one that ASP.NET Core and a JVM both take as an interrupt.
  */
enum ConsoleEvent(val word: String) derives CanEqual:
  case CtrlC extends ConsoleEvent("ctrl-c")

/** How a system sends a stop signal to the server of a signal run. */
enum SignalWay derives CanEqual:
  /** The program `kill`, to a server that started with the signal at its default action. */
  case Kill(signal: StopSignal)

  /** The console program, to a server in a console of its own. */
  case Console(event: ConsoleEvent)

/** The server of a signal run. */
enum SignalServer derives CanEqual:
  /** The hub of this port, as a service of a host that owns the signals of its process. */
  case Ours(server: OurServer)

  /** An ASP.NET Core hub. It is the reference: this port does what it does. */
  case AspNet(version: DotNet)

/** One check of the signal leg: what the official JavaScript client reports while a signal stops
  * its server. The order is the order of a run.
  */
enum SignalCheck(name: String) extends RunCheck derives CanEqual:
  /** An invocation completed, so the server has the connection when the signal comes. */
  case Connected extends SignalCheck("signal-connected")

  /** The client starts to reconnect, and a Close message arrived on its socket before: the server
    * sent a Close message that allows a reconnect.
    */
  case ReconnectAfterClose extends SignalCheck("signal-reconnect-after-close")

  /** The client starts to reconnect, and no Close message arrived on its socket: the server ended
    * the connection with no Close message.
    */
  case ReconnectAfterLoss extends SignalCheck("signal-reconnect-after-loss")

  val id: ScenarioId = ScenarioId.of(name)
end SignalCheck

object SignalCheck:
  /** The check with this name in a report. */
  def named(text: String): Option[SignalCheck] = SignalCheck.values.find(_.id.text == text)

  /** How the client of `server` learns of the stop. Our hub sends each client a Close message; an
    * ASP.NET Core hub ends the connection without one.
    */
  def reconnect(server: SignalServer): SignalCheck = server match
    case SignalServer.Ours(_) => ReconnectAfterClose
    case SignalServer.AspNet(_) => ReconnectAfterLoss

  /** What a signal run with `server` asks of its client. */
  def expected(server: SignalServer): Vector[SignalCheck] = Vector(Connected, reconnect(server))

/** Why a pair does not run a scenario. */
enum SkipReason(val text: String) derives CanEqual:
  case NeedsDotNet11 extends SkipReason(".NET 10 has no cancel of a regular invocation")
  case OfficialJsHasNoRegularCancel
      extends SkipReason("the official JavaScript client has no cancel of a regular invocation")
  case AspNetCoreSendsNoCloseOnStop
      extends SkipReason("an ASP.NET Core hub sends no Close message when it stops")
  case OtherOrigin
      extends SkipReason("the hub with the short client timeout has another origin than the page")

/** Whether a pair runs a scenario. */
enum Support derives CanEqual:
  case Runs
  case Skipped(reason: SkipReason)

object Support:
  /** Decide whether `pair` runs `scenario`. */
  def of(pair: Pair, scenario: Scenario): Support =
    scenario.needs match
      case Needs.Baseline => Runs
      case Needs.OurServer =>
        if pair.ourServer.nonEmpty then Runs else Skipped(SkipReason.AspNetCoreSendsNoCloseOnStop)
      case Needs.ShortHub =>
        if pair.reachesShortHub then Runs else Skipped(SkipReason.OtherOrigin)
      case Needs.RegularCancel =>
        // The official JavaScript client has no call for it in any version, so that reason
        // comes first.
        if pair.officialJsClient then Skipped(SkipReason.OfficialJsHasNoRegularCancel)
        else if pair.partnerVersion.contains(DotNet.V10) then Skipped(SkipReason.NeedsDotNet11)
        else Runs

  /** The scenarios that `pair` runs, in the order of the list. */
  def expected(pair: Pair): Vector[Scenario] =
    Scenario.values.toVector.filter(scenario => of(pair, scenario) == Runs)

  /** The scenarios that `pair` does not run, each with its reason. */
  def skipped(pair: Pair): Vector[(Scenario, SkipReason)] =
    Scenario.values.toVector.flatMap { scenario =>
      of(pair, scenario) match
        case Skipped(reason) => Some(scenario -> reason)
        case Runs => None
    }
end Support

/** One run of the suite: two processes, and what the client is asked for. */
enum Run derives CanEqual:
  /** A pair of the matrix, which runs the scenario list. */
  case OfPair(pair: Pair)

  /** The silent server and a client of this port that is a process. It runs the silent checks. */
  case Silent(client: OurClient)

  /** A server that gets `signal` while the official JavaScript client holds a connection to it. */
  case Signal(server: SignalServer, signal: StopSignal)

  /** The name that the report and `--pair` use. */
  def name: String = this match
    case OfPair(pair) => pair.name
    case Silent(client) => s"silent-${client.name}"
    case Signal(server, signal) =>
      val of = server match
        case SignalServer.Ours(OurServer.Jvm) => "ours"
        case SignalServer.Ours(OurServer.Native) => "native-hub"
        case SignalServer.AspNet(version) => s"aspnet${version.major}"
      s"signal-${signal.flag.toLowerCase}-$of"

  /** What the client of the run is asked for when the program names nothing. */
  def expected: Vector[RunCheck] = this match
    case OfPair(pair) => Support.expected(pair)
    case Silent(_) => SilentCheck.values.toVector
    case Signal(server, _) => SignalCheck.expected(server)

  /** The scenarios that the run does not run, each with its reason. Only a pair skips one. */
  def skipped: Vector[(Scenario, SkipReason)] = this match
    case OfPair(pair) => Support.skipped(pair)
    case Silent(_) | Signal(_, _) => Vector.empty
end Run

object Run:
  /** The runs of the pairs: thirty. */
  val pairs: Vector[Run] = Pair.all.map(OfPair(_))

  /** The silent runs, one for each client of this port that is a process: four. */
  val silent: Vector[Run] = OurClient.all.map(Silent(_))

  /** The signal runs, two for each server: eight. */
  val signals: Vector[Run] =
    for
      server <- OurServer.values.toVector.map(SignalServer.Ours(_)) ++
        DotNet.values.toVector.map(SignalServer.AspNet(_))
      signal <- StopSignal.values.toVector
    yield Signal(server, signal)

  /** Every run: the pairs, the silent runs, and then the signal runs. */
  val all: Vector[Run] = pairs ++ silent ++ signals

  /** The run with this name. */
  def named(name: String): Option[Run] = all.find(_.name == name)
end Run

/** What one run asks of its client. The checks go with the kind of the run, so a pair is asked for
  * scenarios of the list only, and a silent run for silent checks only. The checks of a signal run
  * follow from its server, so it holds no list.
  */
enum Asked derives CanEqual:
  case OfPair(pair: Pair, scenarios: Vector[Scenario])
  case Silent(client: OurClient, silent: Vector[SilentCheck])
  case Signal(server: SignalServer, signal: StopSignal)

  /** The run that asks. */
  def run: Run = this match
    case OfPair(pair, _) => Run.OfPair(pair)
    case Silent(client, _) => Run.Silent(client)
    case Signal(server, signal) => Run.Signal(server, signal)

  /** What the client is asked for, as the lines of a report name it. */
  def checks: Vector[RunCheck] = this match
    case OfPair(_, scenarios) => scenarios
    case Silent(_, silent) => silent
    case Signal(server, _) => SignalCheck.expected(server)
end Asked

object Asked:
  /** A run that gives its client a list of checks and sends no signal: a pair or a silent run. */
  type Listed = OfPair | Silent

  /** Everything that `run` runs. `only` limits a pair to some scenarios, and no other run. */
  def of(run: Run, only: Option[Vector[Scenario]] = None): Asked = run match
    case Run.OfPair(pair) =>
      val expected = Support.expected(pair)
      OfPair(pair, only.fold(expected)(some => expected.filter(some.contains)))
    case Run.Silent(client) => Silent(client, SilentCheck.values.toVector)
    case Run.Signal(server, signal) => Signal(server, signal)
