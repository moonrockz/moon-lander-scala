# Design

## Context

In the [J1.10 hardening journey](proposal.md), an application combines conflicting **JSON/JSON5**, **YAML**, and **TOML** layers into a single immutable configuration tree, binds **nested product records**, **collections**, and **maps**, and safely redacts sensitive keys without ever resolving secret references during load or bind.

Today, `moon-lander-config` only resolves pre-parsed `Map[String, Value]` snapshots (TOML parsing lives separately in JVM `lander` via `tomlj` and Scala.js `browser` via `smol-toml`, with no Native parser), `ConfigNode.overlay` only supports replacement for lists and does not guard secret references, and `Binding` / `ConfigDecoder` / `ConfigEncoder` only handle flat records (single-level field origins, no `Vector`/`List`/`Chunk`/`Map` decoders, no nested default merging, no indexed decode paths).

See [configuration-core](specs/configuration-core/spec.md), [configuration-binding](specs/configuration-binding/spec.md), and [configuration-conventions](specs/configuration-conventions/spec.md) for the exact normative requirements (R69–R74).

## Goals / Non-Goals

**Goals:**
- Provide one zero-dependency, pure Scala 3 parser suite (`TomlFormat`, `YamlFormat`, `Json5Format`) inside `moon-lander-config` so JVM, Scala.js, and Scala Native execute identical parsing and merge rules with 1-based error positions and bounded resource budgets.
- Preserve exact scalar-over-object, object-over-scalar, null-overlay, list merge policy (`Replace`, `Append`, `MergeByKey`), secret-reference leaf isolation (`Value.Secret`), and rank-ordered multi-source provenance.
- Close the flat-record binding gap with recursive nested product, `Vector`/`List`/`Chunk`, `Map[String, A]`, finite `Double`, `SecretRef`, and `Binding.root[A]` support, including deep default overlays across `derives ConfigDecoder`, `derives ConfigCodec`, and `Option[Child]`, deep leaf origins, and safe `DecodePath` reporting (`server.tls.port`, `targets[1].level`).
- Keep all pure logic free of I/O, preserve existing `JsonInput` (R10), `TomlConfig` (R1), and `BrowserToml` (R49–R58) contracts untouched, and keep JVM/JS boundary adapters thin.

**Non-Goals:**
- Priority 2 (bounded logging sink overload) and Priority 3 (Acme browser bundle size/startup optimization).
- Amazon Ion format, arbitrary-precision `BigInt`/`BigDecimal` beyond signed 64-bit `Long` and IEEE-754 `Double`, or effectful secret resolvers.
- Changing the 33 frozen `@tck` scenarios in `modules/acceptance/src/test/resources/features/tck/`.

## Decisions

### FMT-1. Portable zero-dependency format parsers in `moon-lander-config`

**Owner.** Preserve cross-compilation across JVM, Scala.js, and Scala Native (`CrossType.Pure`), pure domain cores free of I/O, and minimal browser bundle weight.

**Call.** Introduce `ParsePosition`, `FormatExtension`, `ConfigFormat`, `FormatRegistry`, and `YamlProfile` in `moon-lander-config` alongside three pure Scala 3 recursive-descent parsers (`TomlFormat`, `YamlFormat`, `Json5Format`). Keep them completely self-contained in `moon-lander-config` with zero new external dependencies.

```scala
/** 1-based positive source coordinates for parse errors. */
final case class ParsePosition private (line: Int, column: Int)
object ParsePosition:
  def create(line: Int, column: Int): Result[ConfigError, ParsePosition] = ...

/** Non-empty lowercase-normalized ASCII extension without leading dot or separators. */
opaque type FormatExtension = String
object FormatExtension:
  def parse(text: String): Result[ConfigError, FormatExtension] = ...
  extension (ext: FormatExtension) def value: String

/** Pure parser for one configuration serialization format. */
trait ConfigFormat:
  def name: String
  def extensions: Vector[FormatExtension]
  def parse(text: String, path: String): Result[ConfigError, Map[String, Value]]
  private[config] def parseRaw(text: String, path: String): Result[ConfigError, Map[String, ParsedValue]]

final class FormatRegistry private (val formats: Vector[ConfigFormat]):
  def formatFor(path: String): Result[ConfigError, ConfigFormat]
  def parse(path: String, text: String): Result[ConfigError, Map[String, Value]]
  def extensions: Vector[FormatExtension]

enum YamlProfile:
  case Default, Strict

object Formats:
  val toml: ConfigFormat
  def yaml(profile: YamlProfile = YamlProfile.Default): ConfigFormat
  val json5: ConfigFormat
  val standard: FormatRegistry
```

