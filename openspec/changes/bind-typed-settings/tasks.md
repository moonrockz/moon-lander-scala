# Tasks

## 1. Check one typed server record

- [x] 1.1 Start with a failing Cucumber-Scala journey in `modules/acceptance` for @j1.declare @R12 and @j1.bind @R11. Assert a real check process starts on defaults, then accepts one TOML port override. Verify the typed result and field origins through the public API. Strip inherited `CHECK_` variables case-insensitively before inserting fixture overrides. Test with `CHECK_SERVER__PORT=0` in the parent.
- [x] 1.2 Add a failing typed provider case to `config-tck`. Implement the first section projection, ConfigValue scalars, ConfigNode view and integer ConfigDecoder. Bind over a typed default without encoding it. Verify missing and supplied integer fields under `src/test/scala` and retain J1.1 text behavior.
- [x] 1.3 Add the JVM check command and an sbt launcher task using the existing host. Run the documented clean-directory example with trace on and off. Assert exit 0, the exact success line and one ordered lifetime.
- [x] 1.4 Add the example to Docusaurus and execute its commands. Verify the existing hello walkthrough still works unchanged.

## 2. Override fields without losing type or source

- [x] 2.1 Extend the R10 provider TCK for absent, empty, unknown-only and scalar sections, boolean false, signed integer bounds, parent replacement and both environment orders. Require lossless numeric token tests on all three targets before adopting the JSON reader.
- [x] 2.2 Implement typed TOML, direct environment and JSON object input. Verify 2^53 + 1, signed 64-bit extrema, overflow, quoted digits and fractions in adapter tests. Omit null object members recursively. Confirm the J1.1 marker view still passes its contract.
- [x] 2.3 Derive flat product decoders with a reusable field mapping, checked aliases and required or optional sections. Test invalid paths, duplicate aliases, missing members, wrong types, 32-bit overflow and ignored extras. Verify R11–R12 with the reusable contract, including wrong-type tables with two distinct sources and removal of overwritten origins.
- [x] 2.4 Add reproducible `BindingLaws` with `kyo-test-prop` for repeated reads, untouched defaults, winning origins and input-order independence. Run the laws on JVM, JS and Native.
- [x] 2.5 Add tagged shared Gherkin cases for the ir record, defaults and type errors. Include R10 null overlays with and without a base and an untouched sibling, plus R11 table errors before and after replacing a file leaf. Bind them through Cucumber-Scala and pinned MoonSpec and update the required IDs. Document explicit aliases and default priority with a working example.

## 3. Diagnose all invalid settings and retry

- [x] 3.1 Write R13 and R15 cases for valid, missing optional, non-text and malformed time limits. Implement the time-limit decoder. Verify the public errors omit the input and unknown token and retain the source and rule.
- [x] 3.2 Write R14 host and binding tests before implementing validation. Check zero validation calls on decode failure, a no-rule success, both port boundaries and neighbors, positive worker bounds, equal bounds and a reversed range.
- [x] 3.3 Implement checked domain construction and aggregated validation. Verify the invalid port plus reversed worker range yield exactly two failures with the three expected paths and origins and no command invocation.
- [x] 3.4 Extend shared cases with timeout binding and cross-field validation on explicitly supplied fields. Verify both runners agree on categories, affected paths and available sources. Keep Scala-only redaction and binding-default attribution checks separate.
- [x] 3.5 With `CHECK_SERVER__PORT=0` inherited by the parent, run a forked JVM with a malformed timeout, then invalid settings from two sources, then a corrected snapshot. Assert safe stderr, no events or stdout on exit 2, then one successful command on exit 0. Reproduce the recovery steps in Docusaurus.

## 4. Encode a record and read it back

