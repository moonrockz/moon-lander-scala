---
title: Configuration contracts
sidebar_label: config-tck
---

import Module from '@site/src/components/Module';

Choose the contracts for the parts of configuration your adapter implements. Start with key resolution before adding discovery or decoding.

<Module name="config-tck" />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.config.tck.*
import moonrockz.lander.config.Config

class SettingsTest extends ConfigContract:
  def provider = Config
```

Replace `Config` with your `ConfigProvider`. For nested values, also exercise
`NestedBindingContract` with your format registry. Use `DiscoveryContract`
for file lookup and `SnapshotContract` to check changes between reads.
A resolution-only suite does not cover those paths.

In this checkout, run `mise exec -- sbt "configTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See the [config module guide](config.md) for production use.
