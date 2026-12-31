---
title: Request dispatch
sidebar_label: mediator
---

import Module from '@site/src/components/Module';

Use a sender when a caller expects one reply. Use a topic when several subscribers should see the same notification.

<Module name="mediator" />

## Keep request data separate from context

```scala
import kyo.*
import moonrockz.lander.mediator.*

final case class Greet(name: String)

val greeting = Mediator.sender[String, Greet, String, Nothing] {
  (prefix, request) => s"$prefix ${request.name}"
}

def dispatch = greeting.send("Hello", Greet("Grace"))
```

The four types specify context, request, reply and application error.
The handler returns `Hello Grace`. `Nothing` excludes application errors,
while dispatch itself can still fail. Add middleware with `.use` before
sending to apply logging, timeouts or authorization consistently.

Follow [dispatch and publishing](../journeys/mediator.md),
[composition](../journeys/mediator-composition.md) or the [mediator contracts](mediator-tck.md).
