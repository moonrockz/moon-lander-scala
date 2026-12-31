---
title: Command and service hosting
sidebar_label: hosting
---

import Module from '@site/src/components/Module';

Use a host to own command selection, configuration and lifetime notifications. Keep conversion to a process exit status in the launcher.

<Module name="hosting" />

## Check a selection before starting work

```scala
import moonrockz.lander.config.DiscoveryOptions
import moonrockz.lander.hosting.Host

val selected = Host.select(Vector.empty, DiscoveryOptions())
```

A left result is an early `Exit`. A right result carries selected options and
an optional warning. This operation lets a parent inspect arguments without
starting a service.

For a complete command, call `Host.execute` with a loader and a command or use
`Host.discover` to support deployment selectors. Handle the emitted `HostEvent`
values outside the command. For long-lived work, register services in a
`ServicePlan` and give the enclosing application ownership of shutdown.

Follow [a worker](../journeys/worker.md), [its parent](../journeys/parent.md)
or the [hosting contracts](hosting-tck.md).
