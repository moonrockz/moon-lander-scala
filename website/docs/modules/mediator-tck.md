---
title: Mediator contracts
sidebar_label: mediator-tck
---

import Module from '@site/src/components/Module';

Check the behavior of requests and notifications independently from the handlers in an application.

<Module name="mediator-tck" />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.mediator.tck.*
import moonrockz.lander.mediator.Mediator

class RoutingTest extends MediatorContract:
  def mediator: Mediator = Mediator
```

Return your implementation from `mediator`. Add `CompositionContract` for
assembled handlers, `DispatchContract` for delivery semantics and
`SuspensionContract` for handlers that suspend. This last suite can expose
ordering problems hidden by an immediately returning handler.

In this checkout, run `mise exec -- sbt "mediatorTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See the [mediator module guide](mediator.md) for production use.