- **Value representation:** Extend `Value` with `case Decimal(value: Double)` and `case Secret(ref: SecretRef)` (`Value.marker` maps both to `Value.Other`, and maps `Value.Elements(_)` to `Value.Array` so legacy text-only snapshots remain unchanged).
- **Internal `ParsedValue` for null safety & duplicate detection:** Parsers produce a package-private `enum ParsedValue` (containing `Null`, `Text`, `Whole`, `Decimal`, `Flag`, `Elements`, `Table`, `Other`) so that:
  1. Duplicate-key detection checks raw keys BEFORE null handling (`port: null` then `port: 8080` fails as duplicate key).
  2. `SecretRef` validation runs on raw `ParsedValue` BEFORE null stripping (`{ env: null }` fails with `InvalidSecret`; `{ env: "prod", debug: null }` has 2 keys and is NOT misclassified as a `SecretRef`).
  3. During merge, `ParsedValue.Null` leaves are ignored at every depth without fabricating an empty table or replacing a base scalar or empty-table origin (`server: { port: null }` over `server = "disabled"` leaves `server = "disabled"` intact!).
  4. In public `ConfigFormat.parse`, `ParsedValue` converts to `Map[String, Value]` with null mapping entries omitted and array null elements mapped to `Value.Other`, keeping JVM `null` unrepresentable in `Value` and `ConfigNode`.
- **Cross-format numeric fidelity & lexeme rules:**
  - All three formats (`TomlFormat`, `YamlFormat`, `Json5Format`) classify numbers consistently by lexeme: integer lexemes (no `.`, `e`, `E`) parse as exact signed 64-bit `Value.Whole(Long)` and reject 64-bit overflow with `ConfigError.Parse` (never silently rounding to `Double`); float/exponent lexemes parse as `Value.Decimal(Double)` (accepting finite IEEE-754 floats; rejecting `NaN`/`Infinity` in `ConfigDecoder[Double]` and `ConfigCodec`).
  - Line endings normalize `\r\n` and `\r` to `\n` for 1-based `ParsePosition(line, column)` tracking on every OS.
  - **TOML (`TomlFormat`):** Tables `[a.b]`, array of tables `[[a.b]]`, inline tables `{...}`, arrays `[...]`, dotted/quoted keys, basic/literal/multiline strings, signed 64-bit ints (`_`, `0x`, `0o`, `0b`), floats, booleans, datetimes mapped to `Value.Other` (matching `TomlConfig`), duplicate key rejection, bounded nesting depth (`maxDepth = 64`), and value-free `ConfigError.Parse`.
  - **JSON5 (`Json5Format`):** `//` and `/* */` comments, trailing commas, unquoted identifier keys, single-quoted strings, line continuations, hex integers, leading/trailing `.` floats, `+` sign, duplicate key rejection, non-object root fails with `ConfigError.InvalidRoot`, bounded nesting depth (`maxDepth = 64`), and value-free `ConfigError.Parse` with 1-based `ParsePosition`.
  - **YAML 1.2 (`YamlFormat`):** YAML 1.2 core schema scalars (`true`/`false`, decimal/`0x`/`0o` signed 64-bit ints, floats, `null`/`~`, while `yes`/`no`/dates remain `Text`), block and flow mappings/sequences, quoted strings, literal/folded block scalars (`|`/`>`), `&anchor`/`*alias` expansion in `Default` profile with explicit DoS budgets (`maxDepth = 64`, `maxNodes = 100_000`, `maxAliasExpansions = 10_000` failing with `ConfigError.Limit`; cyclic/undefined aliases failing with `ConfigError.Parse`), explicit core tags (`!!str`, `!!int`, `!!float`, `!!bool`, `!!null`) in `Default`, rejecting non-string mapping keys (`Parse`), rejecting `<<` merge keys (`UnsupportedYaml`), rejecting duplicate keys (`Parse`), rejecting multiple documents `---` (`Parse`), empty/comment-only documents yield empty `Map.empty`, top-level `null`/`~` or sequence/scalar fails with `InvalidRoot` (`Default`) / `UnsupportedYaml` (`Strict`), and `Strict` additionally rejects anchors, aliases, null values, and non-core tags with `ParsePosition`.
- **Existing adapters preserved:** `JsonInput` (R10 env JSON decoding), `TomlConfig` (JVM `tomlj` loader), and `BrowserToml` (Scala.js `smol-toml` adapter) stay behaviorally unchanged so all existing R1–R68 tests remain green. A separate JVM `ConfigLoader` in `modules/lander` dispatches registered `ConfigFormat`s by extension via `Sync & Abort[ConfigError]` and cross-checks `TomlFormat` against `org.tomlj` in tests.

### MRG-1. Mixed-format merge, list policies, rank-ordered provenance, redaction, and secret isolation

**Call.** Add `MergeKeyName`, `MergePolicy`, `SecretSyntax`, `SecretRef`, `MergeOptions`, `RedactionPolicy`, `Redaction`, and `MixedConfig` in `moon-lander-config`, and store `rankedOrigins: Vector[(Int, Origin)]` on `ConfigNode`.

#### Mixed-format resolution flow

