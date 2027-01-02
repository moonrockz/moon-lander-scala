---
title: SignalR server
sidebar_label: signalr-server
---

import Module from '@site/src/components/Module';

Use a portable `HubEndpoint` when an existing server owns the connection. On the JVM, `HubServer` can also own the listening socket. For Scala Native on Linux, [signalr-server-net](signalr-server-net.md) has the same `HubServer`.

<Module />

## Choose a route and a local address

```scala
import moonrockz.lander.signalr.EndpointPath
import moonrockz.lander.signalr.server.*

val options = EndpointPath.parse("/chat").map(path => ServerOptions(path))
val local = BindAddress.of("127.0.0.1", 0)
```

After handling both parse results, call `HubServer.bind(address, hub, options)`
inside a Kyo scope. Port zero asks the OS to choose a free port. Use the
returned server’s `address` when constructing a [client URL](signalr-client.md).
Closing the scope releases the listener.

On Scala.js, and on Scala Native for macOS and Windows, adapt incoming requests to `HubEndpoint.handle`
and handle the response or upgrade in your transport. See [HTTP and WebSocket
routing](../journeys/signalr-network.md) for negotiation and fallback paths.
