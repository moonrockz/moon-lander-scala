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
  case Js(host: JsHost)

/** A client of Microsoft. */
enum Partner derives CanEqual:
  case DotNetClient(version: DotNet)
  case OfficialJs(version: DotNet, host: JsHost)

/** One server and one client that run the scenario list together. Each pair has a side of this
  * port, because a pair of two partners has no case.
  */
enum Pair derives CanEqual:
  /** Our server and our client. */
  case Ours(client: OurClient)

  /** Our server and a client of Microsoft. */
  case OurServerWith(partner: Partner)

  /** An ASP.NET Core hub and our client. */
  case OurClientWith(client: OurClient, hub: DotNet)

  /** The name that the report and `--pair` use. */
  def name: String = this match
    case Ours(client) => s"ours-${Pair.clientName(client)}"
    case OurServerWith(Partner.DotNetClient(version)) => s"dotnet${version.major}-client"
    case OurServerWith(Partner.OfficialJs(version, host)) =>
      s"official${version.major}-${host.command}"
    case OurClientWith(client, hub) => s"aspnet${hub.major}-${Pair.clientName(client)}"

  /** True when the server of the pair is ours. */
  def ourServer: Boolean = this match
    case _: OurClientWith => false
    case _ => true

  /** The .NET version of the partner. A pair of two sides of ours has none. */
  def partnerVersion: Option[DotNet] = this match
    case Ours(_) => None
    case OurServerWith(Partner.DotNetClient(version)) => Some(version)
    case OurServerWith(Partner.OfficialJs(version, _)) => Some(version)
    case OurClientWith(_, hub) => Some(hub)

  /** True when the client is the official JavaScript client. */
  def officialJsClient: Boolean = this match
    case OurServerWith(_: Partner.OfficialJs) => true
    case _ => false

  /** True when a client of this port on Scala.js takes part. */
  def scalaJsClient: Boolean = this match
    case Ours(_: OurClient.Js) | OurClientWith(_: OurClient.Js, _) => true
    case _ => false
end Pair

object Pair:
  private def clientName(client: OurClient): String = client match
    case OurClient.Jvm => "jvm"
    case OurClient.Js(host) => host.command

  private val ourClients: Vector[OurClient] =
    OurClient.Jvm +: JsHost.values.toVector.map(OurClient.Js(_))

  private val partners: Vector[Partner] =
    DotNet.values.toVector.map(Partner.DotNetClient(_)) ++
      (for
        version <- DotNet.values.toVector
        host <- JsHost.values.toVector
      yield Partner.OfficialJs(version, host))

  /** Every pair of the matrix: fifteen. */
  val all: Vector[Pair] =
    ourClients.map(Ours(_)) ++ partners.map(OurServerWith(_)) ++
      (for
        hub <- DotNet.values.toVector
        client <- ourClients
      yield OurClientWith(client, hub))

  /** The pairs that this stage can run: those with no Scala.js client of this port, which has no
    * network transport yet. Nine.
    */
  val runnable: Vector[Pair] = all.filterNot(_.scalaJsClient)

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

/** The name of a scenario in a report. Only the scenario list makes one. */
opaque type ScenarioId = String

object ScenarioId:
  private[compat] def of(text: String): ScenarioId = text
  extension (id: ScenarioId) def text: String = id
  given CanEqual[ScenarioId, ScenarioId] = CanEqual.derived

/** One scenario of the list, described one time. The order is the order of a run. */
enum Scenario(name: String, val needs: Needs) derives CanEqual:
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
  case KeepAliveTimeout extends Scenario("keep-alive-timeout", Needs.Baseline)
  case CloseReconnect extends Scenario("close-reconnect", Needs.Baseline)

  /** The last one, because it ends the server. */
  case ServerStop extends Scenario("server-stop", Needs.OurServer)

  /** The name that a client program gets and reports. */
  val id: ScenarioId = ScenarioId.of(name)
end Scenario

object Scenario:
  /** The scenario with this name in a report. */
  def named(text: String): Option[Scenario] = Scenario.values.find(_.id.text == text)

/** Why a pair does not run a scenario. */
enum SkipReason(val text: String) derives CanEqual:
  case NeedsDotNet11 extends SkipReason(".NET 10 has no cancel of a regular invocation")
  case OfficialJsHasNoRegularCancel
      extends SkipReason("the official JavaScript client has no cancel of a regular invocation")
  case AspNetCoreSendsNoCloseOnStop
      extends SkipReason("an ASP.NET Core hub sends no Close message when it stops")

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
        if pair.ourServer then Runs else Skipped(SkipReason.AspNetCoreSendsNoCloseOnStop)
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
