---
title: Actor runtime contracts
sidebar_label: actors-tck
---

import Module from '@site/src/components/Module';

Use a runtime contract when implementing a mailbox, directory or scheduling adapter. Exercise each capability you expose.

<Module name="actors-tck" />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.actors.tck.*
import moonrockz.lander.actors.{ActorRuntime, Actors}

class MailboxTest extends ActorContract:
  def runtime: ActorRuntime = Actors
```

Replace `Actors` with your runtime. For scheduling and runtime events,
implement the `platform` fixture of `ActorPlatformContract`. Run
`DirectoryContract` for named lookup and `ReceiveContract` for receive
programs, including suspended and timed receives.

In this checkout, run `mise exec -- sbt "actorsTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See the [actors module guide](actors.md) for production use.
