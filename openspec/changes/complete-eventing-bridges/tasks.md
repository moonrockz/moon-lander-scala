# Tasks

Tracking: GitHub issue `#37` (Wave J2.17).

## 1. The modules

- [x] 1.1 Move the sources into three modules with no change of behavior, move the pure members, `PublishPosition` and the outcome report to the base, and export the members (EVT-1, EVT-2). Give each module its isolation test with `typeChecks` (R650). Add the modules to `build.sbt`, `checkTestCounts`, the mise lists, `verify.sh` and `website/modules.ts`. Verify with `sbt "eventingJVM/testFull; eventingMediatorJVM/testFull; eventingActorsJVM/testFull; eventingTckJVM/testFull; acceptance/testFull"` and with `mise run lint`.

## 2. The base

- [x] 2.1 Write the tests of R651 to R657 with their pinned names, and see the ones with a gap fail.
- [x] 2.2 Add `EventCount`, the names, the texts and the levels, the properties, `EventLog.describe`, the disposition, the checked counts and the default backoff (EVT-6, EVT-9). In the same step change each producer, match and assertion in the other modules, the test kit and the acceptance steps. Verify with `sbt "eventingJVM/testFull; eventingJS/testFull; eventingNative/testFull"`, `sbt "Test/compile"` and the suites of 1.1.

## 3. The mediator part

- [x] 3.1 Write the tests of R658 to R663 with their pinned names.
- [x] 3.2 Add `withMetadata`, `publishAll` and the text of `PostCommitFailure`. Verify with the suites of `eventingMediator` and `eventingTck` on each target.

## 4. The actor part

- [x] 4.1 Write the states and the steps of the decider program and of the projection, and the one reason of an end, with their laws, before the effects (EVT-3, EVT-7).
- [x] 4.2 Run `spawn` on the receive program and add `receive` and the wider `fanOut` (R664 to R667). The cases of R107 stay unchanged and pass. Verify with the suites of `eventingActors` and `eventingTck` on each target.
- [x] 4.3 Add snapshots, the upcaster and the read batch size (EVT-4, R664, R670). Verify with the same suites.
- [x] 4.4 Add the reporter and `ActorReactions.projection`, and write the tests of R668 and R669 on the virtual clock. Interrupt the caller of `stop`, and close the scope at each gate around a terminal failure. Verify with the same suites.

## 5. The host

- [x] 5.1 Write the tests of R671 to R676, add the hosted records (EVT-6) and give `reactor` its missing parameters. Verify with the same suites.

## 6. The journey and the records

- [x] 6.1 Add the steps `@j217.decide` and `@j217.host` to `eventing.feature`: an order actor starts again from a snapshot, and a host stops with its checkpoint saved. Verify with `mise run test:acceptance`.
- [x] 6.2 Update the eventing guide, the module pages, the roadmap and the changelog with the table of names. Verify with `mise run check:docs`.
- [x] 6.3 Map the 54 pinned scenarios in the J2.17 section of `PORTING.md` and set the four capabilities to `ported`. Verify with `mise run validate`.

## 7. Evidence

- [x] 7.1 Put faults into the changed code, and see a test fail for each.
- [x] 7.2 Run the new timing and race tests 40 times on slow cores, with no failure.
- [x] 7.3 Run an independent code review and close its findings.
- [ ] 7.4 Run `mise run check` in a fresh clone with an empty cache, and `mise run tck:compare`.

## Workflow follow-up

- Do not merge without approval.
