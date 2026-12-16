# Proposal

## Why

A Scala application can bind the greeting as text today, but cannot read a
server record with a numeric port and a deadline. An operator should be able
to change one setting, see which inputs need correction and retry before a
command starts. A developer should also be able to turn a record back into
typed configuration values using the same field names and domain rules.

## What Changes

- Provide independent `ConfigDecoder[A]` and `ConfigEncoder[A]` type classes.
  Combine both in `ConfigCodec[A]` and derive them for flat records. Share
  field aliases and support custom codecs for validated opaque types.
- Let a developer bind a section to an immutable Scala case class, supply
  a typed default and validate the result. Preserve origins through binding.
- Retain the data needed to decode text, booleans, signed integers and time
  limits from a single snapshot. Keep the J1.1 text API and example working.
- Add a JVM settings check that exercises the existing Kyo launcher without
  opening a socket. Collect independent rule violations in a single report.
- Extend the portable Gherkin cases and reusable configuration contract.

```mermaid
journey
    title J1.2 Check typed server settings
    section Developer
      Declare a record with defaults and a codec: 5: Developer
      Bind the server section: 5: Developer
      Encode and read back the record in memory: 5: Developer
    section Operator
      Override one field: 5: Operator
      Locate invalid inputs: 4: Operator
      Correct and rerun: 5: Operator
```

Stable steps in order are `j1.declare`, `j1.bind`, `j1.encode`, `j1.override`,
`j1.diagnose` and `j1.recover`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

Partial ports of [Moon-Lander](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs)
at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` as pinned in [PORTING.md](../../../../PORTING.md).

- `configuration-core` retains typed scalar payloads and section presence,
  ignores null object members and tracks the sources of surviving leaves.
- `configuration-binding` adds record decoding, typed defaults, time limits
  and validation with source attribution. Its Scala API also supports
  format-independent encoding and round-trip laws on all three targets.

## Tracking

The tasks in this change track J1.2. The two capabilities remain partial.

## Impact

- `config` and `config-tck` target JVM, Scala.js and Scala Native. Keep the
  domain pure and reuse `core` time limits and the `hosting` command boundary.
  No new Kyo module is expected. Use `kyo(...)` for any Kyo dependency.
- JVM-only `lander` supplies the TOML adapter and settings check. JVM-only
  `acceptance` runs Cucumber-Scala and process tests. Extend the MoonSpec
  runner, sbt launch task and Docusaurus guide.
- Limit this change to flat products under a named section. Defer arbitrary
  nested products, lists, maps, root binding, named options, strict unknown-key
  checks, secrets, general Ion support, profiles and serving traffic.
  Encoding ends at an immutable value. File rendering, writes and
  persistence adapters are outside J1.2.
