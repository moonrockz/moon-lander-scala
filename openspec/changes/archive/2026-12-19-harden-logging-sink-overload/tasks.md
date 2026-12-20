# Tasks

## 1. Harden Session Overload, Reentrancy, Observer, and Post-Timeout Drain

- [x] 1.1 Update `modules/logging/src/main/scala/moonrockz/lander/logging/Session.scala` and `modules/logging/src/main/scala/moonrockz/lander/logging/Logger.scala` to fix concurrent write+render `SinkCounts` accounting (`attempt` returning write outcome), add `Delivery.reentrant`, `Delivery.totalDropped`, optional `observer: SinkFailure => Unit < Sync = _ => ()` on `Session.open`, fiber-scoped `Session.activeSessions` (`kyo.Local`) for `notifyObserver` plus single-frame synchronized `activeThreads` for `admit` and `Logger.write` (`Throwable.toString`/lazy `Arg`, including `Logger.fanOut`), exact render-failure branch accounting, and `inFlight` + `frozen` settlement for immediate concurrent and post-timeout `drain`. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull; loggingNative/testFull"`.

## 2. Expand Black-Box Logging TCK and Property Laws

- [x] 2.1 Extend `modules/logging-tck/src/main/scala/moonrockz/lander/logging/tck/DeliveryContract.scala` with black-box virtual-time tests covering R76–R78 (stalled sink + healthy sibling count/byte overload with recovery, second-destination stall timeout with exact `SinkCounts`, failed-sink byte relief, concurrent write + render failure regression, partial/all render-fail + oversized/full combinations, observer/renderer/error-formatter/fanOut reentrancy and throwing observer isolation, and concurrent + subsequent `drain` after timed-out `close`), plus a JVM concurrency test in `modules/lander/src/test/scala/moonrockz/lander/SessionConcurrencyTest.scala` proving unrelated threads are not blocked or dropped while `observer` runs. Verify with `sbt "loggingJVM/testFull; loggingTckJVM/testFull; loggingTckJS/testFull; loggingTckNative/testFull; lander/testFull"`.
- [x] 2.2 Add `modules/logging-tck/src/test/scala/moonrockz/lander/logging/tck/DeliveryOverloadLaws.scala` (`kyo-test-prop`) proving per-sink count conservation (`confirmed + lost + unsettled == admitted`, `unsettled >= 0`, `admitted <= accepted`), session conservation (`accepted + full + oversized + rejected + reentrant == attempted` under exact open-session and post-close direct `receive` preconditions), strict FIFO sequence order, and bounded queue limits across JVM, Scala.js, and Scala Native. Verify with `sbt "loggingTckJVM/testFull; loggingTckJS/testFull; loggingTckNative/testFull"`.

## 3. Add Cucumber-Scala User-Journey Scenarios and Upstream Comparison Evidence

- [x] 3.1 Add `modules/acceptance/src/test/resources/features/logging_overload.feature` and step bindings in `modules/acceptance/src/test/scala/moonrockz/lander/acceptance/steps/LoggingOverloadSteps.scala` covering the J1.10 user-journey scenarios (`@j1.overload`, `@j1.reentrant`, `@j1.drain`). Verify with `mise run test:acceptance`.
- [x] 3.2 Record the verified pinned upstream `moonrockz/moon-lander` (`1b9e87dd`) `pkgs/logging-hosting-async/session` comparison (20/20 JS tests) and independent missing shared-kit reference cases in `PORTING.md`, `openspec/port.yaml`, `website/docs/journeys/observe.md`, and `website/docs/journeys/qualification.md`, keeping `conformance/lock.json` unchanged. Verify with `mise run port:status`, `mise run lint:tck`, and `mise run check:docs`.

## 4. Strict Verification, Code Review, and Delivery

- [x] 4.1 Run full `Strict` verification (`mise run format`, `mise run check`) and an independent read-only code review of the diff, fixing any confirmed findings; after committing the archived change, verify `mise run tck:compare` on the clean committed tree.

## Workflow follow-up

- Sync specs and archive `harden-logging-sink-overload` once tasks 1.1–3.2 pass `Strict` and code review.
- Commit, run `mise run tck:compare` on the clean committed tree, push the feature branch, and open a pull request against `main` without merging.
