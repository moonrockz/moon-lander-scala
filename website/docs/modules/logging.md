---
title: Structured logging
sidebar_label: logging
---

import Module from '@site/src/components/Module';

Use the logging module in a library that writes events. It has the logger, the levels and filters, the text and JSON
formats, and the plan of a rolling file. It opens no console and no file, and brings no configuration and no host.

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
Use `Logger.fanOut` to send events to multiple loggers.

## Add the outputs in the application

| The program | The module |
| --- | --- |
| writes to a console or to files | [logging-sinks](logging-sinks.md) |
| reads the log settings from a configuration | [logging-config](logging-config.md) |
| runs a host with a log | [hosting-logging](hosting-logging.md) |

The three log modules have one package, `moonrockz.lander.logging`. Each one brings the modules that it needs.

Continue with [log events](../journeys/log-events.md) or
[named properties](../journeys/named-properties.md).
