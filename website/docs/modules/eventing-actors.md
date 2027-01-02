---
title: Eventing with actors and a host
sidebar_label: eventing-actors
---

import Module from '@site/src/components/Module';

Give a stream one owner that keeps its state in memory, and run projections as services of a host. The application
supplies the event store and the checkpoint store.

<Module />

## Own a stream

```scala
import moonrockz.eventing.*
import moonrockz.lander.eventing.*

def order(
    id: StreamId, store: EventStore,
    decider: Decider[Int, Int, Int, String], ids: IdGenerator
)(using EventCodec[Int]) =
  DeciderActor.spawn(id, store, decider, ids)
```

The actor reads the stream one time, and then handles one command at a time. Its scope owns it. For long streams,
[start from a snapshot](../journeys/eventing.md#start-from-a-snapshot).

## Run a projection in a host

`EventServices.projection` and `EventServices.reactor` make a service for a `ServicePlan`. The host drains the batch and
saves its checkpoint when it stops. See [Run fulfillment with the host](../journeys/eventing.md#run-fulfillment-with-the-host).
