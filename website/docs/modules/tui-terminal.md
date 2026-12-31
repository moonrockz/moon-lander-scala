---
title: JVM terminal driver
sidebar_label: tui-terminal
---

import Module from '@site/src/components/Module';

Add this module at the JVM entry point to display portable views through JLine. It brings in the portable TUI module.

<Module name="tui-terminal" />

## Print a report without acquiring a raw terminal

```scala
import moonrockz.lander.tui.*

def report = Tui.printReport(output = Output.Plain) { _ =>
  View.line("Build complete")
}
```

Run the returned Kyo effect to write one plain line to stderr.
Use `Output.Machine` to suppress terminal output entirely. `Output.Auto`
detects an interactive terminal and `Color.Auto` respects a nonempty `NO_COLOR`.

Use `Tui.run` for a progress board or `Tui.runApp` for an [interactive app](tui.md).
Poll promptly so the driver can also handle input. The caller owns background work.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args
```

Try the [simulated toolchain run](../journeys/terminal-progress.md)
to inspect failures and quit without provisioning tools.
