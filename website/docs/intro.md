---
sidebar_position: 1
---

# Getting Started

**Moon-Lander for Scala** is an application framework for **Scala 3** and
[Kyo](https://github.com/getkyo/kyo), ported incrementally from
[moonrockz/moon-lander](https://github.com/moonrockz/moon-lander).

[Run a configured greeting](./journeys/hello.md) to try the first JVM application.

For an interactive example, [watch tasks in a terminal](journeys/terminal-progress.md).
The demo simulates toolchain resolution and includes an editable task plan.
You can also [compose a terminal app](journeys/terminal-apps.md) and
[build a grid](journeys/terminal-grids.md) without opening a terminal.

[![A two-pane terminal file browser with test.log marked in the artifacts pane.](./journeys/img/tui-harbor.png)](./journeys/terminal-skins.md)

Try the [two-pane file browser](./journeys/terminal-skins.md) to compare
skins and [navigate a menu](./journeys/terminal-menus.md) with the keyboard.

## Use the library

[Browse the module guides and API reference](./modules.md) to find a dependency,
try an example or search the Scaladoc for your platform.

For a Scala 3.9.0 JVM project, choose the modules you need in `build.sbt`.

```scala
libraryDependencies ++= Seq(
  "io.github.moonrockz" %% "moon-lander-core" % "0.1.0",
  "io.github.moonrockz" %% "moon-lander-tui-terminal" % "0.1.0"
)
```

The optional JVM terminal driver brings in `moon-lander-tui`. For pure views and reports
on Scala.js or Scala Native, use `"io.github.moonrockz" %%% "moon-lander-tui" % "0.1.0"`
with the corresponding sbt platform plugin.

## Build and Verify Locally

With [mise](https://mise.jdx.dev/) installed:

```bash
mise trust
mise install
mise run hooks:install
(cd website && mise exec -- npm ci)
mise run check
```

## Example: Validated Core Domain Types

```scala
import kyo.Result
import moonrockz.lander.core.{AppName, TimeLimit}

val app: Result[_, AppName] = AppName.parse("moon-lander_cli")
val timeout: Result[_, TimeLimit] = TimeLimit.parse("1m 30.5s")

// Bridge directly to Kyo Duration:
val kyoDuration = timeout.map(_.toKyoDuration)
```

Every domain primitive is a zero-allocation `opaque type` with smart constructors returning
explicit `kyo.Result` errors — no primitive obsession, no thrown exceptions.
[Write a time limit](journeys/time-limits.md) lists the accepted text and each rejection rule.
