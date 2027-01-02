---
title: Log outputs
sidebar_label: logging-sinks
---

import Module from '@site/src/components/Module';

Write events to a console and to rolling files on the JVM, on Node.js and on Scala Native. A program needs no host and no
configuration for it.

<Module />

## Log to standard error

```scala
import kyo.{Async, Scope, <}
import moonrockz.lander.logging.*

def report: Delivery < (Async & Scope) =
  // On Node.js: NodeConsole.consoleIo. On Scala Native: NativeConsole.consoleIo.
  val console = ConsoleOutput.destination(ConsoleSettings(), JvmConsole.consoleIo)
  for
    session <- Session.open(Vector(console))
    _ <- session.logger.info("Loaded {Count} files", Arg(3))
    delivery <- session.close
  yield delivery
```

`close` waits until each destination wrote its events, and gives a report with the events that were written and lost.

## Choose the adapter of the target

| Target | Console | Files | Log directory |
| --- | --- | --- | --- |
| JVM | `JvmConsole.consoleIo` | `JvmFiles.fileIo()` | `java.nio.file.Path` |
| Scala.js on Node.js | `NodeConsole.consoleIo` | `NodeFiles.fileIo()` | `LogDirectory` |
| Scala Native | `NativeConsole.consoleIo` | `NativeFiles.fileIo()` | `LogDirectory` |

An adapter compiles only on its own target. In a browser, use the console of the [browser module](browser.md).

[Read the console](../journeys/observe.md#read-the-console) shows the text and the colors, and
[Write rolled log files](../journeys/file-writer.md) covers the files. To write an adapter of your own, run the
[logging contracts](logging-tck.md) on it. To read the settings from a file, add [logging-config](logging-config.md).
