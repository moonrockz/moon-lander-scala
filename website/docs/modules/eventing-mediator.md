---
title: Eventing with a mediator
sidebar_label: eventing-mediator
---

import Module from '@site/src/components/Module';

Send a command through a mediator, store the events of a decider, and notify subscribers after the commit. The
application supplies the event store.

<Module />

## Wrap a decider runner

```scala
import moonrockz.eventing.*
import moonrockz.lander.eventing.*

def orders(runner: DeciderRunner[Int, Int, Int, String]) =
  EventBridge.sender[Unit, Int, Int, Int, String](runner)
```

Here the command is a quantity, the state a total, the event a change in that total and the rejection a string. Send a
`StreamCommand` to select the stream. The default publisher is silent. Supply `EventPublisher.perEvent` to notify
subscribers after storage.

If publication fails, the events are stored. Check what was stored before you send the command again. See
[Place the order](../journeys/eventing.md#place-the-order) for the results.
