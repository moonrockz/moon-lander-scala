---
sidebar_position: 2
---

# Testing a contract across languages

A developer moving a configuration file from MoonBit to Scala should get
the same timeout or the same reason for rejection. The time limit pilot
uses one Gherkin feature and two sets of bindings to check that promise.

## Run a module contract in Scala {#module-contracts}

A technology compatibility kit (TCK) provides test suites that exercise an
implementation through its public API. Pick a [module contract](../modules.md)
and add its dependency in test scope. For a fresh JVM test project, configure
the Kyo runner used by this checkout in `build.sbt`.

```scala
libraryDependencies += "io.getkyo" %% "kyo-test-runner" % "1.0.0-RC7" % Test
Test / testFrameworks += new TestFramework("kyo.test.runner.SbtFramework")
```

Start with the reference fixture in the guide. Run `sbt testFull` on sbt 2,
confirm the expected cases ran, then substitute your implementation and run
the same suite again. Report the suite and target that passed. For example,
the [command host contract](../modules/hosting-tck.md) and the
[logging contracts](../modules/logging-tck.md) exercise different boundaries.

## From rule to example

The [upstream specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/time-limits/spec.md)
defines the accepted units. In the Scala port, R5 in
`openspec/specs/time-limits/spec.md` requires case-sensitive spelling and
preservation of the unrecognized unit and input. Three scenarios exercise
that rule. A near miss can expose a bug that a successful parse cannot.

| Input | Observable result |
| --- | --- |
| `10 seconds` | 10000 milliseconds |
| `10 secs` | Unknown unit `secs` with the original input |
| `10 Seconds` | Unknown unit `Seconds` with the original input |

The cached copy of the shared file lives under
`modules/acceptance/src/test/resources/features/tck/time_limits.feature`.
Each scenario has a journey step, a requirement tag and a stable case ID.
Both runners check the executed IDs against `required.txt` in the same
directory. A missing, duplicated, unexpected or skipped case fails the run.

## Run the shared cases

Start from a clean, committed Scala checkout with the mise tools installed.

```sh
mise run tck:verify
mise run tck:compare
```

Verification checks the cached inputs and runs as part of lint. Comparison
also runs the JVM acceptance suite through Kyo and Cucumber-Scala. Use
`mise run test:acceptance` alone while editing the Scala bindings. No step
needs a MoonBit installation or a GitHub token.

## Reference comparison

