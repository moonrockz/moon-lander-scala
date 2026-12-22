# logging Specification

## Purpose

Logging gives a library one `Logger` to write structured events to, and gives an
application the pieces to route them: categories, level filters, switches, fan-out and
scoped properties. An event keeps its template, its typed values and its error, so a sink
can format it later. The pinned scenarios of the MoonBit implementation give the same
results in the Scala implementation.

R30 covers the two `j1.record` cases that both implementations run from the shared
conformance kit. The change `port-logging` adds R305 to R326, which port the 22
requirements of the upstream logging specification at the revision pinned in
`openspec/port.yaml`. Each of their scenarios keeps the upstream scenario name after its
tags. A scenario marked "pinned test" or "pinned source" comes from the upstream tests or
source, and one marked "Scala only" states a rule that the Scala port adds. `PORTING.md`
lists the one upstream scenario with no Scala equivalent and the Scala additions.

## Requirements

### Requirement: R30 Preserve event structure

When a caller logs through an explicit or Kyo-provided logger, the logger SHALL check category and level before binding template arguments, preserve JSON types, ordered duplicates and scoped context, and keep missing holes literal. The longest matching dot prefix SHALL win. Changes to live rules SHALL reach existing loggers.

#### Scenario: @j1.record @R30 Preserve event structure

- **WHEN** context Target is linux and the template binds Target to wasm
- **THEN** the message uses wasm and ordered properties retain both values
