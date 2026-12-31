---
title: Hosting contracts
sidebar_label: hosting-tck
---

import Module from '@site/src/components/Module';

Verify that a host handles arguments, configuration and command lifetimes before connecting process-level services.

<Module name="hosting-tck" />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.hosting.tck.*
import moonrockz.lander.hosting.Host

class CommandTest extends HostContract:
  def host = Host
```

Return your own host from `host` to check its observable behavior.
Use `SelectorContract` for discovery and `ServiceContract` for a service
runner. For an embedded application, supply an enclosing runner and
a way to call it from outside the application in `EnclosingParityContract`.

In this checkout, run `mise exec -- sbt "hostingTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See the [hosting module guide](hosting.md) for production use.
