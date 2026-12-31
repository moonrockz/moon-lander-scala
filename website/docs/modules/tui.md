---
title: Portable terminal views
sidebar_label: tui
---

import Module from '@site/src/components/Module';

Build reports and interactive applications in memory. The portable library owns layout, messages and transitions. The application chooses where to display the result.

<Module name="tui" />

## Test a narrow viewport

```scala
import moonrockz.lander.tui.{Columns, Rows, View, Viewport}

val report = View.line("Ready") ++ View.line("Waiting")
val visible = report.fit(Viewport(Columns(5), Rows(1))).text
```

The visible text is `Ready`. Render the original view again at a larger size
to recover the second line. For a stateful screen, pair `app.App` with
`app.TestApp` to send messages, press keys and inspect focus without a terminal.
Keep the report `View` and the interactive `app.View` distinct in imports.

[![Two panes with a selected log file](../journeys/img/tui-harbor.png)](../journeys/terminal-skins.md)

Build [a counter](../journeys/terminal-apps.md), [a grid](../journeys/terminal-grids.md)
or [a menu](../journeys/terminal-menus.md). Add the [JVM driver](tui-terminal.md)
to read real keystrokes.
