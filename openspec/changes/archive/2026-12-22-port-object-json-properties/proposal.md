# Port the full named JSON properties contract

## Why

A maintainer reads a log file to find the path that a failed build used. With the ordered array
of schema version 1 they scan each entry for the name `path`. With the object format of schema
version 2 they read `properties.path`, and `duplicateProperties.path` when the name occurred
more than one time. The format is useful only when the winner, the history and the value types
follow one rule in each implementation.

`Format.json` in the Scala port writes both schemas. The local `object-json-properties`
specification has 1 requirement and 1 scenario. The pinned source has 5 requirements, 10
scenarios and 15 tests and programs in 9 files. The Scala tests assert parts of 5 of the 10
scenarios, and none with the upstream fixture values.

The rule for the winner and the history is written two times in the Scala port: in
`Format.json` and in the browser console payload.

The choice between the two schemas for a file is made inside the JVM adapter. A sink for
Scala.js or Scala Native would have to repeat it.

`object-json-properties` is the fourth slice of the Hosting & Core and Logging & Sinks parity
campaign. It follows the evidence rule for `ported` in `PORTING.md`.

## User Journey

```mermaid
journey
    title J1.16 — Read named properties with the same result in each implementation
    section Read a record
      Read a value at properties.name without a scan: 5: Maintainer
      Read the record level beside a property named level: 5: Maintainer
      Keep the ordered array when no policy is set: 5: Operator
    section Read a history
      Read each value of a repeated name in its order: 5: Maintainer
      Tell one array value from a history of two values: 4: Maintainer
      Read the scope that set a context property last: 4: Developer
    section Read a rolled file
      Select the object format for one file in configuration: 5: Operator
      Decode each record of each rolled file after a restart: 4: Operator
    section Rely on parity
      Trace every pinned scenario to a Scala test: 5: Maintainer
      Mark the capability ported after all targets have a file sink: 3: Maintainer
```

Stable step keys: `@j1.named-read`, `@j1.named-history`, `@j1.named-roll`, `@j1.named-parity`.

## What Changes

- **`moon-lander-logging`:** `NamedProperties.of(properties)` holds the rule for the winner and
  the history as one pure value. `Format.json` and `ConsolePayload.render` read it. The bytes
  that they write do not change.
- **`moon-lander-logging`:** `FileSettings.render(record)` gives the text of one record for the
  file: `Format.text` for the text format, and `Format.json` with the policy of the file for
  JSON Lines. It is a pure function on JVM, Scala.js and Scala Native. No behavior changes.
- **`moon-lander`** (JVM): `JvmLogging.file` calls `FileSettings.render`. The files that it
  writes do not change.
- **Evidence:** one portable suite asserts the 9 pinned scenarios that need no file, and the
  rows of the pinned formatter tests, with the upstream values on JVM, Scala.js and Scala
  Native. One JVM suite asserts the scenario "Object records across file rolls" and the pinned
  file rows on the public rolling file destination. Property laws compare the formatter with a
  rule written apart from it. A Cucumber-Scala feature covers the maintainer's view on the JVM.
- **Records:** the local specification gains R333 to R337. `PORTING.md` lists the evidence, the
  Scala forms of the upstream values and the open item below.
- **Status:** `openspec/port.yaml` keeps `object-json-properties` at `partial`. The pinned
  requirement "Public rolling sink selection" asks for decoded rolling files on each target
  with a file system. The Scala port has a rolling file destination on the JVM only. The status
  changes when `logging-sinks` adds a file destination for Scala.js on Node and Scala Native
  and the file suite passes there, or when the owner accepts the JVM-only destination in
  writing.

## Out of Scope

- A file destination for Scala.js or Scala Native. It belongs to `logging-sinks`.
- The text and console formats, their context block and their escapes. They belong to
  `logging-sinks`.
- File names, ownership markers, rolling and retention rules. This change asserts only that the
  property policy does not change them.
- A JSON value type with a kept number text (`Json::number(1.0, repr="1.00")` upstream). Scala
  values come from a Kyo `Schema`, which has no such text.
- The other two open capabilities of the campaign (`host-lifecycle`,
  `enclosing-host-controls`).
- `scripts/qualification/`, which stays manual-only.

## Capabilities

### New Capabilities

- None.

### Modified Capabilities

- `object-json-properties`: adds R333 to R337, the 5 pinned requirements with their 10
  scenarios, the rows of the pinned tests and the Scala rules. R33 stays.

## Tracking

Source capability: `openspec/specs/object-json-properties/spec.md` in `moonrockz/moon-lander` at
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, the revision pinned in `PORTING.md`. Requirement
numbers continue the campaign range after R327 to R332 of `port-logging-configuration`.

## Impact

- **`moon-lander-logging`** (JVM, Scala.js, Scala Native): `NamedProperties` in `Format.scala`,
  one method on `FileSettings` in `Settings.scala`, and tests. No new dependency.
- **`moon-lander`** (JVM): `JvmLogging.file` calls the new method. New tests.
- **`acceptance`** (JVM only, `cucumber-scala`): one new feature file, one steps class and a
  coverage check in the runner.
- **Behavior changes:** none. No configuration key changes and no file content changes.
- **Docs:** `PORTING.md`, `openspec/port.yaml` (note only),
  `website/docs/journeys/named-properties.md`, `website/docs/journeys/observe.md`,
  `website/docs/journeys/roadmap.md`, `website/docs/architecture/testing-and-tcks.md`,
  `website/sidebars.ts`.
