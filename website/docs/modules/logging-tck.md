---
title: Logging contracts
sidebar_label: logging-tck
---

import Module from '@site/src/components/Module';

Start with deterministic console formatting. Exercise delivery and file I/O separately so a formatting failure can be reproduced without a disk.

<Module />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.logging.tck.*
import moonrockz.lander.logging.{ConsolePayload, LogRecord}

class RenderingTest extends ConsoleContract:
  def render(record: LogRecord, includeContext: Boolean) =
    ConsolePayload.render(record, includeContext)
```

Delegate to your renderer and forward the context flag in both modes.
Use `DeliveryContract.adapt` to wrap the probe destination. For a file
backend supply the path and file operations required by `RealFiles` and
run `FileIoContract` and `FileDeliveryContract` on each supported system.
For a console adapter supply the captured streams of `RealConsole` and run
`ConsoleIoContract`.

In this checkout, run `mise exec -- sbt "loggingTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See the [logging module guide](logging.md) for production use.
