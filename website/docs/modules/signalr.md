---
title: SignalR protocol
sidebar_label: signalr
---

import Module from '@site/src/components/Module';

Use this portable module to share a method definition between a hub and a client. It handles the JSON protocol without opening a connection.

<Module name="signalr" />

## Describe a two-argument method

```scala
import moonrockz.lander.signalr.*

val addition = MethodName.parse("add").map { name =>
  HubMethod.call(name, Arguments.args2(Codec.int, Codec.int), Codec.int)
}
```

Both ends now agree that the arguments are a pair of integers and the reply
is an integer. Register a server method with `HubContract.server`. Register
a callback in the other direction with `client`. Names are case-sensitive
and must be unique in their direction.

Continue with [binding a hub](hubs.md), [a typed client](signalr-client.md)
or [the full chat protocol](../journeys/signalr.md).
