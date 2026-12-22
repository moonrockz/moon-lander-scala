# openrpc-documents Specification

## Purpose

Provide a portable, zero-I/O Scala 3 model of OpenRPC `1.3.2` and `1.4.x` documents with draft-07
schemas: exact-number RFC 8259 JSON, source-preserving CST and ownership-checked value edits,
explicit zero-I/O reference resolution, five-facet profiled validation with pruned pinned
metaschemas and structured findings, canonical/pretty writing, and bounded fallible Kyo
`Structure.Value` interop across JVM, Scala.js, and Scala Native.

## ADDED Requirements

### Requirement: R160 Independent versioned OpenRPC module

The library SHALL support OpenRPC `1.3.2` and `1.4.x` documents across JVM, Scala.js, and Scala
Native with zero I/O and no dependency on `ujson`, `kyo-core`, `hosting`, `mediator`, `actors`,
`eventing`, `signalr`, `hubs`, or `auth`, keeping document `openrpc` versions distinct from
`info.version` and enforcing explicit `JsonLimits` so oversized or truncated checks report
`LimitExceeded` and `Coverage.Incomplete` without overflowing the stack.

#### Scenario: J4.2.read R160 Supported versions retain distinct document and service versions

- **WHEN** a caller reads and writes documents with `openrpc` equal to `1.3.2`, `1.4.0`, and `1.4.12` and `info.version` equal to `2026-10-21`
- **THEN** all documents preserve both version fields unchanged on JVM, Scala.js, and Scala Native

#### Scenario: J4.2.read R160 Unsupported or malformed versions remain inspectable in CST

- **WHEN** valid JSON has `openrpc` equal to `2.0.0`, `1.2.6`, or `1.4.01`
- **THEN** the CST preserves the exact source and typed lowering reports `UnsupportedVersion` without mutating the source

#### Scenario: J4.2.validate R160 Configured depth and finding limits bound execution explicitly

- **WHEN** JSON input exceeds `maxDepth` or validation exceeds `maxFindings`
- **THEN** parsing fails with `LimitExceeded` without stack overflow, and validation preserves any already-computed `Failed` facet while marking truncated non-failed facets `Incomplete` with `LimitExceeded`

### Requirement: R161 Checked immutable domain values and exact JSON numbers

The library SHALL provide checked immutable domain values (`DocumentVersion`, `MethodName`,
`ComponentKey`, `ExtensionName`, `ErrorCode`, `JsonPointer`, `UriReference`, `JsonNumber`) that
preserve arbitrary valid RFC 8259 numeric tokens without binary float rounding, enforce
`maxNumberLength` and zero-mantissa short-circuiting, prevent duplicate-key `JsonValue.Obj`
construction, and reject invalid inputs with typed diagnostics.

#### Scenario: J4.2.write R161 Exact numeric tokens survive round-trip and compare mathematically

- **WHEN** schemas, examples, error data, and extensions contain `9007199254740993`, `0.10000000000000000001`, `1e400`, `-0.00`, and `0e99999999999999999999`
- **THEN** reading and writing retain every exact token while exact numeric comparison distinguishes adjacent large integers and equates `1`, `1.0`, and `1e0` as well as `-0.00` and `0e99999999999999999999`

#### Scenario: J4.2.read R161 Invalid domain values fail with typed diagnostics

- **WHEN** a caller parses a number from `01`, an error code from `1.5`, an extension name from `vendor-data`, or a pointer from `/bad~2escape`
- **THEN** parsing returns a typed `JsonDiagnostic` and constructs no valid domain value

### Requirement: R162 Strict source-preserving JSON CST and checked value edits

The reader SHALL parse strict RFC 8259 JSON into a source-preserving `CstDocument` with value-only
`NodeId`s bound to their owning `CstDocument` and a `SourceMap` of UTF-16 spans and 1-based
line/column positions, SHALL reproduce the exact input string, SHALL reject duplicate decoded
object keys during lowering while preserving the CST, and SHALL support checked value span
replacement (`replaceValue`) that enforces `maxSource` safely and rejects stale or foreign `NodeId`s.

#### Scenario: J4.2.read R162 Source text and duplicate decoded keys remain visible

- **WHEN** input contains CRLF, custom whitespace, `\u006eame` alongside `name`, and non-normalized numbers
- **THEN** `CstDocument.reproduce` equals the exact original text and AST lowering reports `DuplicateKey` referencing both decoded locations

