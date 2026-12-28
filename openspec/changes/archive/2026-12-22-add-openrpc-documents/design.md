# Design

## Context

Upstream `moonrockz/moon-lander` (`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`) implements
`pkgs/openrpc` as an independent, zero-I/O OpenRPC `1.3.2`/`1.4.x` library containing exact-number
JSON + CST, domain types, draft-07 schema document validation, pure RFC 3986/6901 + plain-name
`$id` reference resolution, complete typed OpenRPC AST, and five-facet profiled validation with
pruned pinned metaschemas.

`moon-lander-scala` uses Scala 3.9, sbt 2, and Kyo `1.0.0-RC7` (`kyo-schema-json`, `kyo-test`,
`kyo-test-prop`) across JVM, Scala.js, and Scala Native without adding external `ujson`
dependencies to new modules.

## Goals / Non-Goals

- **Goals:**
  - Keep `moon-lander-openrpc` completely pure and independent (depends ONLY on `moon-lander-core`
    and `kyo("kyo-schema-json")`, no `ujson`, no `kyo-core`, no I/O, no network/filesystem access).
  - Preserve exact arbitrary-precision JSON number spellings (`9007199254740993`,
    `0.10000000000000000001`, `1e400`, `-0.00`), exact CST source reproduction, ownership-checked
    value-only CST span edits with stale-node rejection, duplicate decoded key detection with both
    spans, and lossless `x-*` extensions / `ReferenceObject` siblings / instance data.
  - Provide complete presence-preserving OpenRPC `1.3.2` and `1.4.x` typed AST, draft-07 schema
    document validation with dialect gating and `$ref` sibling ignoring, pure zero-I/O RFC 3986 +
    RFC 6901 + plain-name `$id` reference resolution over explicit `ResourceSet`, five-facet
    profiled validation (`Specification` vs `MetaschemaCompatibility`) including pruned pinned
    1.3.2 and 1.4 metaschema `Artifact` checks, and profile-gated `ValidatedDocument`.
  - Provide pluggable cross-platform `Test[Any]` black-box TCK contracts in `moon-lander-openrpc-tck`,
    `kyo-test-prop` algebraic laws, and JVM Cucumber-Scala user-journey BDD scenarios.
- **Non-Goals:**
  - `openrpc-rollout` (publication pipeline, public-registry verification, Smithy adapter).
  - External HTTP/file fetching of `$ref` targets or execution of document-controlled expressions.
  - Runtime JSON Schema instance validation against payloads (this module validates schema
    *documents* only).

## Decisions

### ORPC-1. Owner — zero-I/O independent dependency surface with bounded Kyo `Structure.Value` interop

`moon-lander-openrpc` depends ONLY on `core` and `kyo("kyo-schema-json")` (in `build.sbt`,
`.settings(libraryDependencies += kyo("kyo-schema-json"))` MUST precede
`.jsSettings(kyoTestJsSettings)` so `checkKyoDependencies` applies JS CLDR/TZDB exclusions). It
imports no `ujson`, no `kyo-core`, and no `hosting`, `mediator`, `actors`, `eventing`, `signalr`,
`hubs`, or `auth`. All parsing, lowering, editing, reference resolution, validation, and writing
are pure total functions returning `Result[E, A]` or typed reports (`ReadResult`,
`ValidationReport`, `ClosedValidation`).

Because OpenRPC requires exact-number token preservation (`1.0` != `1` in source spelling, `1e400`
without overflow, `-0.00` preserved) and source-preserving CST spans, `moon-lander-openrpc` defines
its own immutable exact JSON layer (`JsonNumber`, `JsonValue`, `CstDocument`) and provides
**bounded, fallible, iterative** bridging (`JsonValue.toStructureValue(limits)` /
`JsonValue.fromStructureValue(v, limits)` returning `Result[JsonDiagnostic, ...]`) to Kyo's
`Structure.Value` (`kyo-schema-json`). Conversion is intentionally *not* claimed lossless for
non-canonical numeric spellings (`-0.00`, `1.0` vs `1`, `1e0`) or extreme exponents outside
`BigDecimal`'s 32-bit scale range; out-of-range exponents, non-finite `Double` (`NaN`/`Infinity`),
`null` strings, non-string or duplicate `MapEntries` keys, and non-JSON variants (`VariantCase`,
`Bytes`, `Instant`, `Duration`) fail cleanly with typed `JsonDiagnostic` (`InvalidNumber`,
`LimitExceeded`, `InvalidValue`, `DuplicateKey`).

