---
title: Diagnostics
sidebar_label: diagnostics
---

import Module from '@site/src/components/Module';

Use a diagnostic when a caller needs a stable code, a severity and enough context to correct an input. Keep the code stable when you reword a message.

<Module name="diagnostics" />

## Produce a machine-readable finding

```scala
import moonrockz.lander.diagnostics.*

val report = Code.parse("config.port").map { code =>
  val issue = Diagnostic(code, Severity.Error, "Port must be positive")
  val bag = DiagnosticBag.empty.add(issue)
  (bag.hasErrors, Canonical.lines(bag))
}
```

This produces a failing report with one encoded line. Use `Canonical.decodeLines`
to read the records back. Put human progress on a separate stream.

When limiting output with `DiagnosticBag.limited`, check `complete` before
claiming that the list is exhaustive. Use `hasErrors` for the exit decision.
It remembers dropped errors even if the visible list has none.

See [the settings checker](../journeys/check.md) for a command that reports findings.
