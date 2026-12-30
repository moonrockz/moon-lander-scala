package moonrockz.lander.signalr.compat

import kyo.{Hub as _, *}
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec

/** The hub that every pair of the compatibility suite runs: its contract, and its handlers for the
  * server of this port. The ASP.NET Core fixture has the same methods under the same names.
  */
object ScenarioHub:
  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The scenario hub is not valid: $result"))

  private def method(text: String): MethodName = must(MethodName.parse(text))

  /** Endpoint path of the hub. */
  val endpoint: EndpointPath = must(EndpointPath.parse("/scenarios"))

  /** `add(a, b)` gives the sum. */
  val add: HubMethod[(Int, Int), Int] =
    HubMethod.call(method("add"), Arguments.args2(Codec.int, Codec.int), Codec.int)

  /** Contract of the hub. */
  val contract: HubContract =
    must(HubContract.create(must(HubName.parse("scenarios"))).server(add))

  /** The hub with its handlers. */
  def hub: Hub =
    must(Hub.bind(contract).on(add)((_, numbers) => numbers._1 + numbers._2).flatMap(_.build))
end ScenarioHub
