---
title: Structured logging
sidebar_label: logging
---

import Module from '@site/src/components/Module';

Use the logging module for events you want to filter, inspect or send to multiple destinations.

<Module />

## Capture an event in a test

```scala
import kyo.*
import moonrockz.lander.logging.{Arg, Level, LogEvent, Logger}

def capture =
  for
    sink <- Logger.memory
    event = LogEvent.bind(Level.Information, None, "Sent {count}", Seq(Arg(3)))
    _ <- sink.receive(event)
    events <- sink.events
  yield events
```

Inspect the captured event before formatting. Keeping the template and argument
separate lets a console and a file render the same event differently.
Use `Logger.fanOut` to send events to multiple loggers. For file output, choose
a rolling policy and close the session so queued records have a chance to drain.

`ConsoleOutput.destination` writes readable lines to a console on each target.
[Read the console](../journeys/observe.md#read-the-console) shows the text, the
colors and how a program on Node.js or Scala Native opens it.

Continue with [named properties](../journeys/named-properties.md),
[file delivery](../journeys/file-writer.md) or the [logging contracts](logging-tck.md).
