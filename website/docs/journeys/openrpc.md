---
sidebar_position: 15
---

# Read, edit, validate, and write OpenRPC documents (J4.2)

Tools and services targeting OpenRPC `1.3.2` and `1.4.x` need one portable, zero-I/O model that
keeps exact JSON numbers, raw source formatting, `x-*` extensions, presence distinctions, and
explicit reference boundaries across JVM, Scala.js, and Scala Native without adding `ujson` or
silently fetching external URLs.

Run `mise run test:acceptance` to execute the end-to-end journey in `openrpc.feature` (wired in
`OpenRpcSteps.scala`).

## Read into a source-preserving CST and apply checked edits

`OpenRpc.read` parses strict RFC 8259 JSON with an explicit iterative stack into a `CstDocument`
and attempts typed AST lowering into `Document`. Even when lowering fails (`DuplicateKey`,
`UnsupportedVersion`, `WrongType`), the exact parsed CST and `SourceMap` remain intact.

```scala
import moonrockz.lander.openrpc.*

val source =
  """{
    |  "openrpc": "1.4.0",
    |  "info": {"title": "Ledger", "version": "2026-10-21"},
    |  "methods": [],
    |  "x-vendor": 1.00
    |}""".stripMargin

val read = OpenRpc.read(source, Some("ledger.openrpc.json")).getOrThrow
val node = read.cst.sourceMap.first(Vector("x-vendor")).get.nodeId
val edited = OpenRpc.replaceValue(read.cst, node, JsonValue.Str("v2")).getOrThrow
```

`CstDocument.replaceValue` checks `NodeId` ownership against the exact owning `CstDocument`,
updates only the target value span while keeping surrounding whitespace and CRLF intact, enforces
`JsonLimits.maxSource` safely, and rejects stale or foreign node handles with
`DiagnosticCode.StaleNode`.

## Preserve exact numbers, presence, and bounded Kyo interop

`JsonNumber` keeps arbitrary valid RFC 8259 numeric tokens (`9007199254740993`,
`0.10000000000000000001`, `1e400`, `-0.00`, `0e99999999999999999999`) without binary floating-point
rounding or exponent expansion. Exact token equality (`equals`) distinguishes `1` from `1.0`, while
`numericEqual` and `numericCompare` compare exact decimal values.

For Kyo ecosystem interop, `JsonValue.toStructureValue` and `JsonValue.fromStructureValue` provide
bounded, fallible, iterative conversion to and from `kyo.Structure.Value` (`kyo-schema-json`),
cleanly rejecting non-finite `Double` values, out-of-range exponents, duplicate keys, and non-JSON
variants.

## Resolve references purely with zero I/O

External references are resolved exclusively against an explicit immutable `ResourceSet` using
RFC 3986 §5.2 resolution, single-pass UTF-8 fragment percent-decoding, RFC 6901 JSON Pointers, and
nested draft-07 `$id` scopes (including plain-name `#anchor` fragments). Literal data in Error
Object `data`, schema `default`/`const`/`enum`/`examples`, and `x-*` extensions is never walked as
schemas or references; extension-held schemas can be validated explicitly with
`OpenRpc.validateSchema`.

```scala
val extJson = ExactJson
  .parse("""{"definitions":{"ExtId":{"type":"string"}}}""")
  .flatMap(_.lower())
  .getOrThrow
val extUri = UriReference.parse("https://example.test/ext.json").getOrThrow
val resources = ResourceSet.create(Vector(Resource.schema(extUri, extJson).getOrThrow)).getOrThrow
```

## Evaluate five-facet profiles and gate closed validation

`OpenRpc.validate` evaluates five independent facets (`Model`, `SchemaDocument`, `References`,
`Normative`, `Artifact`) and sorts findings deterministically with UTF-16 spans, 1-based
line/column positions, `related`, and `$ref` `chain` locations.

- **`ValidationProfile.Specification`**: gates `OpenRpc.validateClosed` on `Model`,
  `SchemaDocument`, `References`, and `Normative` passing while keeping pinned metaschema
  `Artifact` findings visible in the report.
- **`ValidationProfile.MetaschemaCompatibility`**: downgrades **only** the frozen three recorded
  prose-vs-metaschema discrepancies (`OptionalParameterBeforeRequired`, `ServerNameOmitted`,
  `LicenseNameOmitted`) from `Error` to `Warning`, never excusing unrelated semantic errors (such
  as omitted `1.3.2` `Link.name`, duplicate methods, duplicate exact integer error codes, or
  missing link targets), and gates `ValidatedDocument` on `Artifact == Coverage.Passed` as well.

```scala
val closed = OpenRpc.validateClosed(
  document = edited.document.get,
  profile = ValidationProfile.Specification,
  resources = resources,
  sourceMap = Some(edited.cst.sourceMap)
)

val canonical: String = OpenRpc.write(edited.document.get, WriteFormat.Canonical).getOrThrow
```

## Verify an implementation with the TCK

Extend the pluggable cross-platform `Test[Any]` contracts in `moon-lander-openrpc-tck` with an
`OpenRpcDriver`:

- `moonrockz.lander.openrpc.tck.OpenRpcCodecContract` for versions, exact numbers, CST edits,
  presence preservation, `ReferenceObject` siblings, and canonical UTF-16 output.
- `moonrockz.lander.openrpc.tck.OpenRpcReferenceContract` for RFC 3986/6901 pointers, plain-name
  `$id` scopes, recursive schemas, explicit `ResourceSet` zero-I/O boundaries, and literal-data
  isolation.
- `moonrockz.lander.openrpc.tck.OpenRpcValidationContract` for five-facet 1.3.2 vs 1.4.x parity,
  profile divergence, non-BMP UTF-16 spans, and profile-gated `ValidatedDocument` proof tokens.
