---
title: Core domain values
sidebar_label: core
---

import Module from '@site/src/components/Module';

Start here when a command, environment variable or settings file gives you text. A successful parse gives downstream code a value it can use without repeating the checks.

<Module name="core" />

## Parse a deadline

```scala
import moonrockz.lander.core.{AppName, TimeLimit}

val app = AppName.parse("report-worker")
val timeout = TimeLimit.parse("10 seconds").map(_.millis)
val typo = TimeLimit.parse("10 secs")
```

The first duration yields 10000 milliseconds. The second preserves the bad unit
in a `TimeLimitError`. Keep the error until you can explain which input failed.
For an already numeric setting use `ofMillis` or `ofSeconds` to check range and precision.

Use `AbsolutePath` for path inputs. Continue with [time limit spellings](../journeys/time-limits.md)
or [bind a setting](config.md).