[Moon-Lander Suite](https://github.com/moonrockz/moon-lander-suite) owns the
portable contracts, dictionary, six features and sorted inventory.
`conformance/suite.lock` names the reviewed suite commit and kit digest.
Moon-Lander vendors the same inputs under `tests/scala-reference`. Its task executes the committed MoonSpec
bindings on JS against the exact implementation revision named by
`openspec/port.yaml`. A snapshot of the 50 outcomes lives in
`conformance/reference.json`. The reviewed `conformance/lock.json` pins
the MoonBit runner commit and the SHA-256 digests of the kit and report.

The Scala CLI audit reads the same feature files that Cucumber executes.
It checks the inputs before and after the run, requires a fresh execution
and compares the case IDs, scenario names and outcomes. Missing, duplicate,
unexpected, skipped, undefined or failed cases prevent a pass. A successful
comparison writes both reports to `target/tck/`. The optional `ci:tck`
slice uploads them. The claim covers these cases on MoonBit JS and Scala
JVM only. Follow the [shared case guidance](https://github.com/moonrockz/moonbase/blob/main/kb/standards/conformance-cases.md).

### Refresh the snapshot

1. Review the [suite handoff](https://github.com/moonrockz/moon-lander-suite/blob/main/SOFTWARE_FACTORY.md),
   MoonBit bindings and implementation pin. Use the
   `scala-reference-<commit>` artifact for that reviewed upstream revision,
   or reproduce it with `mise run test:scala-reference` at the same commit
   in a full Moon-Lander checkout. Re-export if the upstream SHA changes.
2. Compare the entire `kit/` directory with
   `modules/acceptance/src/test/resources/features/tck/`. Preserve all
   required cases and add Scala steps for any additions. Review the independent
   ID lists in `conformance/j1.txt` and `conformance/j2.txt` separately. A
   replacement export must match their sorted union. Replace the
   cached directory, `conformance/suite.lock` and `conformance/reference.json` with the exact export.
   From the reviewed suite checkout run
   `python3 conformance/check.py --moonbit ../moon-lander --scala ../moon-lander-scala`.
   This checks both locks against the suite commit and compares the fixture bytes.
   Local verification alone cannot authenticate the claimed source revision.
3. Check the report's implementation against the port pin. Set the lock's
   `kitRevision` to the reviewed MoonBit runner commit and `kitSha256` to the report's kit
   digest. Set `reportSha256` using `sha256sum conformance/reference.json`.
   The verifier recomputes the kit digest over filenames in sorted order,
   each followed by a zero byte and the raw SHA-256 of that file.
   A checksum alone cannot authenticate the producer.
4. Run `mise run lint:tck`, review the diff and commit the snapshot and lock
   together. Run `mise run tck:compare` again. For binding changes, use
   disposable copies to change the expected winner and confirm both
   runners fail the same case. Remove a required ID and check rejection.

## Shared test helpers

`moon-lander-testkit` holds the helpers that each area uses. `must` takes a
value that the test needs and throws with the place of the call. The trait
`Assertions` adds `succeeded` and `failed`, which check a result and give its
value or its error. `Waits` waits for the work of another fiber. All of its
waits but `poll` work without a clock, so they fit virtual time.

`moon-lander-signalr-testkit` holds the Object Mothers of the SignalR values:
names, users, tokens, limits, hub messages and contracts. A test then reads
as the case that it checks.

```scala
for
  pipe <- runtime.connected(connection("c1"))
  _ <- pipe.send(Messages.invoke(invocation("1"), method("hold")))
  _ <- pipe.send(Messages.cancel(invocation("1")))
  answer <- pipe.message
yield assert(answer == Messages.failed(invocation("1"), "Invocation canceled."))
```

Both modules are published, because the published TCKs use them in their main
sources. Every area takes `must` from the shared module, and no suite has a copy
of its own. The configuration suites have a small `Names` object per module for
the keys and paths that they repeat.

## Testing time boundaries

Describe the trigger, elapsed time and expected behavior in Gherkin.
For a one-second retry, wait until the timer is registered, advance Kyo
virtual time by 999 ms and expect one attempt. Advance the last millisecond,
let the scheduled work run and expect two attempts. Keep clock reads and
timer scheduling on the same clock. Use signals to order concurrent steps.

Keep the Scala case running if MoonBit cannot yet demonstrate the boundary.
Record the gap with the case ID and target. Claim parity only for behavior
both bindings have demonstrated.

## What the result covers

The five shared time limit examples cover composition, unit order and
spelling. Both bindings run them, so they are the only time limit behavior
with paired evidence. The other pinned requirements, including overflow,
whitespace, error precedence and message text, have local evidence:
`TimeLimitParityTest` asserts every scenario of the upstream specification
and the example rows of the upstream tests under requirements R300 to R304,
and `CoreTypesLaws` holds the generated round-trip law. See
[Write a time limit](../journeys/time-limits.md). The Kyo Duration bridge is
local to Scala. Unit tests and generated laws run with `kyo-test` and
`kyo-test-prop` on the JVM, Scala.js and Scala Native. Only the JVM runs
Cucumber-Scala.

The nine scenarios in `configuration.feature` exercise defaults, a partial
file, an environment override, a missing file, and nested variables. Both
bindings compare values and origins. For example, `HELLO_GREETING={"name":"Grace"}`
overrides `HELLO_GREETING__NAME=Ada` in either insertion order and preserves
a sibling title.

The nine scenarios in `binding.feature` compare typed records, defaults,
null overlays, a deadline and failures with multiple contributing sources.
The 33 original IDs and [17 messaging cases](../journeys/messaging-parity.md)
bring the total to 50 distinct IDs. Scala additionally checks
exact large JSON integers, redacted diagnostics, binding-default attribution
and in-memory codec laws. These Scala checks make no claims about MoonBit
encoding or JSON precision.

Extend `TypedContract` and `CodecContract` with a `TypedProvider` to
exercise section resolution and its integration with the Scala codecs.
To test another text provider, extend `ConfigContract` in `config-tck` and supply
a `ConfigProvider`. For a single-command host, extend `HostContract` in
`hosting-tck` and supply a `Host`. Each suite runs on all three Scala targets.
The JVM process tests separately check the launcher, streams and exit codes.

When adding a case, state the observable rule first. Give each example
an ID, update the required list in sorted order, and bind it through each
implementation's public API. Check that the new example fails against an
implementation that violates the rule before relying on it for parity.

## Select profiles

Six scenarios in `profiles.feature` run against Scala discovery and pinned
MoonBit conventions. Both runners supply the same three files and selector
inputs. They check the ordered active names, membership without a matching
file, a typed server port, winning file origins and malformed selectors or
controls. The MoonBit fixture lists the directory explicitly.

Extend `DiscoveryContract` with a `DiscoveryProvider` for ordered layers
and resumable requests. Extend `SelectorContract` with a `DiscoveryHost`
for the optional flags. Scala also checks the group expansion against a
simple reference traversal, exercises the limits and runs the JVM adapter
on a case-insensitive Jimfs filesystem.

The six profile cases and four observability cases complete the inventory.
The observability bindings check code boundaries, invalid codes, scoped
properties, escaped braces, missing holes and numeric values. The JVM
process and rolling file tests are Scala-specific. The cross-platform
`logging-tck` module exposes `DeliveryContract` for a destination adapter.
It exercises the public session under backpressure, failure and virtual
time. These tests do not establish MoonBit delivery or filesystem parity.

Two of the four observability cases are the paired evidence for `logging`.
The other pinned requirements of the upstream logging specification have
local evidence under requirements R305 to R326: `LoggingParityTest` asserts
50 of its 51 scenarios under their upstream names and rows of the upstream
tests, and `LoggingParityLaws` and `LoggingCombinatorLaws` hold seven
generated laws. Five scenarios in `log_events.feature` run on the JVM. See
[Write and route a log event](../journeys/log-events.md).

The upstream `logging-configuration` specification has local evidence under
requirements R327 to R332. `SettingsParityTest` asserts its 9 scenarios
under their upstream names, rows of the 13 upstream binder tests and rules
read from the upstream source. `AbsolutePathTest` holds the 3 upstream tests
of the base directory type. `SettingsParityLaws` and `AbsolutePathLaws` hold
five generated laws. `JvmLoggingBindTest` and seven scenarios in
`logging_settings.feature` run on the JVM. See
[Configure logging settings](../journeys/log-settings.md).

The upstream `object-json-properties` specification has local evidence under
requirements R333 to R337. `ObjectJsonParityTest` asserts the 9 scenarios
that need no file under their upstream names, and rows of the upstream
formatter tests. `ObjectJsonLaws` holds two generated laws that compare the
formatter with a model. `ObjectJsonFilesTest` asserts the tenth scenario and
the upstream acceptance program on the rolling file destination of the JVM,
and six scenarios in `named_properties.feature` run on the JVM. The group
R336 of `FileDeliveryContract` asserts the tenth scenario on the JVM, on
Node.js and on Scala Native, and the capability is `ported`. See
[Read named log properties](../journeys/named-properties.md).

The upstream `rolling` package of `logging-sinks` has local evidence under
requirements R338 to R343. `RollingParityTest` asserts its 37 tests and the
4 examples of its README under their upstream names, with the upstream
fixture values and expected texts, and rules read from the upstream source.
`RollingLaws` holds five generated laws that compare the stem, the byte
count, the file names, the plans of a run and the retention selection with
models written apart from the code. Six scenarios in `rolling_plan.feature`
run on the JVM. These tests give no file to the plan and assert no written
file. See [Plan the next log file](../journeys/rolling-plan.md).

The upstream file writer of `logging-sinks` has local evidence under
requirements R344 to R349. `FileWriterParityTest` asserts the 17 tests of
the upstream `files_wbtest.mbt` under their upstream names, with the
upstream fixture values, and rules read from the upstream source. It writes
to `MemoryFiles`, an in-memory file system with failures on request, so the
suite is the same source on the JVM, Scala.js and Scala Native.
`FileWriterLaws` holds one generated law that compares runs with rolls,
restarts and a clock that moves back with a model directory. The
`logging-tck` module exposes two suites for a file system adapter.
`FileIoContract` has 9 tests of the port and the writer in a real directory.
An adapter states its ownership rule with `OwnershipRule`: `Lock` for a lock
of the operating system, or `Marker` for a marker file that the close
deletes. `FileDeliveryContract` has 18 tests that write rolled files through
a session with a controlled clock, with the rolling scenarios of
`object-json-properties` among them. The two suites run for the JVM adapter
(`JvmFileIoTest`, `JvmFileDeliveryContractTest`), for the Node.js adapter
(`NodeFileIoTest`, `NodeFileDeliveryTest`) and for the Scala Native adapter
(`NativeFileIoTest`, `NativeFileDeliveryTest`). Each test reads and fills the
directory through a second way that does not use the adapter. The configured-file
leaf loads the pinned TOML through `MixedConfig.load` and `LoggingConfig.bind`
on all three targets, with the environment override.
`NodeFilesTest` and `NativeFilesTest` replace one call of an adapter to
assert partial writes, interrupted writes, marker identity, competing directory
creation, and files that change kind between the check and the open. The FIFO
seam checks the nonblocking flag before opening a real FIFO, so a seeded
missing flag fails without hanging the process. Six scenarios in
`file_writer.feature` run on the JVM. See
[Write rolled log files](../journeys/file-writer.md).

`ConsoleIoContract` runs the console destination on the real streams of the JVM,
Node.js and Scala Native, and reads them back without the adapter. The Scala
Native suite also writes to a real terminal: a pseudoterminal on Linux and
macOS, and a console on Windows.

`modules/log-programs` has the upstream acceptance programs with a log session
and no host (R613), and is not published. Its tests run on the JVM, because Kyo
has no process API for each target. They start the JVM program (`logProgramsJVM`),
the linked Node.js program (`nodeLogPrograms`) and the linked Scala Native program
(`nativeLogPrograms`) as processes, and read the output and the files. They also
kill a writer, and on Linux and Windows they let a JVM writer and a Scala Native
writer compete for one file set. The programs with a host and a log session
(R620 to R628) run in the same way, also with a real signal and with configuration
files.

The modules of the log have one test suite each. `loggingJVM` has the events, the
formats and the rolling plan, `loggingSinksJVM` has the session, the console and the
file writer, and `loggingConfigJVM` has the settings reader. A test in each module
(R640) asks the compiler for names of the other modules, so a library that logs
cannot get the outputs, the configuration or the host by accident.
`logging-sinks` is `ported`.