### ORPC-2. Call — exact arbitrary-precision `JsonNumber`, duplicate-free `JsonValue.Obj`, and ownership-checked RFC 8259 CST

```scala
final case class Span(start: Int, end: Int) derives CanEqual
final case class Position(line: Int, column: Int) derives CanEqual

final class NodeId private[openrpc] (val index: Int, private[openrpc] val owner: AnyRef):
  override def equals(that: Any): Boolean = ...
  override def hashCode: Int = ...
object NodeId:
  given CanEqual[NodeId, NodeId] = CanEqual.derived

final class JsonNumber private[openrpc] (val token: String):
  def numericKey: String
  def numericEqual(other: JsonNumber): Boolean
  def numericCompare(other: JsonNumber): Int
  def isInteger: Boolean
  override def equals(that: Any): Boolean = ... // exact token equality ("1" != "1.0")
  override def hashCode: Int = token.hashCode
object JsonNumber:
  given CanEqual[JsonNumber, JsonNumber] = CanEqual.derived
```

- `JsonNumber.parse(token: String, limits: JsonLimits = JsonLimits.Default): Result[JsonDiagnostic, JsonNumber]`
  enforces `limits.maxNumberLength` (`DiagnosticCode.LimitExceeded`) and strict RFC 8259 number
  grammar (`-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?`), rejecting `null`, `""`, `"01"`,
  `"+1"`, `".5"`, `"1."`, `"1e"`.
- Normalization checks for all-zero mantissas (`0`, `-0.00`, `0e99999999999999999999`) **before**
  parsing the exponent and short-circuits directly to `(false, "0", BigInt(0))`, avoiding `BigInt`
  exponent DoS on zero mantissas. Non-zero exponents strip an optional leading `'+'` before
  `BigInt(...)` so cross-platform parsing is uniform.
- `JsonValue.Obj` has a `private[openrpc]` primary constructor; callers construct objects via
  checked `JsonValue.obj(fields: Vector[(String, JsonValue)])` returning
  `Result[JsonDiagnostic, JsonValue.Obj]` so no duplicate-key object can ever be forged.
  `JsonValue.deepEquals(other, numeric: Boolean, limits: JsonLimits): Result[JsonDiagnostic, Boolean]`
  uses an explicit iterative stack bounded by `limits.maxDepth` and a node comparison budget
  (`numeric = true` uses `numericEqual` for draft-07 `enum` uniqueness; `numeric = false` uses
  exact token equality for resource identity checks).
- `CstDocument` stores `source: String`, `sourceId: Option[String]`, an identity object
  `private[openrpc] val owner: AnyRef`, value-only `Vector[CstNode]` (where each member's key and
  `keySpan: Option[Span]` live on its value node, so `NodeId` can never target a member key span),
  and `SourceMap` mapping decoded `Vector[String]` paths to every `SourceLocation` (including
  duplicate decoded keys such as `"name"` and `"\u006eame"`).
- `CstDocument.replaceValue(node: NodeId, replacement: JsonValue, format: WriteFormat, limits: JsonLimits): Result[JsonDiagnostic, CstDocument]`
  verifies `(node.owner eq this.owner) && node.index >= 0 && node.index < nodes.length` (else
  `DiagnosticCode.StaleNode`), renders `replacement` under `limits`, performs an overflow-safe
  source-size check (`rendered.length > limits.maxSource - kept` -> `LimitExceeded`), splices the
  exact value span, and re-parses with `(sourceId, limits)`.
- Parsing, lowering, writing, `deepEquals`, `Structure.Value` bridging, schema indexing, and
  artifact evaluation ALL use explicit iterative stacks bounded by `JsonLimits` (`maxSource =
  8_388_608`, `maxNodes = 100_000`, `maxDepth = 256`, `maxNumberLength = 4_096`, `maxFindings =
  256`) so deeply nested inputs never overflow the stack on JVM, Scala.js, or Scala Native.
