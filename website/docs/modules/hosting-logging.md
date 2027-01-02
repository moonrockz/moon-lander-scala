---
title: Hosts with a log session
sidebar_label: hosting-logging
---

import Module from '@site/src/components/Module';

Run a host whose log stays open until its last fault is reported, on the JVM, on Node.js and on Scala Native.

<Module />

## Log from a command

```scala
import kyo.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.hosting.logging.*

def report(app: AppName, log: HostLog): RunResult < Async =
  LoggedHost.run(app, log) { session =>
    Child((), ServicePlan.empty[Unit], _ => session.logger.info("report sent"))
  }
```

`HostLog` holds the outputs of the log and the standard error of the process.
`HostLog.of` makes one from logging settings, which your code makes or
[logging-config](logging-config.md) reads from a configuration. The host closes the log before
`run` returns, so a launcher can end the process with the selected code.

## Read the settings from a file

`ConfiguredHost` loads the configuration before it opens the log, and takes the
options and commands of your program, such as `--log-level`. Follow
[Take the log settings from a file](../journeys/parent.md#take-the-log-settings-from-a-file).

Follow [Log until the process ends](../journeys/parent.md#log-until-the-process-ends)
for signals, faults and failed outputs. See [hosting](hosting.md) for service
lifetimes, [logging](logging.md) for events and [logging-sinks](logging-sinks.md) for outputs.
