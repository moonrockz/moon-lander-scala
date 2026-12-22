# Tasks

## 1. Tracer: one pinned rule from text to message on every layer

- [x] 1.1 Add `modules/core/src/test/scala/moonrockz/lander/core/TimeLimitParityTest.scala` with one group per requirement (R300 to R304) and one leaf per scenario of the delta, using the pinned values, without the comparison leaf. Verify with `sbt "coreJVM/testFull"` that the non-breaking space leaf and the message leaves fail and the other leaves pass.
- [x] 1.2 Change `modules/core/src/main/scala/moonrockz/lander/core/TimeLimit.scala`: the `White_Space` predicate (TXT-1) and the pinned messages with escaping (MSG-1). Verify that every leaf of 1.1 passes with `sbt "coreJVM/testFull"`.
- [x] 1.3 Add `modules/acceptance/src/test/resources/features/time_limit_text.feature` tagged `@j1 @core` with scenarios tagged `@j1.limit-text @R303`, and the message step in `CoreSteps.scala`, leaving `features/tck/` untouched. Verify with `mise run test:acceptance`.

## 2. Comparison, rendering and laws

- [x] 2.1 Add the comparison extensions (CMP-1) and `given Render[TimeLimit]` (TXT-2) with the "Equal values" leaf and a rendering leaf. Verify with `sbt "coreJVM/testFull; coreJS/testFull; coreNative/Test/compile"`.
- [x] 2.2 Add the ordering, totality, whitespace and message-escaping laws to `modules/core/src/test/scala/moonrockz/lander/core/CoreTypesLaws.scala`. Verify with `sbt "coreJVM/testFull; coreJS/testFull"` and check that the `kyo-test` line counts the new leaves.

## 3. Records without the status change

- [x] 3.1 Update the Purpose of `openspec/specs/time-limits/spec.md`. Add the rule for `ported`, the J1.13 evidence table and the list of API differences to `PORTING.md`. Add the guide `website/docs/journeys/time-limits.md` and update `website/docs/journeys/roadmap.md`, `website/docs/architecture/testing-and-tcks.md` and `website/docs/intro.md`. Keep `time-limits` at `partial` in `openspec/port.yaml`. Verify with `mise run validate` and `mise run check:docs`.

## 4. Strict verification, review and the status change

- [x] 4.1 Run `mise run format` and the local gate (`mise run lint`, `mise run validate`, `mise run build`, `mise run test:jvm`, `mise run test:js`, `mise run check:docs`). Run an independent code review of the diff and fix each confirmed finding. Verify that each command exits 0 and that `coreJVM` and `coreJS` report the same leaf count.
- [ ] 4.2 Push the branch, open the pull request with the `ci:js` and `ci:native` labels, and wait for the Scala.js and Scala Native slices. Verify that `coreNative` reports the same leaf count as `coreJVM` with 0 failed in the CI log.
- [ ] 4.3 After 4.2 is green, set `time-limits` to `ported` in `openspec/port.yaml` and name the CI run in `PORTING.md`. Verify with `mise run validate` and a second green run of the three slices.

## Workflow follow-up

- Sync the delta into `openspec/specs/time-limits/spec.md` and archive `port-time-limits` when groups 1 to 4 pass.
- Do not merge without approval.