The [mixed-format pipeline](#mixed-format-resolution-flow) parses each layer into `ParsedValue`, validates and converts secret references into atomic `Value.Secret` leaves, merges layers with rank-ordered provenance and null preservation, and feeds both `Redaction` and `Binding`.

```mermaid
flowchart LR
    Raw["Ordered sources (JSON5 / YAML / TOML / Env)"] --> Parse["ConfigFormat.parseRaw -> ParsedValue"]
    Parse --> SecretCheck["SecretSyntax validation -> Value.Secret"]
    SecretCheck --> Merge["ConfigNode.overlayParsed(MergeOptions)"]
    Merge --> Tree["Immutable ConfigNode (rankedOrigins)"]
    Tree --> Redact["Redaction.redact(node, policy)"]
    Tree --> Bind["Binding.bind / Binding.root (nested + collections)"]
```

- **Domain types & smart constructors (Parse, Don't Validate):**
  ```scala
  opaque type MergeKeyName = String
  object MergeKeyName:
    def parse(name: String): Result[ConfigError, MergeKeyName] = ... // non-empty, no control chars

  enum MergePolicy:
    case Replace
    case Append
    case MergeByKey(key: MergeKeyName)

  enum SecretSyntax:
    case Standard, None

  sealed trait SecretRef extends Product with Serializable
  object SecretRef:
    final case class Env private[config] (variable: String) extends SecretRef
    final case class File private[config] (path: String) extends SecretRef
    final case class Command private[config] (args: Vector[String]) extends SecretRef
    final case class Keyring private[config] (service: String, account: String) extends SecretRef
    def env(variable: String): Result[ConfigError, SecretRef]
    def file(path: String): Result[ConfigError, SecretRef]
    def command(args: Vector[String]): Result[ConfigError, SecretRef]
    def keyring(service: String, account: String): Result[ConfigError, SecretRef]

  final case class MergeOptions(
      defaultPolicy: MergePolicy = MergePolicy.Replace,
      keyPolicies: Map[KeyPath, MergePolicy] = Map.empty,
      secretSyntax: SecretSyntax = SecretSyntax.Standard
  )

  final class RedactionPolicy private (val fragments: Vector[String]):
    def isSensitive(keyName: String): Boolean
  object RedactionPolicy:
    val default: RedactionPolicy // 9 Morphir fragments
    def create(fragments: Vector[String]): Result[ConfigError, RedactionPolicy] = ...

  final case class RawLayer(path: String, text: String, origin: Option[Origin] = None)
  final class MixedConfig private (val root: ConfigNode, val layers: Vector[Origin]):
    def section(key: KeyPath): Option[ConfigNode] = root.at(key.segments)
  object MixedConfig:
    def load(
        layers: Vector[RawLayer],
        registry: FormatRegistry = Formats.standard,
        options: MergeOptions = MergeOptions(),
        defaults: Map[KeyPath, String] = Map.empty,
        envPrefix: Option[String] = None,
        env: Map[String, String] = Map.empty
    ): Result[ConfigError, MixedConfig]
  ```
- **Rank-ordered provenance (`ConfigNode`):**
  - `ConfigNode` stores `private val rankedOrigins: Vector[(Int, Origin)]` so `origin: Option[Origin]` is `rankedOrigins.lastOption.map(_._2)`, `sources: Vector[Origin]` collects all surviving `(rank, origin)` pairs sorted by `rank` and deduplicated in merge order, and `toValue: Value` reconstructs the full nested `Value` tree from `fields`!
  - Table over Table: merges recursively; untouched base children keep their exact `ConfigNode` (structural sharing). A table whose overlay fields are all `ParsedValue.Null` makes no change to a base scalar or table and does not overwrite its origin.
  - Scalar / `Elements` / `Secret` over Table: replaces the entire node with `fields = Map.empty` and `rankedOrigins = Vector(rank -> source)`, clearing all stale descendant fields and origins.
  - Table over Scalar / `Elements` / `Secret`: replaces with a fresh Table carrying only the new table's children and origin.
- **List merge policies (`Replace`, `Append`, `MergeByKey`):**
  - `Replace`: overlay list replaces base with `rankedOrigins = Vector(rank -> source)`.
  - `Append`: `baseItems ++ overlayItems` with `rankedOrigins = base.rankedOrigins :+ (rank -> source)`.
  - `MergeByKey(key)`: validated on EVERY layer (even if only one layer supplies the list, blaming that layer's `Origin`!). Every list item must be a `Table` containing scalar key `key` (`Text | Whole | Flag | Decimal` excluding `NaN` and `Secret`), with no duplicate keys within a single layer (else `ConfigError.MergeKey(path, index, source.source)`). Matching items merge recursively using the same `MergeOptions` (preserving nested null ignoring and secret isolation); unmatched overlay items append in order; `rankedOrigins = base.rankedOrigins :+ (rank -> source)`.
- **Secret references (`SecretSyntax.Standard`):**
  - Never recognized at root (depth 0); recurses into tables and `Elements`.
  - Matches upstream `pkgs/config/secret.mbt`: a single-key table with key in `{"env", "file", "command", "keyring"}` whose value is a nested `Table` when key != `"keyring"` (such as `[logging.file]\ndirectory = "/var/log"` or `runner: { env: { A: "1" } }`) is treated as an ordinary table, not a secret reference. Otherwise it MUST match one of the four valid `SecretRef` shapes (`Env(nonEmpty)`, `File(nonEmpty)`, `Command(nonEmptyVectorOfStringsWithNonEmptyHead)`, `Keyring(nonEmptyService, nonEmptyAccount)`), converting to `Value.Secret(ref)`, or fail with `ConfigError.InvalidSecret(path, source.source)` (value-free!).
  - Under `SecretSyntax.None`, no table is converted to `Value.Secret`.
- **Display redaction (`Redaction`):**
  - `Redaction.redact(node: ConfigNode, policy: RedactionPolicy = RedactionPolicy.default): Value` (via `node.toValue`), plus `redact(value: Value, policy)` and `redact(value: ConfigValue, policy)`.
  - Recurses through tables, `Value.Elements`, and `ConfigValue.Sequence`, replacing the entire subtree under any sensitive key name (including `Value.Secret`) with `Text("<redacted>")` without mutating inputs.
  - `RedactionPolicy.create` rejects empty or blank fragments with `ConfigError.ConventionPolicy` and normalizes fragments to lowercase with `-` -> `_`.

### BND-1. Nested product, collection, map, and root binding with deep origins and `DecodePath`

**Call.** Generalize `DecodePath`, `DecodeError`, `ConfigDecoder`, `ConfigEncoder`, `ConfigCodec`, and `Binding` so nested products, sequences, maps, finite `Double`, `SecretRef`, and root binding work uniformly across all targets and render safely in `Reports`.

```scala
enum PathStep:
  case Field(name: String)
  case Index(position: Int)

final case class DecodePath(steps: Vector[PathStep]):
  def field(name: String): DecodePath = DecodePath(steps :+ PathStep.Field(name))
  def index(position: Int): DecodePath = DecodePath(steps :+ PathStep.Index(position))
  def prepend(step: PathStep): DecodePath = DecodePath(step +: steps)
  def render: String // "(root)" if empty; dotted fields with quoting for '.'/'\"'/empty; "[n]" for Index
  def toKeyPath: Option[KeyPath] // Some when non-empty and all steps are valid KeyPath Field segments

enum DecodeError:
  case MissingField(name: String)
  case Rejected(ruleText: String, member: Option[String])
  case Nested(path: DecodePath, cause: DecodeError)
  case SecretReference
```

- **Typed error propagation (preserving R4/R11/R15/R57):**
  - `DecodeError.at(step: PathStep)` prepends `step` instead of overwriting, preserving arbitrary depth (`service.tls.port`, `targets[1].level`). Flat 1-level record errors continue to produce `MissingField(name)` / `Rejected(rule, Some(name))` for 100% compatibility with existing `TypedContract`, `CodecContract`, and `BindingSteps`.
  - When a `Binding[A]` (at a `KeyPath` or `Binding.root[A]`) fails:
    - Walks the full `DecodePath` through `ConfigNode` (descending into `fields` for `PathStep.Field`, and blaming the owning sequence node's `sources` once `PathStep.Index` is reached) so `sources` ALWAYS contains the exact merge-ordered origins of the failing value!
    - If the full failing path is a valid `KeyPath` (non-empty, no indices, valid segments), emits `ConfigError.Decode(keyPath, leafReason, sources)` (keeping 100% backwards compatibility).
    - If root-level, indexed (`targets[1].level`), or containing non-`KeyPath` map keys (`""`, `"us.east"`), emits `ConfigError.DecodeAt(fullPath, leafReason, sources)` whose `.message` renders `s"${fullPath.render}: ${leafReason.rule} [...]"`.
  - `Reports.configuration` handles both `ConfigError.Decode` and `ConfigError.DecodeAt` safely without ever calling `sys.error("invalid key")` (using `Location.logical` only when segments pass `Location.logical` validation, otherwise attaching `path.render` as a note).
- **Recursive default overlay & deep leaf origin collection on `ConfigDecoder[A]`:**
  - Add package-private methods on `ConfigDecoder[A]`:
    - `protected[config] def acceptsSecret: Boolean = false` (set to `true` only on `ConfigDecoder[SecretRef]` and forwarded on `ConfigDecoder[Option[A]]`). A centralized `readChecked(node, default)` gate rejects any `Value.Secret(_)` with `DecodeError.SecretReference` BEFORE invoking user or derived decoder logic (covering custom R16 decoders!).
    - `private[config] def decodeWithDefault(node: ConfigNode, default: Option[A]): Result[DecodeError, A]` — overridden by `RecordDecoder`, `RecordCodec` (delegating to `decoder`), and `Option[A]` (overlaying when `default` is `Some(Some(inner))`). Scalars and sequences ignore `default` once a node is present (so a configured list replaces a default list!).
    - `private[config] def collectOrigins(prefix: Vector[String], node: Option[ConfigNode], default: Option[A]): Map[KeyPath, Origin]` — recursively collects leaf origins for nested `RecordDecoder`, `RecordCodec`, `Option[Child]`, and `Map[String, Child]` (including `Origin.BindingDefault` for absent fields filled from default!).
  - Add `ConfigNode.fromValueWithOrigins(value: Value, rankedOrigins: Vector[(Int, Origin)])` so `Vector[A]`, `List[A]`, and `Chunk[A]` decoders materialize each element `Value` into a `ConfigNode` retaining the sequence's ranked origins!
- **New `given` instances:**
  - `ConfigDecoder[Double]` / `ConfigEncoder[Double]`: decodes finite `Value.Decimal(d)` or exact `Value.Whole(n)` where `math.abs(n) <= (1L << 53)` (rejecting `NaN`, `Infinity`, and lossy `Long`s); encodes finite `Double` to `ConfigValue.Decimal(d)`.
  - `ConfigDecoder[SecretRef]`: decodes `Value.Secret(ref)` directly without resolving; no `ConfigEncoder[SecretRef]` (secrets are never serialized as plain config values by default).
  - `ConfigDecoder[Vector[A]]`, `ConfigDecoder[List[A]]`, `ConfigDecoder[Chunk[A]]` and matching `ConfigEncoder`s emitting `ConfigValue.Sequence`.
  - `ConfigDecoder[Map[String, A]]` and `ConfigEncoder[Map[String, A]]` emitting `ConfigValue.Record`.
  - `Binding.root[A](using Mirror.ProductOf[A])` (and `Binding.rootWith[A](decoder: RecordDecoder[A])`), plus `def root: ConfigNode` exposed on `LayeredSnapshot`, `ProjectSettings`, and `MixedConfig`.
- **Kyo `Schema[A]` interop (`SchemaConfig`):**
  - `moon-lander-config` depends on `kyo("kyo-schema")` (cross-compiled to JVM, Scala.js, and Scala Native, and already present in `logging` and `browser` so it adds zero extra browser bundle dependencies).
  - `SchemaConfig` streams `ConfigNode` directly through `kyo.Codec.Reader` and encodes directly into `ConfigValue` through `kyo.Codec.Writer` (zero JSON round-trip), exposing `decoder[A: Schema]`, `encoder[A: Schema]`, `codec[A: Schema]`, `bind[A: Schema]`, and `bindRoot[A: Schema]`.
  - Any `Value.Secret` leaf encountered is rejected with `DecodeError.SecretReference` and its exact relative `DecodePath` before Kyo `Schema` decoding runs, and every `kyo.SchemaException` is translated into a safe, value-free `DecodeError` (never exposing raw input or out-of-range values).
  - When a `default: Option[A]` is supplied to `SchemaConfig.bind` / `bindRoot`, the default is encoded via `ConfigValueWriter` into a `ConfigNode` carrying `Origin.BindingDefault`, overlaid by the actual configuration `ConfigNode`, and decoded via `Schema[A]` so nested defaults and leaf origins work uniformly for nested products, sealed `enum` ADTs, collections, maps, and `Option`/`Maybe`.
- **All new `ConfigError` variants (value-free by construction):**
  ```scala
  enum ConfigError:
    // existing variants preserved unchanged...
    case DecodeAt(path: DecodePath, reason: DecodeError, sources: Vector[Origin])
    case Parse(format: String, path: String, rule: String, position: Option[ParsePosition])
    case InvalidRoot(format: String, path: String, found: String)
    case UnsupportedYaml(path: String, feature: String, position: Option[ParsePosition])
    case UnsupportedFormat(path: String, registered: Vector[FormatExtension])
    case ConventionPolicy(input: String, rule: ConventionRule)
    case MergeKey(path: DecodePath, index: Int, source: String)
    case InvalidSecret(path: DecodePath, source: String)
  ```
  Every variant carries only format names, file/key paths, `ParsePosition`, enum/static rule descriptions, and source labels—NEVER raw input text, parser excerpts, or configured values (preserving R15 and R57).

### CNV-1. Ordered mixed-format discovery (`FormatLayers`, `FormatGroup`, `MixedDiscovery`)

**Call.** Add `ConventionRule`, `FormatGroup`, `FormatLayers`, and standalone `MixedDiscovery` in `moon-lander-config`, keeping existing single-primary TOML `Discovery` and `ProjectPlan` untouched and backwards-compatible.

```scala
enum ConventionRule:
  case EmptyExtension, ExtensionCharacters, EmptyFormatGroup, DuplicateExtension,
    EmptyFormatOrder, UnregisteredExtension, EmptyRedactionFragment, EmptyMergeKey

final class FormatGroup private (val extensions: Vector[FormatExtension])
object FormatGroup:
  def create(extensions: Vector[FormatExtension]): Result[ConfigError, FormatGroup]

final class FormatLayers private (val groups: Vector[FormatGroup])
object FormatLayers:
  def create(groups: Vector[FormatGroup]): Result[ConfigError, FormatLayers]
```

- `FormatExtension.parse` accepts ASCII `[A-Za-z0-9_-]+` and normalizes to lowercase so `"YAML"` and `"yaml"` deduplicate and match registered extensions consistently.
- `MixedDiscovery.selectCandidates(app, directory, rootEntries, hiddenAppEntries, dotConfigEntries, registry, layers)`:
  - Checks all three layouts in fixed deterministic order:
    1. `<app>.<ext>` (in `directory`)
    2. `.<app>/<app>.<ext>` (in `directory/.<app>`)
    3. `.config/<app>/config.<ext>` (in `directory/.config/<app>`)
  - Validates all `FormatLayers` extensions against `registry` BEFORE inspecting entries (failing with `ConfigError.ConventionPolicy(ext, ConventionRule.UnregisteredExtension)`).
  - Unordered (`layers = None`): collects all matching candidates across all registered extensions in layout-then-extension order; `size > 1` fails with `ConfigError.Ambiguous(paths)` in that deterministic order.
  - Ordered (`layers = Some(fl)`): evaluates each `FormatGroup` in declared order; within a group `size > 1` fails with `ConfigError.Ambiguous(paths)` in layout-then-extension order; `0` or `1` match per group yields the ordered `Vector[VirtualPath]` to merge in group order, completely independent of `FormatRegistry` registration order.
- `MixedDiscovery.load(app, directory, rootEntries, hiddenAppEntries, dotConfigEntries, files, registry, layers, mergeOptions, defaults, env)` provides a pure, I/O-free end-to-end discovery + mixed-format merge API across JVM, Scala.js, and Scala Native.
- In `modules/lander`, `ConfigLoader` pairs `MixedDiscovery` with `java.nio.file.Files` (exact spelling checks via `Files.list`, just like `TomlConfig.discover`) inside Kyo `Sync & Abort[ConfigError]`.

### TCK-1. Black-box contracts, property laws, and BDD acceptance

**Call.** Supply black-box verification across all three targets:
- **`moon-lander-config-tck` (JVM, Scala.js, Scala Native):**
  - `MixedFormatContract`: YAML/JSON/JSON5/TOML equivalence, lexeme numeric fidelity (`1.0`, `1e3`, `9007199254740993`, overflow rejection), YAML Default vs Strict + Billion Laughs & cyclic alias rejection, CRLF syntax positions, scalar-over-object & object-over-scalar replacement, null-only overlay over scalar base, `Append` & `MergeByKey` multi-source merge-order provenance, `ConfigNode`/sequence redaction, `SecretRef` atomic replacement & `{env: null}` / `{env: "prod", debug: null}` / `[logging.file]` edge cases, and value-free error checks.
  - `NestedBindingContract`: 3-level nested products, `derives ConfigCodec` & `Option[Child]` deep defaults, `Vector[Child]`/`List[A]`/`Chunk[A]`/`Map[String, Child]` binding & round-trip, `Binding.root[A]`, quoted map keys, deep leaf `Bound.origins`, `targets[1].level` indexed errors, and `SecretRef` vs custom R16 decoder gating.
  - `FormatLayersContract`: `FormatExtension` case normalization & rejection, `FormatGroup`/`FormatLayers` invariants, unregistered extension pre-I/O check, deterministic `Ambiguous` path ordering, and JSON -> YAML -> TOML group precedence independent of registration order.
- **`kyo-test-prop` laws in `modules/config` (JVM, Scala.js, Scala Native):**
  - `MixedFormatLaws`: empty-table value identity on tables, table-merge associativity, right-bias of scalar-over-object and object-over-scalar, null-overlay idempotence, provenance monotonicity under pure table/`Append`/`MergeByKey` merges and stale-origin elimination on scalar replacement, redaction idempotence & non-mutation, and cross-format equivalence.
  - `NestedBindingLaws`: generated nested products, `Vector`/`Chunk`, `Map`, and finite `Double` round-tripping through `ConfigCodec` and preserving deep defaults and leaf origins.
- **`modules/acceptance` (`cucumber-scala`, JVM):**
  - `mixed_config.feature` tagged with `@j1.parse`, `@j1.precedence`, `@j1.bind-nested`, `@j1.redact`, `@j1.discover-mixed`, `@j1.diagnose-deep` and `@R69`–`@R74` (NOT tagged `@tck`, leaving the 33 frozen cases untouched).

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Hand-written YAML/TOML/JSON5 parsers diverge on edge cases | Cross-check `TomlFormat` against `org.tomlj` in `lander` tests; cover upstream parser test vectors (YAML 1.2 core schema, anchors/aliases, strict mode, JSON5 comments/trailing commas/numbers, TOML dotted/quoted keys, arrays of tables, multiline strings) and property laws. |
| Alias expansion DoS (Billion Laughs) or deep nesting crashes | Enforce bounded `maxDepth = 64`, `maxNodes = 100_000`, `maxAliasExpansions = 10_000`, and cyclic-alias rejection with hostile regression tests. |
| Breaking additions to closed enums (`Value`, `ConfigValue`, `DecodeError`, `ConfigError`) | Audit and update every exhaustive match across all sbt modules under `-Werror`, and preserve `JsonInput`, `TomlConfig`, and `BrowserToml` contracts untouched. |
| Windows ARM64 Scala Native linker lacks `pthread.lib` locally | Verify `Test/compile` across all Native projects locally and document the local link limitation clearly; Linux CI (`ci-ok`) executes full Native test binaries. |

## Migration Plan

1. Add portable formats, merge policies, rank-ordered `ConfigNode`, redaction, `Value.Secret`, nested binding/`DecodePath`, and `FormatLayers`/`MixedDiscovery` in `moon-lander-config`, updating exhaustive matches and `Reports.configuration`.
2. Add black-box TCK contracts in `moon-lander-config-tck`, property laws in `moon-lander-config`, JVM `ConfigLoader` in `modules/lander`, and Cucumber-Scala BDD scenarios in `modules/acceptance`.
3. Update `openspec/port.yaml`, `PORTING.md`, and `website/docs/journeys/` with verified mixed-format evidence and Priorities 2 & 3 handoff notes.
4. Rollback is a single PR revert since all existing flat-record, `Discovery`, `ProjectPlan`, `TomlConfig`, and `BrowserToml` entry points remain intact.

## Planning review

An independent adversarial review (`Adversarial Plan Reviewer`, fresh read-only context) evaluated the initial proposal, specs, design, and tasks and returned **does not hold** with 1 P0, 7 P1, and 3 P2 findings. Every finding was folded into the revised artifacts above with explicit blocking verification in `tasks.md`:

| Finding | Correction in revised design/spec | Closure check |
| --- | --- | --- |
| P0: `Binding.root`, multi-level `DecodeError`, `Reports.field` crash on root/quoted keys, unranked `Append` provenance, missing `root` accessor | Added `DecodePath`, `DecodeError.Nested`, `ConfigError.DecodeAt`, safe `Reports.configuration`, `ConfigNode.rankedOrigins`, and `root` on `LayeredSnapshot`/`ProjectSettings`/`MixedConfig` | Task 3.1 & 5.1 (`BindingTest`, `NestedBindingContract`, `ReportsTest`) |
| P1: `JsonInput` decimal change broke `TypedContract` R10; `BrowserToml` scope conflict | Kept `JsonInput`, `TomlConfig`, and `BrowserToml` untouched; scoped `Value.Decimal` to new portable formats | Task 1.2 & 3.2 (`configTckJVM/testFull`, `browser/testFull`) |
| P1: Parse-time null-stripping broke `{env: null}`, `{env: "prod", debug: null}`, duplicate keys, and scalar-base preservation | Introduced internal `ParsedValue` retaining `Null` through duplicate detection, secret validation, and overlay | Task 1.2 & 2.1 (`MixedFormatTest`, `MixedFormatContract`) |
| P1: `RecordCodec`, `Option[Child]`, `Vector[Child]`, and `Map[String, Child]` bypassed recursive defaults/origins | Added internal `decodeWithDefault`/`collectOrigins` on `ConfigDecoder` and `ConfigNode.fromValueWithOrigins` | Task 3.1 & 5.1 (`BindingTest`, `NestedBindingContract`) |
| P1: Missing `Value.Secret` broke `SecretSyntax.None`, `[logging.file]`, arrays, and custom R16 decoders | Added `Value.Secret(SecretRef)`, matched upstream `secret.mbt` nested-table rule, and added central `acceptsSecret` gate | Task 2.1 & 3.1 (`RedactionTest`, `MixedFormatContract`, `NestedBindingContract`) |
| P1: YAML alias expansion lacked node/expansion budget (Billion Laughs) | Added `maxDepth = 64`, `maxNodes = 100_000`, `maxAliasExpansions = 10_000`, and cyclic-alias rejection | Task 1.2 (`YamlFormatTest` Billion Laughs & cycle tests) |
| P1: `Json5Format` numeric coercion diverged from TOML/YAML; edge cases unspecified | Standardized lexeme-based int/float parsing across all 3 formats, rejected int overflow & JSON5 duplicates, bounded `Double` exact-int conversion to `2^53` | Task 1.2 & 5.1 (`MixedFormatContract` cross-format numeric matrix) |
| P1: `Redaction.redact` missed `ConfigNode`, sequences, and fragment validation | Added `ConfigNode.toValue`, `Redaction.redact(node, policy)`, sequence recursion, and `RedactionPolicy` smart constructor | Task 2.1 (`RedactionTest`, `MixedFormatContract`) |
| P2: `FormatExtension` casing, `Ambiguous` ordering, `MixedDiscovery` boundary | Lowercase-normalized `FormatExtension`, fixed layout-then-extension `Ambiguous` order, standalone `MixedDiscovery` | Task 4.1 & 5.1 (`FormatLayersTest`, `FormatLayersContract`) |
| P2: `MergeByKey` edge cases & `MixedFormatLaws` wording | Validated every layer on `MergeByKey` with typed scalar keys & recursive item merge; scoped laws accurately | Task 1.2 & 2.1 (`MixedFormatLaws`, `MixedFormatContract`) |
| P2: Missing error/API signatures, R15/R57 leak guard, hardcoded path in `tasks.md` | Specified all 8 new `ConfigError` cases and value-free rule; removed hardcoded local path from `tasks.md` | Task 5.1 & 6.1 (sentinel leak tests & `mise run validate`) |

## Implementation review

An independent code review (`Independent Code Reviewer`, fresh read-only context) evaluated the implementation against `CODING_STANDARDS.md`, `.agents/factory/profile.md`, `.agents/factory/local.md`, and OpenSpec R69–R74 and reported 3 P1, 6 P2, and 3 P3 findings. All 12 findings were resolved before syncing/archiving:

| Finding | Correction | Closure check |
| --- | --- | --- |
| P1 #1: `SchemaConfig` blindly merged payload-bearing enum defaults | Made `overlayTyped` inspect `schema.structure`, merging only `Structure.Type.Product` records while replacing `Sum`/`Mapping`/`Collection` | `NestedBindingTest`, `NestedBindingContract` (`Active(2)` -> `Standby("backup")`) |
| P1 #2: `SchemaConfig` eagerly rejected secrets in undeclared keys and recorded extra-key origins | Moved secret gating into read-time `ConfigNodeReader` (bypassed by `skip()`) and recorded only visited leaf origins | `NestedBindingTest` (`TlsOnly` with undeclared `{ env = "OTHER_TOKEN" }`) |
| P1 #3: `ConfigLoader.discover` listed directories before validating `FormatLayers` | Added preflight `layers.validateAgainst(registry)` before any `Files.list` call | `ConfigLoaderTest` (closed Jimfs proves zero filesystem I/O) |
| P2 #4: `SecretRef` exposed unchecked raw constructors | Replaced with `sealed trait SecretRef` + `private[config]` case classes + checked smart constructors (`SecretRef.env`/`file`/`command`/`keyring`) | `RedactionTest` boundary checks |
| P2 #5: `YamlFormat` flow nesting and non-string keys | Tracked `[`/`{` depth in `FlowCursor.parseItem` and routed unquoted flow keys through `parseKeyString` covering all YAML 1.2 core non-string scalars | `MixedFormatTest` (`{ a: &x [1, 2], b: *x }` and `{ 1: a }` / `True: a` / `1.5: a`) |
| P2 #6: Recursive null-only tables fabricated empty tables in `ParsedValue.toValue` | Shared `ParsedValue.isAllNull` across `toValue`, `toValueMap`, and `ConfigNode.overlayParsed` | `MixedFormatTest` (nested null-only tables omitted while `{}` preserved) |
| P2 #7: Quoted paths fabricated `"secret"`/`"list"` in `InvalidSecret`/`MergeKey` | Switched `InvalidSecret` and `MergeKey` to carry exact `DecodePath` | `RedactionTest` & `MixedFormatTest` (`"us.east"`) |
| P2 #8: `ConfigNodeReader.captureValue()` dropped enclosing `DecodePath` | Preserved `pathSteps` and `originsSink` in `captureValue()` | `NestedBindingTest` (`mode.Fixed.delayMs`) |
| P2 #9: Missing smart constructor & boundary tests | Added boundary tests for `ParsePosition`, `MergeKeyName`, `FormatRegistry`, `ConfigLoader.loadFiles`, and `ConfigDecoder[Double]` negative/non-finite bounds | `MixedFormatTest`, `NestedBindingTest`, `ConfigLoaderTest` |
| P3 #10: `FormatGroup`/`FormatLayers`/`RedactionPolicy` lacked structural equality | Switched to `final case class ... private (...)` | `FormatLayersTest` & `RedactionTest` |
| P3 #11: YAML `---\n...\n---` multi-doc, synthetic node charging, strict float suffixes | Called `checkTrailingDocuments()` after `---\n...`, charged `MaxNodes` in synthetic collections, rejected `d`/`D`/`f`/`F` float suffixes and `1e500` overflow | `MixedFormatTest` |
| P3 #12: `tasks.md` checkboxes and verification evidence | Ticked tasks and recorded verification evidence after passing final gates | `tasks.md` & `mise run validate` |
