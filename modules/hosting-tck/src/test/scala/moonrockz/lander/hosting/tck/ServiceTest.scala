package moonrockz.lander.hosting.tck

import kyo.{<, Async}
import moonrockz.lander.config.{KeyPath, Origin}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*

class ServiceTest extends ServiceContract:
  def runner[S](plan: ServicePlan[S]): HostedRunner[S] = plan

class ServiceParityTest extends ServiceParityContract:
  def runner[S](plan: ServicePlan[S]): HostedRunner[S] = plan

/** The same answers for a run that an owner encloses. */
class EnclosedServiceParityTest extends ServiceParityContract:
  def runner[S](plan: ServicePlan[S]): HostedRunner[S] = new HostedRunner[S]:
    def run(
        app: AppName,
        state: S,
        origins: Map[KeyPath, Origin],
        timeout: TimeLimit,
        signals: Signals
    )(observe: HostEvent => Unit < Async)(command: RunContext[S] => Work): Outcome < Async =
      plan
        .enclosing(origins, timeout)
        .run(app, state, SignalSource.Installed(signals))(observe)(command)
        .map(_.outcome)
