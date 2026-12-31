---
title: Notebook contracts
sidebar_label: notebooks-tck
---

import Module from '@site/src/components/Module';

Exercise source preservation, format conversion and virtual tree behavior independently.

<Module name="notebooks-tck" />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.notebooks.tck.*
class SourceTest extends DibCodecContract
class ExportTest extends ConversionContract
class TreeTest extends TreeFormatContract
class CellTest extends NavigationContract
```

The defaults exercise the built-in codecs. Override `standardLosslessCodec`
and `standardNormalizedCodec` to supply your DIB implementation.
For conversion, inject both `strictConverter` and `sourceOnlyConverter`
so tests distinguish a rejected conversion from an intentional loss of metadata.

In this checkout, run `mise exec -- sbt "notebooksTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See the [notebooks module guide](notebooks.md) for production use.
