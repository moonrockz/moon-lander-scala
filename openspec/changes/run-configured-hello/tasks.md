# Tasks

## 1. Run the default greeting from a clean directory

- [x] 1.1 Add a failing JVM Cucumber scenario for @j1.start @R1 and @j1.observe @R6 in `modules/acceptance`. Assert one stdout line, status 0, defaults origin and the complete lifetime sequence.
- [x] 1.2 Wire cross-built config and hosting projects, JVM lander and the example main into sbt. Include test-bearing projects in testFull, the test count guard and its regression task.
- [x] 1.3 Implement a declared text default, a bound record and a single-command Kyo host. Pass the scenario and a Kyo unit test for the default origin on all three targets.
- [x] 1.4 Document and execute the launcher from a clean temporary directory. Verify stdout and exit status outside sbt.

## 2. Override the greeting without recompiling

- [x] 2.1 Write config-tck provider cases for R1–R4, R8 and R9 and add ConfigLaws for priority, winning origins and variable order. Include sibling retention, parent replacement and malformed inputs.
- [x] 2.2 Implement immutable resolution and exact text binding. Verify shadowed invalid types, missing keys and value-free diagnostics with Kyo tests under src/test/scala.
- [x] 2.3 Bind the working directory, TOML parser and environment snapshot on JVM. Verify the selected parser against nested tables, duplicate keys, malformed text and unsupported file types.
- [x] 2.4 Extend the shared Gherkin inventory and pinned MoonSpec harness for default, partial file, environment override and missing explicit file. Run both bindings and prove a missing case fails the inventory check.
- [x] 2.5 Block environment parity on P1. Run the R8 parent object example in both orders in Scala and pinned MoonBit. Check the name, sibling and both origins. Verify that ` []` stays text, `[]` is an array and a parent scalar clears descendants.
- [x] 2.6 Add the Grace and Ada examples to Docusaurus. Execute both and assert the observed origins and output.

## 3. Diagnose a failure and retry

- [x] 3.1 Add hosting-tck cases for R5–R7 using recording file reads, command invocations and event traces. Cover rejected usage, help, failed configuration, typed command failure and unexpected exceptions.
- [x] 3.2 Implement argument handling, terminal events, exit mapping, opt-in stderr trace and safe diagnostics. Check the absence of sentinel values in reports and events on all applicable targets.
- [x] 3.3 Block command failure parity on P2. Fork a test-only main using the real launcher for typed failure and a nonfatal exception. Assert status 1, safe stderr with no sentinel or exception text, and exactly one ordered Started, Stopping, Stopped sequence per process.
- [x] 3.4 Run the JVM executable with a missing explicit file, create the file, then rerun successfully. Verify exit codes, stdout and stderr in separate process assertions. Document recovery and the subset of supported flags.

## 4. Verify the combined journey

- [x] 4.1 Run formatting and the full Strict check, including cross-target laws, TCKs, Cucumber acceptance and the documentation build. Run the separate pinned MoonBit comparison.
- [x] 4.2 Check the parity map against the pinned clone and confirm coverage claims match the passing scenarios. Keep unsupported capabilities explicit.

## Proposal review

The independent J1 contract reviewer (`j1_contract_review`) found two gaps in
the proposed change against Scala `1fbf4fed` and MoonBit `1b9e87dd`. The
adversarial review concluded that the proposal holds with conditions.

- **P1** covered parent objects and literal JSON prefixes. R8, R9 and CFG-1 now
  follow upstream `configuration-core/spec.md` lines 297–338 and
  `pkgs/config/env.mbt` lines 103–137. The JVM and MoonBit
  bindings both passed the two parent orders, sibling origin, array, initial
  space and scalar cases in task 2.5. Removing `@case.config.scalar` from a
  temporary copy failed the inventory check.
- **P2** covered the process boundary for command errors. R6 and TCK-1 now
  require the actual launcher for both failure modes. Task 3.3 passed
  in two forked JVMs. Both failures produced exit 1 and exactly one ordered
  lifetime, without the sentinel or raw exception.

## Implementation review

The author reviewed the local diff against Scala `1fbf4fe`, including the new
modules, tests and fixtures. The review found two observable errors.

- A loader panic returned the command exit category. `Host.execute` now
  reports a configuration failure. The R7 host contract verifies that the
  sentinel, command call and lifetime events are absent on all three targets.
- A JVM with the C locale replaced a Unicode name with a question mark.
  `Hello` now writes UTF-8. The R6 child JVM test reproduced the input and
  verified the complete greeting and empty standard error.

Delivery checkpoints after both reviews returned **continue**. Convergence
counts commits, so the local uncommitted changes were checked separately.

## Workflow follow-up

- Follow repository review and delivery checkpoints. Request CI coverage for JS, Native and the pinned TCK when publishing.
- The three specs are synchronized and mapped as partial. Archive after landing.
