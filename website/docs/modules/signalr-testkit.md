---
title: SignalR test fixtures
sidebar_label: signalr-testkit
---

import Module from '@site/src/components/Module';

Use the fixture builders to construct valid protocol values in tests. A broken fixture fails at its construction site.

<Module name="signalr-testkit" />

## Pair a call with a completion

```scala
import moonrockz.lander.signalr.testkit.{Messages, Names}

val id = Names.invocation("42")
val request = Messages.invoke(id, Names.method("refresh"))
val completed = Messages.done(id)
```

The same invocation ID connects both messages. Substitute `Messages.failed`
for an error or `Messages.cancel` for cancellation. Use `FrameBatch.of`
when testing several messages arriving together.

For a malformed method name test, call the production parser directly so you
can inspect the failure. See [the protocol module](signalr.md)
and [SignalR contract suites](signalr-tck.md).
