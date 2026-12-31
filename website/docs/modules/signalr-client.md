---
title: SignalR client
sidebar_label: signalr-client
---

import Module from '@site/src/components/Module';

Choose a transport for the target and keep calls within the scope that owns the connection.

<Module name="signalr-client" />

## Invoke a typed method

```scala
import kyo.*
import moonrockz.lander.signalr.{HubMethod, HubUrl}
import moonrockz.lander.signalr.client.*

def sum(url: HubUrl, add: HubMethod[(Int, Int), Int])(using ClientTransport) =
  Scope.run {
    for
      connection <- HubConnection.connect(url)
      result <- connection.invoke(add, (1, 2))
    yield result
  }
```

Parse the endpoint with `HubUrl.parse` and share the [method definition](signalr.md)
with the server. The calculator handler returns 3. Handle `ClientError`
at the application boundary.

Supply `KyoNetTransport` on the JVM or `FetchTransport` on Scala.js.
On Native, implement `ClientTransport` and tie the socket release to its
acquiring scope. See [the network example](../journeys/signalr-network.md)
and [compatibility checks](../journeys/signalr-compatibility.md).
