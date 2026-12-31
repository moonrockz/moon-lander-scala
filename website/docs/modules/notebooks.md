---
title: Notebook formats
sidebar_label: notebooks
---

import Module from '@site/src/components/Module';

Use the portable notebook model for import, source control and export. Parsing a document does not run its cells.

<Module name="notebooks" />

## Round-trip source text

```scala
import moonrockz.lander.notebooks.dib.Codec

val codec = Codec.lossless
val saved = codec.parse("#!md\n\nHello\n").flatMap(book => codec.write(book))
```

Choose lossless mode when empty cells or leading blank lines matter.
Use a normalized codec when you want trimming. For Jupyter documents,
start with `nbformat.NbFormat.parse`.

Before converting formats, decide whether to reject information loss or
allow a source-only projection. The `files` package models virtual paths so
you can examine a projected tree before writing anything to disk.

See [notebook conversion](../journeys/notebooks.md) and [the notebook contracts](notebooks-tck.md).
