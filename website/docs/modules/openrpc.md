---
title: OpenRPC documents
sidebar_label: openrpc
---

import Module from '@site/src/components/Module';

Use this module to inspect an API description, preserve source locations during edits and choose a validation policy before exporting it.

<Module name="openrpc" />

## Read a document with a source name

```scala
import moonrockz.lander.openrpc.OpenRpc

val source = """{"openrpc":"1.4.0","info":{"title":"Ledger","version":"1"},"methods":[]}"""
val ledger = OpenRpc.read(source, Some("ledger.openrpc.json"))
```

Keep the source map when reporting a problem to the author. Reading a document
alone does not establish that all references resolve. Provide external schemas
in a `ResourceSet`, choose a `ValidationProfile` and inspect `OpenRpc.validate`
or use `validateClosed` as a gate before writing a canonical artifact.

Continue with [editing and validating OpenRPC](../journeys/openrpc.md)
or [the OpenRPC contracts](openrpc-tck.md).