- `ExactJson.write(value, format, limits)` sorts object keys by UTF-16 code units, preserves exact
  `JsonNumber` tokens and array order, emits minimal RFC 8259 string escapes, and rejects unpaired
  UTF-16 surrogates with `DiagnosticCode.InvalidValue`.
- Every `opaque type` and `final class` (`DocumentVersion`, `MethodName`, `ComponentKey`,
  `ExtensionName`, `JsonNumber`, `NodeId`, `ValidatedDocument`, `CstDocument`) provides
  `given CanEqual[T, T] = CanEqual.derived`.

### ORPC-3. Call — checked immutable domain identifiers and presence-preserving OpenRPC AST

- `DocumentVersion`: accepts exact `"1.3.2"` or `"1.4." + nonNegIntWithoutLeadingZero` (`"1.4.0"`,
  `"1.4.12"`), rejecting `"1.2.6"`, `"2.0.0"`, `"1.4.01"`, `null`, and empty text with
  `DiagnosticCode.UnsupportedVersion`.
- `MethodName` (non-empty), `ExtensionName` (`"x-"` prefix), `ComponentKey` (`parse` checks
  `^[a-zA-Z0-9.\-_]+$`; `fromWire` preserves non-conforming wire keys with `isConforming: Boolean`
  so reading succeeds and `1.3.2` `Normative` validation flags `InvalidValue`), `ErrorCode` (wraps
  `JsonNumber` where `isInteger == true`, comparing numerically via `numericEqual` so `1000` and
  `1e3` are recognized as duplicate error codes).
- `ReferenceObject` retains `ref: UriReference` AND its full raw `JsonValue.Obj` (preserving any
  sibling properties or `x-*` extensions across `read -> write` so `Artifact` validation sees
  disallowed siblings).
- `InlineOrRef[+A]` models every OpenRPC reference site (`Method`, `ContentDescriptor`, `Example`,
  `ExamplePairing`, `Link`, `ErrorObject`, `Tag`). Reusable entries inside `components.*` tables
  reject `$ref` objects during decode (`WrongType`).
- `Example` enforces mutual exclusion between `value` and `externalValue` during decode (`WrongType`
  at `externalValue`).
- Complete immutable AST (`Document`, `Info`, `Contact`, `License`, `Server`, `ServerVariable`,
  `Method`, `ParamStructure`, `ContentDescriptor`, `Example`, `ExamplePayload`, `ExamplePairing`,
  `Link`, `ErrorObject`, `Tag`, `ExternalDocumentation`, `Components` with all 7 categories plus
  historical `1.3.2` `examplePairingObjects`) retains the exact underlying `JsonValue.Obj`
  alongside typed accessors, preserving absent vs explicit-false booleans, absent vs empty
  collections, absent `result` vs a `result` whose schema is `{"type":"null"}` (note: JSON
  `"result": null` fails decoding with `WrongType`), arbitrary `x-*` extensions, and unknown
  additional fields without inserting defaults.
- `Document.asResource(uri, aliases = Vector.empty, limits = JsonLimits.Default)` constructs a
  `Resource` whose `schemaRoots` cover every schema position in the typed document (`methods[*].params[*].schema`,
  `methods[*].result.schema`, `components.schemas.*`, `components.contentDescriptors.*.schema`),
  leaving error `data`, `examples`, and `x-*` extensions opaque.

### ORPC-4. Call — draft-07 `SchemaDoc`, `$ref` sibling short-circuiting, and literal-data isolation

```scala
enum SchemaDoc derives CanEqual:
  case BoolSchema(value: Boolean)
  case ObjectSchema(raw: JsonValue.Obj)
```

- Retains every keyword, annotation, unknown keyword, and exact JSON value losslessly.
- **Dialect gating first:** Accepts all four draft-07 `$schema` URIs:
  - `http://json-schema.org/draft-07/schema`
  - `http://json-schema.org/draft-07/schema#`
  - `https://json-schema.org/draft-07/schema`
  - `https://json-schema.org/draft-07/schema#`
  (or omitted `$schema`). Any other `$schema` string preserves the raw schema and reports
  `Information(UnsupportedDialect)` -> `Coverage.Incomplete`. Non-string `$schema` reports
  `Error(WrongType)`.
