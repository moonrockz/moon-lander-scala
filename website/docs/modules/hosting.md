---
title: Command and service hosting
sidebar_label: hosting
---

import Module from '@site/src/components/Module';

Use a host to own command selection, configuration and lifetime notifications. Keep conversion to a process exit status in the launcher.

<Module />

## Check a selection before starting work

```scala
import moonrockz.lander.config.DiscoveryOptions
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.{Host, Invocation}

def selected(app: AppName) =
  Host.select(app, Invocation(Vector.empty, Map.empty), DiscoveryOptions())
```

A left result is an early `Exit`: the help, the version or a `UsageError`. A right
result carries the selected options, the parsed arguments and an optional warning. This operation lets a parent inspect arguments without
starting a service.

`Host.select` also takes a `CommandLine` with the
[options and commands](../journeys/parent.md#describe-options-and-commands) of your
application. `ConfigFiles.discover` loads the files for the
selected options on the JVM, on Node.js and on Scala Native.

For a complete command, call `Host.execute` with a loader and a command or use
`Host.discover` to support deployment selectors. Handle the emitted `HostEvent`
values outside the command. For long-lived work, register services in a
`ServicePlan` and give the enclosing application ownership of shutdown.

Follow [a worker](../journeys/worker.md), [its parent](../journeys/parent.md)
or the [hosting contracts](hosting-tck.md).