#### Scenario: J4.2.edit R162 Checked value replacement preserves surrounding text and rejects stale nodes

- **WHEN** a caller replaces one extension value in a parsed document, then retries with the old `NodeId` on the new CST
- **THEN** the first edit updates only that value span and recomputes the source map while the stale node attempt fails with `StaleNode`

#### Scenario: J4.2.read R162 Non-JSON syntax fails at its offending span

- **WHEN** input contains comments, trailing commas, or a second trailing root value
- **THEN** reading fails with `SyntaxError` carrying the offending UTF-16 span

### Requirement: R163 Complete presence-preserving OpenRPC AST and canonical writing

The AST SHALL cover all OpenRPC `1.3.2` and `1.4.x` objects, inline-or-reference sites (retaining
`ReferenceObject` siblings), all component categories (rejecting `$ref` entries inside
`components.*` and mutually exclusive `Example` `value`/`externalValue`), and presence distinctions
without inserting defaults. `OpenRpc.write` SHALL emit deterministic canonical or pretty JSON with
UTF-16 sorted keys and reject unpaired UTF-16 surrogates.

#### Scenario: J4.2.write R163 Full OpenRPC model and presence distinctions survive write and read

- **WHEN** a document includes contact, license, external docs, server variables, tags, links, examples, pairings, all seven component categories, explicit `false` flags, absent vs empty collections, and an absent `result` alongside a method whose `result` schema is `{"type":"null"}`
- **THEN** canonical writing and re-reading preserve every field, presence distinction, and array order without inserting defaults

#### Scenario: J4.2.write R163 Unpaired UTF-16 surrogates are rejected on write

- **WHEN** a string value contains an unpaired UTF-16 surrogate code unit
- **THEN** `OpenRpc.write` fails with `InvalidValue` instead of emitting invalid Unicode JSON

### Requirement: R164 Lossless extensions, instance data isolation, and bounded Kyo `Structure.Value` interop

The library SHALL retain arbitrary exact JSON under `x-*` extensions, treat Error Object `data` and
literal example values strictly as instance data rather than schemas or references, allow explicit
validation of extension-held schemas, and provide iterative fallible conversion to and from Kyo
`Structure.Value` that cleanly rejects non-JSON variants, non-finite numbers, out-of-range
exponents, and duplicate map keys.

#### Scenario: J4.2.read R164 Literal `$ref` in error data or extensions is never resolved

- **WHEN** an Error Object `data` or `x-vendor` extension contains `{"$ref":"https://example.invalid/instance"}`
- **THEN** reading, validation, and writing preserve the object unchanged without requiring an external resource

#### Scenario: J4.2.schema R164 Extension-held schema can be validated explicitly

- **WHEN** a caller submits a schema stored inside an `x-smithy-error-data` extension to `OpenRpc.validateSchema`
- **THEN** the validator evaluates the schema at the supplied document path and base URI

#### Scenario: J4.2.read R164 Bounded Kyo Structure.Value conversion handles valid JSON and rejects non-JSON values

- **WHEN** a caller converts valid exact JSON to and from Kyo `Structure.Value`, and also attempts conversion of `Double.NaN` or an out-of-range exponent `1e99999999999999999999`
- **THEN** representable JSON values round-trip cleanly while non-finite or out-of-range values return a typed `JsonDiagnostic`

### Requirement: R165 Draft-07 schema-document validation, `$ref` sibling short-circuiting, and dialect gating

The library SHALL model boolean and object draft-07 schemas, check `$schema` dialect first
(accepting `http`/`https` draft-07 URIs with or without `#`, else `Incomplete`/`UnsupportedDialect`),
ignore sibling keywords when draft-07 `$ref` is present, validate draft-07 keywords and ECMA-262
regex syntax without instance execution, and isolate literal data in `default`/`const`/`enum`/
`examples`.

#### Scenario: J4.2.schema R165 Invalid draft-07 keywords and regex patterns are diagnosed

- **WHEN** a schema contains `multipleOf: 0`, `enum: [1, 1.0]`, `required: [1]`, empty `allOf`, or an invalid regex pattern in `patternProperties`
- **THEN** schema validation fails with `InvalidSchema` or `WrongType` at the offending keyword pointer

#### Scenario: J4.2.schema R165 Literal schema keywords, `$ref` siblings, and unsupported dialects are handled accurately

