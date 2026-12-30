package moonrockz.lander.signalr.testkit

import kyo.*
import moonrockz.lander.signalr.*
import moonrockz.lander.testkit.must

/** Hub contracts of the tests. */
object Contracts:
  /** The contract `name` with `methods`, in their order. Two methods of one name throw. */
  def serving(name: HubName, methods: HubMethod[?, ?]*)(using Frame): HubContract =
    methods.foldLeft(HubContract.create(name))((contract, method) => must(contract.server(method)))
