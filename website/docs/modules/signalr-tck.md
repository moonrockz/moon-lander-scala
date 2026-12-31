---
title: SignalR contracts
sidebar_label: signalr-tck
---

import Module from '@site/src/components/Module';

Select the suite for the protocol, session or transport boundary you own. Start with the portable protocol driver.

<Module name="signalr-tck" />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.signalr.tck.*
class ProtocolTest extends SignalRProtocolContract:
  override val driver: SignalRProtocolDriver = new SignalRProtocolDriver {}
```

The default driver uses the built-in protocol. Adapt its state and pair
creation methods to exercise another implementation. Use `SignalRHubContract`
for sessions and `SignalRNetworkContract` for a network fixture.
The [peer compatibility run](../journeys/signalr-compatibility.md) separately
checks interaction with external clients and servers.

In this checkout, run `mise exec -- sbt "signalrTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See the [signalr module guide](signalr.md) for production use.