- **WHEN** a schema has properties named `default` and `examples` alongside literal `$ref` values inside `default`/`examples`, a `$ref` schema carries an ignored sibling keyword, and another schema declares draft 2020-12
- **THEN** the property subschemas are validated, literal `$ref` data and draft-07 `$ref` siblings are ignored without error while preserved raw, and the 2020-12 schema marks the schema facet `Incomplete` with `UnsupportedDialect`

### Requirement: R166 Pure zero-I/O RFC 3986, RFC 6901, and plain-name `$id` reference resolution

The library SHALL resolve OpenRPC and schema `$ref`s purely against the document and explicit
`ResourceSet` (`Resource.schemaRoots`, `Document.asResource`) using RFC 3986 resolution,
single-pass UTF-8 fragment decoding, RFC 6901 pointers, and nested draft-07 `$id` scopes
(including `#anchor`), permitting recursive schema cycles while diagnosing missing, conflicting,
wrong-kind, or cyclic references with zero I/O.

#### Scenario: J4.2.schema R166 Escaped pointers, single-pass percent-decoding, nested `$id` scopes, and recursive schemas resolve cleanly

- **WHEN** a document uses escaped pointer tokens (`~0`, `~1`), percent-encoded pointer fragments (`#/a%2Fb` vs `#/a%252Fb`), nested `$id` scopes with plain-name `#anchor`, and a recursive `#/components/schemas/Node` reference
- **THEN** closed validation resolves every edge with `references == Passed` and no infinite expansion

#### Scenario: J4.2.schema R166 Missing external resources stay Incomplete in report and block closed validation

- **WHEN** a `$ref` points to an external URI not present in `ResourceSet`, and later that resource is supplied explicitly
- **THEN** without the resource both `validate` and `validateClosed` produce the exact same report with `UnavailableResource` and `references == Incomplete` while `validateClosed` returns `document == None`, and with the resource both resolve with zero I/O

### Requirement: R167 Structured five-facet validation with explicit profiles

Validation SHALL report separate `Coverage` for `Model`, `SchemaDocument`, `References`,
`Normative`, and `Artifact`, enforce OpenRPC `1.3.2` vs `1.4.x` normative rules and pinned
metaschema `Artifact` checks, downgrade ONLY the frozen three-item `Discrepancy` list under
`MetaschemaCompatibility`, and emit deterministically sorted findings with UTF-16 spans, `related`,
and `chain`.

#### Scenario: J4.2.validate R167 Profile divergence on optional parameter before required and non-downgraded 1.3.2 Link.name

- **WHEN** a `1.3.2` document declares an optional parameter before a required parameter and omits `server.name`, while another omits `link.name`
- **THEN** `MetaschemaCompatibility` downgrades `ParameterOrder` and `ServerNameOmitted` to `Warning` while keeping omitted `link.name` as `Error` in both profiles

#### Scenario: J4.2.validate R167 Semantic errors and non-BMP UTF-16 positions agree deterministically

- **WHEN** a document has duplicate resolved method names, duplicate exact integer error codes (`1000` and `1e3`), or a missing link target after a non-BMP character
- **THEN** validation reports deterministically sorted findings with exact UTF-16 spans, 1-based line/column positions, and related locations

### Requirement: R168 Profile-gated closed validation

`OpenRpc.validate` SHALL return only a `ValidationReport`, while `OpenRpc.validateClosed` SHALL
return the exact same `ValidationReport` plus `Some(ValidatedDocument)` ONLY when `model`,
`schemas`, and `references` pass AND the selected profile's required facets pass (`normative ==
Passed` for `Specification`; `normative == Passed && artifact == Passed` for
`MetaschemaCompatibility`), never excusing unrelated semantic errors.

#### Scenario: J4.2.validate R168 Artifact disagreement distinguishes Specification from MetaschemaCompatibility

- **WHEN** a closed OpenRPC `1.3.2` document uses a prose-valid `externalValue` example that fails the pinned artifact rule
- **THEN** `Specification` closed validation returns `Some(ValidatedDocument)` while retaining `artifact == Failed` in its report, and `MetaschemaCompatibility` returns `None`

#### Scenario: J4.2.validate R168 Semantic errors block ValidatedDocument under both profiles

- **WHEN** a document contains duplicate resolved method names or duplicate exact integer error codes
- **THEN** neither `Specification` nor `MetaschemaCompatibility` closed validation returns a `ValidatedDocument`
