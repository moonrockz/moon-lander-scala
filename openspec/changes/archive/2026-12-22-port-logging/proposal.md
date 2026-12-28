# Port the full logging contract

## Why

A library author wraps the logger it is given with the category `morphir.build`. In MoonBit
Moon-Lander every event the library writes has that category. In the Scala port the
application's own wrapper, nearer the receiver, renames the event to `morphir`, so a rule for
`morphir.build` never matches and the library cannot be made quiet or verbose on its own.

The local `logging` specification has 1 requirement and 1 scenario. The pinned source has 22
requirements and 51 scenarios. A reading of the Scala tests found 21 of the 51 asserted, 10 of
them only in part. Five more differences can be seen from code: an event keeps the text of an
error but not the error value, a category prefix error does not say what was wrong, levels have
no public order, there is no level switch, and a decimal number prints as `3.0` on JVM and
Scala Native and as `3` on Scala.js.

`logging` is the second slice of the Hosting & Core and Logging & Sinks parity campaign. It
follows the evidence rule for `ported` that `port-time-limits` proposed in `PORTING.md`.

## User Journey

```mermaid
journey
    title J1.14 — Write a log event that reads the same in each implementation
    section Write an event
      Give any logger to library code: 5: Developer
      Keep the error value and the JSON type of each value: 5: Developer
      Read the same message and line on JVM, Scala.js and Scala Native: 5: Developer
    section Route an event
      Name events by the category at the call site: 5: Developer
      Turn levels up and down while the application runs: 5: Operator
      Read why a category prefix was rejected: 4: Operator
    section Rely on parity
      Trace every pinned scenario to a Scala test: 5: Maintainer
      Mark the capability ported after all three targets pass: 4: Maintainer
```

Stable step keys: `@j1.log-write`, `@j1.log-route`, `@j1.log-parity`.

## What Changes

- **Nested categories (`moon-lander-logging`, behavior change):** the category wrapper at the
  call site names the event, and a wrapper nearer the receiver keeps that name. The level check
  uses the same category. Before, the wrapper nearest the receiver named the event.
- **Level check of a write (behavior change):** a write asks `enabled(level)`. Before, it asked
  `enabledFor(None, level)`. The two differ only for a logger whose `enabledFor` gives a
  different answer from its `enabled`.
- **Error values:** each level method has a form that takes a `Throwable`. An event holds the
  value and its text in a `LogError`. Before, an event held only the text, and only `write`
  took an error. `LogEvent.error` changes type from `Option[String]` to `Option[LogError]`, and
  `LogEvent.bind` takes `Option[Throwable]`.
- **Category prefix errors:** `CategoryPrefix.parse` fails with a `FilterError` that holds the
  input and one of six `CategoryPrefixRule` cases, with the pinned message text. It replaces
  the three-case `CategoryPrefix.Invalid`. Length is counted in characters, as upstream does.
- **Additions:** `<`, `<=`, `>`, `>=` and an `Ordering` on `Level`; `LevelFilter.default` and
  `Render[LevelFilter]`; `FilterRules.resolve`, `withRule`, `rules`, `fromLevel` and `off`;
  `LevelSwitch` with `Logger.minLevel`; `FilterSwitch.allows` and a default start value;
  `LogEvent.property`; `Property.of`.
- **Fan-out:** `Logger.fanOut` copies the loggers it is given, and its level check asks each
  logger's level check.
- **Number text (behavior change on Scala.js):** a `Double` value prints with the JVM layout on
  each target, so `3.0` stays `3.0` and 1.0E21 stays `1.0E21`.
- **Evidence:** one portable suite asserts 50 pinned scenarios and the rows of the pinned
  tests with the upstream values on JVM, Scala.js and Scala Native. Seven property laws cover
  level order, prefix parsing, prefix resolution, template rendering, number text, nested
  categories and fan-out. A Cucumber-Scala feature covers the developer's view on the JVM.
- **Records:** the local specification gains R305 to R326. `PORTING.md` lists the evidence, the
  one pinned scenario with no Scala equivalent and the differences in API shape.
  `openspec/port.yaml` moves `logging` from `partial` to `ported` only after the Scala.js and
  Scala Native CI slices pass on the pull request.

## Out of Scope

- The other five capabilities of the campaign (`host-lifecycle`, `enclosing-host-controls`,
  `logging-configuration`, `logging-sinks`, `object-json-properties`). The console, file and
  JSON formats belong to the last two.
- The managed `Session`, its overload rules and its reentrancy guard (`logging-sinks`, R76 to
  R78). This change keeps them as they are.
- The redaction text of `LogEncoder.redacted`. Upstream has no such encoder. A configuration
  secret already shows `<redacted>` in both implementations.
- New shared conformance cases. Moon-Lander owns the shared kit, and the cached cases stay
  byte-identical.
- `scripts/qualification/`, which stays manual-only.

## Capabilities

### New Capabilities

- None.

### Modified Capabilities

- `logging`: adds R305 to R326, the 22 pinned requirements with 50 of their 51 scenarios and 24
  scenarios from the pinned tests, the pinned source and the Scala additions. R30 stays, because the shared cases carry it.

## Tracking

Source capability: `openspec/specs/logging/spec.md` in `moonrockz/moon-lander` at
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, the revision pinned in `PORTING.md`. Requirement
numbers continue the campaign range after R300 to R304 of `port-time-limits`.

## Impact

- **`moon-lander-logging`** (JVM, Scala.js, Scala Native; `kyo-core`, `kyo-schema-json`):
  `Event.scala`, `Logger.scala`, `Format.scala`, `ConsolePayload.scala`, `TextEncoding.scala`
  and tests. No new dependency.
- **`moon-lander-core`:** a `Quoted` helper for the text of error messages, shared by
  `TimeLimitError` and `FilterError`. It is `private[lander]`.
- **`logging-tck`, `browser-example`:** two callers that gave an error as text now give a
  `Throwable`.
- **`acceptance`** (JVM only, `cucumber-scala`): one new feature file, one steps class and a
  coverage check in the runner.
- **Behavior changes:** nested category wrappers, the level check of a write, the type of
  `LogEvent.error`, the error type of `CategoryPrefix.parse`, and number text on Scala.js, as
  listed above. No configuration key changes. A prefix that parsed before still parses, and a
  prefix that failed before still fails, except a text of more than 256 UTF-16 units and at
  most 256 characters, which now fails as `InvalidCharacter` in place of `Length`.
- **Docs:** `PORTING.md`, `openspec/port.yaml`, `website/docs/journeys/log-events.md`,
  `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md`,
  `website/docs/architecture/testing-and-tcks.md`.