- **Draft-07 `$ref` sibling short-circuit:** After dialect checking, if a draft-07 schema object
  contains `"$ref"`, draft-07 semantics ignore all sibling keywords in **both** `$id` scope
  indexing and draft-07 keyword validation (while preserving the raw `JsonValue.Obj` losslessly).
- Validates draft-07 keyword shapes iteratively:
  - `multipleOf`: exact numeric value strictly `> 0` (`1e-400` valid, `0` / `-0.0` / `-1` invalid).
  - Non-negative integer bounds (`minLength`, `maxLength`, `minItems`, `maxItems`, `minProperties`,
    `maxProperties`): `isInteger && numericCompare(0) >= 0`.
  - `enum`: non-empty array with mathematically unique elements (`JsonValue.deepEquals(..., numeric = true, limits)`
    so `[1, 1.0]` fails; bounded by comparison budget).
  - `required`: array of unique strings (empty array `[]` is valid per draft-07).
  - `type`: one valid `SimpleType` string OR a non-empty array of unique `SimpleType` strings.
  - `items`: subschema OR non-empty array of subschemas (tuple validation).
  - `dependencies`: object whose values are either a subschema or an array of unique strings.
  - `allOf`/`anyOf`/`oneOf`: non-empty arrays of subschemas; `not`/`if`/`then`/`else`/
    `additionalItems`/`properties`/`patternProperties`/`additionalProperties`/`contains`/
    `propertyNames`/`definitions`: subschema positions.
  - `pattern` and `patternProperties` keys: validated by a pure cross-platform ECMA-262 syntax
    validator (no reliance on JVM `java.util.regex.Pattern`).
- Literal-data isolation: `default`, `const`, `enum`, `examples`, and `x-*` extension payloads are
  NEVER walked as schemas or `$ref`s, while properties *named* `"default"`, `"examples"`, or
  `"x-vendor"` inside `properties: { ... }` ARE validated as subschemas. Callers can explicitly
  validate an extension-held schema via `OpenRpc.validateSchema(schema, path, resources, base, limits)`.

### ORPC-5. Call — pure zero-I/O RFC 3986 + RFC 6901 + plain-name `$id` reference resolution

- `JsonPointer.parse(text, limits)` enforces strict RFC 6901 (`""` or leading `/`, `~0` -> `~`,
  `~1` -> `/`, rejecting `~2`, trailing `~`, or limit breaches).
- `UriReference.parse(text, limits)` parses RFC 3986 URI references (`scheme`, `authority`, `path`,
  `query`, `fragment`), implements RFC 3986 §5.2 relative resolution (`base.resolve(ref)` with dot
  segment removal), and supports fragment classification (`ReferenceFragment`):
  - `WholeResource` (absent or empty fragment `""`)
  - `PointerFragment(pointer)` (fragment starting with `/`, percent-decoded in a **single pass**
    from `%XX` to UTF-8 bytes with strict UTF-8 decoding **before** splitting on `/` and unescaping
    `~1`/`~0`, so `#/a%2Fb` -> `["a","b"]`, `#/a%252Fb` -> `["a%2Fb"]`, `#/a~1b` -> `["a/b"]`;
    malformed `%` escapes or invalid UTF-8 sequences fail with `InvalidReference`)
  - `IdentifierFragment(name)` (draft-07 plain-name `$id` identifier such as `#foo`, matched
    against `^[A-Za-z][A-Za-z0-9._:-]*$` after single-pass UTF-8 percent-decoding).
- `Resource(uri, document, aliases = Vector.empty, schemaRoots = Vector.empty)` and `ResourceSet`
  supply explicit immutable external documents with zero I/O. Document `base` URI MUST be absolute
  and fragment-free (else `InvalidReference`); conflicting resource content at the same `base` URI
  or colliding `$id` identifiers report `ConflictingIdentifier`.
- Distinct reference diagnostic codes:
  - `UnavailableResource` (Information -> `Coverage.Incomplete`) when an external absolute URI is
    not registered in `ResourceSet`.
  - `MissingBaseUri` (Information -> `Coverage.Incomplete`) when a relative non-fragment reference
    has no base URI.
  - `UnresolvedReference` (Error -> `Coverage.Failed`) when a local pointer or identifier does not
    exist inside an available resource.
  - `ConflictingIdentifier` (Error -> `Coverage.Failed`) on colliding base URI or `$id` target.
  - `ReferenceCycle` (Error -> `Coverage.Failed`) on OpenRPC reference-only cycles.
  - `WrongType` (Error -> `Coverage.Failed`) when a resolved OpenRPC `$ref` target does not match
    the expected object kind.
