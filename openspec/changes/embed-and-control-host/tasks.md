# Tasks

## 1. Close one child and keep the parent running

- [ ] 1.1 Add a failing Cucumber-Scala journey in modules/acceptance with a parent that captures the control from a startup hook, waits for a suspended command, closes the child with code 7 and prints a parent-alive marker. Verify the failure identifies the missing behavior (R43).
- [ ] 1.2 Implement the smallest public control, Embedder cause and returning hosted entry in hosting. Wire the JVM example in lander. Verify the actual reason in a stop hook and the outcome, status 7 and a live parent in the scenario. Run the matching Docusaurus quick start (R43).
- [ ] 1.3 Add EnclosingContract to hosting-tck. Verify duplicate owner requests, an absent first code, values 0 and 255, earlier application requests, chronological writes of 3, 4, 5 and 9 on the new path alongside the unchanged J1.6 law, an earlier failure and two-service reverse cleanup. Document the precedence rules and exhaustive match change (R43–R44).

## 2. Isolate concurrent runs and foreign callbacks

- [ ] 2.1 Exercise both orderings of pending startup stop, readiness, command completion and owner stop using Kyo promises. Add StopDecisionLaws with kyo-test-prop under hosting/src/test/scala against an independent transition model. Check active siblings release once before Stopping, a timed-out hook skips later hooks and a stale control cannot alter a later run (R43–R44).
- [ ] 2.2 Expose context, control and token polling with a synchronous callback adapter. Prove idle and requested reads in a real Scala.js timer callback and a JVM foreign thread, plus isolated subordinate cancellation in the portable TCK. Show read-only use and per-run handle disposal in the guide (R45).

## 3. Let the enclosing application own signals

- [ ] 3.1 Add a typed external probe and per-run retention. Test pending, consumed, sticky, changed and late signals through the public TCK. Assert no hook or command before a pending stop, no second-signal escalation and no bleed across sequential or concurrent runs. Document the non-raising reader contract (R45–R46).
- [ ] 3.2 Integrate scoped observation while work is suspended. Prove wakeup at the 50 ms interval with Kyo virtual time just before and at the boundary. Check that no polling survives completion and no watcher is created for the default path (R46).
- [ ] 3.3 Exercise a real owned Node worker with an atomic parent flag for both Interrupt and Terminate, a non-yielding poll loop and bounded parent cleanup. Verify the public hook reason and 130 or 143. Verify listener identities before, during and after external operation, then rerun the Linux JVM default escalation tests. Record platform limits and the JS test command (R45–R46).

## 4. Hand back a final result

- [ ] 4.1 Add the public finalization and completion pipeline. Verify the exact report, finalize, complete and return order, a finalizer selecting 7 or raising on success and signal paths, callback failure on zero and nonzero codes, and signal precedence during each stage with immutable entry snapshots. Document how to consume a result without a prescribed payload (R47–R48).
- [ ] 4.2 Implement the configured close snapshot with logging and logging-tck tests. Gate in-flight write with queued work and destination close separately under virtual time. Check per-sink confirmed, lost and unsettled counts, a healthy second destination, stable repeated close and callback visibility after timeout. Document the bound and physical closure limitation (R47).
- [ ] 4.3 Integrate the returning configured JVM launcher and reuse it from Worker. Verify help and rejected preflight outcomes with and without a pending signal, escaping construction and installation exceptions with no callback, typed installation refusal, a returned factory failure, pending signals, failed startup, command usage and binding errors, normal completion, owner stop and timeout. Assert callback counts, diagnostics and bounded session close results including early close or delivery failure in acceptance. Run the updated parent guide including a second launch (R47).
- [ ] 4.4 Cancel the awaiting task during gated work release, B.stop, drain and completion separately in the public TCK on all three targets. Verify normal and timed-out shutdown through Stopped, callback and lease release. Assert callback and final codes of 143 and 143 for TERM during drain, then 0 and 143 for TERM during completion. Verify ordinary one-shot commands and the standalone worker remain compatible and document the cancellation boundary (R48).

## 5. Qualify the supported targets

- [ ] 5.1 Compare the public traces with independent pinned enclosing, foreign-callback and console fixtures. Record the coverage and gaps in PORTING.md, update openspec/port.yaml, terminology and the J1.7 roadmap link. Check all 33 shared cases remain byte-identical.
- [ ] 5.2 Pass mise run check, strict OpenSpec validation, the pinned source port check and mise run tck:compare on a clean commit. Record positive suite counts for JVM, JS and Native and execution evidence for the Node worker and JVM examples.

## Workflow follow-up

- Reconcile the local J1.6 dependency with main before opening an independent J1.7 PR. Synchronize the new specification and archive completed changes before publication.
- Follow the repository's delivery and review checkpoints. Include ci:js, ci:native and ci:tck when publishing the implementation.
