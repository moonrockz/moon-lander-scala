# Port the full time-limits contract

## Why

A developer who parses `10\u00A0s` (a non-breaking space pasted from a document) gets the rule
"unexpected space" from MoonBit Moon-Lander and "unknown unit" from the Scala port. The two
implementations also word five of the ten rejection messages differently. The local
`time-limits` specification covers 3 of the 5 pinned requirements and 4 of the 25 pinned
scenarios, so `openspec/port.yaml` has to report the capability as `partial`, like every other
capability in the manifest.

`time-limits` is the smallest capability of the Hosting & Core and Logging & Sinks parity
campaign. It needs no owner decision about behavior, so it goes first and proposes the evidence
rule that the other six capabilities follow.

## User Journey

```mermaid
journey
    title J1.13 — Trust a time limit wherever it is written
    section Write a limit
      Give a timeout as code or as configuration text: 5: Developer
      Read the same value on JVM, Scala.js and Scala Native: 5: Developer
    section Correct a mistake
      Match the broken rule as an enum case: 5: Developer
      Read the same message as the MoonBit implementation gives: 5: Developer
    section Rely on parity
      Trace every pinned scenario to a Scala test: 5: Maintainer
      Mark the capability ported after all three targets pass: 4: Maintainer
```

Stable step keys: `@j1.limit-value`, `@j1.limit-text`, `@j1.limit-parity`.

An operator who edits a configuration file reads the shorter binding text
(`invalid time limit: UnexpectedSpace`), which names the same rule. R13 of
`configuration-binding` owns that text, and this change leaves it as it is.

## What Changes

- **Whitespace rule (`moon-lander-core`):** `TimeLimit.parse` rejects every character with the
  Unicode `White_Space` property except a single ASCII space with the rule `UnexpectedSpace`.
  Today it uses the Java whitespace set, which leaves out U+0085, U+00A0, U+2007 and U+202F and
  adds U+001C to U+001F.
- **Messages:** `TimeLimitError.message` gives the pinned upstream text for all ten rules and
  escapes the input and the unit as upstream does, so no character below U+0020 reaches a
  terminal or a log line unescaped.
- **Comparison:** `TimeLimit` gets `<`, `<=`, `>` and `>=`, as upstream has. `Ordering[TimeLimit]`
  stays.
- **Evidence:** one portable suite asserts each of the 25 pinned scenarios and each row of the
  pinned tests with the upstream values on JVM, Scala.js and Scala Native. Property laws cover
  ordering, totality, the whitespace set and message escaping. A Cucumber-Scala feature covers
  the developer's view on the JVM.
- **Records:** the local specification holds all five pinned requirements. `PORTING.md` states
  what `ported` means and lists the evidence and the differences in API shape.
  `openspec/port.yaml` moves `time-limits` from `partial` to `ported` only after the Scala.js and
  Scala Native CI slices pass on the pull request.

## Out of Scope

- The other six capabilities of the campaign (`host-lifecycle`, `enclosing-host-controls`,
  `logging`, `logging-configuration`, `logging-sinks`, `object-json-properties`).
- The text of configuration binding errors for a time limit. R13 of `configuration-binding`
  owns it. Upstream passes the full message into the binding error. The Scala binder names the
  rule without the value, and that difference stays open under `configuration-binding`.
- New shared conformance cases. Moon-Lander owns the shared kit, and the cached cases stay
  byte-identical.
- `scripts/qualification/`, which stays manual-only.

## Capabilities

### New Capabilities

- None.

### Modified Capabilities

- `time-limits`: adds R300 to R304, the five pinned requirements with their 25 scenarios. R3 to
  R5 stay, because the shared cases carry those tags.

## Tracking

Source capability: `openspec/specs/time-limits/spec.md` in `moonrockz/moon-lander` at
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, the revision pinned in `PORTING.md`. Requirement
numbers start at R300 so they cannot collide with open branches (J3.1 uses R110 to R119, J2.5
uses R250 to R253).

## Impact

- **`moon-lander-core`** (JVM, Scala.js, Scala Native; pure, `kyo-data` and `kyo-prelude` only):
  `TimeLimit.scala` and its tests. No new dependency.
- **`acceptance`** (JVM only, `cucumber-scala`): one new feature file, four steps and a coverage check in the runner.
- **Behavior change:** a time limit text holding U+0085, U+00A0, U+2007 or U+202F now fails
  with `UnexpectedSpace` (was `UnknownUnit` or `NotANumber`). A text holding U+001C to U+001F
  now fails with `UnknownUnit` or `NotANumber` (was `UnexpectedSpace`). Every such text was
  already rejected, so no accepted input changes. Five message strings change, and the input in
  a message is now escaped.
- **Docs:** `PORTING.md`, `openspec/port.yaml`, `website/docs/journeys/roadmap.md`,
  `website/docs/architecture/testing-and-tcks.md`, `website/docs/intro.md`.
