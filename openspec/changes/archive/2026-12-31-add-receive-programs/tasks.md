# Tasks

## 1. Send three numbers and join for six

- [x] 1.1 Write the R581 and R585 finite actor tracer first in the public actors TCK and a tagged Cucumber-Scala journey under `modules/acceptance`. Confirm the missing public API is the reason the tracer fails.
- [x] 1.2 Model execution, closure and typed completion states before effects. In `src/test/scala`, prove terminal exclusivity, cancellation and cleanup precedence with `ReceiveStateLaws` using kyo-test-prop.
- [x] 1.3 Implement done, next, map and zipWith through the trampoline, fixed input and scoped launch. Verify 1, 2, 3 gives 6 in both runners and a fourth send reports closed. Add compile-time negative reads and positive controls.
- [x] 1.4 Add the finite example to a Docusaurus journey, sidebar and roadmap. Exercise the example in the TCK and verify the guide renders with `mise run check:docs`.
- [x] 1.5 Cover J212-3 with an R581 public TCK case typed against `RuntimeEvents`. Expose `ActorRuntime & ReceiveRuntime` on its runtime and the event hub. Verify `events.runtime.startReceive` compiles without casts, joins for 6 and emits Started then Ended(Completed) exactly once for the same reference address. Document the change for custom event providers.

## 2. Compose, stop and recover

- [x] 2.1 Add R582 and R589 TCK and Cucumber checks for asynchronous sequencing, recovery extent, count boundaries, stop and closure. Verify cancellation bypasses recovery, independent joins wait for cleanup and the first failure survives a cleanup error.
- [x] 2.2 Implement flatMap, zip, andThen, eval, recovery, closure, loop, receiveN and receiveAll. Use `ReceiveLaws` for map identity, associativity on finite inputs and fresh runs. Verify actor unit tests and TCK with `testFull`.
- [x] 2.3 Exercise R584 against all seven pinned stack rows, including 100,000 nested recovery frames and live loop messages. Verify exact totals on JVM, Scala.js and Scala Native and document stop, error and join behavior in the guide.

## 3. Select and replay a login

- [x] 3.1 Write R583, R585 and R586 public cases and Gherkin for the pinned login, skipped mail, new matches, throwing selectors, polling after close and capacity-one backpressure. Check leftover Noise values and FIFO order explicitly.
- [x] 3.2 Model test end policy, input cursor and mailbox read registration before adding effects. Prove oldest-match, duplicate identity, unchanged queue on failure, single wake and unselected order in `ReceiveSelectionLaws`.
- [x] 3.3 Implement projected select, poll and fixed Wait and Close modes. Verify no actor startup or real-time dependency, interrupted reader release, concurrent reuse and a stale candidate invalidated during selection with gated kyo-test cases.
- [x] 3.4 Document the login example and define receive, projection and completion terms in `CONTEXT.md`. Run the documented login in acceptance and check "ann:7" with both noise entries left.

## 4. Rehearse and enforce deadlines

- [x] 4.1 Add R585–R588 cases for the 10 ms read, 4,999 and 5,000 ms login, grouped deliveries, failed scripts, shared asks and skipped 60-second advance. For J212-4 keep two named capacity-one TCK cases. Verify "expired", "skip", "match" at 20 ms and "timed out", "queued 1", "A", "B" at 30 ms. Gate the latter before dequeue to read `actor.ref.queuedCount` with B still blocked.
- [x] 4.2 Model budgets, precise deadlines, script cursor and scoped work states before wiring effects. Use `ReceiveBudgetLaws` to verify elapsed wait conservation, outer ties, 10/12/5 ms nesting, 0.5 ms left after a 9.5 ms wake under a 10 ms limit, and residual advances across consecutive waits.
- [x] 4.3 Implement within and fixed Expire. For J212-2 retain full precision through alarm registration and check monotonic deadlines under the mailbox lock. With a controlled clock, gate the expiry callback and admit at and after the deadline for FIFO and select. Verify expiry wins, the next read gets the arrival once and the old callback cannot disturb a subsequent wait. Verify nonmatches never reset a budget, 60 ms of work costs none of a 30 ms limit and cancellation releases alarms.
- [x] 4.4 Implement grouped delivery, virtual advance and the explicit shared-clock barrier. For J212-1 keep a single registered ask pending through a partial advance. Test a single three-second advance, two plus one seconds, and exhaustion after two seconds. Assert one alarm while pending and none after completion, exhaustion or cancellation. Verify all seven pinned script rows plus termination during an advance. Exercise the split advance in Cucumber and document how to coordinate an external ask without sleeps.
- [x] 4.5 Map the source scenarios and runtime rows to named tests and actual target results in `PORTING.md`. Document Scala additions, callback access and the outstanding owner-scope failure difference. Verify `actors` stays partial in `openspec/port.yaml` with `mise run port:status` and the pinned source check.

## 5. Verify the integrated slice

- [x] 5.1 Run `mise run format`, `mise run openspec:validate` and the Strict `mise run check`. Confirm positive `testFull` counts for actors and actorsTck on JVM, Scala.js and Scala Native, JVM acceptance and the docs build.
- [x] 5.2 Obtain independent code review, resolve findings with regression evidence, repeat affected gates and verify the Mission Control delivery checkpoint and final diff.

## Workflow follow-up

- Sync the actors delta, archive the completed change, validate again and check convergence against fresh main.
- Capture Strict evidence for the delivery revision, compare the unchanged shared kit, and open a PR against main with cross-target CI. Leave merging to the owner.
