---
title: Eventing base
sidebar_label: eventing
---

import Module from '@site/src/components/Module';

Classify the errors of an event store, plan retries and report what happened. This module has the parts that the
mediator and the actor modules share. It needs no mediator, no actors and no host.

<Module />

## Decide what to do with a store error

```scala
import moonrockz.eventing.EventStoreError
import moonrockz.lander.eventing.*

def retry(error: EventStoreError): Boolean =
  StoreErrorKind.classify(error).disposition match
    case FailureDisposition.TransientConflict => true
    case FailureDisposition.Duplicate | FailureDisposition.Permanent => false
```

`EventLog.describe(error)` gives a message without the free text of the store, so it is safe in a log.

## Choose the next module

| You want to | Add |
| --- | --- |
| Send commands through a mediator and notify after a commit | [eventing-mediator](eventing-mediator.md) |
| Own a stream in an actor or run projections in a host | [eventing-actors](eventing-actors.md) |
| Check your own event store | [eventing-tck](eventing-tck.md) |

All of them use the package `moonrockz.lander.eventing`. See [the order and shipping example](../journeys/eventing.md).
