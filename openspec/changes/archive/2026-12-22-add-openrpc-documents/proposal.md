# Proposal

## Why

Tools and services targeting OpenRPC `1.3.2` and `1.4.x` need one portable, zero-I/O Scala 3
model that preserves exact JSON numbers, raw source formatting, `x-*` extensions, presence
distinctions, and explicit reference boundaries without silently fetching external URLs or
rounding numbers through binary floating point.

For example, a tool should be able to read an OpenRPC `1.4.0` or `1.3.2` document containing
`9007199254740993`, `0.10000000000000000001`, recursive `#/components/schemas/Node` references,
and producer `x-*` metadata, apply a checked source-preserving edit, validate it under either
`Specification` or `MetaschemaCompatibility` profiles with structured findings, and write
deterministic canonical JSON across JVM, Scala.js, and Scala Native.

## What Changes

```mermaid
journey
    title J4.2 Read, edit, validate, and write OpenRPC documents
    section Read
      J4.2.read Parse strict JSON into source-preserving CST and typed AST: 5: Developer
      J4.2.edit Apply a checked value edit while preserving surrounding source: 5: Developer
    section Verify
      J4.2.schema Validate draft-07 schemas and explicit zero-I/O references: 5: Developer
      J4.2.validate Evaluate five-facet profiles and gate closed validation: 5: Operator
    section Emit
      J4.2.write Emit deterministic canonical or pretty JSON with exact numbers: 5: Developer
```

## Capabilities

### New Capabilities

The pinned upstream source in `moonrockz/moon-lander` (`openspec/specs/openrpc-documents/spec.md`)
at commit `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` (recorded in `PORTING.md`):

- `openrpc-documents` provides checked immutable OpenRPC `1.3.2` and `1.4.x` domain types,
  exact-number RFC 8259 JSON values and source-preserving CST with ownership-checked value-only
  span edits, bounded fallible Kyo `Structure.Value` interop, complete presence-preserving typed
  OpenRPC AST and canonical/pretty writer, draft-07 schema-document validation with dialect gating
  and `$ref` sibling short-circuiting, pure zero-I/O RFC 3986 + RFC 6901 + plain-name `$id`
  reference resolution, five-facet profiled validation (`Specification` and
  `MetaschemaCompatibility`) including pruned pinned metaschema artifact checks, profile-gated
  closed validation (`ValidatedDocument`), and a pluggable cross-platform black-box TCK
  (`moon-lander-openrpc-tck`).

### Modified Capabilities

None. Existing modules (`core`, `config`, `diagnostics`, `logging`, `hosting`, `mediator`,
`actors`, `eventing`, `signalr`, `hubs`, `auth`) remain completely unchanged.

## Tracking

Wave `J4-openrpc` (Journey `J4.2`), factory change `add-openrpc-documents`, requirements
`R160`–`R168`.

## Impact

- **New sbt cross-projects (`JVM`, `Scala.js`, `Scala Native`, `CrossType.Pure`):**
  - `openrpc` (`modules/openrpc`, artifact `moon-lander-openrpc`): depends ONLY on `core` and
    `kyo("kyo-schema-json")` (zero `ujson`, zero `kyo-core`, zero
    `hosting`/`actors`/`mediator`/`auth`/`signalr`, zero I/O, network, or filesystem effects).
  - `openrpcTck` (`modules/openrpc-tck`, artifact `moon-lander-openrpc-tck`): depends on `openrpc`
    and `kyo("kyo-test-api")`, providing three focused reusable `Test[Any]` black-box contracts
    (`OpenRpcCodecContract`, `OpenRpcReferenceContract`, `OpenRpcValidationContract`) parameterized
    by a pluggable `OpenRpcDriver`.
- **Updated JVM-only acceptance module (`modules/acceptance`):** depends on `openrpc.jvm` and adds
  `openrpc.feature` (`cucumber-scala`) plus `OpenRpcSteps.scala` with J4.2 / `R160`–`R168` tag
  enforcement in `CucumberAcceptanceTest.scala`.
- **Build, parity, and docs:** wire `openrpc` and `openrpcTck` into `build.sbt` (`root.aggregate`,
  `TestCountPlugin`, `checkTestCounts`, `kyo("kyo-schema-json")` chained before
  `.jsSettings(kyoTestJsSettings)`), `.config/mise/config.toml`, `openspec/port.yaml`
  (`openrpc-documents` -> `partial`, `openrpc-rollout` stays `not-started`), `PORTING.md`,
  `website/docs/journeys/openrpc.md`, `website/docs/journeys/roadmap.md`, and `website/sidebars.ts`.
- **Out of scope:** `openrpc-rollout` (publication pipeline, registry consumers, and Smithy
  migration), external Ajv qualification runner, runtime JSON Schema instance validation, full
  ECMA-262 Unicode property-escape regex table generation (cross-platform ECMA-262 syntax checks
  are included with explicit limits documented), and changes to the locked 33-case
  `conformance/lock.json` kit.
