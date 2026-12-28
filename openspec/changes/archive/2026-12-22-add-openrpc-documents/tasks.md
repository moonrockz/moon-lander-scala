# Tasks

## 1. Build Wiring & Exact JSON / Domain Core (`moon-lander-openrpc`)

- [x] 1.1 Wire `openrpc` (`modules/openrpc`) and `openrpcTck` (`modules/openrpc-tck`) cross-projects (JVM, Scala.js, Scala Native, `CrossType.Pure`) in `build.sbt` — placing `kyo("kyo-schema-json")` before `.jsSettings(kyoTestJsSettings)`, adding `root.aggregate`, `acceptance.dependsOn(openrpc.jvm)`, `TestCountPlugin`, `checkTestCounts`, `kyo("kyo-test-api")` (zero `ujson`, zero `kyo-core`) — and add both modules to `.config/mise/config.toml` (`test:jvm`, `test:js`, `test:native`).
- [x] 1.2 Implement `ExactJson.scala` (`JsonNumber` exact arbitrary-precision normalization with `maxNumberLength` and zero-mantissa short-circuit, `JsonLimits`, `Span`, `Position`, ownership-checked `NodeId`, `DiagnosticCode`, `JsonDiagnostic`, `JsonValue` with private `Obj` constructor + checked `JsonValue.obj` + iterative `deepEquals`, bounded fallible iterative `Structure.Value` interop, explicit-stack strict RFC 8259 parser into value-only source-preserving `CstDocument` + `SourceMap`, overflow-safe checked `replaceValue` with `StaleNode` rejection, canonical/pretty UTF-16 sorted writer with unpaired surrogate rejection).
- [x] 1.3 Implement `Domain.scala` (`DocumentVersion` 1.3.2 & 1.4.x, `MethodName`, `ComponentKey` `parse`/`fromWire`, `ExtensionName`, exact integer `ErrorCode`, `Extensions`) and `Reference.scala` (RFC 6901 `JsonPointer`, RFC 3986 `UriReference` with §5.2 resolution and single-pass UTF-8 fragment percent-decoding into `WholeResource | PointerFragment | IdentifierFragment`, `ReferenceObject` retaining raw siblings, `InlineOrRef`, immutable `Resource` with `schemaRoots` / `ResourceSet`).

## 2. Draft-07 Schema, Complete OpenRPC AST & Five-Facet Validation

- [x] 2.1 Implement `SchemaDoc.scala` (boolean & object schemas, 4-URI draft-07 dialect check -> `UnsupportedDialect`/`Incomplete`, draft-07 `$ref` sibling short-circuiting in indexing & validation, iterative draft-07 keyword validation including exact `multipleOf > 0` and mathematically unique `enum`, cross-platform ECMA-262 regex syntax validation, literal-data isolation for `default`/`const`/`enum`/`examples`).
- [x] 2.2 Implement `Document.scala` (all OpenRPC 1.3.2 & 1.4.x objects retaining exact raw JSON, 7 component categories + 1.3.2 `examplePairingObjects` rejecting `$ref` entries inside `components.*`, `Example` mutual exclusion for `value` + `externalValue`, `Document.asResource`, `OpenRpc.read`, `OpenRpc.lower`, `OpenRpc.replaceValue`, `OpenRpc.write`).
- [x] 2.3 Implement `Validator.scala` and `ArtifactSchema.scala` (`Coverage`, `ValidationProfile`, `Severity`, `Phase`, `Discrepancy`, `FindingLocation`, `Finding` with `related`/`chain`/`expectedField`/`discrepancy`, `ValidationReport`, `ValidatedDocument` with `resources`, `ClosedValidation`, pure iterative `SchemaIndex` with `$id` plain-name/relative scopes & recursive schema handling, exact 1.3.2 vs 1.4.x `Normative` rules, pruned pinned 1.3.2/1.4 `Artifact` metaschema evaluator, upstream deterministic finding sort + pre-truncation `Failed` computation, `OpenRpc.validate`, `OpenRpc.validateClosed`, `OpenRpc.validateSchema`, and pluggable `OpenRpcDriver`).

## 3. Unit Tests, Property Laws, Black-Box TCKs & Acceptance BDD

- [x] 3.1 Add `OpenRpcUnitTest.scala` and `OpenRpcLaws.scala` (`kyo-test` + `kyo-test-prop`) in `modules/openrpc/src/test` covering exact numbers & zero-exponent DoS, CST round-trip & value-only edits, duplicate decoded keys, deep explicit-stack safety, draft-07 keywords/4-URI dialects/`$ref` siblings/regex, RFC 3986/6901 single-pass percent-decoding & plain-name `$id` scopes, 1.3.2 vs 1.4.x normative + artifact rules, finding limits/truncation, and fallible `Structure.Value` interop.
- [x] 3.2 Implement pluggable focused reusable black-box TCK contracts in `modules/openrpc-tck` (`OpenRpcCodecContract`, `OpenRpcReferenceContract`, `OpenRpcValidationContract`, all extending `Test[Any]` with `def driver: OpenRpcDriver`) and execute them across JVM, Scala.js, and Scala Native via `OpenRpcTckTest.scala`.
- [x] 3.3 Add `openrpc.feature` and `OpenRpcSteps.scala` in `modules/acceptance` (and register J4.2 / `R160`–`R168` assertions in `CucumberAcceptanceTest.scala`).

## 4. Docs, Parity, Review & Delivery

- [x] 4.1 Update `openspec/port.yaml` (`openrpc-documents` -> `partial`, `openrpc-rollout` remains `not-started`), `PORTING.md`, `website/docs/journeys/openrpc.md`, `website/docs/journeys/roadmap.md`, and `website/sidebars.ts`.
- [x] 4.2 Run independent code review, fix findings, run full `Strict` verification (`mise run check`, `mission-control-tools port check --source ../moon-lander`), sync/archive `add-openrpc-documents`, and open a PR to `main`.
