# Tasks

## 1. Mixed-format vertical tracer bullet (R69–R70)

- [x] 1.1 Add core domain types (`ParsePosition`, `FormatExtension`, `ConventionRule`, `ConfigFormat`, `FormatRegistry`, `YamlProfile`, `MergeKeyName`, `MergePolicy`, `SecretSyntax`, `SecretRef`, `MergeOptions`, `RedactionPolicy`, `DecodePath`, `PathStep`) and extend `Value` (`Decimal`, `Secret`), `ConfigValue` (`Decimal`, `Sequence`), `DecodeError` (`Nested`, `SecretReference`), `ConfigNode` (`rankedOrigins`, `toValue`), `ConfigError` (`DecodeAt`, `Parse`, `InvalidRoot`, `UnsupportedYaml`, `UnsupportedFormat`, `ConventionPolicy`, `MergeKey`, `InvalidSecret`), and `Reports.configuration` safely under `-Werror`. Verify `mise run build` compiles JVM, Scala.js, and Scala Native cleanly.
- [x] 1.2 Implement pure portable `Json5Format`, `YamlFormat` (`Default` and `Strict`, with `maxDepth`, `maxNodes`, `maxAliasExpansions`, and cyclic-alias guards), and `TomlFormat` in `moon-lander-config` using internal `ParsedValue`, plus `MixedConfig` (scalar-over-object, object-over-scalar, null-only table overlay preservation, `Append` and `MergeByKey` with per-layer validation and rank-ordered provenance). Verify unit tests (including Billion Laughs, cyclic alias, CRLF positions, lexeme numbers, and 4-layer interleaved provenance) pass on `configJVM/testFull` and `configJS/testFull` while existing `TypedContract` (R10) stays untouched and green.

## 2. Display redaction and secret-reference isolation (R71)

- [x] 2.1 Implement pure `Redaction.redact` (`ConfigNode`, `Value`, and `ConfigValue`, recursing into sequences) with `RedactionPolicy`, and atomic `Value.Secret(SecretRef)` validation/isolation (matching upstream nested-table rules, rejecting `{env: null}` / `{command: 5}`, not misclassifying `{env: "prod", debug: null}`, honoring `SecretSyntax.None`). Verify `RedactionTest` and `MixedFormatLaws` (`kyo-test-prop`) pass on JVM and Scala.js.

## 3. Nested product, collection, map, and root binding (R72–R73)

- [x] 3.1 Extend `ConfigDecoder`, `ConfigEncoder`, `ConfigCodec`, `RecordDecoder`, `RecordEncoder`, `RecordCodec`, and `Binding` with nested products, `Vector[A]`/`List[A]`/`Chunk[A]` (with `ConfigNode.fromValueWithOrigins`), `Map[String, A]`, finite `Double` (exact integer bound `2^53`), `SecretRef` (central `acceptsSecret` gate covering custom R16 decoders and `Option[SecretRef]`), `Binding.root[A]`, `root: ConfigNode` on `LayeredSnapshot`/`ProjectSettings`/`MixedConfig`, deep nested default overlaying across `derives ConfigDecoder`/`derives ConfigCodec`/`Option[Child]`, deep leaf `Bound.origins`, and `DecodePath` (`service.tls.port`, `targets[1].level`, root & quoted keys), plus direct `kyo.Schema[A]` interop in `SchemaConfig`. Verify `BindingTest`, `ConfigCodecLaws`, `NestedBindingLaws`, and `ReportsTest` pass on JVM and Scala.js.
- [x] 3.2 Verify existing `JsonInput` (R10), `TomlConfig` (R1), and `BrowserToml` (R49–R58) contracts remain green without regressions by running `lander/testFull` and `browser/testFull`.

## 4. Ordered mixed-format conventions and JVM loader (R74)

- [x] 4.1 Implement `FormatGroup`, `FormatLayers`, and `MixedDiscovery` across `<app>.<ext>`, `.<app>/<app>.<ext>`, and `.config/<app>/config.<ext>` in `moon-lander-config` (deterministic layout-then-extension `Ambiguous` ordering, pre-I/O unregistered-extension check, group order independent of registration order), plus JVM `ConfigLoader` in `modules/lander` cross-checked against `org.tomlj`. Verify `FormatLayersTest` and `ConfigLoaderTest` pass.

