---
title: Actors
sidebar_label: actors
---

import Module from '@site/src/components/Module';

Choose an actor when several producers share a state transition that must run one message at a time.

<Module name="actors" />

## Send an increment and read the result

```scala
import kyo.*
import moonrockz.lander.actors.*

enum Counter:
  case Add(n: Int)
  case Read(reply: Reply[Int])

def total: Int < (Async & Abort[ActorError]) =
  Scope.run {
    for
      actor <- Actors.start[Int, Counter](0) { (n, message) =>
        message match
          case Counter.Add(delta) => Next.Continue(n + delta)
          case Counter.Read(port) => port.send(n).andThen(Next.Continue(n))
      }
      _ <- actor.ref.send(Counter.Add(7))
      value <- actor.ref.ask(Counter.Read.apply)
    yield value
  }
```

The read follows the increment in the mailbox and returns 7. Share the ref
with producers. Keep the actor handle in the scope that owns shutdown.

Next try [named actors](../journeys/named-actors.md),
[worker pools](../journeys/available-workers.md) or [testing an actor runtime](actors-tck.md).
