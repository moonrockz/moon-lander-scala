# Tasks

## 1. Tracer: one plan from typed settings to a file action

- [x] 1.1 Add `RollingParityTest.scala` in `modules/logging/src/test/scala/moonrockz/lander/logging/` with the groups R338 to R343 and one leaf for each pinned test and README example. Add `Rolling.scala` in `modules/logging/src/main/scala/moonrockz/lander/logging/` with the values of VAL-1, VAL-2, NAM-1, PLN-1 and RET-1, and the date functions of `UtcFormat` in `TextEncoding.scala`. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"`.
- [x] 1.2 Put `FileSet` and `Retention` in `FileSettings`, make the binder build the typed values (SET-1), and remove `Stem.Invalid` and `enum Rolling` from `Settings.scala`. Read the new values in `RollingWriter` in `modules/lander/src/main/scala/moonrockz/lander/JvmLogging.scala` (WRT-1). Verify with `sbt "loggingJVM/testFull; loggingTckJVM/testFull; lander/testFull"` and check that no expected failure text of `SettingsParityTest` changed.

## 2. Laws, feature and seeded faults

- [x] 2.1 Add `RollingLaws.scala` with the five laws of EVD-1, and the leaf and the law of `UtcFormat` in `TextEncodingTest.scala`. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"` and check that the `kyo-test` line counts the new leaves.
- [x] 2.2 Add `modules/acceptance/src/test/resources/features/rolling_plan.feature` tagged `@j1 @logging-sinks`, `RollingPlanSteps.scala` and the coverage check in `CucumberAcceptanceTest.scala`. Verify with `sbt "acceptance/testFull"`.
- [x] 2.3 Seed the faults of EVD-2 one at a time and run `sbt "loggingJVM/testFull"` for each fault of `Rolling.scala`, `TextEncoding.scala` and `Settings.scala`, and `sbt "lander/testFull"` for each fault of `JvmLogging.scala`. Verify that each fault fails at least one test and that the sources are restored.

## 3. Records

- [x] 3.1 Add the J1.17 evidence section to `PORTING.md` with the pinned tests, the Scala additions, the seeded faults and each difference between `RollingWriter` and the plan. Update the campaign section. Update the note of `logging-sinks` in `openspec/port.yaml` and keep the status `partial`. Add the guide `website/docs/journeys/rolling-plan.md` and update `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md`, `website/docs/architecture/testing-and-tcks.md` and `website/sidebars.ts`. Verify with `mise run validate` and `mise run check:docs`.

## 4. Strict verification and review

- [x] 4.1 Run `mise run format` and the local gate (`mise run lint`, `mise run validate`, `mise run build`, `mise run test:jvm`, `mise run test:js`, `mise run check:docs`). Verify that each command exits 0 and that `loggingJVM` and `loggingJS` report the same leaf count.
- [x] 4.2 Run an independent code review of the diff and fix each confirmed finding.
- [ ] 4.3 Push the branch, open the pull request with the `ci:js` and `ci:native` labels, and wait for the slices. Verify that `loggingNative` reports the same leaf count as the JVM with 0 failed in the CI log.

## Workflow follow-up

- Sync the delta into `openspec/specs/logging-sinks/spec.md` and archive `port-rolling-plan` when groups 1 to 4 pass.
- Put `RollingWriter` on `RollingState.plan` and `FileSet.retention` in the next slice, and decide each difference that `PORTING.md` lists.
- Keep `logging-sinks` at `partial` until the file and console sinks of each target and the failure type are ported.
- Do not merge without approval.
