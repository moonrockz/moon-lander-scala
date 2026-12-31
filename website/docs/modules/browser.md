---
title: Browser integration
sidebar_label: browser
---

import Module from '@site/src/components/Module';

Use this Scala.js module at the boundary between a browser application and portable configuration or logging code.

<Module name="browser" />

## Return a Promise to JavaScript

```scala
import moonrockz.lander.browser.BrowserRuntime
import scala.scalajs.js

def readLabel(operation: => js.Promise[String]): js.Promise[String] =
  BrowserRuntime.run(BrowserRuntime.await(operation))
```

Use `await` inside a Kyo program and `run` when returning to JavaScript.
Use `attempt` when your program needs to handle a rejected promise as a typed failure.

For files selected by the user, build a mount with `Selected.create` or
`Directory.create`. Pass it to `BrowserConfig` for loading or discovery.
Keep browser capabilities in that adapter so the [configuration](config.md)
code can also run in a JVM process.

Follow the [browser example](../journeys/browser.md) for file access and persistence.
