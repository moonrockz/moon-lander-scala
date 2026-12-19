# Proposal

## Why

The J1.9 qualification audit identified mixed-format configuration correctness as the top gap before relying on multi-format workspaces: today only TOML is parsed (with separate JVM and browser wrappers and no Native parser), binding supports only flat records without nested products or collections, and display redaction and secret references are absent. Delivering portable YAML, JSON/JSON5, and TOML parsing with exact precedence, scalar-over-object replacement, provenance, nested binding, and safe redaction closes this Priority 1 gap uniformly across JVM, Scala.js, and Scala Native.

## What Changes

- Add portable, pure Scala 3 format parsers (`ConfigFormat`, `FormatRegistry`) in `moon-lander-config` for **TOML**, **YAML 1.2** (`YamlProfile.Default` and `YamlProfile.Strict`, with depth and alias-expansion budgets), and **JSON/JSON5** (comments, trailing commas, unquoted keys, single-quoted strings, exact signed 64-bit integers and IEEE-754 floats) with 1-based line/column parse positions, non-mapping root rejection, duplicate-key rejection, and YAML merge-key rejection.
- Add ordered mixed-format merging (`MixedConfig`, `MergePolicy`: `Replace`, `Append`, `MergeByKey(MergeKeyName)`) with exact scalar-replacing-object and object-replacing-scalar precedence, null-overlay preservation, stale descendant provenance clearing, and rank-ordered multi-source provenance retention for appended/merged lists.
- Add pure display redaction (`Redaction.redact` with `RedactionPolicy`) on `ConfigNode`, `Value`, and `ConfigValue` (including sequences) without mutating configuration, and represent recognized secret references as an atomic `Value.Secret(SecretRef)` leaf (`Env`, `File`, `Command`, `Keyring`) under `SecretSyntax.Standard` / `SecretSyntax.None` that never merges with tables and never resolves during load or bind.
- Close the flat-record-only binding gap in `moon-lander-config`: support **nested product records**, **collections** (`Vector`, `List`, `Chunk`), **maps** (`Map[String, A]`), **root binding** (`Binding.root[A]`), **finite floating-point decoding** (`Double`), `SecretRef` decoding, deep nested default overlaying across `derives ConfigDecoder`, `derives ConfigCodec`, and `Option[Child]`, deep leaf origin tracking, and `DecodePath` (`server.tls.port`, `targets[1].level`).
- Add checked multi-format discovery types (`FormatExtension`, `FormatGroup`, `FormatLayers`, `ConventionRule`) and `MixedDiscovery` across `<app>.<ext>`, `.<app>/<app>.<ext>`, and `.config/<app>/config.<ext>` layouts, rejecting cross-format ambiguity when unordered and intra-group ambiguity when ordered.
- **BREAKING** Extend closed enums `Value` (`Decimal`, `Secret`), `ConfigValue` (`Decimal`, `Sequence`), `DecodeError` (`Nested`, `SecretReference`), and `ConfigError` (`DecodeAt`, `Parse`, `InvalidRoot`, `UnsupportedYaml`, `UnsupportedFormat`, `ConventionPolicy`, `MergeKey`, `InvalidSecret`) for typed mixed-format errors and nested structures. Existing exhaustive matches need corresponding cases.
- Extend `moon-lander-config-tck`, `kyo-test-prop` law suites, `modules/lander` JVM mixed-format file loading (`ConfigLoader`, keeping `TomlConfig` untouched), and `modules/acceptance` (`cucumber-scala`) user-journey BDD scenarios; update `openspec/port.yaml`, `PORTING.md`, and Docusaurus journey docs.

### J1.10 — Harden mixed-format configuration and nested binding

```mermaid
journey
    title Load conflicting YAML, JSON5, and TOML layers into nested settings
    section Parse
      j1.parse Parse YAML, JSON5, and TOML identically across targets: 5: Developer
      j1.discover-mixed Order format layers and reject intra-group ambiguity: 5: Developer
    section Merge
      j1.precedence Replace objects with scalars and retain exact provenance: 5: Developer
      j1.redact Redact sensitive keys and isolate secret references: 5: Operator
    section Bind
      j1.bind-nested Bind nested products, collections, maps, and root config: 5: Developer
      j1.diagnose-deep Report deep indexed paths and origins without leaking values: 5: Operator
```

Out of scope are Priority 2 (bounded logging sink overload with healthy sibling isolation), Priority 3 (Acme browser bundle adoption cost and startup measurement), Amazon Ion format, arbitrary-precision decimals/timestamps, effectful secret backend resolution (`env`/`file`/`command`/`keyring` execution), altering existing `JsonInput` R10 or `BrowserToml` TOML behavior, altering the 33 frozen shared TCK cases under `modules/acceptance/src/test/resources/features/tck/`, and wiring `scripts/qualification/` into CI or hooks.

## Capabilities

### New Capabilities

None. All additions advance existing J1 configuration capabilities.

### Modified Capabilities

At [the PORTING.md pin](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs) (`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`) in `moonrockz/moon-lander`:

- `configuration-core` — portable YAML, JSON/JSON5, and TOML format parsers, mixed-format merge precedence with scalar/object replacement and list merge policies, display redaction, and secret-reference leaf semantics.
- `configuration-binding` — nested product, collection (`Vector`, `List`, `Chunk`), map, and root configuration binding/codecs, deep nested default overlay, indexed decode paths, and non-resolving `SecretRef` handling.
- `configuration-conventions` — multi-format candidate discovery across layouts and ordered `FormatLayers` / `FormatGroup` precedence with intra-group ambiguity rejection.

## Tracking

Follows J1.9 qualification Priority 1 in [Evaluate configuration and logging](../../../website/docs/journeys/qualification.md#priorities-for-the-next-comparison) and [PORTING.md](../../../PORTING.md). Retains `partial` status in `openspec/port.yaml` where Ion, full workspace member walks, or external secret resolvers remain open.

## Impact

- `config` (`moon-lander-config`, targets: **JVM, Scala.js, Scala Native**) — pure domain core stays free of I/O, adds `kyo("kyo-schema")` (already transitively used by `logging` and `browser`, adding zero extra bundle dependencies) for first-class `kyo.Schema[A]` interop (`SchemaConfig`) alongside `ConfigDecoder`/`ConfigCodec`, and adds zero external non-Kyo runtime dependencies.
- `configTck` (`moon-lander-config-tck`, targets: **JVM, Scala.js, Scala Native**) — adds reusable black-box mixed-format parsing, precedence, redaction, nested binding, and convention contracts.
- `lander` (`moon-lander`, target: **JVM**) — adds `ConfigLoader` for mixed-format files (`.toml`, `.yaml`, `.yml`, `.json`, `.json5`) alongside untouched `TomlConfig` compatibility, and updates `Reports.configuration` for safe `DecodePath` rendering.
- `browser` (`moon-lander-browser`, target: **Scala.js**) — updates exhaustive matches if required and preserves existing browser TOML and mount contracts untouched.
- `acceptance` (`moon-lander-acceptance`, target: **JVM**) — adds Cucumber-Scala BDD scenarios (`mixed_config.feature`) without altering the 33 frozen `@tck` cases.
- `website/` and `PORTING.md` / `openspec/port.yaml` — records verified mixed-format and nested-binding evidence and preserves clean handoff notes for Priorities 2 and 3.
