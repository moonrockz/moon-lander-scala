# Tasks

## 1. Run a configured worker once

- [x] 1.1 Write a failing Cucumber-Scala scenario in modules/acceptance for a worker with one resource, a command that requests stop and a final log. Assert readiness, cleanup, status 0 and no duplicate lifetime events (R36, R39, R42).
- [x] 1.2 Add the minimal opt-in runner and JVM worker example. Verify the scenario, the existing host and selector TCKs, and a runnable Docusaurus quick start using the same configuration snapshot.
- [x] 1.3 Complete immutable registration and checked names and exit codes. Use kyo-test-prop ServiceNameLaws in hosting/src/test/scala for byte boundaries, device names, invisible characters, case collisions and rejection without mutation on all targets. Document the naming rules (R35).

## 2. Make partial startup recoverable

- [x] 2.1 Define the public service runner contract in hosting-tck. Assert six ordered passes, late observers, shutdown requested from Started before command dispatch, shared state, omitted hooks and non-prefix eligibility. Implement the coordinator against that contract (R36–R37).
- [x] 2.2 Inject failures and stop requests before the first service, at every startup phase and during Started notification. Check rollback and retry with generated LifecycleLaws and a failed-start Cucumber journey. Show the operator the expected failure trace in the guide (R37).

## 3. Supervise a background worker

- [x] 3.1 Drive worker success, failure, cancellation and concurrent registration with promises in the TCK. Implement run-scoped ownership. Block completion until a gated asynchronous release under cancellation and sibling failure proves that Stopping follows release exactly once on every target. Assert child termination and failure visibility (R38).
- [x] 3.2 Implement stop tokens and first-cause selection. Test repeated requests, cancellation checks during cleanup, request then failure in the same hook, a signal after failure and command completion races with OutcomeLaws. Document cooperative cancellation and the worker API (R39, R42).

## 4. Stop on request or signal

- [x] 4.1 Bind the selected timeout before startup. Check 30s default, 5s builder with a missing key, explicit 100ms override and invalid values through the launcher. Test the shared 100 ms budget just before and at expiry with Kyo virtual time. Verify continued cleanup after hook faults and final Stopped on timeout (R40).
- [x] 4.2 Qualify the opt-in Linux JVM adapter on the pinned JDK. Test installation failure, ownership restoration, SIGINT, SIGTERM and escalation in bounded subprocesses with explicit readiness. Document supported platforms and signal status codes (R41).
- [x] 4.3 Route lifecycle events, diagnostics and logging close through the worker. Test command usage or binding failure plus cleanup failure retaining status 2, late signal precedence, delivery faults, JSONL isolation and final logs for shutdown and rollback in modules/acceptance. Run the documented example end to end (R42).

## 5. Verify the journey across targets

- [x] 5.1 Compare eligible portable cases with independently run upstream fixtures. Preserve the existing 33 cases, record gaps and verify any additions in both runners with a failing counterexample. Link the guide and update the partial parity manifest.
- [x] 5.2 Pass mise run check, mise run tck:compare, the pinned source parity check and strict OpenSpec validation. Record review outcomes and supported targets. Confirm positive suite counts on JVM, JS and Native.

## Workflow follow-up

- Synchronize host-lifecycle, update the stale purpose and archive this completed change before opening its PR.
- Run the delivery checkpoint and select ci:js, ci:native and ci:tck. Merge after review and green ci-ok.