- Schema `$ref` resolution indexes nested draft-07 `$id` scopes iteratively (only within
  `schemaRoots`, ignoring `$id` inside `$ref`-sibling objects or literal data) and permits
  recursive schema graphs (`Node -> next -> #/components/schemas/Node`) via visited-site cycle
  breaking without infinite expansion.

### ORPC-6. Call — five-facet profiled validation, exact 1.3.2/1.4.x parity, and profile-gated `ValidatedDocument`

```scala
enum Coverage derives CanEqual { case Passed, Failed, Incomplete }
enum ValidationProfile derives CanEqual { case Specification, MetaschemaCompatibility }
enum Severity derives CanEqual { case Error, Warning, Information }
enum Phase derives CanEqual { case Model, SchemaDocument, References, Normative, Artifact }
enum Discrepancy derives CanEqual {
  case OptionalParameterBeforeRequired, ServerNameOmitted, LicenseNameOmitted
}
```

- Exact `1.3.2` vs `1.4.x` `Normative` rules matching pinned upstream `normative.mbt`:
  - Version field tables: `1.3.2` excludes `Document.$schema` and `Components.examplePairings`;
    `1.4.x` excludes `Tag.summary`, `ExamplePairing.summary`, `Example.externalValue`, and
    `Components.examplePairingObjects`. Unknown non-`x-*` fields are `Warning(UnknownField)` in
    `Normative` (never failing `Normative`) and `Error(UnknownField)` in `Artifact`.
  - `1.3.2`: `Server.name` (`Discrepancy.ServerNameOmitted`) and `License.name`
    (`Discrepancy.LicenseNameOmitted`) are required in `Normative` and downgrade to `Warning` under
    `MetaschemaCompatibility`; **`Link.name` is required in `Normative` with NO `Discrepancy` tag**
    (stays `Error` in both profiles); `ComponentKey` grammar `^[a-zA-Z0-9.\-_]+$` is a `Normative`
    error (`InvalidValue`) only in `1.3.2`.
  - `1.4.x`: `Server.name`, `License.name`, and `Link.name` are optional; `Example.name` and
    `Example.value` are required in `Normative` (`MissingField`); no `Normative` component key
    grammar (enforced by `Artifact` `[0-z]+`).
  - Uniqueness & links: unique resolved method names (`DuplicateName`), unique resolved parameter
    names per method (`DuplicateName`), optional parameter before required (`ParameterOrder` with
    `Discrepancy.OptionalParameterBeforeRequired`), unique exact integer error codes per method
    (`DuplicateErrorCode`, so `1000` and `1e3` collide), and `Link.method` targeting a known
    method (`UnknownMethod` when `methodsComplete == true`, or `Information(UnsupportedCheck)` when
    an unresolved method `$ref` made `methodsComplete == false`).
- `Artifact` facet embeds the pruned pinned OpenRPC `1.3.2` (release `1.14.9`) and `1.4`
  (commit `876aa30e341f7669f5ba261e89520a5fc3057038`) metaschemas and evaluates them iteratively
  against the document JSON, enforcing exact pinned metaschema rules (`additionalProperties: false`,
  required fields, `$ref` siblings, `[0-z]+` component keys, `1.3.2` inline `Example.value`, etc.).
- Full `Finding` metadata (`diagnostic`, `severity`, `phase`, `location(resource, path, span, sourceId)`,
  `related`, `chain`, `expectedField`, `discrepancy`, `version`, `profile`) sorted deterministically
  by `(resourceKey, comparePaths(numeric array indices "2" < "10", UTF-16 tokens), code.toString,
  span.start, message)`.
- Truncation semantics: `Failed` facets are computed **before** truncating at `limits.maxFindings`;
  any non-failed phase with omitted findings receives an `Information(LimitExceeded)` marker and
  becomes `Coverage.Incomplete`.
