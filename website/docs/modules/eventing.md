---
title: Eventing integration
sidebar_label: eventing
---

import Module from '@site/src/components/Module';

Use this bridge to dispatch a command through a mediator and store the events produced by a decider. The application supplies the event store.

<Module name="eventing" />

## Wrap a decider runner

```scala
import moonrockz.eventing.*
import moonrockz.lander.eventing.*

def orders(runner: DeciderRunner[Int, Int, Int, String]) =
  EventBridge.sender[Unit, Int, Int, Int, String](runner)
```

Here the command is a quantity, the state a total, the event a change in that
total and the rejection a string. Send a `StreamCommand` to select the stream.
The default publisher is silent. Supply `EventPublisher.perEvent` to notify
subscribers after storage.

If publication fails, check what was stored before retrying the command.
A projection can resume from its checkpoint. See [the order and shipping
example](../journeys/eventing.md) and [eventing contracts](eventing-tck.md).
