package moonrockz.lander.signalr.compat

import kyo.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.client.*

/** Where a client program finds its hubs, and what tells its run apart from another one. */
final case class Target(hub: HubUrl, shortHub: HubUrl, peer: PeerProfile, runKey: RunKey)

/** A text that is new for each run of a pair, so users, groups and notes of two runs on one server
  * never meet. It holds letters, digits and `-` only.
  */
final case class RunKey private (text: String) derives CanEqual

object RunKey:
  def parse(text: String): Option[RunKey] =
    val allowed = text.nonEmpty && text.length <= 40 &&
      text.forall(c => (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')
    if allowed then Some(RunKey(text)) else None

/** The scenarios as the client of this port runs them. One source for the JVM and for Scala.js. */
object Driver:
  /** Most time for one scenario, on the clock of the machine. */
  val ScenarioLimit: Duration = 15.seconds

  /** A check that did not hold. */
  final private case class Unmet(detail: String)

  private type Check = Unit < (Scope & Async & Abort[ClientError] & Abort[Unmet])

  private def expect(holds: Boolean, detail: => String): Unit < Abort[Unmet] =
    if holds then () else Abort.fail(Unmet(detail))

  private def connect(target: Target)(using
      ClientTransport
  ): HubConnection < (Scope & Async & Abort[ClientError]) =
    HubConnection.connect(target.hub, options = ClientOptions(server = target.peer))

  private def check(scenario: Scenario, target: Target)(using ClientTransport): Check =
    scenario match
      case Scenario.Invoke =>
        connect(target).map { connection =>
          connection
            .invoke(ScenarioHub.add, (2, 3))
            .map(sum => expect(sum == 5, s"add(2, 3) gave $sum"))
        }

  /** Run one scenario and give its result line. Each failure becomes a line: a failed check, a
    * client error, a defect, and a scenario that passes its time limit.
    */
  def run(scenario: Scenario, target: Target)(using ClientTransport): ReportLine < Async =
    val work = Abort.run[Unmet](Abort.run[ClientError](Scope.run(check(scenario, target))))
    Abort.run[Timeout](Async.timeout(ScenarioLimit)(work)).map {
      case Result.Success(Result.Success(Result.Success(_))) => ReportLine.Passed(scenario)
      case Result.Success(Result.Success(Result.Failure(error))) =>
        ReportLine.Failed(scenario, error.message)
      case Result.Success(Result.Failure(unmet)) => ReportLine.Failed(scenario, unmet.detail)
      case Result.Success(Result.Success(Result.Panic(error))) =>
        ReportLine.Failed(scenario, s"defect ${error.getClass.getName}")
      case Result.Success(Result.Panic(error)) =>
        ReportLine.Failed(scenario, s"defect ${error.getClass.getName}")
      case Result.Failure(_) =>
        ReportLine.Failed(scenario, s"no result within ${ScenarioLimit.toSeconds} seconds")
      case Result.Panic(error) => ReportLine.Failed(scenario, s"defect ${error.getClass.getName}")
    }
  end run

  /** Run the scenarios one after another, and give each line to `report` as it comes. */
  def runAll(scenarios: Vector[Scenario], target: Target)(
      report: ReportLine => Unit < Sync
  )(using ClientTransport): Vector[ReportLine] < Async =
    Kyo
      .foreach(scenarios)(scenario => run(scenario, target).map(line => report(line).andThen(line)))
      .map(_.toVector)
end Driver