- [x] 4.1 Add failing R16–R17 fixtures to `config-tck` with independent expected values. Compile and run derived records with a decode-only field and an encode-only field. Check typed defaults, safe opaque Port rejection and exact output without origins or extra keys.
- [x] 4.2 Extend `ConfigValue` with records and implement `ConfigNode.fromValue` and the independent `ConfigEncoder` using the existing field mapping. Test `map`, `emap` and `contramap` with custom opaque types. Verify exact integers, false, text, unit-bearing time limits and optional field omission.
- [x] 4.3 Add R18 cases before implementing `ConfigCodec`, `imap` and Scala 3 derivation. Verify a pair of custom field instances, a single field codec, shared aliases and rejected key collisions. Demonstrate the public API in Docusaurus with a compiled in-memory example.
- [x] 4.4 Add reproducible `ConfigCodecLaws` using `kyo-test-prop` on JVM, JS and Native. Check decode after encode for generated scalars, validated opaque values and records including None, Some, signed bounds and 2^53 + 1. Check equivalent time-limit spellings by decoded value. Exercise @j1.encode in Scala acceptance tests.

## 5. Confirm combined coverage

- [x] 5.1 Run `mise run format`, `mise run check` and the separate pinned MoonBit harness. Verify all original and new required IDs and demonstrate a missing or mismatched case fails in a disposable copy.
- [x] 5.2 Update coverage notes and the two existing spec purpose summaries to reflect the tested subset. Keep both capabilities partial and verify the manifest against the pinned clone and the synchronized specs.

## Workflow follow-up

- Follow the repository review and delivery checkpoints. Request JS, Native and TCK coverage when publishing. Archive after landing.

## Proposal review

Independent adversarial review of the J1.2 proposal against Scala
`a908387` and MoonBit `1b9e87dd` found three conditions for acceptance.
The verification below covers each condition.

| Finding | Specification or design correction | Required tests |
| --- | --- | --- |
| P1 JSON null could replace a winner | R10 ignores null object members recursively | 2.2 and 2.5 |
| P2 A rejected table could lose contributors | R11 and CFG-1 preserve surviving leaf origins | 2.3 and 2.5 |
| P2 Process tests could inherit operator settings | TCK-1 isolates the check process | 1.1 and 3.5 |

The independent codec reviewer (`codec_scope`) reviewed the added R16–R18
scope against Scala `a908387` and found no blockers. Reviewed SHA-256
prefixes were `6dad7b0d` (proposal), `0fe382fc` (design), `5a74c15d` (tasks
before this entry) and `45d11265` (binding delta). Strict OpenSpec validation
passed. Tasks 4.1–4.4 and 5.1 passed on JVM, Scala.js and Scala Native.


## Implementation verification

The J1.2 working tree against Scala `a908387` passed `mise run format`
and `CHECK_SERVER__PORT=0 mise run check` on Linux. The 17 project test
runs reported 125 passing tests and zero skips. Each target ran 15
configuration contract tests. The JVM process cases exercised recovery
and inherited environment isolation. The documentation build, both
launcher walkthroughs and the compiled Scala guide example passed.

Code review found that the first version of `ConfigDecoder.scala`
recognized a missing field by its error text. The typed
`DecodeError.MissingField` case and the R11 test in `TypedContract`
now check the section, missing member and contributing file on all targets.

With MoonBit `1.0.0-rc2+ca74ebe6d`, `bash scripts/tck/check-moonbit.sh ../moon-lander`
matched all 23 required IDs at `1b9e87dd`. This includes both null
overlay cases and both table provenance cases. In disposable copies,
removing the timeout ID failed the inventory comparison and changing
the duration to 91 seconds failed the timeout scenario. Both main specs
are synchronized and both manifest entries remain partial.

## Pull request review

[The empty-table finding](https://github.com/moonrockz/moon-lander-scala/pull/3#discussion_r4929918666)
on `c8ba923` reproduced in the R11 provider contract. The corrected resolver
falls back to the table origin only when no leaf contributes. The regression
covers empty sections, empty tables supplied for integers and in-memory
records without origins. The repeated strict check passed all 128 tests
across 17 project runs, including 16 configuration contract tests on each
target. Running check on `[server.port]` exited with status 2 and named
`check.toml` in the diagnostic.
