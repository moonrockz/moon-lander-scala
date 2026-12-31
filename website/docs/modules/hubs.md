---
title: Hub handlers
sidebar_label: hubs
---

import Module from '@site/src/components/Module';

Use a hub to connect a SignalR contract to application code. Build the bindings before accepting sessions.

<Module name="hubs" />

## Attach a handler

```scala
import moonrockz.lander.hubs.Hub
import moonrockz.lander.signalr.{HubContract, HubMethod}

def calculator(contract: HubContract, add: HubMethod[(Int, Int), Int]) =
  Hub.bind(contract).on(add) { (_, args) =>
    args._1 + args._2
  }.flatMap(_.build)
```

Pass a contract that already declares [the add method](signalr.md).
Handle binding errors at startup. For a chat method, use the handler’s first
argument, `HubContext`, to access the current session and route calls.
Use `onConnected` and `onDisconnected` for session lifecycle work.

Follow [the chat hub](../journeys/signalr.md) or [expose a listener](signalr-server.md).
