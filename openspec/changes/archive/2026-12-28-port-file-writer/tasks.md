# Tasks

## 1. Tracer: one record from the port to a file

- [x] 1.1 Add `MemoryFiles.scala` and `FileWriterParityTest.scala` in `modules/logging/src/test/scala/moonrockz/lander/logging/` with the groups R344 to R349 and one leaf for each of the 17 pinned tests. Add `FileWriter.scala` in `modules/logging/src/main/scala/moonrockz/lander/logging/` with the values of PRT-1, FLT-1 and WRT-1, and `FileSet.after` in `Rolling.scala` (WRT-3). Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"` and check that the two targets report the same leaf count.
- [x] 1.2 Replace `RollingWriter` in `modules/lander/src/main/scala/moonrockz/lander/JvmLogging.scala` with the adapter of JVM-1. Update `FileDeliveryTest` only where WRT-2 makes an expectation wrong. Verify with `sbt "loggingTckJVM/testFull; lander/testFull"`.

## 2. Contract, law, feature and seeded faults

- [x] 2.1 Add `FileIoContract.scala` in `modules/logging-tck/src/main/scala/moonrockz/lander/logging/tck/` (TCK-1), the test dependency of `lander` on `loggingTck.jvm` in `build.sbt`, and `JvmFileIoTest.scala` in `modules/lander/src/test/scala/moonrockz/lander/`. Verify with `sbt "lander/testFull"`.
- [x] 2.2 Add `FileWriterLaws.scala` with the law of EVD-1. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"`.
- [x] 2.3 Add `modules/acceptance/src/test/resources/features/file_writer.feature` tagged `@j1 @logging-sinks`, `FileWriterSteps.scala` and the coverage check in `CucumberAcceptanceTest.scala`. Verify with `sbt "acceptance/testFull"`.
- [x] 2.4 Seed the faults of EVD-2 one at a time. Verify that each fault fails at least one test and that the sources are restored.

## 3. Records

- [x] 3.1 Add the J1.18 evidence section to `PORTING.md` with the pinned tests, the removed differences, the Scala additions, the pinned rows that are not ported and the seeded faults. Update the J1.17 section and the campaign section. Update the note of `logging-sinks` in `openspec/port.yaml` and keep the status `partial`. Add the guide `website/docs/journeys/file-writer.md` and update `website/docs/journeys/rolling-plan.md`, `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md`, `website/docs/architecture/testing-and-tcks.md` and `website/sidebars.ts`. Verify with `mise run validate` and `mise run check:docs`.

## 4. Strict verification and review

- [x] 4.1 Run `mise run format` and the local gate (`mise run lint`, `mise run validate`, `mise run build`, `mise run test:jvm`, `mise run test:js`, `mise run check:docs`). Verify that each command exits 0 and that `loggingJVM` and `loggingJS` report the same leaf count.
- [x] 4.2 Run an independent code review of the diff and fix each confirmed finding.
- [x] 4.3 Push the branch, open the pull request with the `ci:js` and `ci:native` labels, and wait for the slices. Verify that the `Scala Native` slice passes, and that `loggingNative` reports the same leaf count as the JVM with 0 failed in the WSL run, because the CI log prints no count for each project.

## Workflow follow-up

- Sync the delta into `openspec/specs/logging-sinks/spec.md` and archive `port-file-writer` when groups 1 to 4 pass.
- Add a file system adapter for Scala.js on Node.js and for Scala Native, and run `FileIoContract` and the three pinned ownership tests there.
- Port the typed failure of the session report, so a `FileFault` reaches the report as a value.
- Keep `logging-sinks` at `partial` until the file and console sinks of each target and the failure type are ported.
- Do not merge without approval.