## 5. Black-box TCK contracts, BDD acceptance, and documentation

- [x] 5.1 Add black-box `MixedFormatContract`, `NestedBindingContract`, and `FormatLayersContract` in `moon-lander-config-tck` (including sentinel value-free error checks) and wire them into `ConfigTest`. Verify `configTckJVM/testFull` and `configTckJS/testFull` execute all new leaves with non-zero counts.
- [x] 5.2 Add `modules/acceptance/src/test/resources/features/mixed_config.feature` and `MixedConfigSteps` covering `@j1.parse`, `@j1.precedence`, `@j1.bind-nested`, `@j1.redact`, `@j1.discover-mixed`, `@j1.diagnose-deep` (`@R69`–`@R74`) without altering the 33 frozen `@tck` cases. Verify `mise run test:acceptance` and `mise run tck:verify` pass.
- [x] 5.3 Update `openspec/port.yaml`, `PORTING.md`, and Docusaurus journey docs (`website/docs/journeys/qualification.md`, `website/docs/journeys/check.md`, `website/docs/journeys/roadmap.md`) with verified mixed-format evidence and handoff notes for Priorities 2 and 3. Verify `mise run validate` and `mise run check:docs` pass.

## 6. Integrated Strict verification

- [x] 6.1 Run `mise run format`, `mise run lint`, `mise run validate`, `mise run build`, `mise run test:jvm`, `mise run test:js`, `mise run check:docs`, and `mission-control-tools port check --source <moon-lander-clone>` (recording the local Windows ARM64 Scala Native `pthread.lib` link limitation alongside clean Native `Test/compile`). Record verification evidence in `tasks.md` before archiving.

## Verification evidence

Verified after completing independent adversarial plan review and independent code review fixes:

- `mise run format` & `mise run lint`: passed (`scalafmtCheckAll`, `scalafmtSbtCheck`, `checkKyoDependencies` with JMH excluded, `checkTestCounts`, `yamllint --strict`, `actionlint`, CI scripts, and `tck:verify` confirming 33 MoonSpec JS cases at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, kit `8aa722631473be5f657f02d7ba8c2670e91dfe71`).
- `mise run validate` & `mission-control-tools port check --source <moon-lander-clone>`: passed (18/18 OpenSpec items valid strictly, factory/openspec bundles OK, 56 port entries verified: `16 partial`, `33 not_started`, `7 out_of_scope`).
- `mise run build`: passed `Test/compile` cleanly under `-Werror` across all JVM, Scala.js, and Scala Native cross-projects.
- `mise run test:jvm`: 59 suites, 196 tests passed, 0 failed, 0 skipped (`coreJVM`: 7, `configJVM`: 50, `hostingJVM`: 9, `configTckJVM`: 26, `diagnosticsJVM`: 4, `loggingJVM`: 7, `loggingTckJVM`: 10, `hostingTckJVM`: 33, `lander`: 21, `acceptance`: 29).
- `mise run test:js`: 49 suites, 152 tests passed, 0 failed, 0 skipped (`coreJS`: 7, `configJS`: 50, `hostingJS`: 10, `configTckJS`: 26, `diagnosticsJS`: 4, `loggingJS`: 7, `loggingTckJS`: 10, `hostingTckJS`: 33, `browser`: 5).
- `mise run check:docs`: passed (`tsc` + `docusaurus build`).
- **Local Windows ARM64 Scala Native note:** `Test/compile` succeeds cleanly across all 8 Native cross-projects (`coreNative`, `configNative`, `hostingNative`, `configTckNative`, `diagnosticsNative`, `loggingNative`, `loggingTckNative`, `hostingTckNative`), while local `nativeLink` cannot complete on Windows ARM64 because `lld-link` cannot locate `pthread.lib`. Linux CI links and executes all Native test suites.

## Workflow follow-up

- Independent code review completed and all findings (#1–#12) resolved and documented in `design.md`.
- Sync specs, archive `harden-mixed-format-config`, push the branch, and open a PR against `main`.
