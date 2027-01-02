---
title: Log settings from a configuration
sidebar_label: logging-config
---

import Module from '@site/src/components/Module';

Read the levels, the console and the log files of a program from layered configuration files and environment variables.

<Module />

## Bind the `logging` section

```scala
import kyo.Result
import moonrockz.lander.config.{ConfigError, MixedConfig}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.*

def settings(
    config: MixedConfig,
    base: AbsolutePath
): Result[ConfigError, LoggingSettings[LogDirectory]] =
  LoggingConfig.bind(config.root.section(LoggingConfig.defaultPath), base)(Some(_))
```

`LoggingConfig.bind` opens no file. A wrong value fails with the path of its key, and with its source and never the
value. `LoggingConfig.bindRules` reads only the levels, for a program with outputs of its own.

Follow [Configure logging settings](../journeys/log-settings.md) for the keys and their defaults. Give the settings to
the outputs of [logging-sinks](logging-sinks.md), or to a [host with a log session](hosting-logging.md).
