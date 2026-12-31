---
title: Configuration
sidebar_label: config
---

import Module from '@site/src/components/Module';

Use this module to turn inputs into typed settings while keeping track of which source supplied each value.

<Module name="config" />

## Inspect the origin of a default

```scala
import moonrockz.lander.config.{Config, KeyPath}

val greeting = KeyPath.parse("greeting.name").map { key =>
  val config = Config.defaults(Map(key -> "Grace"))
  config.lookup(key)
}
```

The outer result checks the path. The inner option tells you whether the key
exists. A hit contains a `Located` value whose origin here is `Origin.Defaults`.

Use `Config.resolve` when more than one input competes for a key. Use
`Config.section` to select a subtree and a `ConfigDecoder` to turn it into an
application type. Report the origin when explaining precedence to an operator.

Try [overriding a greeting](../journeys/hello.md) or [checking settings](../journeys/check.md).
Provider authors can run the [configuration contracts](config-tck.md).