- `OpenRpc.validateClosed(...)` returns `ClosedValidation(report, document: Option[ValidatedDocument])`
  where **`report` is identical to `OpenRpc.validate(...)`** (preserving `references == Incomplete`
  on missing external resources or base URIs) and `ValidatedDocument` (which retains `document`,
  `report`, `profile`, `version`, and `resources: Vector[UriReference]`) is produced ONLY when:
  - `report.model == Passed && report.schemas == Passed && report.references == Passed`, AND
  - under `Specification`: `report.normative == Passed` (retaining any `artifact` findings in
    `report`);
  - under `MetaschemaCompatibility`: `report.normative == Passed && report.artifact == Passed`.

### ORPC-7. Call — pluggable cross-platform `Test[Any]` black-box TCKs, property laws, and BDD

Define `trait OpenRpcDriver` (with `OpenRpcDriver.Default` delegating to `OpenRpc.*`) so alternate
implementations can run the full conformance kit without hard-coding `OpenRpc.*`. Ship
`moon-lander-openrpc-tck` (`modules/openrpc-tck`, JVM + Scala.js + Scala Native) with three focused
reusable `Test[Any]` contracts (matching the pure zero-`Async` surface of `moon-lander-openrpc`),
each parameterized by `def driver: OpenRpcDriver`:
- `OpenRpcCodecContract`: exact-number round-trip, CST exact source reproduction, duplicate decoded
  key diagnostics with both spans, ownership-checked `replaceValue` value-only span preservation &
  stale-node rejection, presence preservation (absent vs false/empty, absent result vs `{"type":"null"}`
  result schema), UTF-16 canonical key ordering, unpaired surrogate rejection, and bounded fallible
  `Structure.Value` interop.
- `OpenRpcReferenceContract`: escaped RFC 6901 pointers, single-pass UTF-8 fragment percent-decoding,
  plain-name `$id` fragments, recursive component schema resolution, nested `$id` scopes, explicit
  external `ResourceSet` resolution vs `UnavailableResource`/`MissingBaseUri` (`Incomplete` in
  `report`, `None` from `validateClosed`), wrong-kind target & reference-only cycle diagnostics,
  and literal `$ref` isolation in error `data`, `default`/`const`/`enum`/`examples`, and `x-*`
  extensions.
- `OpenRpcValidationContract`: 1.3.2 vs 1.4.x version field tables & required rules (`Link.name`
  non-downgraded in 1.3.2, `Example.name`/`value` required in 1.4.x, `ComponentKey` 1.3.2 vs 1.4),
  draft-07 keyword, 4-URI dialect gating & `$ref` sibling short-circuiting, `Specification` vs
  `MetaschemaCompatibility` 3-item discrepancy downgrades, duplicate methods/params/exact integer
  error codes, missing link targets (including `UnsupportedCheck` when `methodsComplete == false`),
  UTF-16 spans with non-BMP prefix characters, limit truncation (`LimitExceeded` -> `Incomplete`),
  and profile-gated `ValidatedDocument` rules.

Plus `OpenRpcLaws` (`kyo-test-prop` in `modules/openrpc`) and `openrpc.feature` / `OpenRpcSteps`
(`cucumber-scala` in `modules/acceptance`).

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Binary floating-point drift or zero-exponent DoS on JSON numbers | `JsonNumber` checks `maxNumberLength`, short-circuits zero mantissas before exponent parsing, and compares exact decimal digits with `BigInt` exponents |
| Stack overflow on deeply nested JSON, schemas, or `Structure.Value` | Explicit iterative stacks bounded by `JsonLimits` (`maxDepth`, `maxNodes`, `maxFindings`) across parser, writer, `deepEquals`, bridging, schema index, and artifact evaluator |
| Regex syntax edge cases across JVM, Scala.js, and Scala Native | Pure cross-platform ECMA-262 syntax checker rather than platform `java.util.regex.Pattern` |
| Stale or key-span CST edits corrupting document source | Value-only CST nodes + `NodeId(index, owner)` identity check + overflow-safe `maxSource` check before re-parse |
| Scope creep into `openrpc-rollout` / external Ajv runner | Keep `openrpc-documents` at `status: partial` and `openrpc-rollout` at `not-started` in `openspec/port.yaml` with exact evidence and limits in `PORTING.md` |
