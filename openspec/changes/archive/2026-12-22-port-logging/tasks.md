# Tasks

## 1. Tracer: one event from a nested category wrapper to a kept category on every layer

- [x] 1.1 Change `modules/logging/src/main/scala/moonrockz/lander/logging/Logger.scala` and `Event.scala` for CAT-1 and CHK-1, and add `LoggingParityTest.scala` with the groups R305, R308, R314 to R318 and R325. Verify with `sbt "loggingJVM/testFull"` that the existing `LoggerTest` still passes.
- [x] 1.2 Add `modules/acceptance/src/test/resources/features/log_events.feature` tagged `@j1 @logging`, `LogEventSteps.scala`, and the coverage check in `CucumberAcceptanceTest.scala`, leaving `features/tck/` untouched. Verify with `sbt "acceptance/testFull"`.

## 2. Event values, errors and text

- [x] 2.1 Add `LogError`, the level methods with a `Throwable`, `LogEvent.property` and `Property.of` (ERR-1), and change `Format.scala`, `ConsolePayload.scala`, `ConsoleContract.scala` and `ConsoleDemo.scala` to the new error type. Add the groups R307, R309 to R313, R319, R321 and R326. Verify with `sbt "loggingJVM/testFull; loggingTckJVM/testFull; lander/testFull; browserExample/compile"`.
- [x] 2.2 Lay out decimal numbers the same way on each target in `TextEncoding.scala` (NUM-2) with the group R320. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"` that both targets report the same count and 0 failed.

## 3. Levels, filters, prefixes and switches

- [x] 3.1 Add the `Level` order, `LevelFilter.default`, `Render[LevelFilter]`, `FilterRules.resolve`, `withRule`, `rules`, `fromLevel` and `off`, `Logger.minLevel`, `LevelSwitch` and the fan-out copy (LVL-1, FAN-1), with the groups R306, R322 and R324. Verify with `sbt "loggingJVM/testFull"`.
- [x] 3.2 Add `CategoryPrefixRule` and `FilterError` with the pinned messages (PFX-1), move the quoting rules to `modules/core/src/main/scala/moonrockz/lander/core/Quoted.scala`, and add `QuotedTest.scala` and the group R323. Verify with `sbt "coreJVM/testFull; coreJS/testFull; loggingJVM/testFull; loggingJS/testFull"`.
- [x] 3.3 Add `LoggingParityLaws.scala` with the seven laws of EVD-2. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"` and check that the `kyo-test` line counts the new leaves.
- [x] 3.4 Seed faults in `Event.scala`, `Logger.scala` and `TextEncoding.scala` one at a time (category overwrite, level check of a write, prefix length, prefix range, shortest prefix, number thresholds, context order and others) and run `sbt "loggingJVM/testFull"` for each. Verify that each fault fails at least one test and that the sources are restored.

## 4. Records without the status change

- [x] 4.1 Update the Purpose of `openspec/specs/logging/spec.md`. Add the J1.14 evidence table, the scenario with no Scala equivalent, the Scala additions and the differences in API shape to `PORTING.md`, and the PAR-2 reading to its `ported` rule. Add the guide `website/docs/journeys/log-events.md` and update `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md`, `website/docs/architecture/testing-and-tcks.md` and `website/sidebars.ts`. Keep `logging` at `partial` in `openspec/port.yaml`. Verify with `mise run validate` and `mise run check:docs`.

## 5. Strict verification, review and the status change

- [x] 5.1 Run an adversarial review of this change and an independent code review of the diff, and fix each confirmed finding. Run `mise run format` and the local gate (`mise run lint`, `mise run validate`, `mise run build`, `mise run test:jvm`, `mise run test:js`, `mise run check:docs`). Verify that each command exits 0 and that `loggingJVM` and `loggingJS` report the same leaf count.
- [x] 5.2 Push the branch, open the pull request on top of the `time-limits` pull request with the `ci:js` and `ci:native` labels, and wait for the Scala.js and Scala Native slices. Verify that `loggingNative` reports the same leaf count as `loggingJVM` with 0 failed in the CI log.
- [x] 5.3 After 5.2 is green, set `logging` to `ported` in `openspec/port.yaml` and name the CI run in `PORTING.md`. Verify with `mise run validate` and a second green run of the three slices.

## Workflow follow-up

- Sync the delta into `openspec/specs/logging/spec.md` and archive `port-logging` when groups 1 to 5 pass.
- Do not merge without approval.
