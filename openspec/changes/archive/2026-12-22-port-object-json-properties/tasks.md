# Tasks

## 1. Tracer: one named record from an event to a decoded file

- [x] 1.1 Add `ObjectJsonParityTest.scala` in `modules/logging/src/test/scala/moonrockz/lander/logging/` with a first leaf that asserts the JSON text of each value of VAL-1, and the groups R333, R334, R335 and R337. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"`.
- [x] 1.2 Add `NamedProperties` in `modules/logging/src/main/scala/moonrockz/lander/logging/Format.scala` and read it from `Format.json` and `ConsolePayload.render` (NAM-2). Add `FileSettings.render` in `Settings.scala` and call it from the file destination in `modules/lander/src/main/scala/moonrockz/lander/JvmLogging.scala` (REN-1). Add the portable leaves of R336 to `ObjectJsonParityTest.scala`. Verify with `sbt "loggingJVM/testFull; loggingTckJVM/testFull; lander/testFull"`.
- [x] 1.3 Add `modules/lander/src/test/scala/moonrockz/lander/ObjectJsonFilesTest.scala` with the pinned acceptance program, the restart, the two context rows, the configured file and the comparison of names, markers and kept files of R336. Verify with `sbt "lander/testFull"`.

## 2. Laws, feature and seeded faults

- [x] 2.1 Add `ObjectJsonLaws.scala` with the two laws of EVD-1. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"` and check that the `kyo-test` line counts the new leaves.
- [x] 2.2 Add `modules/acceptance/src/test/resources/features/named_properties.feature` tagged `@j1 @object-json-properties`, `NamedPropertiesSteps.scala` and the coverage check in `CucumberAcceptanceTest.scala`. Verify with `sbt "acceptance/testFull"`.
- [x] 2.3 Seed the faults of EVD-2 one at a time and run `sbt "loggingJVM/testFull; lander/testFull"` for each. Verify that each fault fails at least one test and that the sources are restored.

## 3. Records

- [x] 3.1 Update the Purpose of `openspec/specs/object-json-properties/spec.md`. Add the J1.16 evidence table, the Scala forms of the upstream values and the open item of STA-1 to `PORTING.md`. Add the guide `website/docs/journeys/named-properties.md` and update `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md`, `website/docs/architecture/testing-and-tcks.md` and `website/sidebars.ts`. Keep `object-json-properties` at `partial` in `openspec/port.yaml` and update its note. Verify with `mise run validate` and `mise run check:docs`.

## 4. Strict verification and review

- [x] 4.1 Run an independent code review of the diff and fix each confirmed finding. Run `mise run format` and the local gate (`mise run lint`, `mise run validate`, `mise run build`, `mise run test:jvm`, `mise run test:js`, `mise run check:docs`). Verify that each command exits 0 and that `loggingJVM` and `loggingJS` report the same leaf count.
- [x] 4.2 Push the branch, open the pull request with the `ci:js` and `ci:native` labels, and wait for the slices. Verify that `loggingNative` reports the same leaf count as the JVM with 0 failed in the CI log.

## Workflow follow-up

- Sync the delta into `openspec/specs/object-json-properties/spec.md` and archive `port-object-json-properties` when groups 1 to 4 pass.
- Set `object-json-properties` to `ported` only after `logging-sinks` adds a file destination for Scala.js and Scala Native and the file suite passes there, or after the owner accepts the JVM-only destination in writing (STA-1).
- Do not merge without approval.
