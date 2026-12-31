---
title: JVM launchers
sidebar_label: lander
---

import Module from '@site/src/components/Module';

The artifact named `moon-lander` contains the JVM entry points and examples of how to connect application code to process arguments, files and exit statuses.

<Module name="lander" />

## Run a launcher from the checkout

```sh
mise exec -- sbt "lander/prepareHello"
mise exec -- java @target/hello.args
```

With no overrides, `Hello` prints a greeting for `world`. The argument file
records the local classpath. Regenerate it after rebuilding the code.

| Entry point | What to follow |
| --- | --- |
| [Hello](../journeys/hello.md) | Where a default greeting gets overridden |
| [Check](../journeys/check.md) | How settings errors become diagnostics |
| [Worker](../journeys/worker.md) | When a service becomes ready and how it stops |
| [Parent](../journeys/parent.md) | How an enclosing process owns its child |

For your own command, start with [hosting](hosting.md) and [configuration](config.md).
