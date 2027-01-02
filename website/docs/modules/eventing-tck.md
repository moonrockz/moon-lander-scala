---
title: Eventing contracts
sidebar_label: eventing-tck
---

import Module from '@site/src/components/Module';

The bridge tests need a fresh event store and checkpoint store. The reference implementation also needs `"io.github.moonrockz" %% "eventing-memory" % "0.7.0" % Test` on the JVM.

<Module />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.eventing.tck.*
import moonrockz.eventing.EventClock
import moonrockz.eventing.memory.*

class BridgeTest extends EventingContract:
  def newStore = InMemoryEventStore.init(EventClock.fromKyoClock)
  def newCheckpoints = InMemoryCheckpointStore.init
```

Replace the constructors with isolated stores for your adapter. Reusing
a checkpoint from another test can skip the events the projection needs
to observe. The suite exercises mediator dispatch, projections, streams
and hosting against these fixtures.

In this checkout, run `mise exec -- sbt "eventingTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See [eventing-mediator](eventing-mediator.md) and [eventing-actors](eventing-actors.md) for production use.
