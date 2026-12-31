---
title: Module guides and API reference
---

import { Directory } from '@site/src/components/Module';

Choose a module for a worked example or a platform to open its **Scaladoc**.
Use the search field there to find types, methods and companion objects in that artifact.
For a complete application that combines modules, start with the [user journeys](journeys/roadmap.md).

## Choose a version {#version}

The guides and Scaladoc follow the source revision of this site. New APIs can appear
here before a release. To use a published version, set one value in `build.sbt`
for all modules and check the [release notes](https://github.com/moonrockz/moon-lander-scala/releases).

```scala
val landerVersion = "0.1.0"
```

Use `%%` in a JVM build and `%%%` with the Scala.js or Scala Native sbt plugin.
For example, the [portable views](modules/tui.md) work on all three targets.
Only a JVM application needs the [terminal driver](modules/tui-terminal.md).

<Directory />
