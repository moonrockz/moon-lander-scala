---
title: OpenRPC contracts
sidebar_label: openrpc-tck
---

import Module from '@site/src/components/Module';

Choose whether you are testing syntax, reference handling or validation. Running all three against one driver checks how the layers work together.

<Module name="openrpc-tck" />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.openrpc.tck.*
class ReadingTest extends OpenRpcCodecContract
class LinkingTest extends OpenRpcReferenceContract
class ValidationTest extends OpenRpcValidationContract
```

These suites use `OpenRpcDriver.Default`. Override `driver` in each suite
to exercise your own adapter. If a document decodes correctly but references
fail, start with `LinkingTest` before changing validation policy.

In this checkout, run `mise exec -- sbt "openrpcTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See the [openrpc module guide](openrpc.md) for production use.
