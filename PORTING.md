# Port of moonrockz/moon-lander

This repository is an incremental, user-journey-driven Scala 3 and Kyo port of
[moonrockz/moon-lander](https://github.com/moonrockz/moon-lander) (MoonBit).

[openspec/port.yaml](openspec/port.yaml) is the machine-checked parity manifest verified offline by
`mise run port:status` and against a source clone by
`mission-control-tools port check --source <path>`.

## Pinned upstream source

| Item | Value |
| --- | --- |
| Repository | `https://github.com/moonrockz/moon-lander` |
| Commit | `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` (`0.23.0` + `diagnostics`) |
| Requirements | `openspec/specs/<capability>/spec.md` at that commit |
| Source & tests | `pkgs/` and `tests/` at that commit |

### J1.8 browser evidence

The [local browser bundle](browser-tests/cases/BrowserCases.scala) projects
the pinned mounts, selected-file, profile and error cases onto TOML.
`configTck` replays the same typed documents on JVM, Scala.js under Node
and Native. The JVM and page also parse the source strings independently.
The browser gate checks the bundle digest and exact case IDs. Observations
cover signed integers, the environment override, file order, origin labels,
profile selection, ambiguity, decode failure and malformed TOML. The page
suite separately exercises actual transport, HTML File objects, read-only
handles, cancellation, cleanup and limits. WebKit uses a fresh temporary
profile for origin-private storage because a private session rejected it.

Coverage is partial. Native replay does not prove native TOML parsing.
Mixed YAML, JSON, JSON5, Ion, arbitrary precision, append/exclusion policies
and skipped-source assertions in the upstream parity fixture remain outside
this projection. The 33 J1 shared cases have separate evidence.

Direct and bounded console delivery ran on Chromium, Firefox and WebKit.
The checks compare methods, escaped messages, argument counts, metadata,
filter changes, clock reads and drain reports. Store tests cover isolated
profiles, remounting and controlled concurrent writes. The MoonBit WasmGC
import ABI and transactions across tabs are outside this Scala.js scope.

## Porting Philosophy

1. **Functional & contractual equivalence where it matters:** Preserve observable behavior,
   precedence rules, wire formats, error semantics, and TCK invariants.
2. **Idiomatic Scala 3 & Kyo first:** Do not transliterate MoonBit line by line. Use Scala 3 ADTs
   (`enum`, `opaque type`, `final case class`), Domain Modeling Made Functional, type classes
   (`given`/`using`), immutability, Kyo effects (`Abort`, `Env`, `Emit`, `Clock`, `Resource`,
   `Async`, `Channel`), and appropriate Scala ecosystem libraries.
3. **Performance & ergonomics:** Use zero-cost `opaque type`s, `Chunk`, and ergonomic builders /
   extension methods so the library feels native to Scala 3 developers.
4. **User journeys first:** Deliver thin, end-to-end vertical slices that produce real value and
   runnable examples early rather than porting bottom-up layers in isolation.

## What `ported` means

`openspec/port.yaml` marks a capability `ported` only when all five rules hold.
Until then it stays `partial`.

1. **Coverage.** The local specification has a requirement for each requirement of the
   pinned source specification and a scenario for each source scenario, with the source
   scenario name kept.
2. **Proof.** A named Scala test asserts each scenario through the public API, with the
   source fixture values where the source gives them. The rows of the pinned source tests
   for the capability are asserted too.
3. **Every target has run.** The tests have passed on every target the module supports, and
   this file says where each target ran. A target that only compiled does not count.
4. **No silent difference.** This file lists each source scenario with no Scala equivalent
   (MoonBit toolchain or runtime only) and each difference in API shape, with the reason. A
   difference in observable behavior keeps the capability `partial` unless the owner accepts
   it in writing here. "Observable behavior" means the result of a pinned scenario or of a
   row of a pinned test. A rule that the Scala port adds for inputs that no pinned scenario
   or test row covers is a Scala addition: this file lists it with its reason, the local
   specification states it, and a test asserts it.
5. **Shared kit apart.** The shared cases (33 for J1) are upstream evidence with their own score.
   Moon-Lander Suite owns them. A capability can be `ported` with no shared case, and a shared
   case does not make it `ported`.

## J0.1 — Run repository automation with Scala CLI

Prioritize this work independently of the planned Mission Control port.
Follow the [shared Scala roadmap](https://github.com/moonrockz/moonbase/blob/main/kb/plans/scala-ports.md).
Scala CLI is the default for repository-owned automation.

1. **CI scope.** The [Scala scripts](scripts/ci/README.md) use the mise
   pin, Kyo JSON and the same Actions outputs and v2 pass keys. Exercise
   the policy with `mise run lint:ci` and maintainer journeys with
   `mise run test:acceptance`.
2. **Shared evidence.** [Moon-Lander Suite](https://github.com/moonrockz/moon-lander-suite) owns the portable features. Moon-Lander
   runs MoonSpec against the pinned modules. [Compare all 50 cases](website/docs/architecture/testing-and-tcks.md#reference-comparison)
   with `mise run tck:compare`. Keep the cached files byte-identical.
3. **Checkout verification.** Install the hooks and run `mise run check`,
   `mise run tck:compare` and `mise run release:prepare` without MoonBit
   on PATH. The last command creates local packages, POMs and draft notes.
   Keep Node.js for Scala.js, OpenSpec and Docusaurus.

Released Mission Control binaries are acceptable during the transition.
Switch one command at a time after comparing output, errors and exit
status on valid and invalid fixtures. Verify separately that an enterprise
checkout can run without downloading or invoking MoonBit-built binaries.

## Incremental User Journey Waves

| Wave | User Journey | Target Modules | Status |
| --- | --- | --- | --- |
| **J0** | Contributor walking skeleton (sbt 2, Kyo, `kyo-test`, `cucumber-scala`, Docusaurus, Mission Control factory) | `moon-lander-core` (bootstrap), `acceptance`, `website/` | In progress |
| **J1** | Build & run a configured, observable headless Kyo app | `core`, `diagnostics`, `config` (+ TCK), `logging`, `hosting` (+ TCK), `lander` | [Configured greeting](website/docs/journeys/hello.md) and [typed settings with deployment environments and profiles](website/docs/journeys/check.md) implemented, [application diagnostics and structured logging](website/docs/journeys/observe.md) available for check, [hosted services and graceful shutdown](website/docs/journeys/worker.md) available for the JVM worker |
| **J2** | Compose in-process messaging, typed actors, and `eventing-scala` bridges | `mediator` (+ TCK), `actors` (+ TCK), `eventing` (+ TCK) | [J2.1 typed mediator](website/docs/journeys/mediator.md), [J2.2 typed actors](website/docs/journeys/actors.md), [J2.3 actor work](website/docs/journeys/actor-work.md), [J2.4 eventing](website/docs/journeys/eventing.md), [J2.5 shared cases](website/docs/journeys/messaging-parity.md), [J2.6 mediator parity](website/docs/journeys/mediator-parity.md), [J2.7 composition](website/docs/journeys/mediator-composition.md), [J2.8 first-available workers](website/docs/journeys/available-workers.md), [J2.9 coordination](website/docs/journeys/coordination.md) and [J2.10 runtime events](website/docs/journeys/runtime-events.md) available. |
| **J3** | Host & connect real-time hubs with SignalR wire compatibility | `hubs`, `signalr`, `signalr-server`, `signalr-client` (+ TCK) | [J3.1 SignalR JSON protocol, payload codecs, and typed hubs](website/docs/journeys/signalr.md) and [J3.2 hub server, typed client, and authentication](website/docs/journeys/signalr-network.md) available (JVM listener, client transport on the JVM and on Scala Native for Linux; cores on JVM, Scala.js and Scala Native). [J3.3 compatibility with real peers](website/docs/journeys/signalr-compatibility.md) runs nineteen pairs and four silent runs with the JVM server and the JVM, Scala.js and Scala Native clients. J3.4 adds six signal runs, which J3.5 runs on Linux, macOS and Windows (three there, with Ctrl+C): a host that a signal stopped ends with 0, as ASP.NET Core does. J3.6 adds the Scala Native client on Linux; macOS waits for a Kyo release. A Scala Native listener remains planned. |
| **J4+** | Independent ecosystem slices: Authorization, Plugins (+ TCK), OpenRPC (+ TCK), Notebooks (+ TCK), Sigstore (+ TCK) | `auth` (+ TCK), `plugins`, `openrpc` (+ TCK), `notebooks` (+ TCK), `sigstore` | [J4.1 authorization](website/docs/journeys/authorization.md), [J4.2 OpenRPC](website/docs/journeys/openrpc.md), and [J4.3 notebooks](website/docs/journeys/notebooks.md) available; Plugins and Sigstore planned |

MoonBit-only capabilities (`async-runtime`, `scheduler-kernel`, `moonx-launcher`,
`moonrun-host-driver`, `framework-modules`, `framework-publication`, Telescope `docs-site`) are
explicitly recorded as `out-of-scope` in [openspec/port.yaml](openspec/port.yaml).

## J1.6 host evidence

The [worker guide](website/docs/journeys/worker.md) exercises the JVM launcher.
For the pinned [MoonBit hosting package](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/hosting),
`moon test pkgs/hosting --target js` passed 220 tests. The following manual
comparison uses independently executed fixtures. The 33 J1 automated shared cases
are unchanged. None of these additional observations extends the shared kit.

| Observable result | Pinned upstream fixture | Scala evidence |
| --- | --- | --- |
| Device names and case-equivalent registrations fail, while the first service remains registered | `names_test.mbt`, `host_test.mbt` lines 51 and 77 | `ServiceNameLaws` |
| Six separate passes, one readiness event, late handlers and reverse cleanup | `run_test.mbt` lines 180 and 269 | `ServiceContract` R36 and R40 |
| Pending stop excludes all services, failure cleans up only eligible services, request in Started skips the command | `signals_wbtest.mbt` line 114, `engine_wbtest.mbt` lines 95, 130 and 664 | `LifecycleLaws`, `ServiceContract` R36–R37, `worker.feature` |
| First reason survives another request or fault. A late signal changes neither the reason nor the status, where the source lets it change the status (J3.4) | `engine_wbtest.mbt` lines 569, 726 and 779 | `OutcomeLaws`, `ServiceContract` R39, `WorkerProcessTest` |
| Timeout ends hook dispatch and gives 1 also after a signal, where the source keeps the signal status (J3.4). Usage or binding faults exit 2 | `shutdown_timeout_wbtest.mbt` lines 2 and 220, `run_wbtest.mbt` line 312 | `ServiceContract` R40 and `WorkerProcessTest` R42 |

The Scala tests use Kyo promises for asynchronous releases and virtual time
for the 99 ms and 100 ms observations. The upstream suite exercises its own
runtime. There is no paired virtual-clock boundary or Kyo supervision case in
the pinned report. The process tests of J1.6 qualified only the worker on a
Linux JVM. See J1.7 below for enclosing controls and J1.20 for the other targets.

The [Scala CLI generator](scripts/unicode/Generate.scala) checks the hashes
of the Unicode 18 inputs. A one-off comparison against the pin's
`moonbit-community/unicode-data` 0.9.0 matched all 1,404 XID_Start and
1,642 XID_Continue range boundaries and 1,581 nonidentity mappings for
identifier scalars. Regeneration requires the three UCD files listed in the
generator and the [Unicode license](scripts/unicode/LICENSE.txt). Normal
builds use the checked-in tables.

## J1.7 enclosing host evidence

The [parent guide](website/docs/journeys/parent.md) covers an in-process
owner. At the same [pinned revision](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/hosting),
independent JS runs passed 220 hosting tests and 17 console tests.
The table compares public observations manually. These fixtures do not
increase the 33 J1 automated shared cases.

| Observable result | Pinned fixture under `pkgs/hosting` | Scala evidence |
| --- | --- | --- |
| The owner closes an active command with no code or with 7. Both services clean up in reverse. Earlier requests and failures survive. | `enclosing_test.mbt` lines 8, 59 and 71 | `enclosing.feature`, `EnclosingContract` R43–R44 |
| Write 3, request 4 and optionally write 5. Request 9 cannot change the result. | `run_wbtest.mbt` line 407 | `EnclosingContract` R43 and `StopDecisionLaws`. The earlier J1.6 entry keeps its first-write rule. |
| Idle timer polling, a parent flag and a late signal are observable without a current task. | `foreign_probe.js_wbtest.mbt` lines 9, 25 and 49 | `ForeignCallbackTest` uses a real Node timer and two Scala.js workers. The observed hook reasons are Signal(Interrupt) and Signal(Terminate). The selected code is the 7 of the finalizer, where the source selects 130 and 143 (J3.4). `ForeignThreadTest` separately covers JVM polling. |
| Finalization precedes one completion. A late signal changes nothing, where the source lets it change the final code (J3.4). | `console/console_wbtest.mbt` | `EnclosingContract` R47–R48, with TERM during report, finalization and completion: the finalizer gets 0, and the callback and the result get its 7. A reader that hands the signal out one time still has it |
| Help, usage and configuration failure bypass services. | `configuration.mbt` lines 204–228 and `run.mbt` lines 140–165 | `ConfiguredHostTest` exercises returning JVM launch with and without pending Interrupt. |

Kyo virtual time qualifies the 49/50 ms watcher boundary, service expiry
and bounded log close independently. There is no paired upstream
virtual-clock, per-sink uncertainty or Kyo scope-drain trace in the shared
kit. The Node worker evidence does not qualify browsers. The external
reader leaves signal handling with the parent. J1.20 adds the process
signals of each target.

## J1.9 — Manual configuration and logging evidence

The [adoption guide](website/docs/journeys/qualification.md) records
the packaged consumer setup and two measurement runs. At `2549c3e`,
the [reviewed inventory](scripts/qualification/inventory.tsv) matched
214 headings in ten pinned capabilities. Across six targets 78 entries
had partial evidence, 1,149 lacked a mapping to a passing case and 57
were excluded. The 33 shared comparisons apply to JVM only. Retain the
partial manifest statuses. Typed replay on Native cannot prove browser
TOML parsing or upstream equivalence.

Use the [manual commands](scripts/qualification/README.md) to reproduce
the evidence or review a new pin. Keep all qualification inputs and
outputs independent of normal tests, CI and release preparation.
Prioritize mixed-format precedence, sink overload and startup cost.

The one-time isolation check used a disposable clone with the inventory
and qualification outputs absent. A manual invocation tripped a failing
probe. After clearing that log, the ordinary check (418 tests and 36 page
cases), release preparation, strict OpenSpec validation and the 33-case
comparison all passed with zero probe hits. No recurring isolation check
is required.

## J1.10 — Logging sink overload evidence

At the pinned [MoonBit revision](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/session),
`moon test pkgs/logging-hosting-async/session --target js` passed 20 of 20 tests.
The table below records independent comparison of bounded overload, fault isolation,
reentrancy, and close/drain outcomes across JVM, Scala.js, and Scala Native without
modifying the locked 33-case shared kit (`conformance/lock.json`).

| Observable behavior | Pinned upstream fixture (`session_cases_wbtest.mbt`) | Scala evidence (JVM, JS, Native + JVM BDD) |
| --- | --- | --- |
| Stalled sink fills bounded queue alongside healthy sibling, drops newest and oversized, delivers ordered prefix on release | `case_stalled_writer_bounds_queue_by_count`, `case_byte_limit_counts_every_destination_and_in_flight`, `case_oversized_record_counted_without_eviction` | `DeliveryContract` R76, `DeliveryOverloadLaws`, `logging_overload.feature` |
| Healthy first sink writes record 1 while stalled second sink times out under overload | `case_timeout_at_second_destination_counts_front_once`, `case_drain_timeout_ends_close_and_counts_undelivered` | `DeliveryContract` R76 (Kyo virtual time), `logging_overload.feature` |
| Failed destination stops, frees queue byte budget, and counts render/write loss without stopping healthy siblings | `case_failed_destination_stops_and_others_continue` | `DeliveryContract` R76 (including concurrent write+render and render-all-failed regressions), `logging_overload.feature` |
| Observer and error formatter reentrant log attempts are rejected without blocking concurrent producers | `case_log_call_from_observer_is_reentrant`, `case_log_call_from_error_show_is_reentrant` | `DeliveryContract` R77, `SessionConcurrencyTest` (JVM threads), `logging_overload.feature` |
| Concurrent and subsequent `drain` calls settle immediately on timed-out close | `case_drain_after_timeout_returns_false` | `DeliveryContract` R78 (Kyo virtual time), `logging_overload.feature` |

Documented Scala divergences from the pinned MoonBit session:

1. **Per-sink timeout accounting:** Scala reports `SinkCounts(confirmed, lost, unsettled)` separately so callers distinguish confirmed destination failures (`lost`) from deadline-interrupted records (`unsettled`), preserving `confirmed + lost + unsettled == admitted`. Upstream folds abandoned records into `DestinationReport.undelivered`.
2. **Deadline freeze boundary:** Scala freezes the report of a close that timed out at exact `limits.deadline` (preserving R47's virtual-clock boundary), whereas upstream adds up to 1,000 ms post-cancel grace (`500ms + 500ms`).
3. **Success predicate:** Scala `Delivery.successful` treats `failures`, `timedOut`, `full`, and `oversized` as unsuccessful (preserving existing host exit codes) while excluding `reentrant`; upstream `SessionReport::delivery_failed()` excludes all admission drops. Since J1.24 both exclude a retention failure.

Missing shared-kit reference cases (recorded independently of the Scala virtual-time tests):
multi-sink bounded overload recovery, second-destination stall timeout, failed-sink byte relief,
reentrant observer/error-formatter rejection, and post-timeout `drain` are not yet part of the
pinned `modules/acceptance/src/test/resources/features/tck/` snapshot. Non-JVM OS rolling
file sinks also remain open, so `logging-sinks` stays `partial` in `openspec/port.yaml`.

## J1.11 — Mixed-format configuration and nested binding evidence

Priority 1 from the J1.9 audit is now implemented in `moon-lander-config`,
`moon-lander-config-tck`, `moon-lander` (`ConfigLoader`), and
`modules/acceptance` (`mixed_config.feature`) without altering the 33
frozen shared `@tck` cases or existing `TomlConfig`/`BrowserToml` contracts:

- **Portable parsers (`Formats.toml`, `Formats.yaml(Default|Strict)`, `Formats.json5`):**
  Pure zero-dependency Scala 3 parsers cross-compiled for JVM, Scala.js,
  and Scala Native with lexeme-consistent signed 64-bit integers and
  IEEE-754 floats, duplicate-key rejection, non-mapping root rejection,
  1-based CRLF-normalized error positions, and bounded YAML alias-expansion
  limits (blocking Billion Laughs and cyclic aliases). `TomlFormat` is
  cross-checked against JVM `org.tomlj` in `ConfigLoaderTest`.
- **Mixed-format merge, redaction, and secret isolation (`MixedConfig`, `Redaction`, `SecretRef`):**
  Conflicting JSON/JSON5, YAML, and TOML layers verify scalar-over-object
  and object-over-scalar replacement, stale descendant provenance clearing,
  null-overlay and null-only table preservation, `Replace`/`Append`/`MergeByKey`
  list policies with rank-ordered multi-source provenance, pure display
  redaction across tables and sequences, and atomic `Value.Secret(SecretRef)`
  leaves.
- **Nested binding and Kyo `Schema` interop (`Binding`, `ConfigCodec`, `SchemaConfig`):**
  Supports nested products, `Vector`/`List`/`Chunk`, `Map[String, A]`,
  finite `Double`, `Binding.root`, deep nested default overlays, deep leaf
  `Bound.origins`, indexed decode paths (`targets[1].level`), non-resolving
  `SecretRef` binding, and direct `kyo.Schema[A]` streaming via `kyo.Codec`.
- **Ordered multi-format discovery (`FormatLayers`, `FormatGroup`, `MixedDiscovery`, `ConfigLoader`):**
  Checks `<app>.<ext>`, `.<app>/<app>.<ext>`, and `.config/<app>/config.<ext>`,
  enforcing cross-format ambiguity when unordered, intra-group ambiguity
  when ordered, and declared group precedence independent of parser
  registration order.

## J1.12 — Browser adoption cost evidence

J1.12 closed Priority 3 from [qualification.md](website/docs/journeys/qualification.md)
while keeping `scripts/qualification/` strictly manual-only (`R68`) and leaving
`conformance/lock.json` and `conformance/reference.json` untouched:

- **POM database exclusions (`build.sbt`, `Packages.Staged.verify`):**
  Scoped exclusions for Kyo `1.0.0-RC7`'s leaked Scala.js compile-scope databases
  (`locales-full-currencies-db_sjs1_3` and `scala-java-time-tzdb_sjs1_3`) to
  Scala.js projects only, enforced by `checkKyoDependencies` and verified on
  resolved consumer classpaths without polluting JVM or Scala Native POMs.
- **Locale-, formatter-, and schema-free hot paths (`core`, `config`, `diagnostics`, `logging`):**
  Added `Ascii` and `UnicodeCase` (fast ASCII path + `Locale.ROOT` fallback for non-ASCII)
  to remove `Locale.ROOT` from ASCII hot paths while preserving full Unicode contextual casing,
  replaced `LogRecord.utc`'s `timestamp.toJava.toString` with pure integer UTC
  formatting (`UtcFormat`, verified via `kyo-test-prop` against `java.time.Instant`),
  added RFC 8259 `JsonString.quote` (escaping controls and unpaired surrogates),
  and implemented direct primitive `LogEncoder` givens while preserving
  `LogValue.encode[A: Schema]` and `LogEncoder.derived[A: Schema]`.
- **Measured before/after results (`mise run qualify:measure`, format 2):**
  - **Production Acme bundle:** cut from `12,956,267` B raw / `2,101,567` B gzip (`7438021`) to
    **`1,286,551` B raw (-90.1%) / `330,157` B gzip (-84.3%)** (`b3d2342`), with `0` esbuild
    warnings (down from `1`) and `989` split modules (down from `2,927`).
  - **Cold Chromium startup (10 fresh contexts, loopback `/private/acme.toml`):**
    Run 1 median `86.85 ms` load + `23.45 ms` first `runAcme` (`110.50 ms` total; p95 `115.90 ms`);
    Run 2 median `116.65 ms` load + `31.90 ms` first `runAcme` (`149.95 ms` total; p95 `673.10 ms` on shared host).
  - **Steady-state direct logging (format 2, `2` units):**
    Run 1 median `7.70 µs/op` (`8.30 µs/op` p95); Run 2 median `12.80 µs/op`
    (`68.65 µs/op` p95 on shared host; not directly compared against format-1 `1`-unit runs).

## J1.13 — Time limit parity evidence

The [time limit guide](website/docs/journeys/time-limits.md) covers the pinned
[`time-limits` specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/time-limits/spec.md)
in full: 5 requirements and 25 scenarios. The Scala parser already followed
`pkgs/core/time_limit.mbt` step for step. J1.13 removed three differences and added the
missing evidence.

| Pinned requirement | Scenarios | Local requirement | Scala evidence |
| --- | --- | --- | --- |
| Time limit range | 5 | R300 | `TimeLimitParityTest` "R300 Time limit range" |
| Time limit constructors | 2 | R301 | `TimeLimitParityTest` "R301 Time limit constructors", `CoreTypesLaws` ordering law |
| Time limit text form | 4 | R302 | `TimeLimitParityTest` "R302 Time limit text form", `CoreTypesLaws` compound text law, `time_limit_text.feature` |
| Time limit text errors | 12 | R303 | `TimeLimitParityTest` "R303 Time limit text errors", `CoreTypesLaws` totality, whitespace and message laws, `time_limit_text.feature` |
| Time limit text round trip | 2 | R304 | `TimeLimitParityTest` "R304 Time limit text round trip", `CoreTypesLaws` round-trip law |

Each test leaf has the name of the upstream scenario. Leaves marked "pinned test" assert
the rows of the 28 tests in `pkgs/core/time_limit_test.mbt` that no scenario names, such as
the 200 000-digit inputs and the digit limits. The upstream generated law is the round-trip
law in `CoreTypesLaws`. R3 to R5 and the five shared cases are unchanged.

Where each target ran (rule 3): CI run
[51013119800](https://github.com/moonrockz/moon-lander-scala/actions/runs/51013119800) at
commit `f93771f` ran the `core` suites on Linux in the `Linux JVM and acceptance`,
`Scala.js` and `Scala Native` slices. `coreJVM`, `coreJS` and `coreNative` each report
56 tests, 56 passed. The JVM and Scala.js suites give the same counts on the Windows ARM64
development machine. Scala Native compiles there but does not link, so its only evidence
is the CI slice. With that run `openspec/port.yaml` marks `time-limits` as `ported`.

Differences removed:

- **Whitespace.** The parser used the Java whitespace set. It now uses the Unicode
  `White_Space` set, as MoonBit `Char::is_whitespace` does. A text holding U+0085, U+00A0,
  U+2007 or U+202F now fails with `UnexpectedSpace`. A text holding U+001C to U+001F no
  longer does. No accepted text changed.
- **Messages.** `TimeLimitError.message` gives the ten upstream reasons word for word and
  escapes the input and the unit as MoonBit `String::escape` does. The upstream tests pin
  three messages. The other seven and the escape rule come from the pinned source.
- **Comparison.** `TimeLimit` has `<`, `<=`, `>` and `>=`.

Differences in API shape that remain:

| Upstream | Scala | Reason |
| --- | --- | --- |
| `millis(Int32)`, `seconds(Int32)` | `ofMillis(Long)`, `ofSeconds(Long)` | A wider count is checked with the same rules before it is narrowed. |
| `to_millis()` for `moonbitlang/core/async` | `millis`, `toKyoDuration`, `fromKyo` | Kyo `Duration` is the timeout type of the Scala runtime. `fromKyo` reports its input in `ns`, which is not a parse unit. |
| `Show` gives the canonical text | `canonical` and `Render[TimeLimit]` | An opaque type cannot override `toString`, which prints the count. |
| `raise TimeLimitError` | `Result[TimeLimitError, TimeLimit]` | Errors are values. |
| `TimeLimitError` made by the constructors | public `final case class` | A plain record. Making one cannot make an invalid `TimeLimit`. |

No source scenario lacks a Scala equivalent. "Long digit runs" names the MoonBit targets
wasm, wasm-gc, js and native. The Scala targets are JVM, Scala.js and Scala Native.

Binding a time limit from configuration belongs to `configuration-binding` (R13). Upstream
puts the full message in the binding error. Scala names the rule without the value. That
difference stays open there and does not affect this capability.

## J1.14 — Log event parity evidence

The [log event guide](website/docs/journeys/log-events.md) covers the pinned
[`logging` specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/logging/spec.md):
22 requirements and 51 scenarios. Local requirements R305 to R326 hold 50 of the 51
scenarios under their upstream names and 24 more scenarios from the pinned tests, the pinned
source and the Scala additions below.

| Pinned requirement | Scenarios | Local requirement | Scala evidence beyond the `LoggingParityTest` group of the same name |
| --- | --- | --- | --- |
| Bring-your-own logger | 4 | R305 | |
| Log levels | 1 | R306 | `LoggingParityLaws` level order law |
| Level methods | 2 | R307 | `log_events.feature` |
| Level check before event construction | 2 | R308 | |
| Structured log events | 5 | R309 | |
| Message template binding | 2 | R310 | `LoggingParityLaws` template law |
| Template mismatches do not fail | 3 | R311 | `log_events.feature`, `LoggingParityLaws` template law |
| Message rendering | 2 | R312 | `LoggingParityLaws` template law |
| Text line rendering | 3 | R313 | `log_events.feature` |
| Null logger | 1 | R314 | |
| In-memory logger | 1 | R315 | |
| Minimum level filter | 2 | R316 | |
| Fan-out logger | 2 | R317 | `LoggingCombinatorLaws` fan-out law |
| Category wrapper | 3 | R318 | `log_events.feature`, `LoggingCombinatorLaws` call-site category law |
| Logging never fails the caller | 1 | R319 | |
| Same behavior on all targets | 2, 1 with no Scala equivalent | R320 | `LoggingParityLaws` number text law |
| Immutable message segments for formatters | 3 | R321 | |
| Level filter without unemit-able event levels | 2 | R322 | `LoggingParityLaws` level order law |
| Category prefix rules | 3 | R323 | `log_events.feature`, `LoggingParityLaws` prefix and longest-prefix laws, `QuotedTest` |
| Dynamic level and filter switches | 2 | R324 | `log_events.feature` |
| Explicit context enrichment | 3 | R325 | |
| Template isolation from context | 2 | R326 | |

`LoggingParityTest` has one group for each local requirement and one leaf for each scenario
with the upstream name. Leaves marked "pinned test" assert rows of the 65 tests in
`pkgs/logging/*_test.mbt` and of the examples in its `README.mbt.md` that no scenario names.
Leaves marked "pinned source" assert a rule read from the pinned source that no upstream
test asserts. R30 and the two shared cases are unchanged.

The scenario "Suite runs on each target" has no assertion of its own. Its evidence is the
count of tests that each target reports, which rule 3 records below.

Where each target ran (rule 3): CI run
[51054818624](https://github.com/moonrockz/moon-lander-scala/actions/runs/51054818624) at
commit `590f439` passed the `Linux JVM and acceptance`, `Scala.js` and `Scala Native`
slices. The JVM and Scala.js suites report 99 tests in `logging` and 63 in `core` on the
Windows ARM64 development machine. Scala Native does not link on that machine. A Linux run
of the same commit under WSL reports 99 tests in `loggingNative` and 23 in
`loggingTckNative`, all passed. With that run `openspec/port.yaml` marks `logging` as
`ported`.

The first CI run of the `Scala Native` slice, at commit `8e5fb71`, reported 63 passed in
`coreNative` and failed one leaf of `loggingNative`: "a later change to the given loggers
does not change the fan-out". `Logger.fanOut` built its `Vector` with `toVector`, which may
keep the caller's array when the array does not record its element class. A Scala Native
array of references does not. Commit `590f439` copies the elements. The CI log of that
slice prints suite names and counts and no leaf name, so the leaf was found with a Linux
run.

Differences removed:

- **Nested categories.** `logger.category("morphir").category("morphir.build")` now gives
  an event the category `morphir.build`, the name at the call site. Before, the wrapper
  nearest the receiver gave `morphir`. A category wrapper also asks its inner logger before
  it forwards an event.
- **Level check of a write.** A write asks `enabled(level)`. Before, it asked
  `enabledFor(None, level)`. The default `enabledFor` asks `enabled`, so the result changes
  only for a logger whose `enabledFor` gives a different answer from its `enabled`. Such a
  logger now gets the events that `enabled` accepts. A logger that overrides `enabledFor`
  overrides `enabled` too.
- **Direct `receive` through a category wrapper.** The wrapper asks the inner logger before
  it forwards, as upstream does. An event given to `receive` of a category wrapper over a
  closed session is dropped by that check and is not counted as `rejected`, the same as a
  write. A direct `receive` on the session logger is counted as before.
- **Error value.** `LogEvent.error` is `Option[LogError]`, which holds the `Throwable` and
  its text. Each level method has a form that takes the error first. Before, an event held
  the text only and only `write` took an error.
- **Category prefix errors.** `CategoryPrefix.parse` fails with
  `FilterError.InvalidCategoryPrefix`, which holds the input and one of the six upstream
  rules, and its `message` gives the upstream text. Length is counted in code points.
- **Levels.** `Level` has `<`, `<=`, `>` and `>=`. `Logger.minLevel` takes a level or a
  `LevelSwitch`.
- **Fan-out.** `Logger.fanOut` copies its loggers and asks each one's `enabled`.
- **Number text.** A `Double` has one layout on each target. Before, Scala.js gave `3` where
  the JVM gave `3.0`.

One pinned scenario has no Scala equivalent. "Interface is the same on each target" reads
the interface file that the MoonBit toolchain writes for each target. The Scala module has
one source tree for the three targets, so there are no interfaces to compare.

Scala additions (rule 4). The first two and the last cover inputs that no pinned scenario or
test row holds. The third is a difference in the mapping of types, and the owner decides
whether to accept it:

| Addition | Reason | Local evidence |
| --- | --- | --- |
| `Format.line` writes a control character as `\uXXXX` and puts two spaces after a line feed. Upstream writes the text as it is. | A value cannot forge a second log line or send an escape sequence to a terminal. | R313 "Control characters in a line" |
| A filter outside a category wrapper checks its rules with that category. Upstream checks them with no category. | A rule for a category applies in either wrapping order (R30). | R318 "Filter outside a category wrapper" |
| A `Double` prints in the JVM layout (`3.0`, `1.0E7`). Upstream has one number type, and its number 3 prints as `3`. The pinned fixtures with a whole number pass in Scala with an `Int` or a `Long`. A Scala `Double` that holds 3 prints as `3.0`, and `1.5` and `9.5` print as upstream prints them. | Scala has `Int` and `Long` for counts. A Scala developer reads `3.0` as a `Double`, and the Kyo JSON writer gives nested values the same layout. | R320 "Number text on each target" |
| The template and each `Arg` are read when the write runs, and only for an enabled level. Upstream reads the values at the call. | A Kyo write is a value that does nothing until it runs. A disabled level costs nothing. A change to a source value after the write has run does not change the event. | R308, R309 "A change to an argument does not change the event" |

The text of a `Double` reads back as the same number on each target. For a number below the
smallest normal `Double` (about 2.2E-308) the targets can pick different digits: the smallest
positive number is `4.9E-324` on the JVM and `5.0E-324` on Scala.js. The fixed values of R320
have one text on each target, and a generated law checks the layout and the read-back on
each target.

Differences in API shape that remain:

| Upstream | Scala | Reason |
| --- | --- | --- |
| Free functions `with_category`, `min_level`, `filter_rules`, `with_property`, `fan_out` | Methods `category`, `minLevel`, `filtered`, `withProperty`, `withProperties` and `Logger.fanOut` | Methods on the trait read in call order. |
| `log`, `enabled_for` | `receive`, `enabledFor` | Scala names. |
| Values are `Json` | `Arg(value)` with a `LogEncoder`, or `LogValue.encode` with a Kyo `Schema` | Typed values. A `LogValue` holds JSON text and display text and cannot change. |
| `error? : Error` on each method | A second form of each method with a leading `Throwable` | A default argument cannot follow `Arg*`. |
| `event.error : Error?` | `Option[LogError]` with `value` and `text` | The text is read one time under the bind guard of the session. |
| `raise FilterError` | `Result[FilterError, CategoryPrefix]` | Errors are values. |
| `InvalidCharacter(Char)` | `InvalidCharacter(codePoint: Int)` | A Scala `Char` is one UTF-16 unit. |
| `Show` for `LevelFilter` | `Render[LevelFilter]` | An enum keeps its `toString`. |
| `FilterRules::new`, `from_level`, `off`, `with_rule`, `default_filter` | A case class with `default` and `categories`, and `fromLevel`, `off`, `withRule`, `rules` | Equality by value comes with the case class. |
| `LevelSwitch::new`, `FilterSwitch::new`, `get`, `set` | `LevelSwitch.init`, `FilterSwitch.init`, `get`, `set`, all `< Sync` | State is an effect. |
| `MemoryLogger::new`, `events()` gives a copy | `Logger.memory`, `events`, both `< Sync` | State is an effect. The vector cannot change. |
| `scoped(logger, pairs, body)` | `Logger.scoped(properties)(body)` with the logger from `Env[Logger]`, and `Log.withProperty` | The ambient logger is a Kyo environment value. |
| `to_line()` | `Format.line(event)` | Formatters are apart from the event. |
| Reads give copies of mutable values | Immutable `Vector`, `Property`, `LogValue` | No copy is needed. The three "does not change the event" scenarios assert that a changed copy leaves the event as it was. |

The quoting rules of the messages are in `moonrockz.lander.core.Quoted`, which
`TimeLimitError` uses too. The table of characters that do not print comes from
`builtin/char.mbt` of the MoonBit core library, because the pinned repository does not hold
it. `Logger.kyoBackend` and `Logger.diagnostic` have no counterpart in the pinned
`pkgs/logging` package. `kyoBackend` has no test of its own. Neither is part
of this evidence.

## J1.15 — Logging configuration parity evidence

The [logging settings guide](website/docs/journeys/log-settings.md) covers the pinned
[`logging-configuration` specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/logging-configuration/spec.md):
4 requirements and 9 scenarios. Local requirements R327 to R332 hold the 9 scenarios and 47
more: 15 from the pinned tests, 24 from rules read in the pinned source, and 8 for the Scala
rules below.

| Pinned requirement | Scenarios | Local requirement | Scala evidence beyond the `SettingsParityTest` group of the same name |
| --- | --- | --- | --- |
| Portable declarative logging binding | 2 | R327 | `logging_settings.feature`, `ConfigNodeSectionTest` in `config` |
| Declarative level, category and console schema | 2 | R328 | `logging_settings.feature`, `SettingsParityLaws` option text law |
| Named rolling file sinks with explicit base directory | 2 | R329 | `logging_settings.feature`, `SettingsParityLaws` directory law |
| Queue limits and strict validation with blame | 3 | R330 | `logging_settings.feature`, `SettingsParityLaws` unknown key and queue limit laws |
| `AbsolutePath` of `pkgs/core` (3 pinned tests, no scenario) | 0 | R331 | `AbsolutePathTest` and `AbsolutePathLaws` in `core` |
| None | 0 | R332 | `SettingsParityTest`, `JvmLoggingBindTest` in `lander`, `logging_settings.feature` |

`SettingsParityTest` has one group for each of R327 to R330 and R332 and one leaf for each
scenario. The fixtures are the TOML texts of the 13 tests in
`pkgs/hosting/logging/config/bind_test.mbt`, loaded with `MixedConfig.load`. Leaves marked
"pinned test" assert rows of those tests and of the 3 tests in
`pkgs/core/absolute_path_test.mbt` that no scenario names. Leaves marked "pinned source"
assert a rule read from `bind.mbt`, `pkgs/config/file_tree_path.mbt`,
`pkgs/config/unknown_keys.mbt` and `pkgs/logging-hosting-async/settings.mbt` that no upstream
test asserts. R31 is unchanged.

One upstream scenario name changes (rule 1). "Binding runs on all four targets without I/O"
is "Binding runs on all targets without I/O" here, because Scala has three targets. Its
evidence is the type of the binder, which has no effect, and the count of tests that each
target reports.

Where each target ran (rule 3): CI run
[51054877812](https://github.com/moonrockz/moon-lander-scala/actions/runs/51054877812) at
commit `1a88b75` passed the `Linux JVM and acceptance`, `Windows JVM and acceptance`,
`Scala.js` and `Scala Native` slices. Its Linux and Windows JVM slices each report 24 tests
in `lander`, 24 passed. `JvmLoggingBindTest` has a POSIX half and a Windows half: the first
runs in the Linux slice and the second in the Windows slice. The JVM and Scala.js suites
report 154 tests in `logging`, 67 in `core` and 55 in `config` on the Windows ARM64
development machine. Scala Native does not link on that machine. A Linux run under WSL at
commit `b5b0d53`, which has the same Scala sources, reports 154 tests in `loggingNative`,
67 in `coreNative`, 55 in `configNative` and 23 in `loggingTckNative`, all passed. With that
run `openspec/port.yaml` marks `logging-configuration` as `ported`.

Differences removed:

- **Section path.** `LoggingConfig.bind` takes the path of the section, which starts each
  failure path. Before, each path started with `logging`.
- **Caller defaults.** The binder takes defaults. A present section keeps the default level,
  the category rules, the console, the files and each queue limit of the defaults for the
  keys that it does not set. Before, the binder had fixed defaults.
- **Unknown keys.** `UnknownKeys.Allow`, `Reject` and `RejectExcept(paths)`. Before, every
  unknown key failed.
- **Rules-only binding.** `LoggingConfig.bindRules` reads `level` and `categories` and
  checks no other key.
- **Option text.** An option text ignores ASCII case and tab, line feed, carriage return and
  space at its ends. Before, the Scala binder used the case rules of the JVM and did not
  trim. A text that matched only by a Unicode case rule, such as U+017F for `s`, now fails.
- **Base directory and directories.** The binder takes an `AbsolutePath` and resolves each
  `directory` to a `LogDirectory` with the upstream rules on each target. Before, the JVM
  adapter asked `java.nio.file`, and Scala.js and Scala Native had no rule. These texts
  change on the JVM: a relative directory with `\` fails; `/var/log/acme` on Windows and
  `C:/logs` on a POSIX platform fail, where before the first took the drive of the base and
  the second was a relative name; `x/../logs` keeps its `..`, so it is not a duplicate of
  `logs` at bind time; and two directories that differ only in case are two file sets on
  Windows at bind time. The marker lock of the JVM writer still stops a second writer of one
  file set when it opens.
- **File order.** Files are read shorter names first and then by UTF-16 unit, the order of
  `String::compare` in the MoonBit core library, so the later name in that order holds a
  duplicate failure.
- **Failures.** A failure is `ConfigError.Decode` or `DecodeAt` at the key with the sources
  of the value. A record limit above the queue limit names both keys in one
  `ConfigError.Validation` when both are set, and the one key that is set otherwise. Before,
  a failure was a `ConfigError.Control` with one path text. The diagnostic code changes from
  `config.control` to `config.decode` or `config.validation`.
- **Queries.** `LoggingSettings.allows` and `consoleAllows`, and `minimum` of a console and a
  file.

Scala rules (rule 4). Each covers inputs that no pinned scenario or test row holds, and R332
asserts each one:

| Rule | Reason | Local evidence |
| --- | --- | --- |
| A failure does not hold the configured value. Upstream writes the escaped text into the message of an invalid option text and the directory into the message of a duplicate file set. | R31 and the rule of `DecodeError`: a secret in the wrong key does not reach a log or a terminal. The pinned tests assert paths and no message text. | R332 "Failure text holds no configured value" |
| A file table name must be a `SinkName`. | Reports name the destination `file.<name>`. | R332 "File name must be a sink name" |
| Unknown keys and category entries of one table are checked shorter names first and then by UTF-16 unit. Upstream checks them in the order of the source text. | A `ConfigNode` holds its fields in a map with no order. With two invalid entries in one table, the two implementations can name different keys. | R332 "Sibling keys are checked shorter names first" |
| A file with no `directory` fails at the file table with `DecodeError.MissingField("directory")`. Upstream fails at `logging.files.<name>.directory` with the detail `no value`. | The shape of a missing field in the Scala configuration module. | R332 "Missing directory names the file table and the field" |
| An exception path with no step accepts every key. | Upstream cannot write such a path. A `DecodePath` can. | R332 "Empty exception path accepts every key" |
| A value with no source has the source `none` in a queue conflict. | A node made from values in code has no origin, and a `Violation` needs one. | R332 "Queue conflict of values with no source" |
| The JVM adapter rejects a directory that is not absolute on its platform, or that the platform cannot read as a path, at the `directory` key. Upstream accepts the text and fails when the file opens. | The operator reads the key and the source at startup. | R332 "JVM adapter rejects a directory that is not absolute on its platform" |

A table in the shape of a secret reference is not a difference. `MixedConfig.load` gives a
table with the one key `env`, `file`, `command` or `keyring` to the binder as a secret
reference, where upstream keeps the table. A `categories` table with the one prefix `file`
is such a table. The binder reads the reference as the table that it was written as and
never resolves it, so the result is the upstream result. A layer replaces such a table as a
whole in both implementations. R328 "Category named as a secret key" asserts these cases.
Limits of this evidence:

- **Two keys of a queue conflict.** A `Violation` holds only `KeyPath` values. For a section
  path with a name that a `KeyPath` cannot hold, such as `services."worker.a".logging`, the
  failure names the record key alone.
- **Rule texts.** The Scala rule texts name the rule and the accepted texts. They are not
  the upstream messages, which hold the value.
- **MoonBit core rules.** The trim set and the ASCII case rule of an option text and the
  order of file names were read from the core library that the local MoonBit toolchain
  `1.0.0-rc1+3c0520448` installs. They are not verified against the toolchain that the pinned
  commit names.

Seeded faults: 41 faults were put one at a time into `Settings.scala`, `AbsolutePath.scala`
and `JvmLogging.scala`, and each one fails at least one test on the JVM. One fault passed the
first run: any Unicode letter before `:` was a drive letter. Two rows of `AbsolutePathTest`
now fail it.

Differences in API shape that remain:

| Upstream | Scala | Reason |
| --- | --- | --- |
| `bind_session_settings(config, base_dir~, key~, defaults?, unknown~)` raises | `LoggingConfig.bind(section, base, path, defaults, unknown)(locate)` returns `Result` | The caller gives the node. Errors are values. |
| `bind_filter_rules(config, key~, default_level~)` | `LoggingConfig.bindRules(section, path, defaultLevel)` | The same. |
| `SessionSettings` with typed limits | `LoggingSettings[P]` with `Limits` | Existing Scala types. |
| `RollingPolicy`, `Retention` | `rolling`, `maxBytes`, `retained: Option[Int]` until J1.17, which gives `FileSettings` the values `FileSet` and `Retention` | `logging-sinks` owns the rolling types. |
| `SinkFilter::Inherit`, `Rules` | `Option[FilterRules]` | A destination with no rules uses the session rules. |
| `FileSink::directory(): LogDirectory` | `FileSettings.directory: P` | `P` is the handle of the adapter: `LogDirectory` for the portable binder and `Path` on the JVM. |
| `UnknownKeys` in the configuration package | `UnknownKeys` in the logging module | No other Scala binder runs the check. |
| `Decode(failure={at: [...]})` | `Decode`, `DecodeAt`, `Validation` | The error types of the Scala configuration module. |
| `Decode` with the detail `no value` at a missing `directory` | `Decode` at the file table with `MissingField("directory")` | The shape of a missing field in the Scala configuration module. |
| `SessionSettings.filter_switch()` | No switch in the settings. `Session.filters` starts from the rules. | Settings are values. The pinned test row "the settings hold no switch" cannot be written. The other three rows are asserted on rules. |
| `FileTreePath` | A private tree in `LogDirectory` | Only directory resolution is ported. |

## J1.16 — Named JSON properties parity evidence

The [named properties guide](website/docs/journeys/named-properties.md) covers the pinned
[`object-json-properties` specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/object-json-properties/spec.md):
5 requirements and 10 scenarios. Local requirements R333 to R337 hold the 10 scenarios and 25
more: 16 from the pinned tests, 3 from rules read in the pinned source, 4 for Scala rules, one
for the requirement text about numbers that are not finite, and one for the run on each
target.

| Pinned requirement | Scenarios | Local requirement | Scala evidence beyond the `ObjectJsonParityTest` group of the same name |
| --- | --- | --- | --- |
| Opt-in object format | 2 | R333 | `named_properties.feature`, `ObjectJsonLaws` schema law |
| Last value and complete duplicate history | 2 | R334 | `named_properties.feature`, `ObjectJsonLaws` winner and history law |
| Preserve JSON values | 2 | R335 | `named_properties.feature`, both laws with a value of each JSON type |
| Public rolling sink selection | 1 | R336 | `ObjectJsonFilesTest` in `lander`, `named_properties.feature` |
| Context property precedence in named JSON | 3 | R337 | `named_properties.feature`, `ObjectJsonLaws` with an outer and an inner scope |

`ObjectJsonParityTest` has one group for each of R333 to R337 and one leaf for each scenario
that needs no file. `ObjectJsonFilesTest` has the 8 leaves of R336 that write files through
`JvmLogging.bind`, `JvmLogging.file` and `Session.open`. Each record is decoded with `ujson`,
which shares no code with the formatter. R33 is unchanged.

The pinned tests and programs, and where their rows are asserted:

| Pinned source | Tests | Scala leaf |
| --- | --- | --- |
| `pkgs/logging/formatting/object_json_test.mbt` | 3 | R334 "Object properties retain last values and complete interleaved histories", R334 "No repeated names", R334 "A null last value wins", R335 "Strings remain one physical JSON line" |
| `pkgs/logging/formatting/context_format_test.mbt` | 3 of 6 | R337 "Ordered array writes context before event properties", "Precedence and metadata isolation in one record", "Unique context properties do not create duplicateProperties" |
| `pkgs/logging/formatting/README.mbt.md` | 1 | R333 "Named JSON with complete duplicate history", "Event lookup keeps the first occurrence" |
| `pkgs/logging-hosting-async/runtime/files_wbtest.mbt` | 1 | R336 "File sinks include context in both schemas" (the two JSON files) |
| `pkgs/logging-hosting-async/settings_test.mbt` | 1 | R336 "JSON policies share file ownership and default to the ordered array" |
| `pkgs/logging-hosting-async/README.mbt.md` | 1 | R336 "Select named properties for a rolling JSON file" |
| `tests/logging-sinks-acceptance/acceptance_wbtest.mbt` | 3 | R336 "Object records across file rolls", "Named record of the second pinned event", "Ordered array of the second pinned event", "A restart keeps the policy", "Context enrichment reaches a JSONL v2 file", "A configured file drains JSONL v2 records" |
| `tests/registry-consumers/logging/main.mbt` | 1 | R333 "Registry consumer reads the last path" |
| `tests/registry-consumers/logging-hosting-async/main.mbt` | 1 | R336 "Select named properties for a rolling JSON file" (the program only compiles the policy argument) |

Rows of these tests that belong to another capability stay with it. The text and console
lines of `files_wbtest.mbt` and of the two acceptance programs belong to `logging-sinks`.
So do their ownership rows: `assert_no_owner` after the close in the three acceptance tests,
and the equal marker path of the two policies in `settings_test.mbt`. The Scala leaf for
`settings_test.mbt` compares the directory, the stem and the format of the two file sets, and
"A restart keeps the policy" opens the same files a second time after the close.
The `--log-level` flag of the configured host program belongs to `host-lifecycle`: the Scala
leaf sets the level from a later configuration layer. The browser console payload belongs to
`browser-console-logging`. The rows of `bind_test.mbt` for the `json_properties` key are in
J1.15.

Upstream writes a property value as a `Json` value. Scala writes a value with a
`LogEncoder`, and `LogValue.encode` reads any type with a Kyo `Schema`. The tests write each
upstream value in this form, and R335 "Scala values write the pinned JSON values" asserts
the JSON text of each one:

| Upstream value | Scala value |
| --- | --- |
| `Json::null()` | `LogValue.empty` |
| `[1, Json::null()]` | `Vector[Option[Int]](Some(1), None)` |
| `{ "nested": [true, 2] }` | a case class with the field `nested: Vector[Boolean \| Int]` |
| `[1, Json::null(), { "nested": true }]` | `Vector[Option[Int \| FlagJson]]` with a case class `FlagJson(nested: Boolean)` |
| `{}` | a case class with no field |

Where each target ran (rule 3): the JVM and Scala.js suites ran on the Windows ARM64
development machine, 184 tests in `logging` on each. `ObjectJsonFilesTest` and the feature
ran on the JVM there: 32 tests in `lander` and 29 in `acceptance`. Scala Native does not
link on that machine. A Linux run under WSL, at the commit before this record, reports 184
tests in `loggingNative`, 23 in `loggingTckNative`, 67 in `coreNative` and 55 in
`configNative`, all passed. CI run
[51064650014](https://github.com/moonrockz/moon-lander-scala/actions/runs/51064650014) at
commit `47846ac` passed the `Linux JVM and acceptance`, `Scala.js` and `Scala Native`
slices.

Code changes. Neither changes a byte that the formatter writes:

- **One rule for the winner and the history.** `NamedProperties.of` holds the rule.
  `Format.json` and `ConsolePayload.render` read it. Before, each had its own copy.
- **Formatter choice of a file.** `FileSettings.render` gives the text of one record for a
  file on each target. Before, the choice was inside the JVM adapter.

Status. `openspec/port.yaml` keeps `object-json-properties` at `partial`. The pinned
requirement "Public rolling sink selection" says that tests decode rolling files "on native
and JS", the two upstream targets with a file system. The Scala rolling file destination is
in `moon-lander` and runs on the JVM. Scala.js and Scala Native have the formatter and the
choice of formatter, and no file destination at J1.16. The exit needs adapters on each
target and the eight file scenarios, including the pinned TOML through the public binder,
passing on JVM, Node.js and Scala Native. J1.19 supplies that reusable delivery contract.

Differences that this slice found and does not remove. Each is in the JSON text and not in
the decoded value, and each is the same in both schemas, so `logging-sinks` owns them:

- **Number text.** A Scala `Double` that holds 3 prints as `3.0`, and a large one as
  `1.0E21`. Upstream prints `3` and `1e+21`. R320 of J1.14 fixes the Scala layout.
- **Kept number text.** Upstream can keep the text of a number (`Json::number(1.0,
  repr="1.00")`). A Scala value comes from a `Schema` and has no such text.
- **Half of a surrogate pair.** Scala writes it as a `\u` escape. The MoonBit core library
  that the local toolchain installs writes it as it is.
- **Text inside a nested value.** Kyo's JSON writer escapes a text inside a value that a
  `Schema` encodes. `JsonString.quote` escapes a text given as a `String`. The pinned rows
  hold no text inside a nested value with a character that the two could escape in a
  different way.

Seeded faults: 29 faults were put one at a time into `Format.scala` (18), `Settings.scala`
(6), `Event.scala` (2), `ConsolePayload.scala` (2) and `JvmLogging.scala` (1), and each one
fails at least one test on the JVM. Decision EVD-2 of the design lists them. They cover the first value as the winner, a history without the winner, in
reverse order, for a name that occurs one time or only from three values, an empty
`duplicateProperties`, names in sorted order or in the order of the last occurrence, a wrong
schema version, the object format as a default, a property that replaces `level`, a value
written as text, template properties before context properties, inner context before outer
context, a text file that the policy changes, a file that ignores its policy, and a history
name of the console payload without JSON escapes.

Differences in API shape that remain:

| Upstream | Scala | Reason |
| --- | --- | --- |
| `format_json_line(record)` and `format_json_object_line(record)` | `Format.json(record, mode)` with `JsonProperties.OrderedArray` as the default | The file settings hold the same type as the argument. |
| `FileSink::new(json_properties=NamedObject)` and `json_properties()` | `FileSettings.properties`, bound from `json_properties` | Settings are values that the binder makes. |
| `LogRecord::capture(event, timestamp)` | `LogRecord(sequence, timestamp, event)` | Existing Scala type. |
| A `Json` value for a property | A value with a `LogEncoder` or a Kyo `Schema` | See the table of values above. |
| None | `NamedProperties.of(properties)` and `NamedProperties.of(event)` | One place for the rule that two writers use. |

## J1.17 — Rolling plan parity evidence

The [rolling plan guide](website/docs/journeys/rolling-plan.md) covers the pinned package
[`pkgs/logging/rolling`](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging/rolling):
37 tests in 4 files and 4 checked examples in its README. It is the pure part of
`logging-sinks`: the file name, the file action for the next record and the files that
retention deletes. Local requirements R338 to R343 hold 59 scenarios: 37 for the pinned
tests, 4 for the README examples, 7 for rules read in the pinned source, 10 for Scala rules
and one for the run on each target.

| Local requirement | Scenarios | Pinned tests and examples | Scala evidence beyond the `RollingParityTest` group of the same name |
| --- | --- | --- | --- |
| R338 Typed rolling values | 13 | 9 | `RollingLaws` stem law and byte count law, `rolling_plan.feature` |
| R339 Owned file names | 8 | 6 | `RollingLaws` name law, the `UtcFormat` leaf and law of `TextEncodingTest`, `rolling_plan.feature` |
| R340 The file plan | 25 | 19 | `RollingLaws` plan law with a model directory, `rolling_plan.feature` |
| R341 Retention selection | 8 | 7 | `RollingLaws` retention law, `rolling_plan.feature` |
| R342 Settings hold the typed rolling values | 4 | 0 | `SettingsParityTest`, whose expected failure texts did not change |
| R343 One rolling suite on each target | 1 | 0 | The same source on each target |

`RollingParityTest` has one group for each of R338 to R343 and 58 leaves. A leaf has the name
of its pinned test and the suffix `(pinned test)`, `(pinned README)` or `(pinned source)`. A
leaf for a Scala rule has `(Scala only)`. The fifty-ninth scenario is the `UtcFormat` leaf of
`TextEncodingTest`. The scenario names of the pinned `logging-sinks` specification are not
used: they assert written files, and this slice asserts the plan. R32, R34, R76, R77 and R78
are unchanged.

The pinned tests, and where they are asserted:

| Pinned source | Tests | Scala group |
| --- | --- | --- |
| `pkgs/logging/rolling/settings_test.mbt` | 9 | R338, one leaf for each test |
| `pkgs/logging/rolling/names_test.mbt` | 5 | R339, one leaf for each test |
| `pkgs/logging/rolling/state_test.mbt` | 17 | R340, one leaf for each test |
| `pkgs/logging/rolling/retention_test.mbt` | 6 | R341, one leaf for each test |
| `pkgs/logging/rolling/README.mbt.md` | 4 | R339 "the file set owns only its exact names", R340 "a day with two size rolls" and "a restart appends to the newest file of the day", R341 "keep the newest three files" |

Each leaf uses the fixture values of its pinned test: the stem `acme`, the time
2026-10-27T00:00:00Z (the epoch millisecond 1793059200000, the UTC day 20753), the byte limits
and the record sizes. A plan is compared as text, for example `open acme-20261027.log at 0`
and `roll acme-20261028_002.log at 40`.

Where each target ran (rule 3): the JVM and Scala.js suites ran on the Windows ARM64
development machine, 249 tests in `logging` on each. `loggingTckJVM` reports 23 tests,
`lander` 32 and `acceptance` 29 on the JVM there. Scala Native does not link on that machine.
`mise run build` compiles the Native main and test sources of `logging` there.
A Linux run under WSL, at the commit before this record, reports 249 tests in
`loggingNative`, 23 in `loggingTckNative`, 67 in `coreNative` and 55 in `configNative`, all
passed. CI run
[51080910230](https://github.com/moonrockz/moon-lander-scala/actions/runs/51080910230) at
commit `d45ae3d` passed the `Linux JVM and acceptance`, `Scala.js` and `Scala Native`
slices. Its [Native job](https://github.com/moonrockz/moon-lander-scala/actions/runs/51080910230/job/157726005113)
prints `[test-counts]`: `loggingNative` 249 and `loggingTckNative` 23, all passed.

Code changes:

- **A pure rolling source.** `Rolling.scala` in `moon-lander-logging` holds `StemRule`,
  `RollingError`, `Stem`, `ByteCount`, `FileByteLimit`, `RetainedFileCount`, `RollingPolicy`,
  `Retention`, `FileFormat`, `FileSet`, `LogFileName`, `ListedFile`, `FilePlan` and
  `RollingState`. It has no effect type and no `java.nio` call. It reads a time only through
  `UtcFormat.epochDay`, which reads the epoch second of the `Instant`.
- **Date functions.** `UtcFormat` gains `epochDay`, `compactDate`, `daysInMonth` and
  `daysFromCivil`. They share one conversion from a day to a date with the timestamp
  formatter. The text of a timestamp does not change.
- **Stem rules.** `Stem.parse` gives `Result[RollingError.InvalidStem, Stem]` with the six
  pinned rules in the pinned order. `Stem.Invalid` is removed.
- **File settings.** `FileSettings` holds `files: FileSet` and `retention: Retention`. `enum
  Rolling`, `maxBytes` and `retained` are removed. The constructor is public and has the pinned
  defaults.
- **Binder.** It makes the typed values. The path, the text and the order of each binding
  failure do not change. The binder maps `Empty`, `TooLong`, `NotLetterStart` and
  `InvalidCharacter` to the one text that it had for them.
- **JVM writer.** `RollingWriter` reads the policy, the limit and the retention from the new
  values. It has no other change.

Scala additions (rule 4). Each is a rule for an input that the pinned tests do not hold:

- **A time outside 1970 to 9999.** Upstream takes a `LogTimestamp`, which holds only that
  range. `kyo.Instant` holds more. The plan uses the nearest day: `acme-19700101.log` for an
  earlier time and `acme-99991231.log` for a later time. R340 "A time outside 1970 to 9999
  plans the nearest day" asserts it.
- **The size of the open file.** `RollingState.wrote` stops at the largest `Long`. Upstream
  adds two `Int64` values with no check. R340 "The size of the active file stops at the
  largest number" asserts it.
- **Text order.** `Stem` and `LogFileName` sort texts as the MoonBit core library does: the
  shorter text first, then by UTF-16 code units. The rule was read in the core library that
  the local toolchain installs, as in J1.15. R338 "Rolling values compare by their numbers"
  asserts it. No pinned row sorts two stems or the names of two file sets.
- **Defaults of `FileSet`.** `FileSet(stem)` has the default format and policy. R342 "File
  settings made in code hold the defaults" asserts it.

What stayed open after this slice. `RollingWriter` in
`modules/lander/src/main/scala/moonrockz/lander/JvmLogging.scala` had its own copy of the
rules and did not call the plan. A reading of its code at commit `d45ae3d` found these
differences, and no test of this slice ran the writer against the plan. J1.18 removes
`RollingWriter`. The JVM file destination is now the portable writer, which calls the plan.
The [J1.18 section](#j118--file-writer-parity-evidence) names the test for each row. The
table keeps the reading and the line numbers of that commit:

| Case | `RollingWriter` | The plan | Lines of `JvmLogging.scala` |
| --- | --- | --- | --- |
| A restart when the directory holds a file of a later day | Takes the newest owned file of all days and stays in it when its day is not before the day of the record | Counts only the files of the day of the record, and opens the first or the newest file of that day | 238 to 239 |
| A new day with an open file, when files of the new day exist | Does not list the directory. Takes the first name of the day, and when that file has no room opens `_001`, also when `_001` and `_002` exist | Reads the listing and continues the newest file of the new day: `roll acme-20261028_002.log at 40` in the pinned test | 238 to 239, 245 to 251 |
| An owned name that is a directory or a link | Leaves the entry out of its listing. It appends to the newest regular file, and a roll onto that name fails with `IOException("not a regular log file")` | Counts the entry as the newest name and opens the next sequence number | 154, 185 to 186 |
| Retention when the active file is not among the newest files | Keeps the newest `n` listed files and also the active file: `n + 1` files | Keeps the active file and the newest `n - 1` other files: `n` files | 209 |
| The largest sequence number | `Math.incrementExact` throws `ArithmeticException` | Fails with `RollingError.SequenceExhausted` | 147 |
| A time outside 1970 to 9999 with a dated file set | Throws `IOException("date outside log range")` | Plans the nearest day | 235 to 237 |
| A JSON Lines file whose last line has no line feed, at the first open | Opens the next file | Has no input for the content of a file | 246 to 249 |
| Retention after an open | Runs after each open, also the first open after a restart | The pinned documentation of `FilePlan` names retention after `Roll` | 197, 201 to 203 |

The same reading finds the same rule in both for an exact fit, for an oversized record in an
empty file, for a clock that moves back in one run, for the validity of a date and for the
text form of a sequence number (line 244, lines 139 to 147 and 157 to 164), and the same
marker name (line 124).

Open in `logging-sinks` after J1.18: a file system adapter for Scala.js and Scala Native,
the console sink, the text formats and the failure type of a session. `openspec/port.yaml`
keeps `logging-sinks` at `partial`.

Seeded faults: 70 faults were put one at a time into `Rolling.scala` (57), `TextEncoding.scala`
(4), `Settings.scala` (6) and `JvmLogging.scala` (3), and each one fails at least one test on
the JVM. Decision EVD-2 of the design lists them. They cover the exact fit, the empty-file
rule, the day comparison, the text form of a sequence number, a real date, each retention
rule, the order of the stem rules, the device names, the marker name, each restart rule, the
last sequence number, the listing rule, the text order, the three smart constructors, the UTF-8 width, the
clamp of the day, the size at the largest number, each default, the binder values and the
binder texts.

Differences in API shape that remain:

| Upstream | Scala | Reason |
| --- | --- | --- |
| `LogFileStem` | `Stem` | The existing Scala name. |
| `StemRule::InvalidCharacter(Char)` | `StemRule.InvalidCharacter(codePoint: Int)` | A Scala `Char` is one UTF-16 unit and cannot hold each code point. |
| A function that raises `RollingError` | A function that returns `Result` with one case of `RollingError` | A caller matches only the case that can occur. |
| `FileByteLimit::default()`, `Retention::default()` and the other default functions | `FileByteLimit.default`, `Retention.default` as values | Scala constants. |
| `to_int64()`, `to_int()`, `to_string()` | `value` | The form of the other opaque types of the module. |
| `FileSet::new(stem, format, policy)` | `FileSet(stem, format, policy)` with defaults for the format and the policy | See the Scala additions. |
| `@formatting.LogTimestamp` | `kyo.Instant` | The time type of a Scala log record. See the Scala additions. |
| `Array[ListedFile]` and `Array[LogFileName]` | `Seq[ListedFile]` and `Vector[LogFileName]` | Immutable collections. |
| The binder writes `RollingError::message()` for a stem | The binder writes one of three texts with no stem | J1.15 keeps the configured value out of each binding failure. |
| None | `RollingPolicy.dated` and `RollingPolicy.byteLimit`, visible only inside `moonrockz.lander.logging` | The plan reads them. Before J1.18 they were visible inside `moonrockz.lander`, because `RollingWriter` read them. |
| Only the package makes a `RollingError` | The cases of `RollingError` and `StemRule` have public constructors | Scala enum cases. A test compares a failure with a value that it makes. |
| `SessionSettings::new(files=...)` rejects two equal file sets | `FileSettings(...)` is public, and `LoggingSettings` takes files only from the binder | The typed session settings belong to a later slice of `logging-sinks`. |

## J1.18 — File writer parity evidence

The [file writer guide](website/docs/journeys/file-writer.md) covers the pinned `FileOutput` of
[`pkgs/logging-hosting-async/runtime/destinations.mbt`](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/runtime/destinations.mbt)
and the 17 tests of
[`runtime/files_wbtest.mbt`](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/runtime/files_wbtest.mbt).
It is the second part of `logging-sinks`: one writer that takes the ownership of a file set,
follows the rolling plan of J1.17, runs the retention after each open and gives a typed fault
for each failed step. The writer reaches the file system through the port `FileIo`. Local
requirements R344 to R349 hold 71 scenarios: 17 for the pinned tests of `files_wbtest.mbt`, 3
for tests adapted from `ownership_wbtest.mbt`, 20 for rules read in the pinned source, 8 for
Scala rules, one for a generated law, 6 for the other leaves of the file system contract, 8
for the rules of the JVM adapter, 6 for the feature scenarios and 2 for the runs.

| Local requirement | Scenarios | Pinned tests | Scala evidence beyond the `FileWriterParityTest` group of the same name |
| --- | --- | --- | --- |
| R344 One file system port and a typed fault | 10 | 2 | Two leaves of `FileIoContract`, one leaf of `JvmFileIoTest` |
| R345 One writer owns a file set | 17 | 4, and 3 adapted from `ownership_wbtest.mbt` | Three leaves of `FileIoContract`, six leaves of `JvmFileIoTest`, two scenarios of `file_writer.feature` |
| R346 Roll files through the plan | 22 | 5 | `FileWriterLaws`, two leaves of `FileIoContract`, one leaf of `JvmFileIoTest`, two scenarios of `file_writer.feature` |
| R347 Retention at each open | 10 | 4 | One leaf of `FileIoContract`, one scenario of `file_writer.feature` |
| R348 Failures of a file set | 10 | 2 | One leaf of `FileIoContract`, one scenario of `file_writer.feature` |
| R349 One file writer on each target | 2 | 0 | The same source on each target, and `JvmFileIoTest` as a whole |

`FileWriterParityTest` has one group for each of R344 to R349 and 46 leaves. A leaf has the
name of its pinned test and the suffix `(pinned test)`. A leaf with `(pinned source)` asserts
a rule read in `destinations.mbt`, and a leaf with `(Scala only)` asserts a rule that the port
adds. R32 and R34 have no changed requirement text, so the change has no `MODIFIED` entry.
Three expectations of `FileDeliveryTest` changed. The list is below.

The 17 pinned tests, and where they are asserted:

| Pinned test of `runtime/files_wbtest.mbt` | Scala group |
| --- | --- |
| `live FilterSwitch updates an inheriting file sink without reopening the file` | R344 |
| `file sinks respect include_context for Text and include context in JSONL v1 and v2` | R344 |
| `no file-directed event creates no directory, marker or file` | R345 |
| `the first event creates the directory, marker and file; close releases the marker` | R345 |
| `a file set that another writer owns fails, and no file changes` | R345 |
| `two formats in one directory keep their own markers and files` | R345 |
| `a restart appends to the newest file of the period and keeps its bytes` | R346 |
| `a size roll writes whole records, exact fits stay, and one byte more rolls` | R346 |
| `a record larger than the file limit goes whole into an empty file` | R346 |
| `the writer period does not move back with the clock` | R346 |
| `a new day continues a file of that day from an earlier run` | R346 |
| `a replacement that cannot open stops the file and skips retention` | R347 |
| `a deletion failure is reported and the active file keeps the event` | R347 |
| `retention leaves links, directories, unrelated files and other sets` | R347 |
| `keep all deletes nothing` | R347 |
| `a full disk stops the file and a partial write is not replayed` | R348 |
| `a directory that cannot be created is a create directory failure` | R348 |

Each leaf uses the fixture values of its pinned test: the directory `/logs`, the stem `acme`,
the time 2026-10-27T14:23:07.024Z (the epoch millisecond 1793110987024), the byte limits and
the failure texts. `MemoryFiles` in the tests of `moon-lander-logging` is the pinned `FakeFs`:
an in-memory directory with regular files, directories and links, failures on request, and a
record of each step that the writer calls. As in `FakeFs`, the marker file is the ownership.

A pinned test reads the `SessionReport`. Since J1.24 a leaf reads the same facts from the `Delivery`
of the session.

Until then two leaves asserted a value that differs from the pinned test (rule 4). None does now:

| Pinned test | Upstream asserts | The Scala leaf asserts |
| --- | --- | --- |
| `file sinks respect include_context for Text and include context in JSONL v1 and v2` | The text line has `{Target=native RequestId=req-7}` | The same since J1.23. Before, the line had no braces |
| `a deletion failure is reported and the active file keeps the event` | `report.delivery_failed()` is false, because the pinned report keeps a retention failure apart from a failed delivery | The same since J1.24: `Delivery.successful` is true, and the deletion is a warning. Before, it was a failure |

The three tests of
[`runtime/ownership_wbtest.mbt`](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/runtime/ownership_wbtest.mbt)
use the file system of the process. Upstream runs them on native and wasm. `FileIoContract`
has a leaf for each under R345, with the pinned name and the suffix
`(adapted from ownership_wbtest.mbt)`, and `JvmFileIoTest` runs them on the JVM adapter. The
leaves are adapted: they use a file set with a size policy, so no file name depends on the
clock, and they write records through the writer where the pinned tests log events through a
session. The contract asserts that a refused write has a detail, and `JvmFileIoTest` asserts
the pinned detail `another writer has the lock`. No Scala.js or Scala Native adapter exists,
so the leaves run on no other target.

The pinned `logging-sinks` scenarios about written files, and the test for each. The portable
suite ran on the JVM and Scala.js. The contract, `FileDeliveryTest` and the feature run on the
JVM:

| Pinned requirement and scenario | Local evidence | Where it runs |
| --- | --- | --- |
| Sink failures are observable and isolated: "File output fails but console output survives" | In part. R348 "a full disk stops the file and a partial write is not replayed" asserts the failure, the two records that are not written and no second write. That test has no console. | Portable suite |
| Sink failures are observable and isolated: "Retention deletion fails" | R347 "a deletion failure is reported and the active file keeps the event", and `FileDeliveryTest` "R34 retention failure leaves the current writer healthy" | Portable suite, JVM |
| Combined time and size rolling: "One day has several size rolls" | R346 "a size roll writes whole records, exact fits stay, and one byte more rolls", the law, `FileIoContract` "the rolls and a restart keep the contents of each file" | Portable suite, JVM |
| Combined time and size rolling: "The first event of the next day" | R346 "a new day continues a file of that day from an earlier run" and "The file comes from the writer clock, and the record keeps its captured time". The day is the UTC day of the epoch second. No leaf sets a time zone. | Portable suite |
| Combined time and size rolling: "A backward clock does not reopen an older period" | R346 "the writer period does not move back with the clock", the law | Portable suite |
| Combined time and size rolling: "Record larger than the file limit" | R346 "a record larger than the file limit goes whole into an empty file" | Portable suite |
| Exclusive ownership and restart behavior: "Restart after a clean close" | R346 "a restart appends to the newest file of the period and keeps its bytes", `FileIoContract` "the rolls and a restart keep the contents of each file", the feature scenario "Roll at the size limit and continue the newest file after a restart" | Portable suite, JVM |
| Exclusive ownership and restart behavior: "Concurrent owner or stale ownership marker" | R345 "a file set that another writer owns fails, and no file changes", with the marker as the ownership, and `FileIoContract` "a second writer fails while the first one is active, and works after it", with a lock | Portable suite, JVM |
| Exclusive ownership and restart behavior: "No event means no file output" | R345 "no file-directed event creates no directory, marker or file", `FileIoContract` "a file set with no event has no lock file" | Portable suite, JVM |
| Retention touches only the owned file set: "Another file resembles a log" | R347 "retention leaves links, directories, unrelated files and other sets", `FileIoContract` "the retention deletes only old regular files that the file set owns" | Portable suite, JVM |
| Retention touches only the owned file set: "A new roll cannot open" | R347 "a replacement that cannot open stops the file and skips retention", `FileIoContract` "a failed open stops the write, deletes nothing and leaves the earlier file", `FileDeliveryTest` "R34 a restart that cannot open a file prunes nothing" | Portable suite, JVM |
| End of the ownership: "A file without a lock" | `FileIoContract` "a lock file without an owner does not stop the next writer" | JVM |
| End of the ownership: "Restart after a killed process on native and wasm" | None. No test kills a process. | None |

Where each target ran (rule 3): the JVM and Scala.js suites ran on the Windows ARM64
development machine, 296 tests in `logging` on each. `loggingTckJVM` and `loggingTckJS` report
23 tests each, `lander` 50 and `acceptance` 29 on the JVM there. Scala Native does not link on
that machine. `mise run build` compiles the Native main and test sources of `logging` and
`logging-tck` there.

A Linux run under WSL, at the commit before this record with the same Scala sources, reports
296 tests in `loggingNative`, 23 in `loggingTckNative`, 67 in `coreNative` and 55 in
`configNative`, all passed. CI run
[51108245323](https://github.com/moonrockz/moon-lander-scala/actions/runs/51108245323) at
commit `b62c076` passed the `Linux JVM and acceptance`, `Windows JVM and acceptance`,
`Scala.js` and `Scala Native` slices. Its [Native job](https://github.com/moonrockz/moon-lander-scala/actions/runs/51108245323/job/157929224017)
prints `[test-counts]`: `loggingNative` 296 and `loggingTckNative` 23, all passed.
The squash PR #28 [Native job](https://github.com/moonrockz/moon-lander-scala/actions/runs/52356836846/job/161958659062)
prints the same two counts with 0 failed and 0 skipped. The archived task text stays historical.

`FileIoContract` is compiled for each target and runs only on the JVM, in `JvmFileIoTest`.
The three leaves of `JvmFileIoTest` about symbolic links fail on a POSIX system that makes no
link. On Windows a process with no right to create a link makes none, and the leaves then
assert only that no file changed. The development machine has that right. The leaf of
`FileDeliveryTest` that moves an open log directory runs only on a POSIX system. On Windows
the file system gives no file key and no `SecureDirectoryStream`, so the adapter compares the
real path of the directory there, and no test covers the handle of the directory.

Code changes:

- **A portable writer.** `FileWriter.scala` in `moon-lander-logging` holds `SinkOperation`,
  `FileFault`, `FileFaultException`, `OpenFile`, `Ownership`, `OpenedFile`, `FileIo` and
  `FileOutput`. It has no `java.nio` and no `java.io` call. The writer reads `kyo.Clock` one
  time for a record and changes its state only after a step succeeded.
- **The plan.** `Rolling.scala` gains `FileSet.after(name)`. `RollingPolicy.dated` and
  `RollingPolicy.byteLimit` are visible only inside `moonrockz.lander.logging`.
- **The JVM adapter.** `RollingWriter` is removed. `JvmLogging.file(settings)` is
  `FileOutput.destination(settings, JvmLogging.fileIo())`, and `JvmLogging.fileIo()` is public.
  One adapter value serves one writer: it refuses a second log directory, and a second
  ownership while it has one. `JvmLogging.file` and `JvmLogging.outputs` keep their
  signatures.
- **The session.** `Session.scala` has no change. The destination maps a fault that stops a
  write to a failed write, a retention fault to a failed maintenance step and the faults of
  the close to a failed close. The message of the exception has the text of each fault. J1.24
  replaces this mapping.
- **The contract.** `FileIoContract` in `moon-lander-logging-tck` has nine leaves for an
  adapter whose ownership is a lock of the operating system. `moon-lander` has a test
  dependency on `moon-lander-logging-tck`.

The eight differences of the J1.17 record. Seven are removed, and each has a test:

| Case | Behavior now | Test |
| --- | --- | --- |
| A restart when the directory holds a file of a later day | The writer counts only the files of the day of the record | R346 "A restart counts only the files of the day of the record (pinned source)" |
| A new day with an open file, when files of the new day exist | The writer lists the directory and continues the newest file of the new day | R346 "a new day continues a file of that day from an earlier run (pinned test)", and the law |
| An owned name that is a directory or a link | The entry is counted, and the next name opens | R346 "A directory or a link with an owned name is counted, and the next name opens (pinned source)", `FileIoContract` "a directory with an owned name is not written to, and the next name opens" |
| Retention when the active file is not among the newest files | The active file and the newest `n - 1` other files stay | R347 "Retention keeps the active file and the newest n - 1 other files (pinned source)" |
| The largest sequence number | A `PlanFile` fault with the message of `SequenceExhausted` | R346 "No next file name is a plan file fault (pinned source)" |
| A time outside 1970 to 9999 with a dated file set | The file of the nearest day | R346 "A time outside 1970 to 9999 writes the file of the nearest day (Scala only)" |
| Retention after an open | After each open that succeeded, also the first open after a restart, and before the write. Never after a failed open. | R347 "Retention runs after each open and before the write, also at a restart (pinned source)" |
| A JSON Lines file whose last line has no line feed | Not removed. It is a Scala addition. | R346, four leaves with `(Scala only)` |

Expectations of existing tests that changed. All three are in `FileDeliveryTest`:

- **"R32 UTC periods never go back".** The file of a record comes from the writer clock, so
  the test drains the session after each event before it moves the clock. The assertions did
  not change.
- **"R34 keep files outside the supported period and avoid pruning on failed restart"** is now
  "R34 keep files outside the supported period and count a directory with an owned name at
  restart". Before, a directory named `audit_002.jsonl` made the restart fail, and the test
  asserted a failed delivery and an unchanged `audit.jsonl`. Now the plan counts the directory
  and opens `audit_003.jsonl`: the delivery succeeds, the directory stays, the event is in
  `audit_003.jsonl`, and the retention deletes `audit.jsonl` and `audit_001.jsonl`.
- **"R34 a restart that cannot open a file prunes nothing"** is new. It keeps the rule of the
  old leaf: with `audit_2147483647.jsonl` in the directory no next name exists, the write
  fails, and both old files stay.

`ObjectJsonFilesTest` and the other features did not change.

Scala additions (rule 4). Each is a rule for an input that the pinned tests do not hold:

- **A broken JSON Lines file.** A JSON Lines file that is not empty and does not end with a
  line feed is not continued. The writer closes it and opens `FileSet.after(name)`. The rule
  holds at each open of an existing file, also the first open of a new day. Upstream appends
  to the file, and no pinned test opens such a file. `OpenFile.wholeLines` gives the fact
  from the adapter. The writer asks it only for a JSON Lines file that held bytes at its open,
  so it reads no text file and no new file. When the end cannot be read, the writer closes
  the file and gives an `OpenFile` fault. R346 "A JSON Lines file with a broken last line is
  not continued", "A broken JSON Lines file of a new day is not continued", "A broken JSON
  Lines file with no next name is a fault, and its failed close is a fault" and "A JSON Lines
  file whose end cannot be read is an open file fault, and a text file is never read" assert
  it.
- **A time outside 1970 to 9999.** The writer follows the plan of J1.17 to the nearest day.
- **Half of a surrogate pair on the JVM.** The adapter writes U+FFFD, three bytes, so the
  file grows by the count of `ByteCount.ofText`. `JvmFileIoTest` "half of a surrogate pair is
  written as three bytes, as the byte count of the plan" asserts it.
- **The checks of the JVM adapter.** It refuses a log directory that is a symbolic link,
  follows no link, opens only a regular file, and checks at each step and each write that the
  directory is the one that it made. `RollingWriter` had these checks. Five leaves of
  `JvmFileIoTest` and the leaves of `FileDeliveryTest` assert them.
- **One adapter value for one writer.** A `JvmLogging.fileIo()` value keeps what it learned
  about its directory. It refuses a second log directory and a second ownership while it has
  one. `JvmFileIoTest` "one adapter value serves one writer in one directory" asserts it.
- **A held marker whose file was deleted.** `Markers` treats it as not equal to a different
  marker. Before, the comparison raised, and each later writer of a different file set in the
  process failed.

Behavior that follows upstream and differs from `RollingWriter`, beyond the eight cases:

- **Retention before the write.** `RollingWriter` deleted old files only after the write to
  the new file was complete. The writer deletes them after the open and before the write, as
  the pinned `open`. A write that fails after its roll leaves the old files deleted.
- **A roll closes the file first.** `RollingWriter` opened the next file and then closed the
  earlier one. The writer closes the open file and then opens the next name, as the pinned
  `Roll`. After a failed open at a roll the writer has no open file.
- **An old file that is gone or not regular at its deletion.** `RollingWriter` skipped it. The
  adapter fails the step, and the writer gives a `DeleteOldFile` warning for it.
- **The text of a refused ownership.** It is `another writer has the lock`. It was
  `file set already owned`.

Differences from the pinned writer and its session that this slice left. J1.24 removes each:

- **A retention fault of a write that then fails.** The report has the two faults, as upstream.
- **The faults of a close.** `CloseFile` is the failure of the destination, and
  `ReleaseOwnership` is its warning, as upstream.
- **The two leaves above** have the expected value of the pinned test.

Not covered by a test:

- **A session that interrupts its writer.** The close of a session interrupts the writer
  fiber after the deadline. A step of the file system that returns after the interrupt can
  leave an open file or a held marker in the process, because the writer never stores it.
  `RollingWriter` had the same exposure. No test of this slice interrupts a step.
- **The lock of the operating system between two processes**, and a writer process that is
  killed. See the seeded faults below. J1.25 tests each.

Pinned rows that this slice does not port:

- **The lock of the operating system on Scala Native.** The pinned `files.native.mbt` has it.
  No Scala Native adapter exists.
- **The marker rule on Node.js.** In the pinned `files.js.mbt` the marker file is the
  ownership: the adapter creates it with the flag `wx` and deletes it at the release. No
  Scala.js adapter exists. `MemoryFiles` has that rule, so the 17 tests assert it in memory.
- **`ownership_wbtest.mbt` on a target other than the JVM.** See above.
- **The pinned acceptance tests and programs.** They are `tests/logging-sinks-acceptance`,
  `tests/logging-sinks-scenarios`, `tests/logging-sinks-program` and
  `tests/logging-owner-program`. No test of this slice starts a second process for a file
  set, and no test kills a writer. J1.25 ports the programs that have no host.
- **The typed failure of a session.** J1.24 adds it.
- **The `Drain` operation.** `SinkOperation.Drain` exists with its text, and the writer never
  gives it.
- **The console sink and the text formats.** J1.23 adds them.

`openspec/port.yaml` keeps `logging-sinks` and `object-json-properties` at `partial`.

Seeded faults: 80 faults were put one at a time into `FileWriter.scala` (61) and
`JvmLogging.scala` (19). The first 66 are F01 to F51 and J01 to J15. The independent review
then changed the code: the line feed fact moved from the open to `OpenFile.wholeLines`, a
failed write raises its retention faults with it, and the adapter refuses a second writer.
The faults F31 to F36, F46, F47 and J07 were run before that change, in code that the change
replaced. Fourteen more faults, R1 to R14, were seeded in the changed code. R7 to R14 repeat
those earlier faults there. A script applies one fault, runs
`FileWriterParityTest` and `FileWriterLaws` for a fault of the writer, or `JvmFileIoTest`,
`FileDeliveryTest` and `ObjectJsonFilesTest` for a fault of the adapter, and restores the file.
Each fault fails at least one test on the JVM. The leaf R346 "The size of a record is the
count of its UTF-8 bytes" was added together with the fault F51, and it is the only test that
fails for it.
No fault disables the lock of the operating system: the list of markers of the process
refuses a second writer first, so no test would fail.

| Fault | Change | Failed tests | First failed test |
| --- | --- | --- | --- |
| F01 | Retention runs when the open failed | 1 | R347 Retention at each open › a replacement that cannot open stops the file and skips retention (pinned test) |
| F02 | A failed retention listing gives no warning | 1 | R347 Retention at each open › A listing failure in the retention is a warning and deletes nothing (pinned source) |
| F03 | The state counts the bytes of a failed write | 1 | R348 Failures of a file set › A failed write does not count its bytes (pinned source) |
| F04 | The state moves to the file of a failed open | 1 | R348 Failures of a file set › A failed open does not move the state (pinned source) |
| F05 | The writer keeps the file after a failed close | 2 | R348 Failures of a file set › Close gives each fault, keeps the ownership after a failed release, and a later close is safe (pinned source) |
| F06 | The file day comes from the time of the record | 1 | R346 Rolling through the plan › The file comes from the writer clock, and the record keeps its captured time (pinned source) |
| F07 | No listing at a new day while a file is open | 2 | R346 Rolling through the plan › a new day continues a file of that day from an earlier run (pinned test) |
| F08 | A listing for each record | 2 | R344 The file system port, the file destination and the typed fault › The first record calls each step of the port in the pinned order (pinned source) |
| F09 | The ownership is taken for each record | 20 | R346 R347 a run with rolls, restarts and a clock that moves back writes the files of a model directory › forAll @ FileWriterLaws.scala:20 |
| F10 | The ownership is dropped after a failed release | 1 | R348 Failures of a file set › Close gives each fault, keeps the ownership after a failed release, and a later close is safe (pinned source) |
| F11 | The ownership stays after a release that succeeded | 1 | R348 Failures of a file set › Close gives each fault, keeps the ownership after a failed release, and a later close is safe (pinned source) |
| F12 | The close creates the directory and takes the ownership with no record | 4 | R345 Ownership of a file set › A writer with no record calls no step, also at its close (pinned source) |
| F13 | A failed directory creation has the operation AcquireOwnership | 2 | R348 Failures of a file set › a directory that cannot be created is a create directory failure (pinned test) |
| F14 | A failed directory creation has the marker as its subject | 2 | R348 Failures of a file set › A failed step of the acquisition is tried again at the next record (pinned source) |
| F15 | A refused ownership has the operation CreateDirectory | 2 | R345 Ownership of a file set › a file set that another writer owns fails, and no file changes (pinned test) |
| F16 | A refused ownership has the directory as its subject | 2 | R345 Ownership of a file set › a file set that another writer owns fails, and no file changes (pinned test) |
| F17 | A failed listing before the plan has the operation PlanFile | 1 | R348 Failures of a file set › A listing failure before the plan is a list directory fault, and the next record lists again (pinned source) |
| F18 | A failed listing before the plan has no subject | 1 | R348 Failures of a file set › A listing failure before the plan is a list directory fault, and the next record lists again (pinned source) |
| F19 | A failed plan has the operation OpenFile | 1 | R346 Rolling through the plan › No next file name is a plan file fault (pinned source) |
| F20 | A failed plan has the text of the error value as its detail | 1 | R346 Rolling through the plan › No next file name is a plan file fault (pinned source) |
| F21 | A failed open has the operation Write | 3 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F22 | A failed open has no subject | 3 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F23 | A failed write has the operation OpenFile | 3 | R347 Retention at each open › Retention runs after each open and before the write, also at a restart (pinned source) |
| F24 | A record with no open file has the operation CloseFile | 1 | R348 Failures of a file set › A failed close at a roll drops the file, and a record with no open file is a write fault (pinned source) |
| F25 | A failed close has the operation Write | 3 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F26 | A failed release has the operation CloseFile | 2 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F27 | A failed release has no subject | 2 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F28 | A failed deletion has the operation ListDirectory | 2 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F29 | A failed deletion has the path as its subject | 2 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F30 | A failed retention listing has the operation DeleteOldFile | 1 | R347 Retention at each open › A listing failure in the retention is a warning and deletes nothing (pinned source) |
| F31 | A broken JSON Lines file is continued | 3 | R346 Rolling through the plan › A JSON Lines file with a broken last line is not continued (Scala only) |
| F32 | A text file with a broken last line is not continued | 1 | R346 Rolling through the plan › A JSON Lines file with a broken last line is not continued (Scala only) |
| F33 | A broken JSON Lines file is not closed before the next open | 2 | R346 Rolling through the plan › A JSON Lines file with a broken last line is not continued (Scala only) |
| F34 | No name after a broken file has the operation OpenFile | 1 | R346 Rolling through the plan › A broken JSON Lines file with no next name is a fault, and its failed close is a fault (Scala only) |
| F35 | A failed close of a broken file has the operation Write | 1 | R346 Rolling through the plan › A broken JSON Lines file with no next name is a fault, and its failed close is a fault (Scala only) |
| F36 | The retention faults of an open are dropped | 3 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F37 | An opened file counts as empty | 1 | R346 R347 a run with rolls, restarts and a clock that moves back writes the files of a model directory › forAll @ FileWriterLaws.scala:20 |
| F38 | A written record counts two times | 5 | R346 R347 a run with rolls, restarts and a clock that moves back writes the files of a model directory › forAll @ FileWriterLaws.scala:20 |
| F39 | The record is appended after a fault of the file action | 5 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F40 | A failed close at a roll is ignored | 1 | R348 Failures of a file set › A failed close at a roll drops the file, and a record with no open file is a write fault (pinned source) |
| F41 | The close does not close the open file | 3 | R344 The file system port, the file destination and the typed fault › The first record calls each step of the port in the pinned order (pinned source) |
| F42 | The message writes the subject in square brackets | 3 | R344 The file system port, the file destination and the typed fault › A fault message names the operation, the target, the subject and the detail (pinned source) |
| F43 | The message says failed at | 3 | R344 The file system port, the file destination and the typed fault › A fault message names the operation, the target, the subject and the detail (pinned source) |
| F44 | The text of DeleteOldFile is delete file | 2 | R344 The file system port, the file destination and the typed fault › Each sink operation has its text (pinned source) |
| F45 | The target is the directory, not the marker | 3 | R344 The file system port, the file destination and the typed fault › A fault message names the operation, the target, the subject and the detail (pinned source) |
| F46 | The destination drops the retention faults | 2 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F47 | The destination does not raise the stopping fault | 5 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F48 | The destination does not raise the faults of the close | 1 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F49 | The maintenance step raises the same retention faults again | 1 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F50 | The exception joins the fault texts with a semicolon | 1 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| F51 | The size of a record is its count of characters | 1 | R346 Rolling through the plan › The size of a record is the count of its UTF-8 bytes (pinned source) |
| J01 | The release deletes the marker file | 4 | R344 the JVM adapter › a directory with the name of a log file is not opened and not removed |
| J02 | The list of markers refuses no second writer | 1 | R345 the JVM adapter › the second writer of a file set has the detail of the lock |
| J03 | A symbolic log directory is accepted | 1 | R345 the JVM adapter › a symbolic log directory is refused, and no file follows it |
| J04 | The open does not check for a regular file | 1 | R344 the JVM adapter › a directory with the name of a log file is not opened and not removed |
| J05 | The removal does not check for a regular file | 1 | R344 the JVM adapter › a directory with the name of a log file is not opened and not removed |
| J06 | An open gives the size 0 | 3 | R344 the file system port › an open gives the size in UTF-8 bytes and whether the file ends with a line feed |
| J07 | An open says whole lines for each file | 2 | R34 preserve a truncated tail and resume on a clean JSON line |
| J08 | The listing says regular for a directory | 5 | R346 rolling › a directory with an owned name is not written to, and the next name opens |
| J09 | The listing leaves out an entry that is not regular | 4 | R346 rolling › a directory with an owned name is not written to, and the next name opens |
| J10 | Half of a surrogate pair is written as one byte | 1 | R346 the JVM adapter › half of a surrogate pair is written as three bytes, as the byte count of the plan |
| J11 | The missing parents of the log directory are not created | 1 | R345 ownership › a file set with no event has no lock file (adapted from ownership_wbtest.mbt) |
| J12 | The release keeps the lock of the marker | 6 | R34 keep files outside the supported period and count a directory with an owned name at restart |
| J13 | A refusal has the class name as its text | 4 | R344 the JVM adapter › a directory with the name of a log file is not opened and not removed |
| J14 | The deletion of a test is not used | 1 | R34 retention failure leaves the current writer healthy |
| J15 | An open truncates the file | 5 | R34 preserve a truncated tail and resume on a clean JSON line |
| R1 | A failed write raises only the stopping fault | 1 | R344 The file system port, the file destination and the typed fault › A write that fails after a retention fault raises the two faults in one exception (Scala only) |
| R2 | The writer reads the end of a file of each format | 2 | R346 Rolling through the plan › A JSON Lines file with a broken last line is not continued (Scala only) |
| R3 | A file whose end cannot be read is not closed | 1 | R346 Rolling through the plan › A JSON Lines file whose end cannot be read is an open file fault, and a text file is never read (Scala only) |
| R4 | The adapter serves a second directory while it owns nothing | 1 | R345 the JVM adapter › one adapter value serves one writer in one directory |
| R5 | The adapter gives a second ownership | 1 | R345 the JVM adapter › one adapter value serves one writer in one directory |
| R6 | The adapter says the opposite about the last byte | 2 | R344 the file system port › an open gives the size in UTF-8 bytes and whether the file ends with a line feed |
| R7 | A broken JSON Lines file is continued | 4 | R346 Rolling through the plan › A JSON Lines file with a broken last line is not continued (Scala only) |
| R8 | A broken file is not closed before the next open | 2 | R346 Rolling through the plan › A JSON Lines file with a broken last line is not continued (Scala only) |
| R9 | No name after a broken file has the operation OpenFile | 1 | R346 Rolling through the plan › A broken JSON Lines file with no next name is a fault, and its failed close is a fault (Scala only) |
| R10 | A failed close of a broken file has the operation Write | 1 | R346 Rolling through the plan › A broken JSON Lines file with no next name is a fault, and its failed close is a fault (Scala only) |
| R11 | The retention faults of an open are dropped | 4 | R344 The file system port, the file destination and the typed fault › A write that fails after a retention fault raises the two faults in one exception (Scala only) |
| R12 | The destination drops the retention faults of a write that succeeded | 2 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| R13 | The destination does not raise the stopping fault | 6 | R344 The file system port, the file destination and the typed fault › The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only) |
| R14 | The adapter says whole lines for each file | 2 | R34 preserve a truncated tail and resume on a clean JSON line |

Differences in API shape that remain:

| Upstream | Scala | Reason |
| --- | --- | --- |
| `FileIo` with a `String` path | `FileIo[P]` with `path(directory)` and `path(directory, entry)` | `FileSettings[P]` holds a `Path` on the JVM. The writer needs the text for a subject and for the target. |
| A step of `FileIo` gives `String?` for a failure, or `Result[A, String]` | Each step gives `Result[String, A]` | One form for each step. The error is the first type argument of a Kyo `Result`. |
| `FileOutput::new` takes a clock function | `FileOutput(settings, io)` reads `kyo.Clock` | The clock of a Kyo effect. A test sets it with `Clock.withTimeControl`. |
| An open file has `write` and `close` | `OpenFile` has `write`, `wholeLines` and `close` | The Scala rule for a broken JSON Lines file. The writer reads the end of a file only for that rule. |
| `remove_file(path)` and `open_append(path)` | `removeFile(directory, name: LogFileName)` and `openAppend(directory, name: LogFileName)` | An adapter cannot be asked for a name that the file set does not own. |
| `SinkFailure` with an operation, a target, a subject and a detail | `SinkFailure(target, fault)` with `SinkFault(operation, subject, detail)` since J1.24 | A step of a destination gives the fault, and the session adds the target. |
| `FileOutput::write(text, warn)` with a callback for a warning | `write(text): Written(warnings, fault)` | A returned value has the order of the faults and needs no mutable callback. |
| `FileOutput::close()` gives `Array[SinkFailure]` | `close: Vector[SinkFault]` | Immutable collections. |
| A `SinkFailure` in the `SessionReport` | A `DestinationReport` in the `Delivery` since J1.24 | None. |
| The target functions `file_io()` of `files.native.mbt` and `files.js.mbt` | `JvmLogging.fileIo()` in `moon-lander`, one value for one writer | The JVM adapter keeps what it learned about the directory. Scala.js and Scala Native have no adapter. |
| None | `FileSet.after(name)` | The Scala rule for a broken JSON Lines file. |
| None | `FileIoContract[P]` in `moon-lander-logging-tck` | A reusable test suite for an adapter. |

## J1.19 — File system adapters parity evidence

The [file writer guide](website/docs/journeys/file-writer.md) covers the two pinned file
system adapters:
[`runtime/files.native.mbt`](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/runtime/files.native.mbt)
for the native target, and
[`runtime/files.js.mbt`](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/runtime/files.js.mbt)
with
[`adapters/node/index.ts`](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/adapters/node/index.ts)
for the JavaScript target. It is the third part of `logging-sinks`. Scala.js on Node.js and
Scala Native each get an adapter for the port `FileIo` of J1.18, the file system contract
runs for each of the three adapters, and the scenarios about written files run on each target
from one source. Local requirements R350 to R353 hold 69 scenarios, and R336 of
`object-json-properties` gains one.

| Local requirement | Scenarios | Pinned source | Scala evidence |
| --- | --- | --- | --- |
| R350 A file system adapter for Node.js | 27 | `files.js.mbt`, `adapters/node/index.ts` | 16 leaves of `NodeFileIoTest`, 11 leaves of `NodeFilesTest` |
| R351 A file system adapter for Scala Native | 26 | `files.native.mbt` | 16 leaves of `NativeFileIoTest`, 10 leaves of `NativeFilesTest` |
| R352 One contract for the two ownership rules | 4 | The 3 tests of `ownership_wbtest.mbt` | The 9 leaves of `FileIoContract` in `JvmFileIoTest`, `NodeFileIoTest` and `NativeFileIoTest` |
| R353 The rolling file scenarios on each target | 12 | The pinned `logging-sinks` scenarios about written files | The 18 leaves of `FileDeliveryContract` in `JvmFileDeliveryContractTest`, `NodeFileDeliveryTest` and `NativeFileDeliveryTest` |

Each pinned function of the Node.js adapter, and the Scala step for it:

| Pinned function of `adapters/node/index.ts` and `files.js.mbt` | Step of `NodeFiles` |
| --- | --- |
| `text(error)`: `String(error)`, with `/` for `\` on Windows, and `unknown error` for an empty text | `describe`, with the same three rules |
| `makeDirectory`: `mkdir` with `recursive` | `makeDirectory`: `mkdirSync` with `recursive`, and then the checks below |
| `createExclusive`: `open(path, "wx")`, then a close whose error is ignored | `takeOwnership`: `openSync(marker, "wx")`, bigint `fstat`, and the descriptor kept until release |
| `removeFile`: `unlink` | The release unlinks only a marker with the same device and nonzero inode. `removeFile` checks the kind before `unlinkSync` |
| `openAppend`: `open(path, "a")` and the size of `handle.stat()` | `openAppend`: `openSync` with `O_WRONLY`, `O_APPEND`, `O_CREAT` and the available flags `O_NOFOLLOW` and `O_NONBLOCK`, with the size from `fstatSync` |
| `writeFile`: a loop that counts the written bytes, and `<error> (after <n> bytes)` when the count is above 0 | `write`: the byte loop and partial error text; zero bytes fails with `short log write`, where upstream keeps looping |
| `listDirectory`: a sorted `readdir` and `lstat`. `ENOENT` leaves the entry out, and a different error gives size 0 and not regular | `listDirectory`: the same disappearance/error rules, but size 0 for every nonregular entry; upstream returns its `stat.size` |

Each pinned function of the native adapter, and the Scala step for it:

| Pinned function of `files.native.mbt` | Step of `NativeFiles` |
| --- | --- |
| `make_directory`: a recursive `mkdir` | `makeDirectory`: `mkdir(2)` for each missing parent and for the directory, and then the checks below |
| `take_ownership`: open for a write, create when missing, `try_lock(Exclusive)`, and `another writer has the lock` | `takeOwnership`: `open(2)` with `O_WRONLY` and `O_CREAT`, then `flock(2)` with `LOCK_EX` and `LOCK_NB`, and the same text |
| The release closes the file and deletes nothing | The release closes once, deletes nothing and returns a close error; the pinned release returns none |
| `open_append` with the size | `openAppend`: `open(2)` with `O_RDWR`, `O_APPEND` and `O_CREAT`, and the size of `fstat(2)` |
| `write` | `write`: counts accepted bytes and adds `(after N bytes)` on partial failure; the pinned Native adapter does not add it. Scala close also returns a close error, unlike the pin |
| `list_directory`: `readdir` with hidden entries, sorted, and the kind without following a link. An entry that disappeared is left out, and one that cannot be inspected is not regular | `listDirectory`: `readdir(3)`, sorted, and `lstat(2)` for each entry, with the same two rules |
| `remove_file` | `removeFile`: `unlink(2)` after the check of the kind |

The ownership follows the pinned adapter of each target. On Node.js the marker file is the
ownership. Exclusive create makes it, and release deletes only its proven device/inode.
The descriptor stays open until release to prevent inode reuse after unlink. A missing or
foreign marker ends ownership without deletion. Inode 0 cannot prove ownership: release
leaves the marker and ends ownership. A real unlink error keeps ownership for a retry.
A marker that a crash left stops the next writer. On Scala Native the ownership
is a `flock(2)` lock on the marker file. The marker stays after the release, and a marker
with no lock does not stop the next writer. A `flock` lock belongs to the open file and not
to the process, so the operating system also refuses a second writer of the same process, and
the adapter keeps no list of markers. `NativeFileIoTest` "the ownership is the lock of the
operating system on the marker file" takes the lock from an open file of the test, with the
C source of the test, and asserts each side.

The three tests of
[`runtime/ownership_wbtest.mbt`](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/runtime/ownership_wbtest.mbt)
run upstream on native and wasm. `FileIoContract` has their adapted leaves since J1.18. It
now takes an `OwnershipRule`. With `Lock` it is the contract of J1.18 with one assertion
more: the directory holds the marker after each close. With `Marker` the third leaf is "a
marker file that exists stops the next writer, and a close deletes the marker of its writer",
and the directory holds no marker after a close. Each rule has 9 leaves. The JVM and Scala
Native adapters run the `Lock` rule, and the Node.js adapter runs the `Marker` rule. The
Scala Native adapter passes the three adapted leaves, and `NativeFileIoTest` asserts the
pinned detail `another writer has the lock`.

The pinned `logging-sinks` scenarios about written files, and their coverage in
`FileDeliveryContract`. It excludes process death and injected session failures. Each leaf
writes through `Session.open` and
`FileOutput.destination` on a temporary directory, sets the clock with
`Clock.withTimeControl`, and reads the directory through a second way that shares no code
with the adapter. The leaves ran on the JVM, on Node.js and on Scala Native:

| Pinned requirement and scenario | Leaf of the group R353 |
| --- | --- |
| Combined time and size rolling: "One day has several size rolls", "The first event of the next day" | "One day has several size rolls, and the first event of the next day opens the file of that day", with named JSON records |
| Combined time and size rolling: "A backward clock does not reopen an older period" | "A backward clock does not reopen an older period" |
| Combined time and size rolling: "Record larger than the file limit" | "Record larger than the file limit" |
| Exclusive ownership and restart behavior: "No event means no file output" | "No event means no file output" |
| Exclusive ownership and restart behavior: "Concurrent owner or stale ownership marker" | "Concurrent owner: a second session fails, removes no marker and changes no file", and on Node.js "A stale ownership marker stops the session, and the marker and the files stay" |
| Exclusive ownership and restart behavior: "Restart after a clean close" | "Restart after a clean close continues the newest file and truncates nothing" |
| Retention touches only the owned file set: "Another file resembles a log" | "Another file resembles a log: retention deletes only old regular files of the set" |
| Retention touches only the owned file set: "A new roll cannot open" | "A new roll cannot open: the write fails, and retention deletes nothing" |
| End of the ownership: "A file without a lock" | On the JVM and Scala Native: "A file without a lock: a marker with no owner does not stop the session" |
| End of the ownership: "Restart after a killed process on native and wasm" | None. No test kills a process. |

The tenth leaf, "A truncated JSON Lines tail is not continued (Scala only)", asserts the
Scala rule of J1.18 on each adapter. The two scenarios of "Sink failures are observable and
isolated" need a failed write or a failed deletion, which a real directory does not give on
request. Their tests stay those of J1.18: the portable suite on the in-memory file system,
and `FileDeliveryTest` on the JVM.

The group R336 has the 8 file leaves of `ObjectJsonFilesTest`, with the same names and
expected values. "A configured file drains JSONL v2 records" loads the pinned TOML through
`MixedConfig.load`, applies `ACME_LOGGING__LEVEL=Debug`, and binds with `LoggingConfig.bind`
on every target. It uses the existing transitive config dependency. The other leaves use
file settings as values. The JVM class keeps its host-specific `JvmLogging.bind` path.

The checks of the JVM adapter of J1.18, and their state in the two new adapters:

| Check of `JvmFileIo` | Node.js | Scala Native |
| --- | --- | --- |
| A log directory that is a symbolic link is refused | Yes | Yes. A parent can be a link, and only the last name is checked |
| Each step and each write fails when the path leads to a different directory | Yes, by the device and the file number | Yes, by the device and the file number |
| A step for a directory that the adapter did not make is refused | Yes | Yes |
| One value serves one directory and one writer | Yes | Yes |
| While it owns a set, it opens and deletes through a handle of the directory | No. `fs` has no `openat` | No. POSIX has `openat` and `unlinkat`, and the adapter does not call them |
| The marker is opened with no link followed | Yes. `wx` creates only when no entry has the name | Yes, with `O_NOFOLLOW` |
| A list of the markers of the process | Not needed. The marker is the ownership | Not needed. The lock belongs to the open file |
| Only a regular file is opened or removed, and the kind is read without following a link | Yes | Yes |
| The open of a log file follows no link | Yes on a POSIX platform, with `O_NOFOLLOW`. On Windows `fs.constants` has no such flag, and the check of the kind just before the open is the only guard | Yes, with `O_NOFOLLOW` |
| No open truncates | Yes | Yes |
| The size at the open | Yes, from `fstat`, which must say that the descriptor is a regular file | Yes, the same |
| The last byte is read without following a link | With `O_NOFOLLOW` where available. Windows has only the pre-open kind check, so a substituted link can be followed | Yes, with `pread` on the descriptor of the log file |
| Half of a surrogate pair is U+FFFD, three bytes | Yes | Yes |
| `short log write`, and `(after N bytes)` for a partial write | Yes | Yes |
| The listing follows no link, leaves out an entry that disappeared, and gives an entry that cannot be inspected as not regular | Yes | Yes |
| A second release succeeds | Yes, and it deletes nothing. A release that fails keeps the ownership, because the marker is the ownership | Yes |

Where each target ran (rule 3): the JVM and Scala.js suites ran on the
Windows ARM64 development machine at commit `6548af5`: 297 tests in `loggingJVM`, 302 in `loggingJS`, 23 in
`loggingTckJVM`, 63 in `loggingTckJS`, 68 in `lander`, 29 in `acceptance` and 5 in `browser`,
all passed. Scala Native does not link on that machine. A Linux run under WSL on AArch64, at
commit `6548af5`, the commit before this record, reports 303 tests in `loggingNative` and 66
in `loggingTckNative`, all passed. The same run reports 302 tests in `loggingJS` and 63 in
`loggingTckJS` under Node.js 26.15.0 on Linux, where `fs.constants` has `O_NOFOLLOW` and a
directory that holds an open file can move. `FileIoContract` reports 9 leaves and
`FileDeliveryContract` 18 for each adapter: in `lander` for the JVM, in `loggingTckJS` for
Node.js and in `loggingTckNative` for Scala Native. The first CI run on `84ae809` failed in the
[Linux JVM hubs R125 drain test](https://github.com/moonrockz/moon-lander-scala/actions/runs/52592745748/job/162738574680).
The [Windows job](https://github.com/moonrockz/moon-lander-scala/actions/runs/52592745748/job/162738574446)
reported success, but `signalrServerJVM` reported two R129 failures out of 93 tests.
It stopped before acceptance. Both jobs passed 297 logging and 23 logging TCK tests.
On Ubuntu 26.04 x64 the [Scala.js job](https://github.com/moonrockz/moon-lander-scala/actions/runs/52592745748/job/162738574801)
passed 307 logging tests and 66 logging TCK tests. The [Native job](https://github.com/moonrockz/moon-lander-scala/actions/runs/52592745748/job/162738574672)
passed 305 in `loggingNative` and 66 in `loggingTckNative`, with 0 failed and 0 skipped.
The job reached its 30-minute limit after 21 project counts.

[CI run 52600166805](https://github.com/moonrockz/moon-lander-scala/actions/runs/52600166805)
passed on `0771fc0`. All 97 project counts across the four test jobs had 0 failed and
0 skipped. Ten checks passed. The macOS job was not selected.

| Job | Logging | Logging TCK | Other checks |
| --- | ---: | ---: | --- |
| [Linux JVM](https://github.com/moonrockz/moon-lander-scala/actions/runs/52600166805/job/162764083922) | 297 | 23 | `lander` 69, acceptance 35 including six Linux signal tests |
| [Windows JVM](https://github.com/moonrockz/moon-lander-scala/actions/runs/52600166805/job/162764084082) | 297 | 23 | `lander` 69, acceptance 29 |
| [Scala.js on Node.js, Ubuntu 26.04 x64](https://github.com/moonrockz/moon-lander-scala/actions/runs/52600166805/job/162764084110) | 308 | 66 | `browser` 5 |
| [Scala Native, Ubuntu 26.04 x64](https://github.com/moonrockz/moon-lander-scala/actions/runs/52600166805/job/162764083958) | 307 | 66 | All 23 Native projects finished |

The Native log reports 307 tests in `loggingNative` and 66 in `loggingTckNative`.
Both match the local run. Both JVM jobs passed all 27 hubs and 93 SignalR server tests.
[Browser CI](https://github.com/moonrockz/moon-lander-scala/actions/runs/52600166805/job/162764084171)
passed 12 tests each in Chromium and Firefox.

The final adapter code at `0771fc0` passed `mise run check` on macOS 27.2.1 ARM64,
with Node.js 24.14.1. The 72 project counts total 3,100 tests, with 0 failed and
0 skipped. The full JVM, Scala.js and Native runs include the projects below. The browser
qualification passed 12 tests each in Chromium, Firefox and WebKit. The docs type check and build passed.
`mise exec -- openspec validate port-file-adapters --strict` passed too.

| Project | Tests, all passed |
| --- | --- |
| `loggingJVM` | 297 |
| `loggingJS` | 308 |
| `loggingNative` | 307 |
| `loggingTckJVM` | 23 |
| `loggingTckJS` | 66 |
| `loggingTckNative` | 66 |
| `lander` | 69 |
| `acceptance` | 29 |
| `browser` | 5 |

The aggregate compiler first exhausted a 4 GB heap. Later attempts found missing classes
in cached test outputs. The passing clean run used an 8 GB heap, four processors and the
local setting `Global / cacheStores := Nil`. The temporary verification file was removed.
No source or CI setting changed for that recovery. One earlier full run timed out in the
unrelated Native SignalR R124 virtual-time leaf. Its full 112-test TCK passed on retry,
and the final continuous full gate passed too.

Independent reviews closed all findings. The code review found three P3 issues: direct
missing-runtime steps, stale adapter/TOML guidance and a JSON leaf with no independent
count. The separate adversarial review found one P2: a regular replacement could approve
a truncated Node.js output. The corrected tail compares descriptor identities. Its
regression passed, and fault D30 failed it. Fault D31 failed the direct missing-runtime
assertions. Those four findings are closed.

The owner requested another review of `84ae809`. The Node.js tail now maps both link
errors like append. Closed handles reject calls before looking up the directory. The
shared writer refuses writes after a release error. Each regression failed before its fix.
An independent review of these corrections found two more issues. The JVM release retry
could remove the next writer's local registration. A second JVM took the lock too early
before the fix. It now gets the lock only after the new writer releases. The Native
regression now checks the new file created under the other writer's lock.

Delivery checkpoint: `continue`. At the review-corrected/pre-PR checkpoint, convergence
reported 1 commit, 978 requirement lines and 4445 delivery lines, with no budget exceeded.
[PR #30](https://github.com/moonrockz/moon-lander-scala/pull/30) is open for owner review.
The change must not merge without the owner's approval.


Code changes:

- **The Node.js adapter.** `NodeFiles.scala` is in `modules/logging/.js/src/main`, a platform
  directory of the cross project. `NodeFiles.fileIo()` gives a `FileIo[LogDirectory]`. The
  adapter finds the module `fs` at its first step, through `process.getBuiltinModule` or
  `require`, and the source has no `@JSImport`. It calls the synchronous functions of `fs`.
- **The Scala Native adapter.** `NativeFiles.scala` is in `modules/logging/.native/src/main`.
  `NativeFiles.fileIo()` gives a `FileIo[LogDirectory]`. It calls POSIX through the bindings
  of Scala Native. The C source `moonrockz_lander_files.c` gives `O_NOFOLLOW`, whose number
  differs between processor families, `flock(2)`, and the name of the next directory entry.
- **Shared sources.** `Utf8.encode` in `TextEncoding.scala` gives the UTF-8 bytes of a text
  with U+FFFD for half of a surrogate pair. `Refused` in `FileWriter.scala` is the refusal of
  an adapter. Both are private to the logging package. These additions have no `java.io`
  or `java.nio` call. The older shared
  `Session.scala` already calls `java.nio.charset.StandardCharsets`.
- **The contract.** `FileIoContract` takes an `OwnershipRule`. `RealFiles[P]` holds the
  adapter, its rule and the second way. `FileDeliveryContract` is new. `moon-lander-logging-tck`
  names `ujson` as a dependency.
- **The JVM.** `JvmLogging.scala` releases a handle only once. A retry cannot clear the
  next writer's registration. `JvmFileIoTest` uses `JvmRealFiles` and adds a ninth adapter
  test. It checks both a local claimant and a marker probe in a second JVM.
  `JvmFileDeliveryContractTest` is new. `FileDeliveryTest` and `ObjectJsonFilesTest` have no
  change.

The TCK adds the compile dependency `ujson` 4.3.2 for independent JSON decoding. No
`kyo-system` dependency was added. The API of `kyo-system` 1.0.0-RC7 was read from its artifacts. It
has no open that follows no link, no byte count for a failed write and no size on its append
handle. Its lock on Scala.js is a scheme with lock files that is neither pinned rule, and its
Scala.js artifact imports `node:fs` with a static `@JSImport`. Decision ADP-2 of the design
has the table.

A browser. `modules/browser` and `browserExample` depend on `moon-lander-logging` and link an
ES module. The linker keeps only code that a program reaches. The linked output of
`browserExample/fastLinkJS` holds no `node:fs` and no code of `NodeFiles`. A second link with
one more exported function that calls `NodeFiles.fileIo()` has the same one `import`
statement as before, of `smol-toml`, and holds `node:fs` only as the argument of the two
calls that the adapter guards with `typeof`. The extra function was removed after the link.
`NodeFilesTest` "a runtime with no Node.js module fails each write with one error text" gives
the adapter a runtime with no `process` and no `require`. Each step then fails with `the
Node.js file system is not available: this runtime has no process.getBuiltinModule and no
require`. No test loads a bundle with the adapter in a browser.

Scala additions (rule 4). The pinned adapters have none of these rules, and no pinned test
gives such an input:

- **The checks of the table above.** The pinned adapters open the path that they are given.
  The Scala adapters refuse a symbolic log directory, a directory that changed, a link or a
  directory with the name of a log file, and a second writer on one adapter value.
- **A log directory that is not absolute on the platform.** `C:/logs` is a `LogDirectory` on
  each target. On a POSIX platform it is a relative name, and a path from `/` names no drive
  on Windows. Each new adapter refuses it with `the log directory is not an absolute path of
  this platform`.
- **Half of a surrogate pair.** Each new adapter writes U+FFFD, as the JVM adapter since
  J1.18.
- **A runtime with no `fs` module.** Each step of the Node.js adapter fails with one text.
- **The reopened Node.js tail.** Its bigint device and nonzero inode must match the output
  descriptor. A replacement regular file cannot approve a truncated output. If identity
  cannot be proved, the tail read fails with `logging file changed`.
- **Retry after a release error.** A failed close can free a lock. The shared writer keeps
  its handle for a release retry. A write returns the release fault until close succeeds.
  The next write acquires the set and plans from the current files. The Native regression
  checks that it sees a new roll made under another lock.
- **A release that fails on Node.js.** The writer still owns the file set, and the adapter
  refuses a second ownership.
- **A second release on Node.js.** It deletes nothing. The pinned release deletes the path of
  the marker each time, which can be the marker of a later writer.
- **A closed file on Node.js and Scala Native.** It takes no call, and a second close or release does
  nothing. The operating system gives the number of a closed descriptor to the next open
  file.
- **The open flags.** Node.js append and tail read use `O_NONBLOCK` where available.
  Scala Native uses `O_NONBLOCK`, so a FIFO with the name of the marker
  fails the open and does not stop the writer, and Scala Native uses `O_CLOEXEC`, so a program that the process
  starts does not keep the lock.
- **A write that a signal stops on Scala Native.** The adapter tries it again.

Differences from the pinned adapters that remain (rule 4):

- **Synchronous calls on Node.js.** The pinned adapter awaits `fs/promises`. The Scala
  adapter calls the synchronous functions, so a write stops the event loop of Node.js until
  it returns. The result of each pinned scenario is the same.
- **A log file opens for a read and a write on Scala Native.** The adapter reads the last
  byte from the descriptor of the log file. A file that the process can write and cannot
  read fails the open. Upstream opens for a write only. No pinned test has such a file.
- **The error text of the operating system.** On Scala Native it is the call and the text of
  `strerror`, for example `open: No such device or address`. The pinned tests assert only the
  text `another writer has the lock`, which is the same.
- **Windows on Scala Native.** `NativeFiles.fileIo()` refused each step there until J1.22.

Not covered by a test:

- **Two processes.** No test of this slice runs competing Node.js or Native writers in different
  processes or kills a writer. The Scala Native leaf takes the lock from a second open file of the
  test process. J1.25 adds these tests.
- **Other Native systems.** Tests ran on Linux AArch64, Linux x64 and macOS ARM64. No BSD test has
  run. J1.22 adds Windows.
- **A network file system.** On NFS, Linux turns a `flock` lock into an `fcntl` lock, which
  belongs to the process. No test ran on NFS.
- **A changed directory between the check and the call.** The two new adapters check the
  directory just before each call and have no handle of the directory.
- **Node.js on Windows.** It has no `O_NOFOLLOW`. The leaf "a log file that becomes a
  symbolic link after the check of its kind is not followed, where the platform has
  O_NOFOLLOW" asserts the refusal only on a platform with the flag, and it ran there on
  Linux and macOS. Both systems also ran the refusal after a log directory moved.
  On Windows the move can fail while a file is open.
- **An unlinked Native marker.** A lock stays on inode X after someone deletes its name.
  A second writer can create and lock inode Y. The adapter does not detect this, including
  after acquisition. Never delete a lock-rule marker while a writer runs. The pinned Native
  adapter names the same hazard. The stale-marker deletion advice is for Node.js only.
- **A marker replaced between Node.js lstat and unlink.** The identity check and unlink are
  separate calls. A process that changes the marker in that gap can still defeat the check.
- **A browser.** See above.
- **The pinned acceptance programs** `tests/logging-sinks-program` and
  `tests/logging-owner-program`, which start processes. J1.25 ports the ones that have no host.

Status. `openspec/port.yaml` keeps `logging-sinks` at `partial`: the typed failure of the
session report, the console sink and the text formats are open (J1.23 and J1.24 add them). `object-json-properties`
changes to `ported`. The five rules of "What `ported` means" for it:

| Rule | State |
| --- | --- |
| 1. Coverage | The pinned specification has 5 requirements and 10 scenarios. The local specification has R333 to R337 and a scenario with each of the 10 pinned names. |
| 2. Proof | `ObjectJsonParityTest` asserts the 9 scenarios that need no file, with the pinned values (J1.16). "Object records across file rolls" is a leaf of `ObjectJsonFilesTest` and of the group R336 of `FileDeliveryContract`. Each writes the four pinned events through `Session.open` and a file destination, and decodes each file with `ujson`. The J1.16 section has the rows of the pinned tests. |
| 3. Every target has run | The formatter suite runs on the JVM, Scala.js and Scala Native since J1.16. The group R336 ran on the JVM, on Node.js and on Scala Native in this slice, see above. |
| 4. No silent difference | The J1.16 section lists JSON text and API differences. The configured-file leaf now uses the pinned TOML and public config binder on each target. Other file leaves use values. The result of each pinned scenario is the same. |
| 5. Shared kit apart | No shared case counts for this status. |

The group R336 has its 8 file leaves on each target, including the pinned TOML form.
`ObjectJsonFilesTest` remains the JVM host test. The owner decision "Whole numbers as
`Double`" stays open. It concerns JSON text, not a decoded value, as J1.16 states.

Seeded faults: 39 faults were put one at a time into `NodeFiles.scala` (20) and
`NativeFiles.scala` (19). A script applies one fault, runs the tests and restores the file.
Each fault fails at least one test.

The faults of the Node.js adapter ran against `loggingJS` and `loggingTckJS` on Windows.
D04b, D14 and D22 ran on Linux, where Node.js has `O_NOFOLLOW` and a directory that holds an
open file can move. sbt stops at the first project that fails, so a count is the count of
that project. D05 fails 1 test of `loggingJS`, and 7 tests in a run of `loggingTckJS` alone.
D01 to D22 ran before the rule for a second release was added. D02 and D03 change the
release, so they ran a second time after it, and the table has that run. D23 is the fault
for the new rule.

The faults of the Scala Native adapter ran on Linux at commit `107a738`. N10, N17, N18, N21
and N26 ran against `loggingNative`, and the others against `loggingTckNative`. The log of a
Scala Native run has the count and the class of the failed tests. It names a failed test
only in some runs, so the last column is empty for most faults.

The earlier tables omit planned faults, not survivors. The follow-up table below records
each omitted identifier and the new faults of the review corrections. Sources are restored
after each fault. Later tests use guarded calls for the faults that could hang or create a foreign path.

| Fault | Change in `NodeFiles.scala` | Ran on | Failed tests | First failed test |
| --- | --- | --- | --- | --- |
| D01 | The marker is opened with the flag `w`, which takes a marker that exists | Windows | 5 | R345 ownership › a second writer fails while the first one is active, and works after it (adapted from ownership_wbtest.mbt) |
| D02 | The release does not delete the marker | Windows | 15 | R336 Public rolling sink selection › A restart keeps the policy (pinned test) |
| D03 | The adapter keeps the ownership after a release | Windows | 1 | R350 the Node.js adapter › one adapter value serves one writer in one directory |
| D04 | The open of a log file does not read the kind of the entry | Windows | 1 | R350 the Node.js adapter › a symbolic link with the name of a log file is not opened and not removed |
| D04b | The open of a log file has no `O_NOFOLLOW` | Linux | 1 | R350 the Node.js adapter › a log file that becomes a symbolic link after the check of its kind is not followed, where the platform has O_NOFOLLOW |
| D05 | The open of a log file truncates | Windows | 1 | R350 the Node.js adapter › a log file that becomes a symbolic link after the check of its kind is not followed, where the platform has O_NOFOLLOW |
| D06 | An open gives the size 0 | Windows | 4 | R344 the file system port › an open gives the size in UTF-8 bytes and whether the file ends with a line feed |
| D07 | `wholeLines` is true for each file | Windows | 2 | R344 the file system port › an open gives the size in UTF-8 bytes and whether the file ends with a line feed |
| D08 | The listing says regular for each entry | Windows | 6 | R344 the file system port › each step gives an error text for a failure and raises nothing |
| D09 | The removal does not read the kind of the entry | Windows | 2 | R350 the Node.js adapter › a directory with the name of a log file is not opened and not removed |
| D10 | Half of a surrogate pair is written as `?` | Windows | 1 | R350 the Node.js adapter › half of a surrogate pair is written as three bytes, as the byte count of the plan |
| D11 | A partial write is a success | Windows | 2 | R350 the Node.js adapter › a write that takes no byte is a short write |
| D12 | A symbolic log directory is accepted | Windows | 1 | R350 the Node.js adapter › a symbolic log directory is refused, and no file follows it |
| D13 | The identity of the directory is not compared | Windows | 1 | R350 the Node.js adapter › a log directory that was replaced is refused at each step |
| D14 | A write does not check the directory | Linux | 1 | R350 the Node.js adapter › a write to a file below a log directory that was replaced is refused |
| D17 | The adapter gives a second ownership | Windows | 2 | R350 the Node.js adapter › a release that fails keeps the ownership of the writer |
| D19 | An error text keeps `\` on Windows | Windows | 1 | R350 the Node.js adapter › the second writer of a file set has the error of the exclusive create, and the release deletes the marker |
| D21 | A partial write reports one byte too many | Windows | 2 | R350 the Node.js adapter › a write that takes no byte is a short write |
| D22 | `ELOOP` at the open is not a refusal | Linux | 1 | R350 the Node.js adapter › a log file that becomes a symbolic link after the check of its kind is not followed, where the platform has O_NOFOLLOW |
| D23 | A second release deletes the path of the marker again | Windows | 1 | R350 the Node.js adapter › a second release deletes nothing, and the marker of the next writer stays |

| Fault | Change in `NativeFiles.scala` | Failed tests | Test classes that failed | A failed test that the log names |
| --- | --- | --- | --- | --- |
| N01 | The lock is not taken | 4 | NativeFileDeliveryTest, NativeFileIoTest | R345 ownership › a second writer fails while the first one is active, and works after it (adapted from ownership_wbtest.mbt) |
| N02 | The release deletes the marker | 11 | NativeFileDeliveryTest, NativeFileIoTest | |
| N03 | No open has `O_NOFOLLOW` | 1 | NativeFileIoTest | |
| N04 | The open of a log file truncates | 8 | NativeFileDeliveryTest, NativeFileIoTest | |
| N05 | An open gives the size 0 | 4 | NativeFileDeliveryTest, NativeFileIoTest | |
| N06 | `wholeLines` is true for each file | 2 | NativeFileDeliveryTest, NativeFileIoTest | R344 the file system port › an open gives the size in UTF-8 bytes and whether the file ends with a line feed |
| N07 | The listing says regular for a directory and for a link | 6 | NativeFileDeliveryTest, NativeFileIoTest | |
| N08 | The removal does not read the kind of the entry | 2 | NativeFileIoTest | |
| N09 | Half of a surrogate pair is written as `?` | 1 | NativeFileIoTest | |
| N10 | A partial write is a success | 1 | NativeFilesTest | |
| N11 | A symbolic log directory is accepted | 1 | NativeFileIoTest | R351 the Scala Native adapter › a symbolic log directory is refused, and no file follows it |
| N12 | The adapter keeps the ownership after a release | 1 | NativeFileIoTest | |
| N13 | The identity of the directory is not compared | 2 | NativeFileIoTest | |
| N14 | A write does not check the directory | 1 | NativeFileIoTest | R351 the Scala Native adapter › a write to a file below a log directory that was replaced is refused |
| N15 | A closed file takes a call | 1 | NativeFileIoTest | R351 the Scala Native adapter › a closed file and a released ownership take no call of the operating system again |
| N17 | A write that a signal stops is not tried again | 1 | NativeFilesTest | |
| N18 | No open has `O_CLOEXEC` | 1 | NativeFilesTest | |
| N21 | `ELOOP` at the open is not a refusal | 1 | NativeFilesTest | |
| N26 | The descriptor of a log file is not checked for a regular file | 1 | NativeFilesTest | |

Review follow-up faults ran on macOS ARM64 with Node.js 24.14.1 and Scala Native 0.5.12.
Each ran through its project's `testFull`, with the `[test-counts]` and `[FAIL]` lines read.
All 16 faults failed a test; none survived. The script restored the source after each one.
D28 and D29 check the flag through the seam before opening a real FIFO, so they fail
without blocking the process. These are additional runs, separate from the earlier 39.

| Fault | Change | Failed tests | First failed leaf |
| --- | --- | --- | --- |
| D18 | Remove the other-directory refusal | 1 | one adapter value serves one writer in one directory |
| D24 | Release compares presence instead of the marker identities | 2 | a release preserves the marker in a replacement directory |
| D25 | Allow inode 0 to prove marker ownership | 1 | inode zero never authorizes deletion of a marker |
| D26 | Close a Node.js descriptor again | 1 | a closed appender never touches a reused descriptor |
| D27 | Do not map Node.js EMLINK to the nonregular refusal | 1 | EMLINK at append is a nonregular file refusal |
| D28 | Remove O_NONBLOCK from Node.js append | 1 | a FIFO substituted at append or tail read cannot block the event loop |
| D29 | Remove O_NONBLOCK from the Node.js tail reopen | 1 | a FIFO substituted at append or tail read cannot block the event loop |
| N16 | Remove the Native close guard | 1 | a closed file and a released ownership take no call of the operating system again |
| N19 | Report a stalled Native write as success | 1 | a write that takes no byte is a short write |
| N22 | Remove the one-writer refusal | 1 | one adapter value serves one writer in one directory |
| N23 | Remove the other-directory refusal | 1 | one adapter value serves one writer in one directory |
| N24 | Accept the unowned-directory branch | 1 | a step for a directory that the adapter did not make is refused |
| N27 | Treat the competing last-name mkdir EEXIST as a failure | 1 | a directory created by another process during mkdir is accepted |
| N28 | Do not map Native EMLINK to the nonregular refusal | 1 | EMLINK at append is a nonregular file refusal |
| D30 | Skip the identity comparison of the reopened tail | 1 | a regular replacement cannot approve the truncated file receiving writes |
| D31 | Do not load fs before direct-step verification | 1 | a runtime with no Node.js module fails each write with one error text |

The next seven faults ran on the same Mac. Each failed at least one test. D16 and N20
replace mkdir so the test cannot create a foreign path. D20 stops a second stalled call.
N29 removes the marker flag only. It runs against the flag check in `loggingNative`,
without the blocking marker FIFO in `loggingTckNative`. Each source was restored.

| Fault | Change | Failed tests | First failed leaf |
| --- | --- | --- | --- |
| D16 | Drop the Node.js absolute path check | 1 | a foreign path is refused before mkdir |
| D20 | Retry a stalled write | 1 | a write that takes no byte is a short write |
| D32 | Bypass the link error mapping at tail reopen | 1 | EMLINK and ELOOP at append or tail reopen are nonregular file refusals |
| N20 | Drop the Native absolute path check | 1 | a foreign path is refused before mkdir |
| N29 | Remove O_NONBLOCK at the marker open | 1 | no descriptor of the adapter stays open in a program that the process starts |
| N30 | Allow writes after a failed release | 2 | a failed marker close cannot authorize a roll under another writer's lock |
| N31 | Keep the old rolling state after release | 1 | a failed marker close cannot authorize a roll under another writer's lock |

D15 and N25 remain unrun. No definition was found for either identifier. No defined fault
is known to have survived.

Differences in API shape that remain:

| Upstream | Scala | Reason |
| --- | --- | --- |
| `file_io()` in `files.js.mbt` and in `files.native.mbt`, which `moon.pkg` selects by target | `NodeFiles.fileIo()` in the `.js` sources and `NativeFiles.fileIo()` in the `.native` sources of `moon-lander-logging` | A caller names the adapter of its target. sbt-crossproject selects the directory. The JVM adapter stayed `JvmLogging.fileIo()` in `moon-lander`, and J1.29 moves it. |
| A `String` path of the log directory | `LogDirectory` | The type that `LoggingConfig.bind` gives on each target. It is absolute and holds no NUL character. |
| One `FileIo` value with no state | One adapter value for one writer | The adapter remembers the directory that it verified, and whether its writer owns a file set. |
| A TypeScript adapter with asynchronous functions, bound through FFI | A Scala.js facade for the synchronous functions of `fs`, found at run time | No bridge from a promise to a fiber, and no `import` in the linked code. |
| The file API of the MoonBit async library | POSIX calls through the bindings of Scala Native, and one C source | Scala Native has no binding for `O_NOFOLLOW` and `flock(2)`. |
| `ownership_wbtest.mbt` on native and wasm | `FileIoContract[P]` with `OwnershipRule.Lock` or `OwnershipRule.Marker`, on each target | One contract for the two pinned ownership rules. |
| The acceptance tests of `tests/logging-sinks-acceptance` on native and JS | `FileDeliveryContract[P]` with `RealFiles[P]`, and since J1.25 `LogProgramsContract` | A reusable suite for an adapter, with a second way to its directories. |
| None | `NodeFiles.unavailable` | The error text of a runtime with no file system for the adapter. `NativeFiles.unsupported` went away in J1.22. |

## J1.20 — Enclosing host parity evidence

The [parent guide](website/docs/journeys/parent.md#take-the-signals-of-your-process) covers the
pinned [`enclosing-host-controls` specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/enclosing-host-controls/spec.md):
12 requirements and 27 scenarios. Local requirements R360 to R371 hold the 27 scenarios with
their source names, and 9 more: 6 from the pinned tests and 3 for Scala rules. R43 to R48 are
unchanged.

| Pinned requirement | Scenarios | Local | Where each scenario is asserted |
| --- | --- | --- | --- |
| Public embedder stop | 3 | R360 | `EnclosingParityContract` |
| Embedder shutdown cleanup | 1 | R361 | `EnclosingParityContract` |
| Public typed signal read | 1 | R362 | `EnclosingParityContract` |
| External console reader | 3 | R363 | `ForeignCallbackTest` in a real Node.js worker. `EnclosingParityContract` has the first two on each target with a command that only polls |
| Explicit signal ownership | 2 | R364 | "Repeated external reads": `EnclosingParityContract`. "Existing default signal policy": `ProcessSignalsTest` of Scala.js and of Scala Native, `WorkerProcessTest` on the JVM |
| Per-run signal retention | 1 | R365 | `EnclosingParityContract` |
| Console finalization with external signals | 1 | R366 | `EnclosingParityContract`, and `ForeignCallbackTest` in a real Node.js worker |
| Portable public controls and runtime acceptance | 1 | R367 | `PublicControlsTest`, in the package `consumer` |
| Foreign callbacks poll the shared stop request | 6 | R368 | `EnclosingParityContract`, with a timer on Scala.js and a plain thread on the JVM and Scala Native |
| Optional application completion reporting | 3 | R369 | `CompletionTest`, with a real log session |
| Completion preserves finalization and exit precedence | 4 | R370 | `CompletionTest` |
| Completion preserves pre-run and embedded contracts | 1 | R371 | `CompletionTest`. `ConfiguredHostTest` R47 has the same rule for the JVM launcher |

The pinned tests and programs, and where their rows are asserted:

| Pinned source | Tests | Scala evidence |
| --- | --- | --- |
| `pkgs/hosting/enclosing_test.mbt` | 3 | R360, R361, with the same log |
| `pkgs/hosting/signal_probe_test.mbt` | 1 | R362 |
| `pkgs/hosting/foreign_probe.js_wbtest.mbt` | 3 | R368 |
| `pkgs/hosting/lifetime_wbtest.mbt`, the embedder test | 1 | R360 |
| `pkgs/hosting/signals_wbtest.mbt`, the two `stop_requested` tests | 2 | R363 "A parent that publishes Quit", R368 "Task cancellation remains distinct" |
| `pkgs/hosting/console/console_wbtest.mbt` | 13 | R365 (the latch), R366 (the finalizer), R370 (the callback), R48 (a signal during the finalizer, and the protection from cancellation), Scala Native `ProcessSignalsTest` (the numbers of the kinds) |
| `pkgs/hosting/console/console.native_wbtest.mbt` | 3 | Scala Native `ProcessSignalsTest`: each signal has its kind and its code. The row for Windows console events is in J1.21 |
| `pkgs/hosting/console/console.js_wbtest.mbt` | 1 | Scala.js `ProcessSignalsTest`: the listeners come and go |
| `tests/console-signal-acceptance/signal_wbtest.mbt` | 6 of 11 | R363 and R366 (the worker), R364 (a first signal, a second signal, a different second signal), "a command that only polls sees the signal" on Scala Native and the JVM. The native loop with no check is the forked child of Scala Native: it never waits, and the second signal ends it |
| `tests/logging-sinks-scenarios/completion.mbt` | 14 cases | `CompletionTest`: the process code, the reason, the numbers of hooks and commands, and the code of the callback for each case |
| `tests/registry-consumers/hosting/completion/main.mbt` | 1 | R369 "Pending enclosing signal" |

Rows of these programs that belong to another capability stay with it. A clean run, help and
version, the complete output of a pipe and a timer that stays open belong to `host-lifecycle`.
The marker files of the completion cases belong to `logging-sinks`.

Where each target ran (rule 3), with no failure:

| Suite | Windows ARM64 development machine | Linux ARM64 under WSL |
| --- | --- | --- |
| `hostingJVM` | 13 | 13 |
| `hostingJS` on Node.js | 22 | 22 |
| `hostingNative` | Does not link there | 17 |
| `hostingTckJVM` | 62 | In CI |
| `hostingTckJS` on Node.js | 62 | In CI |
| `hostingTckNative` | Does not link there | 62 |
| `WorkerProcessTest` | 5 | 12, with signals from another process |

Scala Native on macOS did not run in this slice. The C file uses POSIX names only.

The signal child of the Scala.js tests also ran by hand under Bun 1.4.5 on both machines, with
the same codes and lines. On Linux it got SIGINT, SIGTERM, SIGQUIT, and SIGTERM then SIGQUIT.
No automated test runs it under Bun.

Seeded faults: 15 faults were put one at a time into the four adapter sources, the state and
the runner. Each fails at least one test. One of them, a Node.js adapter with no check of the
owner, passed at first. The leaf "the signals have one owner" now asks with a process that
accepts listeners.

Code changes:

- **`SignalKind.Quit`**, with 131. An exhaustive match on `SignalKind` needs the new case.
- **`ProcessSignals.platform`** in `moon-lander-hosting`. The JVM source was `WorkerSignals`,
  private to `moon-lander`. It now installs on macOS and Windows too. Before, a worker there
  kept the default action of each signal.
- **One state for a hold.** `SignalHold` has the states Listening, Stopping and Released on the
  JVM and Scala.js. The C file has the same states in one atomic number.

Differences (rule 4). None changes the result of a pinned scenario on a target that both
have:

| Pinned source | Scala | Reason |
| --- | --- | --- |
| The console driver installs the signals when a program gives no probe | `SignalSource.Installed(ProcessSignals.platform)`. The default `SignalSource.Quiet` takes no signal | A library must not take the signals of its host without a word in the code. |
| The JVM does not exist upstream | No Quit on the JVM | The JVM keeps SIGQUIT and Ctrl-Break for its thread dump and refuses a handler. |
| Upstream leaves its handlers in place on native | The release puts the actions from before back | A Scala run ends inside its program, which can go on. |
| `Signal(Unidentified)` | None | Only the Moonrun driver gives it, on Wasm. |
| The embedded driver on Wasm and Wasm-GC | A command that never suspends, on each target | Scala has no driver of its own for it. R368 "An embedded caller uses the same check" has the same reads. |
| `cancelled()` of a task | A finalizer gets the cause that ended its task | `ctx.cancelled` of Scala reads the stop of the run. Kyo gives the cancellation of a task to the task. |
| "The console signal handlers cannot be installed" | `Fault.SignalOwnership`, which the worker reports as `host.signals` | A typed fault in place of an exception with a text. |
| The case `completion-config` has the reason StartFailed, from a wrong argument | The portable row fails in the command with a usage fault, code 2 and the reason Failed. `ConfiguredHostTest` R47 has the StartFailed row on the JVM | Only the JVM has a launcher that reads arguments. The launcher of the other targets belongs to `host-lifecycle`. |

Scala additions:

| Addition | Reason | Evidence |
| --- | --- | --- |
| A second run in one process gets a refusal while the first has the signals | Two owners would each take the signals of the other | R364 "One owner" on each target |
| A signal in the middle of an installation, or a handler that goes on in the next run, leaves nothing behind | The adapters give the signals back, which the pinned driver does not | R364 "A signal at the edge of a hold": the `ProcessSignalsTest` of Scala.js and of Scala Native, and `SignalHoldTest` |
| Scala.js in a runtime with no `process` gets a refusal | A browser has no signals | R364 "No process" |
| The JVM refuses a signal that the process inherited as ignored | HotSpot does not install a handler for it | `WorkerProcessTest`, on Linux and macOS. Node.js and Scala Native install over it, as upstream does |

The rules of "What `ported` means":

| Rule | State |
| --- | --- |
| 1. Coverage | R360 to R371, one for each of the 12 pinned requirements, with the 27 source names. |
| 2. Proof | The two tables above. |
| 3. Every target has run | JVM, Scala.js on Node.js and Scala Native on Linux, see above. |
| 4. No silent difference | The table of differences. The console events of Windows on Scala Native were open after J1.20 and are in J1.21. |
| 5. Shared kit apart | No shared case counts for this status. |

## J1.21 — Scala Native signals on Windows evidence

J1.20 left one gap in `enclosing-host-controls`: Scala Native refused the signals on Windows. It
now takes the three console events of the pinned driver. With that the capability is `ported`.

| Pinned source | Scala evidence, in the `ProcessSignalsTest` of Scala Native |
| --- | --- |
| `console.native_wbtest.mbt`, "install succeeds and no signal is recorded before a signal" | "the signals have one owner, and a later run can take them" |
| "each Windows console event maps to its kind and exit code", the three handled events | "a real signal of each kind reaches the lease of its process", and "a second signal ends the process with its own code" |
| The same test, the events of a logoff and of a shutdown | "a hangup on POSIX, and a logoff or a shutdown on Windows, keeps its action" |
| "each POSIX signal maps to its kind and exit code", with SIGHUP | The same three leaves on Linux |

The pinned test calls the mapping only. The Scala test sends real events to a child process with a
hidden console of its own: Ctrl+C, Ctrl+Break and the close of the console window.

Where each suite ran, with no failure:

| Suite | Windows 11 ARM64, as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `hostingNative` | 19 | 19 |
| `hostingTckNative` | 62 | 62 |

26 of the 28 Scala Native projects link and pass on Windows. `loggingNative` and
`loggingTckNative` did not link there until J1.22, because `NativeFiles` and its tests needed POSIX
file calls. The label `ci:windows-native` runs the projects in CI on an x64 machine.

Seeded faults: 9 faults were put one at a time into the Windows part of the C file. Each fails a
test. One of them, a handler of the close that returns at once, passed at first. The child of the
test now works for a moment after the close, as a stop hook does.

Limits of Windows, which the pinned driver has too:

- **After a close there is no second event.** Windows ended the process 5 seconds after the close,
  and sent it no Ctrl+C or Ctrl+Break before. The rule "a second signal ends the process at once"
  has no test for a close as the first signal.
- **Ctrl+C stays on.** The installation turns Ctrl+C on for a process that started in a process
  group of its own. Windows has no function that reads the earlier value, so the release cannot
  put it back. This is the one exception to "the release gives back what was there before".

| Pinned source | Scala | Reason |
| --- | --- | --- |
| The driver links as a program for the machine | An x64 program, also on Windows on ARM64 | The pinned Scala Native 0.5.12 has no support for Windows on ARM64. |

## J1.22 — Log files on Scala Native for Windows evidence

J1.19 left one platform out of the Scala Native file adapter: `NativeFiles` refused each step on
Windows. The pinned `files.native.mbt` works there through its async library. `NativeFiles` now does
too, so each of the 28 Scala Native projects links and passes on Windows.

`NativeFileIo` keeps the rules of the adapter. `NativeCalls` is its port for the operating system,
with `PosixCalls` for the calls from before and `WindowsCalls` for the new ones.

| Pinned step on Windows | Step of `WindowsCalls` |
| --- | --- |
| `try_lock(Exclusive)`: `LockFileEx` on the byte `0xFFFFFFFFFFFFFFFE` | `LockFileEx` on each byte from 0 to that one, so a JVM writer is excluded too |
| The release: `CloseHandle` | `UnlockFileEx`, and then `CloseHandle` |
| `open` for an append | `CreateFileW` with `FILE_APPEND_DATA`, which opens a link itself, and then a check of the kind on the handle |
| `kind` and `file_size` | One read of the kind, the size and the 128-bit file number from a handle |

Where each suite ran, with no failure and no skipped test:

| Suite | Windows 11 ARM64, as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `loggingNative` | 310 | 311 |
| `loggingTckNative` | 69 | 67 |

The counts differ in the leaves of one platform. Windows has no FIFO in a directory, which two
leaves on Linux use. Three leaves run only on Windows: a junction, the lock of a JVM and a network
share. The leaf of the network share needs an administrator and is cancelled without one.

Seeded faults: 21 faults were put one at a time into `moonrockz_lander_files_windows.c` and
`WindowsCalls.scala`, and 20 fail at least one test on Windows. They change the lock, its range and
its end, the links and junctions, the append, the inherited handle, the file number, the forms of a
path and the error numbers. A lock on only the byte of the pinned adapter fails just the leaf of the
JVM writer, and a lock on only the bytes of a JVM fails just the leaf of the marker lock.

One fault passes: the close without `UnlockFileEx`. Windows then ends the lock at a time of its own,
and in these runs that was before the next lock. The documentation of `LockFileEx` promises no such
time, so the call stays, without a test that proves its need.

The port `NativeCalls` has types of its own for a path, an entry name, the position of a byte, the
bytes of a write and a locked marker. They came after those 21 faults. Four more faults in the types
each fail at least one test on Windows.

The runner of the Windows tests now limits the heap of each test program. The garbage collector of
Scala Native commits 1/16 of its largest heap at the start, and the default of that heap is the
memory of the machine. With 64 GB and 12 programs at a time, a run next to a second build lost whole
programs before their first test. With the limit `4G` the same load gave 20 good runs of 20.

Differences that remain:

- **The error text.** It is the call and the text of Windows, such as `open: Access is denied.`
- **A log directory with an open file does not move.** Windows refuses the move, so the rule
  "logging directory changed" has no test there with an open file. The leaf that closes the file
  first runs on both.
- **An entry with a reparse point that is no link**, such as a deduplicated file, is not a regular
  log file. A writer does not continue it, and retention does not remove it. No test has one.

Not covered by a test: two processes with the adapter on Windows, a volume that is not NTFS, and
Scala Native on macOS since the calls moved to `PosixCalls`.

## J1.23 — Console output on each target evidence

Before J1.23 only the JVM had a console destination, and its text was not the pinned text. Now
`ConsoleOutput.destination` is one destination for each target on the port `ConsoleIo`, and
`Format.console` and `Format.text` give the text of the pinned formatter.

| Pinned source | Tests | Scala evidence |
| --- | --- | --- |
| `pkgs/logging/formatting/format_test.mbt` | 10 | `ConsoleParityTest`, R604 and R605, with the pinned names and texts |
| `pkgs/logging/formatting/context_format_test.mbt`, the two tests of the text | 2 | `ConsoleParityTest`, R604 |
| `pkgs/logging-hosting-async/settings_test.mbt`, the two tests of the colors | 2 | `ConsoleParityTest`, R605 |
| `runtime/console.js.mbt` and `adapters/node/index.ts`, `writeStream` and `streamKind` | None | `NodeConsoleTest`, R607, and `NodeConsoleIoTest`, R606 |
| `runtime/console.native.mbt` | None | `NativeConsoleIoTest`, R606 and R608 |

The pinned `logging-sinks` scenarios about the console and the text:

| Pinned requirement and scenario | Scala evidence |
| --- | --- |
| Literate console output: "Styled values are distinct from text" | R605 "each JSON type of a value has its own style" and "literate output without styles equals plain output for each event" |
| Literate console output: "Application output stays separate" | R606 "Application output stays separate: the default console writes to standard error", and `console_output.feature` |
| Explicit console color policy: "Redirected and unknown terminals stay plain" | R605 "Auto colors need a color terminal, no NO_COLOR and a terminal that is not dumb", and R606 "redirected output is plain for Auto and has styles for Always" |
| Explicit console color policy: "NO_COLOR and explicit force" | R605, the same test, and R607 "the hint comes from the environment of the process" |
| Log text cannot inject terminal commands: "A property contains an ANSI sequence" | R604 "control characters become visible text before any style", the law "no input adds a style, a control character or a line without its indent", and `console_output.feature` |
| Readable and JSON Lines file formats: "Human-readable file output" | R604 "text file output matches the examples byte for byte" |
| Opt-in console and text context rendering: both scenarios | R604 "console and text formatting omit context by default and render escaped context on opt-in" |
| Sink failures are observable and isolated: "File output fails but console output survives" | In part. R606 "a console without a reader stops, and another destination goes on" has the two roles exchanged. |
| Portable formatting and host-only I/O: "Unsupported browser runtime" | R607 "a runtime without process streams has an unknown terminal and a failed write". No session installs a console by itself. Since J1.28 R640 shows it in three browsers. |

`ConsoleIoContract` reads what the streams got without the adapter. On the JVM and Node.js its two
streams are real streams that lead to files. On Scala Native they are the standard streams of the
test process, sent through a pipe with a slow reader. A real pseudoterminal on POSIX and a real
console on Windows check the characters and the colors.

Differences that remain:

| Upstream | Scala | Reason |
| --- | --- | --- |
| Auto writes no styles on native, because the runtime cannot tell what the stream is | Auto writes styles on a terminal on Scala Native. On Windows it asks the console for its ANSI mode, which stays on after the program | The requirement asks for styles when the destination reports support. This is a Scala addition. |
| None | On the JVM, Auto writes styles only on standard output | Java does not tell about standard error. |
| None | A write that fails on the JVM has the text `the stream reports an error` | `PrintStream` keeps no reason. |
| `write_diagnostic` writes one line outside each session | `ConsoleIo.write` does this | One function serves both. |

| Suite | Windows 11 ARM64, with Native as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `loggingJVM` | 314 passed | not run |
| `loggingJS` | 330 passed | not run |
| `loggingTckJVM` | 23 passed | not run |
| `loggingTckJS` | 75 passed | not run |
| `lander` | 78 passed | not run |
| `acceptance` | 33 passed | not run |
| `loggingNative` | 327 passed | 328 passed |
| `loggingTckNative` | 80 passed | 78 passed |

Seeded faults: 39 faults were put one at a time into the formatter, the settings, `Console.scala`,
the three adapters and `moonrockz_lander_console.c`: 15 in shared code, 3 on the JVM, 6 on Node.js,
10 on Scala Native under Linux and 5 on Windows. Each fails at least one suite. Three of the Linux
faults stop the test process or make it wait and so fail the run without the name of a test.

Two faults passed first, and each led to a stronger test. A character cut at the end of a part of
4096 bytes on Windows needs a text that has a character there. A Scala Native write without its lock
needs writes that truly overlap, so the contract starts 8 writes of 200000 characters at once. That
fault fails on Linux only: Windows wrote each text to the pipe whole without the lock. There the lock
serves a console, which gets a long text in parts, and no test proves that.

The type `VisibleLine` came after those faults: only its functions make the text of a console span,
so a raw text does not compile there. Two more faults, a test stream of the JVM and of Node.js that
stays open after a failure, each fail a test.

A program that reads the old text of the JVM must change: the console line has only the time of the
day, inside the bracket of the level, an indent has four spaces, an error has no `error: ` before
it, and a control character is `\xNN` and not `\uNNNN`. U+2028 and U+2029 stay as they are, as
upstream. `Format.line`, the short line of `logging`, did not change.

Not covered by a test: a write that waits for a reader longer than the close of the session, the
pinned acceptance programs, Bun, and a console of Windows before Windows 10. CI runs Scala Native on
Linux and Windows only, so no test of the Scala Native console ran on macOS.

## J1.24 — Session report evidence

Before J1.24 the report of a session had the name of a failed destination and `Write`, `Close` or
`Retention`. Now it has what the pinned
[`report.mbt`](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/report.mbt)
has: for each destination its target, its counts, the fault that stopped it and its latest retention
or release fault, each with the operation, the subject and the error text.

| Pinned source | Scala | Evidence |
| --- | --- | --- |
| `SinkOperation`, `SinkTarget` and their texts | The same cases, and `SinkOperation.Render` | R344 "Each sink operation has its text", R609 |
| `SinkFailure` and its `message()` | `SinkFailure(target, SinkFault(operation, subject, detail))` | R344 "A fault message names the operation, the target, the subject and the detail" |
| `DestinationReport` with `failure` and `retention_failure` | `DestinationReport` with `failure` and `warning` | R609, R344 "The report keeps the fault that stopped a file set apart from its latest warning" |
| `SessionReport` with `closed` and `drain_timed_out`, and `TimeoutBeforeClose` | `Delivery` with one `SessionPhase` | R609 "the phase follows the session, and only a drain that timed out is overdue" |
| `delivery_failed()` without retention failures | `successful` without warnings | R347 "a deletion failure is reported and the active file keeps the event", R609 |
| `failure_messages()` in the order failures, retention failures, timeout | `messages` in that order | R344, R47 "one bounded snapshot for concurrent closers" |
| The test `reports count drops and delivery failures, and name each failure` | No leaf has its name. The leaves above assert each fact, from real sessions, because only a session makes a report | R47, R344, R609 |

Differences that remain:

| Upstream | Scala | Reason |
| --- | --- | --- |
| A report can be made by a program, with a check of its counts and of its timeout | Only a session makes a `Delivery` and a `DestinationReport` | A report that contradicts itself cannot be made, so there is no error for one |
| `undelivered` | `lost` and `unsettled` | See the J1.10 section |
| `queue_full`, `oversized`, `closed`, `reentrant` in `DropCounts` | `full`, `oversized`, `rejected`, `reentrant` in `Delivery`. `full` and `oversized` make `successful` false | See the J1.10 section |
| `drain` has no time limit and gives a `Bool` | `drain` has the time limit of the session and gives a `Delivery`, with the phase `Overdue` when the limit came first | The caller sees the counts of that moment |
| A callback for a warning | A step of a destination has the effect `Emit[SinkFault]` for a warning and `Abort[SinkFault]` for the fault that stops it | One step says both |
| No operation for a renderer | `SinkOperation.Render` | A renderer of a Scala program can raise |
| `Files` has the directory and the file set | `SinkTarget.Files` has the sink name and the path of the marker | The report needs no type of the file system port |
| None | A host tells `Log maintenance failed` with the code `logging.maintenance`, without the error text | An error text can hold a value of the program |

A defect was found and removed. The close of a session interrupts its writer at the time limit, and a
fault of the close of a destination after that changed the later reports of the session. Now the
destinations of a report are final when the close gave it (R609).

The review of the pull request found another one, before the merge. The warning of a file set that had
failed before was the failed close of its file, and it hid a failed release after it. The faults of a
close now come in their order, as upstream (R344 "A file set that stopped keeps the release as its
latest warning after a failed close").

| Suite | Windows 11 ARM64, with Native as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `loggingJVM` | 316 passed | not run |
| `loggingJS` | 332 passed | not run |
| `loggingTckJVM` | 28 passed | not run |
| `loggingTckJS` | 80 passed | not run |
| `lander` | 78 passed | not run |
| `hostingTckJVM` | 62 passed | not run |
| `acceptance` | 34 passed | not run |
| `loggingNative` | 329 passed | 330 passed |
| `loggingTckNative` | 85 passed | 83 passed |

Seeded faults: 25 faults were put one at a time into `Session.scala`, `Report.scala`,
`FileWriter.scala`, `Console.scala`, `Reports.scala` and `ConfiguredHost.scala`, and ran on the JVM.
Each fails at least one test. Five of them did not compile in their first form and ran in another one.
Two more were put into the close of a destination after the review correction, and each fails a test. One of
them passed first: no leaf had a failed release as the only fault of a file set. R344 "A failed release
is a warning of a healthy file set" is for it.

A program must change when it reads the old report: `Session.close` gives a `Delivery`, `LogClose`,
`closeSnapshot`, `Operation`, `FileFault`, `FileFaultException` and `ConsoleFaultException` are gone,
a `Destination` takes a `SinkTarget` and has no `maintain`, and the complete function of a configured
host gets `Option[Delivery]`. A failed deletion of an old log file does not give exit code 1 any more.

Not covered by a test: the time between the interrupt of a file step and its end (see J1.18), and a
session that closes two destinations with the same sink name in different states.

## J1.25 — Log program evidence

`modules/log-programs` has one program for the JVM, Node.js and Scala Native. It ports the scenarios of
[`tests/logging-sinks-scenarios`](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/tests/logging-sinks-scenarios)
that have a log session and no host, and
[`tests/logging-owner-program`](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/tests/logging-owner-program).
`LogProgramsContract` starts it as a process and reads its output and its files, one time for each target.

The file `tests/logging-sinks-acceptance/acceptance_wbtest.mbt` has 31 tests. One of them is the body of
the child process.

| Pinned acceptance test | State |
| --- | --- |
| `a standalone session writes the console and both files, then drains before exit` | R613, same name |
| `a session with no file event creates no directory, marker or file` | R613, same name |
| `a log directory without write permission is a visible ownership failure` | R613, same name, on Linux and macOS as upstream |
| `a large volume reaches the pipe and the file completely and in order` | R613, same name |
| `fan-out, filtering, burst drops, rolling, retention and restart through the public API` | R613, same name |
| `per-sink category routing and live FilterSwitch work across runtimes` | R613 "per-sink category routing and a live filter switch work across runtimes" |
| `context enrichment reaches opt-in console, text, and JSONL v2 across runtimes` | R613, same name |
| `on js, an ownership marker left by a crash stops only its file set` | R613 "an ownership marker left by a crash stops only its file set", on Node.js |
| `a writer in another process stops a second one, and only until its process is killed` | R613, same name, for each pair of the JVM and Scala Native |
| `public rolling files retain approved object properties and the array default` | R336 in `FileDeliveryContract` since J1.19, in the process of the test |
| The other 20: hosted hooks, start failure, shutdown time limit, signals, completion, failed file with a host, probe and the configured host | Each runs a host with a log session. J1.26 has 14 of them and J1.27 has the other 6 |

The last row needs the pinned `hosting/logging` bridge, which Scala has on each target since J1.26.
`logging-sinks` stays `partial`.

**A defect was found and removed.** On Linux a JVM writer and a Scala Native writer did not stop each
other. `FileChannel.tryLock` takes a record lock, the Scala Native adapter took a `flock`, and the two do
not see each other. The two leaves with one writer of each target failed on Linux before the change.
Now the adapter also takes a record lock on the open marker file (`F_OFD_SETLK`). On Windows the two
excluded each other since J1.22.

Differences from the pinned programs:

| Upstream | Scala | Reason |
| --- | --- | --- |
| The targets are native, Node.js and WebAssembly | The JVM, Node.js and Scala Native | The targets of this port |
| The burst of 500 events comes while the console writes, and the pinned writer is a task of the same thread | The program holds the console during the burst | The writer of a Scala session can run on another thread. The count of dropped events must not depend on its speed |
| The report line has the counts of the session | It also has the written records of each destination | A test sees which destination lost a record |
| No test of a log directory below a file | "a file that cannot be made stops its destination, and the console goes on" | Windows has no permission test, so this leaf shows a file failure there |
| No process test of a marker without a lock | "a marker file without a lock does not stop the writer" | The scenario "A file without a lock" |
| No test of two writers in one process and one in another | "a second writer in the process of the owner does not end its lock" | A process loses an ordinary record lock when it closes any other descriptor of the file |
| A killed writer on Node.js has no test | "a writer in another process stops a second one, and its marker stays after a kill" | It shows that the next writer needs the deletion of the marker |

| Suite | Windows 11 ARM64, with Native as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `logProgramsJVM` | 12 passed | 13 passed |
| `logProgramsJS` | 2 passed | 2 passed |
| `logProgramsNative` | 2 passed | 2 passed |
| `nodeLogPrograms` | 9 passed | 10 passed |
| `nativeLogPrograms` | 14 passed | 15 passed |
| `loggingJVM` | 316 passed | not run |
| `loggingJS` | 332 passed | not run |
| `loggingTckJVM` | 28 passed | not run |
| `loggingTckJS` | 80 passed | not run |
| `lander` | 78 passed | not run |
| `loggingNative` | 329 passed | 330 passed |
| `loggingTckNative` | 85 passed | 83 passed |

Seeded faults: 11 faults were put one at a time into `Session.scala`, `FileWriter.scala`, `JvmLogging.scala` and
`LogPrograms.scala`. Ten fail at least one of the new tests. The other one, a continued file that counts
as empty, fails only `FileWriterLaws`, because the retention deletes that file before the process test
reads it. On Linux two faults were put into `moonrockz_lander_files.c`. Without the record lock the two
mixed leaves fail. With an ordinary record lock (`F_SETLK`) no test failed at first. The leaf about a
second writer in the process of the owner is for it, and fails with that fault.

Not covered by a test: a JVM writer and a Scala Native writer on macOS, because the Native tests of CI do
not run there; the Node.js program on macOS runs in no slice; a kill during the write of a partial line; and a network file system.

## J1.26 — Hosted log evidence

`moon-lander-hosting-logging` runs a host with a log session on the JVM, Node.js and Scala Native. It
ports the pinned package
[`hosting/logging`](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/hosting/logging)
with `LoggedHost`, and `ConfiguredHost` on the JVM now uses it. `modules/log-programs` has 28 more programs,
and `HostProgramsContract` starts them as processes, one time for each target.

These are the 20 pinned acceptance tests of a host that J1.25 left open.

| Pinned acceptance test | State |
| --- | --- |
| `a hosted run logs every hook and drains before the driver ends the process` | R620, same name |
| `the default report goes through the logger before the final drain` | R620, same name |
| `a configuration failure before any hook still reaches the final drain` | R620, same name |
| `a start failure still reaches the final drain` | R620, same name |
| `a shutdown timeout skips hooks but not the final drain` | R620, same name |
| `a failed file destination keeps the console and gives exit code 1` | R620, same name |
| `the logger-only bridge forwards a consuming probe through its final drain` | R621, same name |
| `post-close failure reports bypass the logger and signal codes survive sink failures` | R621, same name. The exit code differs, see below |
| `hosted session close drains before telemetry and remains idempotent` | R622, same name |
| `session-aware finalization drains after startup failure and skipped or timed-out stop hooks` | R622, same name |
| `completion reports a pending signal before any hook or command` | R623, same name |
| `completion retains real lifecycle outcomes and closes before reporting` | R623, same name |
| `logger-only completion reports an early signal exactly once` | R623, in the first test of the completion. Scala has one entry point, and its factory always gets the session |
| `omitting completion preserves empty stdout and final drain on early signals` | R623, same name |
| `real parent signals stop a non-yielding logging worker and drain before telemetry` | R625, same name, since J1.27 |
| `a first signal stops gracefully and the stop hook logs reach the outputs` | R625, same name, since J1.27 |
| `a second signal still ends the process at once` | R625, same name, since J1.27 |
| The three tests `config-driven host ...` | R628, since J1.27, which adds a loader for the configuration file on Node.js and Scala Native |

Differences from the pinned bridge:

| Upstream | Scala | Reason |
| --- | --- | --- |
| A run that a signal stopped ends with 130 or 143 | It ends with 0 | Owner decision of J3.4 |
| A failed delivery after a signal keeps 130 or 143 | It gives 1 | The code was 0, and a failed delivery changes 0 to 1. The stop reason stays the signal |
| Entry points with a logger and with a session | One entry point with the session | A session has the logger |
| The factory is a plain function | It is an effect that can log, open resources and refuse to start | A log event is an effect in Kyo |
| The shutdown limits of the programs are 100 and 200 ms | 2 seconds | On a busy computer the short limit ended before the hook that waits. The tests also see that the run came to that hook |
| A report names the program and has the error text | It has neither | An error text can hold a value of the program. The completion function gets the whole report |
| The host does not log its own events | It logs them in the category `host` | The JVM launcher did so since J1.5 |
| The bridge compares the counts of the session before and after a fault, to see if the console took it | The session tells which destinations took it | Another event at the same time changes the counts too |
| A console that fails while it writes the fault loses it | The host writes the fault to standard error after the close | The fault is the line that an operator needs most |

**A defect was found and removed.** A fiber that was interrupted in the moment of a log event could stop the log
of the whole program. The session had taken the gate of its sleeping writer and the fiber did not live to
open it, so the writer slept until the process ended. The program `completion-timeout`, whose shutdown ends after
20 ms, failed in 3 of 300 runs on Node.js. After the change it failed in none of 900. R624 in
`DeliveryContract` shows it on each target with an interrupt at that exact step.

Two changes for users of `ConfiguredHost` on the JVM: a fault that the default console shows comes one time on
standard error and not two times, and `Log delivery failed` has a second line with the destination and
the failed step.

| Suite | Windows 11 ARM64, with Native as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `hostingLoggingJVM` | 16 passed | 16 passed |
| `hostingLoggingJS` | 16 passed | 16 passed |
| `hostingLoggingNative` | 16 passed | 16 passed |
| `logProgramsJVM` | 39 passed | 40 passed |
| `nodeLogPrograms` | 36 passed | 37 passed |
| `nativeLogPrograms` | 41 passed | 42 passed |
| `loggingJVM` | 316 passed | 316 passed |
| `loggingJS` | 332 passed | not run |
| `loggingNative` | 329 passed | 330 passed |
| `loggingTckNative` | 86 passed | 85 passed |
| `lander` | 78 passed | 78 passed |
| `loggingTckJVM` | 29 passed | 29 passed |
| `loggingTckJS` | 81 passed | 81 passed |
| `acceptance` | 48 passed | not run |

Seeded faults: 16 faults were put one at a time into `LoggedHost.scala`, `HostLog.scala`, `HostReports.scala` and
`Session.scala`. Two of them failed no test at first. One made a run use the default shutdown limit, which only
made the tests slower, and the other counted a destination that had refused a report as one that took it. A test
was added for each, and now each fault fails at least one test.

The tests of a suite that start programs run one at a time. At first the test runner started up to 40 programs
together. In CI on Windows 6 tests then failed, because programs waited for a processor until their time
limits ran out. On a computer limited to two processors, 8 of the 41 tests of `nativeLogPrograms` failed that way,
and none of them fails one at a time. The slowest test went from 59 to 7 seconds, and the time of the suite is the
same. Each program also has a small heap, and waits 30 seconds for its last records and not 5.

A Scala Native program on Windows sometimes ended with the code `0xC0000005` and no output, in 2 runs of the suite
and in 1 of more than 1300 runs of that program alone. The cause is not proven. The same end comes when Windows
refuses memory to the program during its start: with limits from 218 to 230 MB, 10 of 360 starts ended so. The program
of `main` and the one of this slice each had no such end in 1000 runs, so nothing shows that this slice brought it.

Not covered by a test: the programs on macOS with Scala Native and Node.js, because those slices of CI run only the
JVM there; and a process that ends while standard error is stalled, which only the test with a controlled clock shows.

## J1.27 — Configured host evidence

A host takes its settings from a configuration file and the command line on the JVM, Node.js and
Scala Native. `ConfigFiles` in `moon-lander-hosting` reads the files, `Override` in
`moon-lander-config` holds a value of the command line, and `ConfiguredHost` in
`moon-lander-hosting-logging` opens the log session from them. The JVM `ConfiguredHost` of
`moon-lander` now calls the shared one.

These are the 6 pinned acceptance tests of a host that J1.26 left open.

| Pinned acceptance test | Scala |
| --- | --- |
| `real parent signals stop a non-yielding logging worker and drain before telemetry` | R625, same name |
| `a first signal stops gracefully and the stop hook logs reach the outputs` | R625, same name |
| `a second signal still ends the process at once` | R625, same name |
| `config-driven host keeps --help, malformed file, and invalid logging config side-effect-free` | R628, same name |
| `config-driven host applies CLI --log-level override and drains JSONL v2 files` | R628, same name |
| `config-driven host preserves running signal exit code, early hosted close, and completion` | R628 "config-driven host preserves running signal, early hosted close, and completion". The exit code differs, see below |

R626 has the values of the command line and R627 has the files.

Differences from the pinned host:

| Upstream | Scala | Reason |
| --- | --- | --- |
| A run that a signal stopped ends with 130 or 143 | It ends with 0. A second signal still gives 130 or 143 | Owner decision of J3.4 |
| An option has an action: flag, count, value or list | An option takes one text, one time | No open scenario of `logging-sinks` needs the others. J1.31 adds them |
| A value of an option is a text, unless the option has a parser | It becomes a value by the rules for a variable, so `8080` is a whole number | A Scala decoder reads no number from a text |
| `OverrideOption` refuses the 6 names that find the configuration | It also refuses `help` and `version`, and each text that is no lowercase name | The host reads `help` itself, and `version` is kept for it. Upstream leaves the other names to its argument parser |
| On Node.js a file with malformed UTF-8 is read with replacement characters | It is refused on each target | The value would change without a word |

The JVM programs keep their own TOML parser, tomlj. The portable parser reads the files on Node.js and
Scala Native.

`kyo.Path` has two limits on Scala Native on Windows. An absent file fails with a general error, and a
directory reads as an empty file. `ConfigFiles` looks for the name in the directory listing when such an error
comes, and refuses a directory before it reads. R627 shows both on that target.

| Suite | Windows 11 ARM64, with Native as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `configJVM` | 59 passed | 59 passed |
| `configJS` | 59 passed | 59 passed |
| `configNative` | 59 passed | 59 passed |
| `hostingJVM` | 25 passed | 25 passed |
| `hostingJS` | 33 passed | 33 passed |
| `hostingNative` | 30 passed | 30 passed |
| `hostingTckJVM` | 62 passed | 62 passed |
| `hostingTckJS` | 62 passed | 62 passed |
| `hostingTckNative` | 62 passed | 62 passed |
| `hostingLoggingJVM` | 33 passed | 33 passed |
| `hostingLoggingJS` | 33 passed | 33 passed |
| `hostingLoggingNative` | 33 passed | 33 passed |
| `logProgramsJVM` | 45 passed | 49 passed |
| `nodeLogPrograms` | 41 passed | 45 passed |
| `nativeLogPrograms` | 46 passed | 50 passed |
| `lander` | 78 passed | 78 passed |
| `acceptance` | 52 passed | 59 passed |

Seeded faults: 22 faults were put one at a time into `Override.scala`, `Discovery.scala`, `Environment.scala`,
`Arguments.scala`, `Host.scala`, `ConfigFiles.scala`, `Preflight.scala` and `ConfiguredHost.scala`. One failed no
test at first: an option took the next option as its value, and the test ended as wrong usage for a different
reason. Two rows were added, and now each fault fails at least one test.

The worker that only polls once lost its line `polled=true`. The stop interrupts the fiber of the command, and
the interrupt could come between the end of the loop and the record of it. That was a fault of the test program:
46 of 246 runs on Linux lost the line. The announcement, the loop and its record are now one step that an
interrupt cannot split, and the stop hook waits for the record. None of 328 runs lost it.

The end with `0xC0000005` and no output that J1.26 describes came again on Windows, in one run of the
`nativeLogPrograms` suite and in 11 of 480 single starts just after that. All later starts were clean: 1199 of this
program and 1606 of the one from before this slice. A program file that Windows never ran before made no
difference. The cause is still not known.

Not covered by a test: the three tests with a real signal on Windows, where a program cannot send a signal to
one other process. The console events of Windows have their own test since J1.21.

## J1.28 — Logging sinks scenario evidence

The pinned `logging-sinks` specification has 59 scenarios. Before this slice 19 had a local scenario with
the pinned name and 5 had a longer name that holds it. Now 58 have one, each with a test, and one has no
Scala equivalent.

| Pinned requirement | Scenarios | Scala |
| --- | --- | --- |
| Portable formatting and host-only I/O | 2 | R640, the same names. `console.spec.mjs` proves "Unsupported browser runtime" in Chromium, Firefox and WebKit |
| Standalone logging runtime | 3 | R640 has two. "A command under Moonrun writes a log file" has no equivalent, see below |
| Typed sink settings | 2 | R629 |
| One captured record per accepted event | 2 | R631 |
| Literate console output | 2 | R605 "Styled values are distinct from text", R606 "Application output stays separate" |
| Explicit console color policy | 2 | R605 |
| Log text cannot inject terminal commands | 1 | R604 |
| Readable and JSON Lines file formats | 3 | R637 |
| Bounded non-raising delivery | 2 | R632 |
| Sink failures are observable and isolated | 2 | R613 "File output fails but console output survives", R347 "Retention deletion fails" |
| The scenarios about rolling files, retention and ownership | 11 | R353 and R613. J1.18 and J1.19 have their tables |
| Explicit drain and close | 2 | R633 |
| The scenarios of a host | 11 | R620 to R628. J1.26 and J1.27 have their tables |
| Session and per-sink category filtering | 3 | R634, R613 |
| Dynamic sink filtering | 1 | R634 |
| Context in formatted outputs | 2 | R638 |
| Opt-in console and text context rendering | 2 | R639 |
| Portable four-target async logging sessions | 2 | R636 |
| Record-aware pluggable destinations | 2 | R635 |
| Validated custom sink names | 2 | R630 |

The rows of the pinned tests:

| Pinned source | Tests | Scala evidence |
| --- | --- | --- |
| `session/session_cases_wbtest.mbt`, which two test files run | 19 | `SessionParityTest`, R631 to R635, one leaf for each case |
| `settings_test.mbt` | 17 | `SinkSettingsParityTest` R629 and R630 has 11, where "Typed defaults" has the two tests of the defaults. The two tests of the colors are R605. The live switch is R634 and `FileWriterParityTest`. Two tests of a report are in J1.24, and the third changes an array, see below |
| `formatting/json_test.mbt` | 5 | `RecordFormatParityTest` R637 has 4. The fifth is about number text, see below |
| `formatting/context_format_test.mbt` | 6 | R638, R639, R604, R334 and R335 |
| `formatting/record_test.mbt` | 4 | R631, R637 and the byte limit of R632. The fourth changes a mutable copy, see below |
| `formatting/timestamp_test.mbt` | 7 | `TextEncodingTest` and `RollingLaws` have the text forms, the day boundary and the leap days. The other rows are about the limits of a type, see below |

What has no Scala equivalent:

- "A command under Moonrun writes a log file". Moonrun runs MoonBit programs as WebAssembly. R613 writes
  the same records with a program on the JVM, on Node.js and on Scala Native.
- The `wasm-gc` part of two scenarios: a session that runs there, and an import that fails there. Scala
  has no such target. R636 runs on each target of Scala, and R640 shows that an adapter compiles only on
  its own target.
- `LogTimestamp` refuses a time before 1970 and after 9999. Scala has the `Instant` of Kyo. J1.17 lists
  the rule for a time outside that range.
- `Json` keeps the text of a number and can hold a text that is no number. A Scala `LogValue` has typed
  numbers.
- Two tests change an array that a record or a report gave. A Scala `Vector` does not change.

Differences:

| Upstream | Scala | Reason |
| --- | --- | --- |
| The root of the log has only the core as a dependency, and the sinks are a module of their own that does not import the configuration | `moon-lander-logging` has the API, the sinks and the reader of settings. It brings `moon-lander-config`, `moon-lander-diagnostics` and `kyo-core` | Closed by [J1.29](#j129--log-modules-evidence), which splits the module as the owner decided |
| A console or a file takes `minimum=` beside its rules | It takes `FilterRules.fromLevel(level)` | One value says it. The result is the same, as "Existing minimum parameter stays compatible" shows |
| The pinned test of the switch changes it when the session reads its clock | The Scala test changes it when the destination renders the event | Kyo lets no test make a clock. Both are steps of the same capture |
| `validate_files` is part of the constructor of the settings | `LoggingSettings.withFiles` refuses two destinations of one file set | Before this slice a Scala program could not put files into the settings without a configuration |

**Changes for a caller.** `LimitError` has the refused value in each case, and the new case
`RecordAboveQueue` has both limits. `SinkName.parse` fails with a `SinkNameError`, which has the input and
its `SinkNameRule`, and not with `SinkName.Invalid`. Each has a `message`.

| Suite | Windows 11 ARM64, with Native as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `loggingJVM` | 378 passed | 378 passed |
| `loggingJS` | 394 passed | 394 passed |
| `loggingNative` | 391 passed | 392 passed |
| `loggingTckJVM` | 29 passed | 29 passed |
| `loggingTckJS` | 81 passed | 81 passed |
| `loggingTckNative` | 86 passed | 85 passed |
| `hostingLoggingJVM` | 33 passed | 33 passed |
| `hostingLoggingJS` | 33 passed | 33 passed |
| `hostingLoggingNative` | 33 passed | 33 passed |
| `logProgramsJVM` | 45 passed | 49 passed |
| `nodeLogPrograms` | 41 passed | 45 passed |
| `nativeLogPrograms` | 46 passed | 50 passed |
| `lander` | 78 passed | 78 passed |
| `mediatorJVM` | 9 passed | 9 passed |
| `acceptance` | 52 passed | 59 passed |
| `browser-tests` | 13 passed in Chromium and 13 in Firefox, and 2 of the console in WebKit | not run |

Seeded faults: 28 faults were put one at a time into `Session.scala` and `Settings.scala`, against `loggingJVM`.
Three failed no test at first: a record at its own limit, a record that fills the queue to its limit, and bytes
that a written record does not give back. One test was added for them. Now 27 fail at least one test. The last
one changes nothing that a caller can see: a drain after a close that timed out waits for a gate that the close
has opened.

One run of `loggingNative` on Windows lost three of its suites. Scala Native could not get the memory for its heap at
the start of those processes, while Linux ran its suites on the same machine. With `GC_MAXIMUM_HEAP_SIZE=4G` no run
lost one.

Not covered by a test in this slice: a program whose class path has only `moon-lander-logging`. J1.29 covers it.

## J1.29 — Log modules evidence

`moon-lander-logging` is now three modules, as the log of upstream. A library that writes events brings no output and no
configuration, and a program on the JVM can write to a console and to files without the host.

| Module | What it has | It depends on | Upstream |
| --- | --- | --- | --- |
| `moon-lander-logging` | `LogEvent`, `Logger`, `FilterRules`, `Format`, `ConsolePayload` and the rolling plan | `moon-lander-core`, `moon-lander-diagnostics`, `kyo-core`, `kyo-schema-json` | `pkgs/logging` |
| `moon-lander-logging-sinks` | `Session`, `Delivery`, `LoggingSettings`, `ConsoleOutput`, `FileOutput`, and the console and the files of the JVM, of Node.js and of Scala Native | `moon-lander-logging` | `pkgs/logging-hosting-async` |
| `moon-lander-logging-config` | `LoggingConfig` and `UnknownKeys` | `moon-lander-logging-sinks`, `moon-lander-config` | `pkgs/hosting/logging/config` |

The three have one package, `moonrockz.lander.logging`. Sections before this one call each of them
`moon-lander-logging`, and say where a file was at that time.

Evidence for the two pinned scenarios that J1.28 left open:

| Pinned scenario | Test |
| --- | --- |
| A library imports only logging | `TargetParityTest` R640 in `moon-lander-logging`. A session, the console settings, the settings reader, a configuration path, the host and the terminal interface do not compile there |
| Standalone sinks do not import the application host | `SinksTargetParityTest` R640 in `moon-lander-logging-sinks`. The host, a configuration path and the settings reader do not compile there |

The compiler sees the class path of the tests in them. It holds everything that the module brings, so a name that is
absent from it is absent from the module too.

Differences:

| Upstream | Scala | Reason |
| --- | --- | --- |
| The root of the log has only the core as a dependency, and no asynchronous and no file system dependency | It also brings `moon-lander-diagnostics` and `kyo-core` | `Logger` needs `Sync`. Kyo has `Sync`, `Async` and `Path` in the one artifact `kyo-core`. The log API uses no `Async` and no `Path`. `Logger` can also take a `Diagnostic` |
| The reader of settings compares the directory, the stem and the format of two files | It also refuses two files with one handle | On Windows `logs` and `Logs` are one `Path`. The second writer failed only when it opened its file |
| A module that runs on `wasm-gc` has no console and no files | The same module name has other adapters on each target | sbt selects the sources of a target. R640 shows that an adapter compiles only on its own target |

**Changes for a caller.** A program with a session, a console or a log file adds `moon-lander-logging-sinks`. One that
reads settings adds `moon-lander-logging-config` and calls `LoggingConfig.bind`, `LoggingConfig.bindRules` and
`LoggingConfig.defaultPath`, which were members of `LoggingSettings`. The imports stay. `JvmLogging` of `moon-lander`
keeps its members, and `JvmConsole` and `JvmFiles` are new.

| Suite | Windows 11 ARM64, with Native as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `loggingJVM` | 216 passed | 216 passed |
| `loggingJS` | 216 passed | 216 passed |
| `loggingNative` | 216 passed | 216 passed |
| `loggingSinksJVM` | 101 passed | 101 passed |
| `loggingSinksJS` | 117 passed | 117 passed |
| `loggingSinksNative` | 114 passed | 115 passed |
| `loggingConfigJVM` | 66 passed | 66 passed |
| `loggingConfigJS` | 66 passed | 66 passed |
| `loggingConfigNative` | 66 passed | 66 passed |
| `loggingTckJVM` | 75 passed | 75 passed |
| `loggingTckJS` | 81 passed | 81 passed |
| `loggingTckNative` | 86 passed | 85 passed |
| `hostingLoggingJVM` | 33 passed | 33 passed |
| `hostingLoggingJS` | 33 passed | 33 passed |
| `hostingLoggingNative` | 33 passed | 33 passed |
| `hostingTckJVM` | 62 passed | 62 passed |
| `logProgramsJVM` | 45 passed | 49 passed |
| `nodeLogPrograms` | 41 passed | 45 passed |
| `nativeLogPrograms` | 46 passed | 50 passed |
| `lander` | 32 passed | 32 passed |
| `mediatorJVM` | 9 passed | 9 passed |
| `eventingJVM` | 6 passed | 6 passed |
| `acceptance` | 56 passed | 63 passed |
| `browser-tests` | 13 passed in Chromium and 13 in Firefox, and 2 of the console in WebKit | not run |

The tests of `moon-lander-logging` before the split are now in three suites, and each target has five more: one for two
directories with one handle, one for the modules of the settings reader, and three that prove a scenario on the
formats and again on a destination or a configuration. The tests of the JVM adapters moved from `lander` to
`loggingTckJVM`.

The published POM of `moon-lander-logging` has no configuration, no outputs and no host. The one of
`moon-lander-logging-sinks` adds only `moon-lander-logging`. The one of `moon-lander-logging-config` adds the sinks and
`moon-lander-config`.

Seeded faults: 15 faults were put one at a time into `LoggingConfig.scala`, `JvmConsole.scala`, `JvmFiles.scala`,
`JvmText.scala` and `JvmLogging.scala`. Each fails at least one test.

The first Native run on Windows and the one in CI did not link. CI starts from the build output of `main`, and that
output still held `.nir` files of the classes that had moved. The incremental compiler deletes a `.class` file whose
source is gone, and nothing told it about the `.nir` files beside it. `project/NirFiles.scala` does now. A build of this
slice on top of the output of `main` leaves none of the 208 old files of the settings and their tests, and `loggingNative` passes.

The release check has its own list of the published modules. It now has the two new ones and
`moon-lander-hosting-logging`, which J1.26 had left out.

## J1.30 — Host lifecycle evidence

The pinned `host-lifecycle` specification has 121 scenarios. This slice gives 69 of them a local scenario with the
pinned name and a test for it (R641 to R654). Eight have no Scala equivalent. The other 44 wait for three more slices:
12 about the command line, 23 about the inputs of a host and where it looks for files, and 9 about the entry point.

| Pinned requirements | Scenarios | Scala |
| --- | --- | --- |
| Typed services record | 2 | R641 |
| Arguments are parsed before configuration, standard flags, empty values, help in an embedded run | 4 | R642 |
| Environment name resolution order, environment files | 6 | R643 |
| Parsed names and exit codes, and their rules | 6 | R644 |
| Unique service names | 3 | R645 |
| The sources of a configuration, a file that is absent, empty or partial | 9 | R646 |
| Start order, stop order, optional hooks | 3 | R647 |
| What counts as started, failed starts and failed stops | 5 | R648 |
| Lifetime events, stop requests, checks and cancellation | 8 | R649 |
| Synchronous code that sees a signal, and a stop in an embedded run | 3 | R650 |
| Shutdown timeout, also from a named key | 5 | R651 |
| Console signals, their identity and the second signal | 8 | R652 |
| Exit codes and their precedence | 6 | R653 |
| Unhandled failure report | 1 | R654 |

Most tests are in three suites. `ServiceParityContract` runs against `ServicePlan.run` and against the enclosed entry.
`HostParityTest` runs a configured host whose arguments, variables and files are values. `NamesParityTest` has the
names and the codes. Eight scenarios about signals have tests that were there before, and one has new tests:

| Scenario | Test |
| --- | --- |
| Synchronous native code sees a signal | `ProcessSignalsTest` R364 "a command that only polls sees the signal" on Scala Native, and `HostProgramsContract` R625 "real parent signals stop a non-yielding logging worker and drain before telemetry" on each target |
| Ctrl-C during a command | `HostProgramsContract` R625 "a first signal stops gracefully and the stop hook logs reach the outputs" |
| SIGTERM on js | the same test in `nodeLogPrograms` |
| SIGQUIT on native | the same test in `nativeLogPrograms`, and `ProcessSignalsTest` R364 "a signal of the process stops the run, and the actions from before come back" |
| Ctrl-Break on Windows, Ctrl-C on Windows | that test of `ProcessSignalsTest` on Windows, where a Scala Native process sends the console events to itself |
| Stop hook reads the signal | the same test, where each `stopping` hook writes the reason |
| Two Ctrl-C presses | `HostProgramsContract` R625 "a second signal still ends the process at once" |
| Second signal during synchronous native code | new: `HostProgramsContract` R652 on the JVM and on Scala Native, and `WorkerProcessTest` R652 on the JVM of each system |

The rows of the pinned tests:

| Pinned source | Tests | Scala evidence |
| --- | --- | --- |
| `names_test.mbt` | 9 | `NamesParityTest` R644 |
| `host_test.mbt` | 8 | R644 and R645 have the four about names. The type of the services is a parameter of `ServicePlan`. The standard flags and the formats wait for the command line and the discovery |
| `engine_wbtest.mbt` | 24 | R647, R648, R649, R651 and R653 have the tables. `ServiceParityLaws` and `StopDecisionLaws` have the two laws and the signals that come late. Eight are about a reply of a driver that cannot occur, see below |
| `report_wbtest.mbt` | 4 | R653 and R654, but for the text of an exception |
| `lifetime_wbtest.mbt` | 5 | R649, and `EnclosingParityContract` R360 to R364 for the probes |
| `shutdown_timeout_wbtest.mbt` | 10 | R651 has six. R44 and R361 have the two about a cancellation of the parent. "signal codes report only the timeout" is about a code that Scala does not give. The last one has no equivalent, see below |
| `run_test.mbt` | 21 | The same scenarios again through the builder: R641, R647 to R649, R653 and R654. `LoggedHostTest` has the failed factory |

What has no Scala equivalent:

- The five scenarios about the Moonrun driver. Moonrun runs MoonBit programs as WebAssembly.
- "Omitted settings on wasm". Scala has no such target.
- "Caller changes a supplied variable map". A Scala `Map` does not change.
- "Bare builder without a factory passed to lander run". A Scala host without a factory does not compile.
- Eight pinned tests in which a driver gives the engine a reply that Scala does not have: six with a reply that
  does not fit its step, one where a start hook is interrupted, and one where a hook fails and runs out of time in
  one reply. The Scala host has no driver between its steps, and a stop lets a start hook finish.
- "a hook that absorbs timeout cancellation cannot run later hooks". A Kyo fiber cannot go on after an interrupt.

Differences:

| Upstream | Scala | Reason |
| --- | --- | --- |
| A run that a signal stopped ends with 130, 143 or 131, also above a fault and above the code of the application | A signal is a reason and gives no code. The run ends with 2 or 1 for a fault, then with the code of the application, then with 0 | Owner decision, J3.4. "Timeout after a signal" gives 1 and "Signal wins over application code" gives 3 |
| The report shows the message of each error | It shows a `PublicText` that the program chose. For an exception it says only what failed | Owner decision in this slice. An exception can hold a secret |
| The message of the argument parser says which argument is wrong | The usage of the program | Since J1.31 the message names the option, see there |
| A report line starts with the name of the program | It has no name | The line goes through the logger, which has its own layout |
| A command that asks for a stop and then fails has its failure in the outcome | The stop interrupts the command, so a failure after that can be lost | Kyo interrupts at once. The source cancels at the next wait |
| The services factory can raise a stop request | It fails with a `Fault` | There is no run to stop before the services exist |

**Changes for a caller.**

- `ServicePlan.run` ends with the last code that `ctx.exit` gave, and not with the first one. The first stop request
  can give a code also after the command ended or failed.
- A usage or configuration error of a hook, a worker or a handler ends the run with 2, and not with 1.
- `HostedCommandError.Failed()` and `Usage()` are now calls, and take a `PublicText`. So are `Fault.Command()` and
  `Fault.Usage()`. `Fault.Hook`, `Worker` and `Observer` have a last field for the text, and `Fault.Timeout` has the
  limit.
- `ServiceName.parse` fails with a `ServiceNameError`, which has the input and its `ServiceNameRule`.
  `RegistrationError.InvalidName` has that error, and `ExitCode.OutOfRange` has the number. Each has a `message`. A rule
  about a character has a `CodePoint`, which is a new type of `moon-lander-core`.
- `ServicePlan.add` also takes a name as text with the hooks.

| Suite | Windows 11 ARM64, with Native as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `core`, on the JVM, on Node.js and on Scala Native | 71 passed | 71 passed |
| `hostingJVM` | 39 passed | 39 passed |
| `hostingJS` | 47 passed | 47 passed |
| `hostingNative` | 44 passed | 44 passed |
| `hostingTckJVM` | 157 passed | 157 passed |
| `hostingTckJS` | 157 passed | 157 passed |
| `hostingTckNative` | 157 passed | 157 passed |
| `hostingLoggingJVM` | 62 passed | 62 passed |
| `hostingLoggingJS` | 62 passed | 62 passed |
| `hostingLoggingNative` | 62 passed | 62 passed |
| `eventingTck`, on each of the three targets | 21 passed | 21 passed |
| `logProgramsJVM` | 45 passed | 50 passed |
| `nodeLogPrograms` | 41 passed | 45 passed |
| `nativeLogPrograms` | 46 passed | 51 passed |
| `signalrServerJVM` | 78 passed | 78 passed |
| `lander` | 32 passed | 32 passed |
| `acceptance` | 57 passed | 64 passed |

One run of `acceptance` on Linux reached the two minutes that the suite of all user journeys has, while two other builds
ran on the same machine. The same sources passed in one minute when it was alone.

Seeded faults: 35 faults were put one at a time into `RunControl.scala`, `Coordinator.scala`, `ServiceName.scala`,
`ServicePlan.scala` and `HostReports.scala`. Six failed no test at first. Two of them change nothing that a caller can
see: the observer of a run cannot fail with a text, and a stop request after the reason and the last hook has no
effect. Two tests were added for the other four: a late signal that did not count as the first request, and the lost
text of a handler, of a late handler and of a worker. Those four now fail too.

The runs also showed a race in three older tests of R363. Their command published a signal in one step and looked for it
in the next, and the host could interrupt it between the two. Then the test waited for ever. A pause between the steps
made all three fail each time. They now do both in one step.

## J1.31 — Command line evidence

The 12 pinned scenarios of `host-lifecycle` about the command line have a local scenario with their name and a test.
With them 81 of the 121 are done. Eight have no Scala equivalent. 23 wait for the inputs of a host and 9 for the entry
point. The source uses the argument parser of the MoonBit core library. Scala has its own model in
`moon-lander-hosting`, with the same grammar for the parts below.

| Pinned requirements | Scenarios | Scala |
| --- | --- | --- |
| A command reads its subcommand, the version in an embedded run, the standard flags | 4 | R682 |
| Parsed arguments become the top configuration layer | 2 | R683 |
| Argument value types | 6 | R684 |

`CommandLineParityTest` runs a whole host for each of them. `CommandLineTest` has the grammar and the rows of the pinned
tests:

| Pinned source | Tests | Scala evidence |
| --- | --- | --- |
| `overrides_wbtest.mbt` | 11 | R682, R683 and R684 have nine. R626 in `OverrideTest` has the names. "a command snapshots mappings and a later command replaces them" has no equivalent, because the description is a value that does not change |
| `arguments_wbtest.mbt` | 7 | R682 and R685 have six. "the command step preserves the earlier builder and the last command wins" has no equivalent, for the same reason |
| `host_test.mbt`, the standard flags | 1 | R682, same name |

Differences:

| Upstream | Scala | Reason |
| --- | --- | --- |
| An argument and a mapping with an action. A mapping of another kind fails in the run | The option has its key, and its case has the kind | Such a mapping does not compile |
| The result has maps from names to texts, flags and counts | `parsed.value(option)` has the type of the option | A wrong name or type does not compile |
| A conversion gets the text of a count or flag, such as `0` | It gets `Occurrences`, which is never below zero, or the boolean | The type says what it is |
| Two options with one name fail in the parse | `CommandLine.of` fails before a run, with the path and the name | The parser takes only a checked description |
| The message has the argument as the user wrote it, and a failed conversion has the value | The message has the name of the option or the place of the argument, and the rule | An argument can be a secret. Public failures have no source values |
| A message proposes a similar option | It does not | No scenario needs it |
| The help shows a default | It does not. The text of the option can say it | A default is a value with a type and has no text |
| The command `help build`, positional arguments, groups, required options and options that need another one | They do not exist | They are parts of the core library of MoonBit and not of this specification. `build --help` shows the same help |
| An option of a program can have the name `version`, or a name with uppercase letters | It cannot | As since J1.27. Each name has one shape |
| `--config " "` is a path | It is wrong usage | As since R5 |
| `--isolated` and `--project` are standard flags | Not yet | They come with the inputs of a host. An option that does nothing would be a false promise |

**Changes for a caller.**

- `ConfiguredHost.run` takes an `Invocation`, which has the arguments and the variables, and a `CommandLine`. Its factory
  gets a `Startup`. `Host.select` takes the same two and gives a `Selected`.
- The text of an option stays a text. Before, `--port 8080` was a number because of how it looked. Use `Reader.whole`.
- `Exit.Usage` has a `UsageError`. `Exit.InvalidOption` is gone, and `Exit.Help` has the help.
- `-h --help` shows the help. It was wrong usage.

| Suite | Windows 11 ARM64, with Native as an x64 program | Linux ARM64 under WSL |
| --- | --- | --- |
| `config`, on each of the three targets | 59 passed | 59 passed |
| `configTck`, on each of the three targets | 26 passed | 26 passed |
| `hostingJVM` | 60 passed | 60 passed |
| `hostingJS` | 68 passed | 68 passed |
| `hostingNative` | 65 passed | 65 passed |
| `hostingTck`, on each of the three targets | 157 passed | 157 passed |
| `hostingLogging`, on each of the three targets | 75 passed | 75 passed |
| `logProgramsJVM` | 45 passed | 50 passed |
| `logProgramsJS` and `logProgramsNative` | 3 passed | 3 passed |
| `nodeLogPrograms` | 41 passed | 45 passed |
| `nativeLogPrograms` | 46 passed | 51 passed |
| `lander` | 32 passed | 32 passed |
| `acceptance` | 57 passed | 64 passed |

In one run on Linux two property tests of `configJS` reached their time limit of almost four minutes. Two other builds
ran on the same machine, and a suite that needs 18 ms took 95 seconds. With less load all 59 tests passed in each of three runs.

Seeded faults: 48 faults were put one at a time into the new files of `moon-lander-hosting`, `Host.scala`,
`Override.scala`, `Preflight.scala` and `ConfiguredHost.scala`. One changes nothing that a caller can see. Five failed
no test at first: a lone `--`, an option after `--`, `-V`, a short name that is a punctuation mark, and the JSON record
of a wrong argument. Three tests were added and two were extended, and the other 47 now fail.

The review of the pull request found two more defects. A count was a plain `Int`, so the parser could hold one below
zero, and a wrong `--environment` after a subcommand showed the help of the root. A count is now `Occurrences`, and
`Parsed` has the help of the selected command. Six more faults were put into these lines. One failed no test at first,
a count that goes below zero after the largest number, and a test was added for it.

## Hosting, core and logging parity campaign

J1.13 is the first slice of a campaign to move seven J1 capabilities to `ported`, J1.14 is
the second, J1.15 is the third, J1.16 is the fourth, J1.17 is the fifth, J1.18 is the sixth,
J1.19 is the seventh, J1.20 is the eighth, J1.21 is the ninth, J1.22 is the tenth, J1.23
is the eleventh, J1.24 is the twelfth, J1.25 is the thirteenth, J1.26 is the fourteenth, J1.27 is the fifteenth, J1.28 is the sixteenth, J1.29 is the seventeenth, J1.30 is the eighteenth and J1.31 is the nineteenth. The table records a reading of the pinned specifications against `main` at `9057624`. The
counts are scenarios. They come from reading tests, not from a run, and some count a test
that runs on one target or asserts part of a scenario. Treat them as a plan and check each
one in its own slice.

| Capability | Pinned scenarios | Asserted by a test today | Main work left |
| --- | --- | --- | --- |
| `time-limits` | 25 | 25 after J1.13 | None. `ported` since J1.13. |
| `object-json-properties` | 10 | 10 after J1.16. Since J1.19 the scenario about file rolls runs on the JVM, on Node.js and on Scala Native. | None. `ported` since J1.19. |
| `logging-configuration` | 9 | 9 after J1.15 | None. `ported` since J1.15. |
| `logging` | 51 | 50 after J1.14. One has no Scala equivalent. | None. `ported` since J1.14. |
| `logging-sinks` | 59 | 25 at that reading. J1.17 adds the 37 tests of the pure rolling package, which these scenarios do not count. J1.18 adds the 17 tests of the file writer, and its section has a table of the 13 pinned scenarios about written files with the test for each. J1.19 adds a file system adapter for Node.js and for Scala Native, and runs the scenarios about written files (R353) on each target. J1.22 adds Windows to the Scala Native adapter. J1.23 adds the console on each target and the pinned text formats, with a table of its scenarios. J1.24 adds the typed report of a session. J1.25 runs the acceptance programs with no host as processes on each target. J1.26 adds a host with a log session on each target and 14 of its 20 acceptance tests. J1.27 adds the other 6, with real signals and configuration files. J1.28 adds the local scenario and the test for each name that was missing, so 58 of 59 have one and one has no Scala equivalent. J1.29 splits the log into three modules, as upstream. | None. `ported` since J1.29. The shared-kit overload cases stay apart (rule 5). |
| `enclosing-host-controls` | 27 | 27 after J1.20 | None. `ported` since J1.21, which adds the console events of Windows on Scala Native. |
| `host-lifecycle` | 121 | 81 after J1.31. Eight have no Scala equivalent. | The inputs of a host and the discovery of files (23), and one entry point for each target (9). |

Decisions the owner must make before the slice that needs them:

- **Nested log categories.** `memory.category("a").category("a.b")` gave `a` in Scala and
  gives `a.b` upstream. J1.14 adopts the upstream rule. The old Scala rule was deliberate,
  so the owner confirms the change or asks for the old rule back, which keeps `logging` at
  `partial`.
- **Error value on an event.** J1.14 changes `LogEvent.error` from `Option[String]` to
  `Option[LogError]`. A caller that reads the text now reads `error.map(_.text)`.
- **Scala additions.** J1.14 adds the reading of rule 4 that a rule for inputs outside the
  pinned scenarios and test rows is a listed Scala addition and not a difference.
- **Values in logging failures.** J1.15 keeps the configured value out of each binding
  failure. Upstream writes the escaped value into some messages. The owner confirms the
  rule or asks for the upstream messages.
- **Filter switch in settings.** Upstream settings can hold a live `FilterSwitch`. Scala
  settings hold rules, and the session owns the switch. `logging-sinks` owns the session, so
  the owner decides there whether settings should hold a switch.
- **Diagnostic code of a logging failure.** J1.15 changes it from `config.control` to
  `config.decode` or `config.validation`.
- **Named properties with a JVM-only file destination.** J1.16 asserts each pinned scenario
  of `object-json-properties`. The scenario "Object records across file rolls" runs on the
  JVM, where the rolling file destination is. Upstream asks for the file tests on each target
  with a file system. The owner accepts the JVM-only destination for `ported`, or the status
  waits for `logging-sinks`. The recommendation is to wait. J1.19 ends the wait: the scenario
  runs on Node.js and Scala Native too, and `object-json-properties` is `ported`.
  The configured-file leaf now loads the pinned TOML and binds it on every target.
  `ObjectJsonFilesTest` keeps the JVM host path; the reusable contract proves the other targets.
- **Scala Native on Windows (decided).** On 2026-12-31 the owner chose to close the gap of Scala
  Native on Windows and not to accept it. J1.21 does this for the signals and J1.22
  for the log files. No known gap of Scala Native on Windows is left.
- **Where the file system adapters live (decided).** J1.19 put the Node.js and the Scala Native
  adapter in the platform source directories of `moon-lander-logging`, and the JVM adapter stayed
  in `moon-lander`. Since J1.29 the three are in `moon-lander-logging-sinks`.
- **No `kyo-system` dependency.** J1.19 writes the two adapters by hand. The file API of
  `kyo-system` 1.0.0-RC7 has no open that follows no link, no byte count for a failed write,
  and neither pinned ownership rule on Scala.js. The owner confirms, or asks for adapters on
  `kyo-system` with the checks that it cannot do listed as differences.
- **A marker that a crash left on Node.js.** The Node.js adapter follows the pinned adapter:
  the marker file is the ownership, and a marker that a crash left stops the next writer
  until a person deletes it. The JVM and Scala Native adapters use a lock that ends with the
  process. The owner confirms the pinned rule for Node.js.
- **Synchronous file calls on Node.js.** The adapter calls the synchronous functions of `fs`,
  where the pinned adapter awaits `fs/promises`. A write stops the event loop of Node.js until
  it returns. The owner confirms, or asks for the asynchronous functions.
- **The JVM writer and the rolling plan.** J1.17 lists eight cases where `RollingWriter`
  differed from the pinned plan. J1.18 takes the plan in seven of them, as recommended, and
  removes `RollingWriter`. In the eighth, a JSON Lines file whose last line has no line
  feed, the writer keeps the Scala rule and does not continue the file. The owner confirms
  that rule, or asks for the upstream rule, which appends after the broken line.
- **A log time outside 1970 to 9999.** The plan of J1.17 uses the nearest day. Since J1.18
  the JVM writer follows the plan and writes the file of the nearest day. It failed the
  write before. Upstream cannot hold such a time. The owner confirms the rule.
- **Retention before the write.** Since J1.18 the writer deletes old files after an open
  that succeeded and before it writes the record, as upstream. `RollingWriter` deleted them
  only after the write to the new file was complete. A write that fails after its roll
  leaves the old files deleted. The owner confirms the upstream order.
- **Whole numbers as `Double`.** A Scala `Double` that holds 3 prints as `3.0`. Upstream
  prints `3`. Accept the mapping (counts are `Int` or `Long`), or print a whole `Double`
  with no fraction, which also needs a JSON writer for nested values.
- **First or last write (decided).** `ServicePlan.run` kept the first application exit code. Upstream keeps
  the last one. On 2027-01-01 the owner chose the upstream rule, and J1.30 does it. The outcome still has the
  first signal, which gives no code.
- **Text of a failure (decided).** Upstream shows the message of each error. On 2027-01-01 the owner chose
  that a command can fail with a text for people, and that an exception shows none. J1.30 does it.
- **Command line (decided).** Upstream requires subcommands, application options, `--version`,
  `--isolated`, `--project` and argument overrides. J1.27 has argument overrides with one text
  value for each option. On 2027-01-01 the owner chose to port the whole argument model. An option
  then declares the type of its value, so `--port 8080` is a number only for an option of numbers.
- **Console and file text.** J1.23 takes the upstream text, so the text of a JVM program changes.
  The owner confirms, or asks for the old Scala text back, which keeps `logging-sinks` at
  `partial`.
- **The modules of the log (decided).** Upstream has three: the log API with no dependency but the
  core, the sinks that need no configuration, and the reader of settings. Scala had one. On
  2027-01-01 the owner chose the split, and J1.29 does it.
- **Exit code after a failed deletion of an old log file.** J1.24 takes the upstream rule: the
  failure is a warning and the exit code does not change. It was 1. The owner confirms the rule.

Shared-kit cases for hosting and for sink overload cannot be added here. Moon-Lander owns
the kit, and its runner does not export the hosting or managed-delivery packages. Rule 5
above keeps that work apart from `ported`.

## J2.1 — Typed mediator evidence

The [greeting journey](website/docs/journeys/mediator.md) covers the first
part of J2. The comparison below is by inspection of the pinned MoonBit
specs, package and acceptance fixtures. J2.5 adds four paired cases alongside these local tests.

| Pinned fixture | Scala evidence |
| --- | --- |
| `tests/mediator-acceptance` send, context, publish and middleware | `mediator.feature`, `MediatorUnitTest` and `MediatorContract` R69–72 cover typed routing, order, transforms and aggregate recovery. `PublishLaws` checks immutable positions and redaction. |
| `tests/mediator-async-acceptance` overlap, failure order, interruption and deadlines | `MediatorContract` R73–75 uses promises, cancellation of send and both publish modes, and Kyo virtual time at 49 and 50 ms. |
| `tests/mediator-composition-acceptance/runtime_wbtest.mbt` and `pkgs/mediator/async/interop_test.mbt` | Suspended reply, success-only after, cleanup and explicit nested publish tests exercise composition on the Scala targets. |

At J2.1 both capabilities were partial. The Scala API uses immutable vectors and
a shared Kyo dispatch type. Immediate and suspended subscriptions have flat
positions by default. Explicitly registering an existing publish reproduces
grouping without a separate MoonBit wrapped-topic alternative. JVM, Scala.js
under Node and Scala Native do not qualify Wasm, WasmGC, embedded host
suspension or the MoonBit runtime drivers. J2.5 covers selected outcomes only. Performance remains unmeasured.

## J2.2 — Typed actor evidence

The [counter journey](website/docs/journeys/actors.md) ports anonymous state
actors from the pinned `actors` specification. Moon-Lander owns MoonBit specs and the suite owns shared cases. These Scala tests are local evidence, outside the
shared MoonSpec score.

| Pinned fixture under `tests/actors-acceptance` | Scala evidence |
| --- | --- |
| `counter.mbt` | R76 in `actors.feature` and `ActorContract` covers private state, suspension, independent consumers and typed reads. |
| `mailbox.mbt` | R77 checks exact capacity, backpressure, cancellation and queued work. `MailboxLaws` and `PolicyTest` check policy inputs. |
| `request.mbt` | R78 covers mixed reply types, out-of-order and duplicate replies, caller cancellation and one virtual deadline across admission and response. |
| `lifetime.mbt` | R79–80 cover close during drain, independent joins, cancellation, scope exit, cleanup and retained failure causes. |

Parity is partial. Scala uses typed message constructors and exhaustive handlers,
with a send-only reference and a separate owner handle. Join returns an explicit
outcome. A failed actor leaves siblings running. J2.11 adds bounded cleanup for receive programs and timer destinations.
J2.12 adds a standalone receive runner. Full base-actor qualification including supervision,
names, directories, general destinations and topics remains open. Coordination, runtime events, scheduling,
workers and eventing bridges have separate entries. J2.5 pairs a counter example. Wasm, GraalVM Native Image and performance remain unqualified.

## J2.3 — Refresh a workspace board

The [board journey](website/docs/journeys/actor-work.md) combines four
bindings from the pinned actor packages. Scala owns these local contracts.
J2.5 pairs four examples. No Wasm, WasmGC,
process transport or GraalVM Native Image qualification is claimed.

| Source capability and pinned examples | Local evidence and limits |
| --- | --- |
| `actor-coordination`, `tests/actors-acceptance/coordination.mbt` | R90–93 cover checked IDs, bounded fan-out, all four policies, shared monotonic deadlines, cancellation and ordered map-reduce. J2.9 proves cancellation at the owning scope boundary and adds the pure state machine. |
| `actor-runtime-events`, `tests/actors-acceptance/events.mbt` | R94–96 cover opt-in observation, lifecycle order, rejected and discarded work, subscriber loss and scope exit. J2.10 adds typed actor destinations, child ownership and optional Ion or JSON disclosure. |
| `actor-scheduling`, `pkgs/actors/runtime/timer_test.mbt` and `keyed_timer_test.mbt` | R97–99 cover fixed and capped doubling delays, counts, backpressure, cancellation and stale keyed ticks with virtual time. J2.11 adds ordered actor deadlines, receive programs and supervised timer destinations. |
| `actor-workers`, `tests/actors-acceptance/workers.mbt` | R100–103 cover fixed routes, bounded rejection, priority, cancellation, local session isolation, expiry and shutdown. J2.8 extends these with first-available dispatch and bounded producer waiting. |

Run `ActorPlatformContract` alongside `ActorContract` on each target. The new
`actor_work.feature` exercises the combined board on JVM. `WorkPolicyTest`
and `WorkLaws` check construction, Unicode, schedule and routing rules.

## J2.4 — Schedule a shipment from an order

The [shipment journey](website/docs/journeys/eventing.md) follows the pinned
`tests/eventing-acceptance` order example. Scala uses published eventing-core
0.7.0. `EventingContract` binds eventing-memory via public APIs on JVM, Scala.js
and Scala Native. JVM Cucumber exercises a failed notification and a hosted
reactor with separate order and shipment stores. These are local tests.
J2.5 pairs retry delays and fulfillment. Wasm, GraalVM Native Image and external stores remain open.
The table gives the state at J2.4. [J2.17](#j217--complete-eventing-bridges) closes its differences.

| Pinned package | Local evidence and remaining differences |
| --- | --- |
| `pkgs/eventing` | R104 covers clocks, checked retry decisions, classification, allowlisted context and observer isolation. One Scala module includes all four bridges. No separate dependency-free artifact or upstream text formatting guarantee. |
| `pkgs/eventing/mediator` | R105–106 cover preview, persisted outcomes, ordered and concurrent publication, failure coordinates, rejection middleware and causal dispatch. One Kyo pipeline serves immediate and suspended work. No separate synchronous topic API. |
| `pkgs/eventing/actors` | R107–108 cover warm state, optimistic retries, post-commit fan-out, terminal replies and timed catch-up. The actor reads the full stream at hydration. Use a codec with an upcaster for older records. No actor snapshot policy or standalone Receive interpreter. |
| `pkgs/eventing/hosting` | R109 covers scoped service plans, readiness, wake, backoff, failure modes and drain. Scala hooks now accept scoped work. Direct hook invocations require Scope and custom RunContext implementations must provide awaitStop and failWorker. Keep runner factories finite. No separate MoonBit driver or four-target claim. |

## J2.5 — Shared messaging qualification

[Compare the 11 examples](website/docs/journeys/messaging-parity.md) with
`mise run tck:compare`. The suite owns the Gherkin. Moon-Lander runs MoonSpec JS.
Scala runs Cucumber on JVM against the same bytes. The reviewed inventories
in `conformance/j1.txt` and `conformance/j2.txt` originally required 33 plus 11 distinct
observations. A refreshed export cannot silently replace either set.

R250 covers four dispatch cases. R251 adds five actor cases. R252 checks
retry delays and one correlated shipment across three bridges. R253 checks
inventory integrity. The guide maps these observations to the 11 capabilities
and lists gaps. All 11 were partial at J2.5. No paired difference surfaced
in these examples.

## J2.6 — Distinguish mediator exits

The [requirement map](website/docs/journeys/mediator-parity.md) accounts for
14 immediate and 18 async headings. R254 pins the portable kit separately
from the MoonBit runner and framework. R255 pairs nested middleware and immediate
recovery. R256 distinguishes subscriber and call deadlines from cancellation
using entry signals and Kyo virtual time. R257 retains the previous 44 IDs and
adds six, giving 33 J1 and 17 J2 examples. At J2.6 both mediator capabilities were
partial. J2.7 adds typed wrappers and scenario-level proof. Wasm drivers
and exact representation equivalence remain outside the evidence.

## J2.7 — Mediator composition and parity

[Add audit to a shipment](website/docs/journeys/mediator-composition.md) uses
the [Suite ML-2 contract](https://github.com/moonrockz/moon-lander-suite/blob/d55936432beeacdf5d67e75aaa917d6f35f085a6/kb/contracts.md).
The comparison below uses [MoonBit at the framework pin](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/mediator).
Both `mediator` and `mediator-async` are **ported**. The two owner decisions
below cover external interruption and concurrent subscriber start order under
rule 4. The ten shared mediator examples remain separate
evidence from MoonBit JS and Scala JVM. J2.7 does not change any fixture or lock.

### Targets and scenario index

On macOS, `testFull` ran 42 public contract checks per target on JVM, Scala.js
under Node and Scala Native, plus 9 mediator tests on JVM and Native and 10 on JS.
The extra JS test waits for a real Promise. The JVM Cucumber scenario
“Add audit without losing the original shipment failure” also checks both shapes.
No run here qualifies a Wasm host, GraalVM Native Image or performance.

Rows give the source scenario names and a searchable fragment of the Scala
test name. `DispatchContract`, `CompositionContract`, `SuspensionContract` and
`MediatorContract` live in [the public TCK](modules/mediator-tck/src/main/scala/moonrockz/lander/mediator/tck).
Compiler checks, adapter fixtures and laws live in [the unit suites](modules/mediator/src/test/scala/moonrockz/lander/mediator).
The first 14 requirements cover 23 scenarios. The next 18 cover 37.

| ID | Source scenarios | Scala proof or host boundary |
| --- | --- | --- |
| R500 | Build a sender from a handler · No sender without a handler | BindingTest “missing, ambiguous” and MediatorUnitTest “construction and request boundaries” |
| R501 | Send a ping · Two senders stay separate | DispatchContract “ping and stop” |
| R502 | Handler raises | DispatchContract “immediate services” and “echo calls once” |
| R503 | Publish to three handlers · Publish does not give a reply | DispatchContract “ordered delivery” checks Unit and all three calls |
| R504 | Log middleware around a send · Middleware ends the call · Middleware changes the reply | DispatchContract “ping and stop” and “successful, bypassed” |
| R505 | Two middleware on one sender | DispatchContract “ping and stop” checks A and B |
| R506 | Handler reads the services from the context | DispatchContract “service reads” and “immediate services” |
| R507 | The ping example on each target | DispatchContract “ping and stop” and the nonzero counts above |
| R508 | No registry in the public API | BindingTest “missing, ambiguous” rejects text dispatch. Mediator.Direct stores the bound function |
| R509 | Second of three handlers raises · Two handlers raise · No handler raises | DispatchContract “ordered delivery” checks each row and original causes |
| R510 | Event and handler error hold a secret | DispatchContract “middleware cannot clear” checks exact redacted text |
| R511 | Middleware catches the combined error | DispatchContract “topic layers” |
| R512 | Construct a rejection or a timeout · Derive a publish error | BindingTest “only supported factories” and “snapshots keep counts”, DispatchContract “login distinguishes”, AdapterLaws |
| R513 | A caller changes arrays · An index is outside the report | BindingTest “snapshots keep counts”, DispatchContract “middleware cannot clear” and PublishLaws |
| R514 | Send a ping through an async sender · A request of the wrong type | SuspensionContract “suspended ping” and “suspended application errors”, BindingTest “missing, ambiguous” |
| R515 | Async handler raises | SuspensionContract “suspended application errors” |
| R516 | Second of three async handlers raises · No async handler raises | DispatchContract “sequential delivery completes” |
| R517 | Handlers overlap · Failures in add order | SuspensionContract “overlapping subscribers” and “third failure arrives first” |
| R518 | Return after the last handler | DispatchContract “sequential delivery completes”, SuspensionContract “overlapping subscribers” and MediatorContract “wait for the last success” |
| R519 | Cancel a send · Cancel a sequential publish · Cancel a concurrent publish | MediatorContract “interrupted send”, “cancellation takes precedence”, “cancellation stops both” and SuspensionContract “sequential cancellation” |
| R520 | One handler times out | SuspensionContract “own deadline” and MediatorContract “real subscriber deadline” |
| R521 | The handler is too slow · The handler ends in time | SuspensionContract “a 1000 ms wait” and “suspended ping” |
| R522 | Two middleware on one async sender · Middleware ends the call | SuspensionContract “suspended ping” and DispatchContract “successful, bypassed” |
| R523 | Finally after a cancellation | SuspensionContract “cancellation bypasses” |
| R524 | Handler reads services from the context | SuspensionContract “suspended ping” and DispatchContract “service reads” |
| R525 | Wrap a core sender | CompositionContract “outer middleware” and DispatchContract “immediate services” |
| R526 | The acceptance suite on each target · A four-target package imports public async composition · A four-target package uses each public operation | All four public contracts compile and run as a separate consumer on all three Scala targets. Four-target MoonBit package planning has no Scala equivalent |
| R527 | Middleware on a wrapped core topic · Add after wrapping | CompositionContract “a wrapped topic”, “audit overlaps”, “unextended success” and “an inner error” |
| R528 | Embedded send completes · Embedded send fails or suspends | MoonBit-only embedded driver. MediatorContract “context and middleware” checks pending versus complete on Kyo |
| R529 | JavaScript Promise completes later · Runtime failure, cancellation and timeout | PromiseDispatchTest “JavaScript Promise completes later” on JS, SuspensionContract “suspended application errors”, “cancellation bypasses” and “a 1000 ms wait” on all three |
| R530 | Sequential publish on wasm-gc · Concurrent publish on wasm-gc · Topic middleware and a wrapped core topic on wasm-gc · Timeout middleware on wasm-gc · A handler waits on wasm-gc | MoonBit-only event-loop-free WasmGC. DispatchContract “ordered delivery”, CompositionContract “a wrapped topic” and MediatorContract “fast reply” prove only the portable outcomes |
| R531 | Handlers overlap on wasm-gc · Failures in add order on wasm-gc · The handler is too slow on wasm-gc · A handler waits with no driver | MoonBit-only runtime driver and missing-driver suspension. SuspensionContract “overlapping subscribers”, “third failure arrives first” and “a 1000 ms wait” assert the timed outcomes under Kyo |

### Pinned tests and representation choices

The rows below group the package tests by file. Counts are source test declarations.
A white-box check of the length of each handler list becomes a public check of
the deliveries from each successive immutable topic.

| Under `pkgs/mediator/` | Tests | Evidence |
| --- | ---: | --- |
| `mediator_test.mbt`, `mediator_wbtest.mbt` | 2 + 1 | R501–502 Ping, Echo, Stop(3), exact replies, isolated counters and unchanged errors |
| `context_test.mbt` | 3 | R506 changed service values, caller identity and both topic observations |
| `middleware_test.mbt` | 10 | R504–505 original and decorated values, helpers, success-only after, cleanup, bypass, uppercasing, suffix, order, recovery and rethrow |
| `error_test.mbt` | 12 | R510–513 login, redaction, exact singular and plural text, empty and successful input, first/last and only failure, copies, rethrow and both timer extrema |
| `topic_test.mbt`, `topic_wbtest.mbt` | 7 + 1 | R503, R509, R511 ordered success, single and multiple failures, catch, nesting, bypass and 1/2/3 deliveries |
| `async/mediator_test.mbt`, `async/context_test.mbt` | 2 + 2 | R514–515 and R524 Echo, service update after suspension and reversed completion |
| `async/middleware_test.mbt` | 9 | R522–523 decorated and original senders, hooks, bypass, transform, recovery and propagation |
| `async/topic_test.mbt`, `async/topic_wbtest.mbt` | 8 + 1 | R516–518 and R522 sequential traces, overlap, out-of-order errors, both recovery paths, ordered layers and immutable add |
| `async/interop_test.mbt` | 7 | R525 and R527 sender and topic success and failure, outer middleware, nested mixed delivery and original reuse |
| `async/cancel_test.mbt` | 13 | R519–521, R523, R529 interrupted send, catch, both publish modes, own and outer deadlines, early reply, finally and failing cleanup. See the cleanup distinction below. |

The four groups in `tests/mediator-acceptance` run eleven examples covered by
R500–511. The 19 cases in `tests/mediator-async-acceptance` correspond to
R514–525. In `tests/mediator-composition-acceptance`, the four runtime cases map
to R529. The three embedded, ten embedded-operation and three driver tests
are host-specific (R528, R530 and R531). Kyo has no MoonBit embedded command,
event-loop-free suspension error, four-target package planner or WasmGC
driver. The scenario index identifies these exclusions individually.

- **Binding.** R532 adds a Scala contextual Handler and inline bind. The compiler
  chooses a single given, or rejects a missing or ambiguous one. Explicit
  function binding is unchanged. No runtime handler lookup or scanning.
- **Effects.** One Kyo Dispatch type represents both kinds of work. Middleware
  receives a continuation bound to the original context. New layers on a
  wrapped sender are outside the original. A wrapped topic delegates both
  modes to sequential publish until add. Only then is the original group one
  slot. Ordinary topics still append flat slots. Concurrent scheduling may vary.
  The assertions force overlap and completion order with signals or controlled
  time and check report order independently of scheduling.
- **Construction.** Scala callers match enum cases and keep the familiar
  factory syntax. Direct `new` is private. Timeout requires a validated
  TimeLimit. PublishFailed takes only a derived report. Optional errors use
  Kyo Maybe. Slots retain Result errors including defects, and immutable
  Vector supplies size, lift and copies. Raw enum construction is a source
  change for callers that used `new` instead of the factories.

### Owner decision under rule 4 — External interruption (2026-12-29)

The owner accepts Kyo's external fiber interruption semantics for `mediator-async`.
In the pinned [MoonBit cleanup test](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/mediator/async/cancel_test.mbt#L222-L244),
protected handler cleanup can replace cancellation with an error. In Scala,
interrupting the dispatch fiber leaves the caller with `Interrupted` even if
cleanup fails. This lets a caller stop work reliably during shutdown. Each
entered cleanup hook still runs once.

The exception applies only to external interruption. With cooperative
cancellation the caller signals the handler through its typed context and
keeps the dispatch fiber alive. A handler can then return a typed cleanup
error. `send` must preserve that error just as a direct call does.

[SuspensionContract](modules/mediator-tck/src/main/scala/moonrockz/lander/mediator/tck/SuspensionContract.scala)
checks both paths on JVM, Scala.js and Scala Native. R519/R523 “interrupting
the sending fiber” checks interruption and cleanup. R515/R519 “send preserves”
compares the cooperative result with direct invocation.

A finally hook of the source ends before its caller has the error. At first the port
did not keep that order. Kyo's short `Sync.ensure` does not see a typed failure, so a fiber
answered its caller first and ran the hook after that. `Middleware.ensuring` and
`Middleware.logging` now name the failure type. MediatorContract “a finally hook runs before”
and “logging writes the outcome before” ask the call itself, so they fail on every run without
the fix.

The original [Foundatio.Mediator generator](https://github.com/FoundatioFx/Foundatio.Mediator/blob/d5db4775332bf50ec066d8e46ea9f98ff4cd8982/src/Foundatio.Mediator/HandlerGenerator.cs#L1030-L1090)
passes a cooperative CancellationToken and rethrows handler exceptions. In a
local .NET 11 probe at that revision, cancellation alone cancelled InvokeAsync.
A handler that caught cancellation and threw a cleanup exception faulted both
the direct call and InvokeAsync with that exception. A throwing Finally middleware
also faulted InvokeAsync. Kyo's ensuring hook preserves the original outcome.
Use the context for cooperative cancellation when cleanup must return a typed
failure. The parity baseline remains the pinned MoonBit revision.

### Owner decision under rule 4 — Concurrent subscriber starts (2026-12-29)

The owner accepts variable subscriber start order **only for concurrent
delivery**. Kyo schedules these subscribers independently, so a later
subscriber can start first.
The pinned [topic tests](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/mediator/async/topic_test.mbt#L93-L120)
and [cancellation test](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/mediator/async/cancel_test.mbt#L89-L104)
observe subscribers starting in registration order, as do the MoonBit
acceptance cases [Handlers overlap](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/tests/mediator-async-acceptance/acceptance_wbtest.mbt#L178-L187)
and [Cancel a concurrent publish](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/tests/mediator-async-acceptance/acceptance_wbtest.mbt#L251-L263).

Sequential `publish` must still run each subscriber to completion in
registration order (R516). Both modes must report failures in registration
order, retaining their original positions regardless of start or completion
order (Suite ML-2b). R517 and R518 check overlap, out-of-order completion
and waiting for all subscribers. R519 checks that cancellation stops both
active subscribers.

## J2.8 — First-available worker dispatch and bounded admission

[Run independent exports](website/docs/journeys/available-workers.md) covers a fixed
local subset of [actor-workers at the pin](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/actor-workers/spec.md).
The comparison is by inspection against the pinned MoonBit tests. The Scala
evidence is the public `ActorPlatformContract` on JVM, JS and Native and
`available_workers.feature` on JVM. The shared J2.5 fixture and locks are unchanged.

| Pinned case | Scala behavior and evidence |
| --- | --- |
| `tests/actors-acceptance/managed.mbt` — `managed_first_available` | R550 and R553 in `AvailableCases` hold jobs 1 and 2, detach caller 1 and observe 5, 3, 4 on the available worker. One local atomic claim avoids a fallible reservation transfer. Keyed routing remains a separate factory option. |
| `managed_admission`, `managed_resume` and `pkgs/actors/workers/admission{_wbtest,_test}.mbt` | R551–553 check FIFO producer promotion, cancellation, positive bounds, overload (Busy), admission expiry and shutdown. `QueueLimitsTest` and `QueueLimitsLaws` cover the constructor. |
| `managed_slow_start`, `managed_at_dispatch` and deadline phases | R552 checks reusable late startup, pending expiry and execution timeout with virtual time. AdmissionTimedOut, Expired and TimedOut correspond to admission, queued and execution expiry. R553 exercises failed startup and retirement. |

Implementers of `ActorPlatform` add `firstAvailable` and exhaustive WorkerError
matches must handle `AdmissionTimedOut`. Worker parity remains **partial**.
Elastic growth, remote supervision and kill/exit protocol, restart budgets,
idle retirement, metrics, coalescing, named pools, progress, retries and heartbeat
remain outside this slice.

## J2.9 — Actor coordination parity

[Collect a workspace board](website/docs/journeys/coordination.md) covers the
[pinned coordination package](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/actors/coordination)
and [acceptance rows](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/tests/actors-acceptance/coordination.mbt).
The following comparison uses the source fixtures by inspection. The public
`ActorPlatformContract` includes `CoordinationParityCases` under the source
scenario names. Every scenario has a Scala equivalent.

| Pinned scenario | Evidence through public APIs |
| --- | --- |
| Invalid configuration | R554 rejects empty plans, the repeated alpha and a quorum of three for two before invocation. |
| Concurrency bound respected | R554 `coordination_concurrency_and_order` runs b0–b5, peaks at two and returns 0 through 50 by tens. |
| FirstSuccessful short-circuits slow branches | R555 `coordination_first_successful_cancels_slow` returns fast-b with 200 and both slow siblings cleaned up. |
| Quorum settles and fails early when unreachable | R555 `coordination_quorum_unreachable_fails_early` observes failed-1 and failed-2 under quorum three, then both releases. The pure case also reaches three successes. |
| BestEffort returns partial results at deadline | R555 `coordination_best_effort_deadline` retains 10 and 30 and expires the two slow reads at 30 ms. A limit of two ensures both successes have reached the collector before the clock advances. |
| All fails fast on required branch failure | R555 one failure interrupts two live siblings and preserves the error. |
| Deadline expires before remaining branches start | R556 two of four start. `coordination_never_starts_expired_branches` also checks a 5 ms budget after 10 ms and a 15 ms budget with a 30 ms first read at limit one. |
| Caller cancels an active scatter-gather | R556 `coordination_external_cancel_cleans_up` checks both releases immediately after the owner exits. Each release awaits its peer's cancellation. |
| Deterministic reduction order | R557 gated partitions finish 4, 3, 2, 1. The reducer sees 1, 2, 3, 4. A partial reduction retains original indices. |
| Portable across all targets | R557 `coordination_map_reduce_with_managed_pool` runs four interactive requests on four first-available sessions with queue limits 8 and 4. Rows 2 and 3 unblock the low rows. The result is 100, 101, 102, 103. |

`GatherStateTest` checks the seven `coordination_test.mbt` rows. These include
the exact identifier strings and typed errors, positive and nonpositive counts,
rejected plans and all four action sequences. It also replays the package README
quorum with alpha, beta and gamma. `GatherStateLaws` varies fan-out and branch
count, checks each refill and replays duplicate and late events. R558 also
checks cancellation, expiry in either order and failure precedence.

### Target and API boundaries

On macOS, `testFull` passed 25 actor tests and 66 actor TCK checks per target on
JVM, Scala.js under Node and Scala Native. JVM Cucumber runs four more scenarios
in `coordination.feature`. The MoonBit Wasm and WasmGC runners have no Scala
target here. No WebAssembly or GraalVM Native Image qualification is implied.
The existing MoonBit JS and Scala JVM `@case.j2.gather` is independent evidence.

- Scala uses `Vector`, `Option`, opaque checked identifiers and counts, and
  `Result[E, A]` or `Abort[CoordinationError]` for typed rejection. A callback
  receives a `Branch` and the shared `Clock.Deadline`. Omitting the limit uses
  `FanOutLimit.all`. The driver and `GatherState.create` use the same checks.
- Update matches from `ControlCharacter` to `ControlCharacter(c)` and handle
  `GatherStatus.Cancelled`. The pure cancel event exposes that report. As in
  the pinned task-group test, observe interrupted children after the owning
  scope exits. Kyo exposes external interruption through the fiber result and
  can deliver it before asynchronous cleanup finishes. Neither the result
  nor a raw fiber join is the owning scope's cleanup boundary.
- Scala additions cover isolated UTF-16 surrogates (R90, R554), thrown defects
  outside the typed error channel (R91, R555), and a simultaneous deadline
  beating a reply (R92). See `WorkPolicyTest`, `GatherStateTest` and
  `CoordinationCases`. They keep malformed JVM strings out of IDs, preserve
  causes and make the deadline inclusive across schedulers.

## J2.10 — Actor runtime events

[Trace missing orders](website/docs/journeys/runtime-events.md) compares
[the pinned runtime](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/actors/runtime)
and [acceptance examples](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/tests/actors-acceptance)
by inspection. The public `ActorPlatformContract` includes `RuntimeEventCases`,
`UndeliveredCases`, `EventPayloadCases` and the earlier `ObservationCases`.
The rows below map `events_test.mbt`, `undelivered_test.mbt` and
`pkgs/actors/payload_test.mbt` to the Scala tests.

| Pinned scenario | Public evidence |
| --- | --- |
| Scope without a channel | R560 completes a silent actor and rejects another message without invoking the JSON encoder. |
| One channel for two scopes | R560 observes both starts at distinct addresses. |
| Child actor events | R561 receives the child's start and completed end between the parent's events. R571 covers a live child at shutdown. |
| Separate top-level scope | R561 starts a silent nested worker alongside an observed child and checks the exact event sequence. |
| Lifecycle order | R562 sends 1 then 0 and waits for Ended, then reads status. R94 checks cleanup and interrupted ownership. |
| Failed actor | R562 preserves the same boom exception in status and Ended. |
| Failed initialization | R562 returns the init error without either event. |
| Full mailbox | R563 rejects 3 and 4 and reenqueue of 99 behind queued 2. |
| Closed mailbox | R563 checks trySend 2 and send 3 while closing and trySend 4 after join. A Kyo virtual clock separates an expired waiter from a live rejected ask. |
| Discarded on cancellation | R563 discards 2 then 3 before Cancelled. |
| Close returns pending messages | R563 returns 2 and 3 without a discard. |
| Discards before the end | R564 checks stop with 2 and 3 queued, failure with 2 queued and cancellation. |
| Send after the end | R564 checks late 1 and 2, and a separate closing rejection with JSON 7. |
| Slow subscriber | R565 blocks a capacity-one actor and observes zero then two drops while a probe receives both lifetimes. |
| No feedback events | R565 checks the exact trace through overflow and cancellation of the subscriber with a queued event. |
| Ended subscriber | R565 removes the subscriber on its own end and detaches an already ended destination on the next publication. |
| Subscription ends with its scope | R566 exits the inner scope, verifies a single delivery, unsubscribes twice and checks the borrowed actor survives hub close. |
| Subscribe after close | R566 and R96 reject actor and queue registration with EventError.Closed and fail reads after close. |
| No application publish | R566 negative compilation in PayloadPolicyTest. |
| Default omits payload | R567 rejects 5 without a body. A service closure stays private and a responder reports only request 21. |
| Ion payload | R567 retains 12.340 and 2026-10-31T12:34:56.789Z in a list and in the policy test's struct. |
| JSON bridge payload | R567 encodes Add(3) and Increment(3) with derived schemas. |
| Redacted payload | R567 maps reader and do-not-log to reader and [redacted] and checks invocation count. |
| Wrong payload policy | R567 rejects missing Ion or JSON evidence and service policy arguments at compile time. |
| No subscriber | R568 checks ten rejections per silent path, a successful delivery, one encode for two readers, and no encoding after close. |
| Independent payloads | R568 adds changed and 99 to a local copy while the other reader retains sample and items [1]. |
| Event acceptance matrix | R569 runs actor tests and the TCK on each supported Scala target. |

### Target and API boundaries

On macOS, `testFull` passed 33 actor tests and 86 actor TCK checks per
target on JVM, Scala.js under Node and Scala Native. The source Wasm and
WasmGC drivers have no Scala equivalent. No GraalVM Native Image claim follows.
JVM Cucumber in `actor_events.feature` exercises a counter with totals (1, 2, 1),
a supervised child and the logger bridge from `dead_letters.mbt`. It checks the
warning properties for Place("tea", 2) and the Ion symbol $10 after a flush reply.
The independent shared MoonBit JS and Scala JVM case `@case.j2.events` covers
only start and completed end.

- Kyo Scope owns a subscription, so callers supply no reusable scope handle.
  The channel exposes queue readers and quiet actor destinations. Map an event
  to a protocol case with `ref.eventTarget`. Application code has no publish
  method. Existing Undelivered extractors need a third field. Constructors
  default it to None.
- Use `startWith` for effectful initialization and scoped child creation.
  Failures use Kyo Abort and the actor handle reports the exact terminal
  outcome. The handler's scope owns child cleanup. The local R571 test checks
  that cleanup and child Ended precede parent Ended even on cancellation.
- Scala uses immutable Ion values for event data, with ordered Vector fields,
  BigDecimal and Kyo Instant. The API covers the event fixtures and does not
  implement an Ion wire codec. Shared immutable values prevent subscriber
  mutation. Kyo Schema supplies the protocol's JSON shape. Service actions
  transform state and ActorRequest pairs the request with its reply port.
- Scala addition R570 isolates non-fatal exceptions because Scala functions
  can throw. The faulty encoder discloses nothing and a faulty destination
  mapping detaches. Other deliveries still succeed. R572 preserves rejected
  symbol IDs as typed diagnostics, since a negative index has no Ion symbol.

### Owner decision under rule 4 — uncontrolled close and send timing

On 2026-12-29 the owner approved either order **only when a send races
completion after close**. The capability is ported with this one difference.
The [pinned immediate close rows](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/actors/runtime/undelivered_test.mbt#L259-L275)
for JSON 7, the reading, Add(3), the redacted credential, the service closure
and the annotated list expect Closed before Ended. The same source permits
either order for the yielding responder request 21.

Close stops admission immediately. A rejection reports Closed for that
attempt. Ended records the completion of cleanup, which can run on another
thread before the caller sends again. Delaying the end event until another
send would leave observers waiting on idle actors. R564 requires both events
exactly once for the ungated send of 7. With a handler held open, it requires
Started, Closed(7), Ended in order. After join, only Closed can follow Ended.
The decision preserves the order of all discards and the final status.

## J2.11 — Actor scheduling parity

[Poll and renew a session](website/docs/journeys/actor-scheduling.md) follows
[the pinned scheduling contract](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/actor-scheduling/spec.md).
The table names all 21 scenarios. The actor module exercises pure rules in
`ScheduleTest`, `ScheduleLaws` and `TimerStateLaws`. The public
`ActorPlatformContract` runs `ClockCases`, `ScheduleParityCases`, `KeyedCases`
and `SchedulingBoundaryCases` alongside the existing `SchedulingCases`.

| Pinned scenario | Scala assertion |
| --- | --- |
| Receive time limit on the test clock | R573 expires at 5 s and receives “in time” at 4,999 ms. |
| Ask deadline on the test clock | R573 advances a separate caller clock, verifies no reply at 9 s, then observes the typed 10 s deadline. |
| Ordered firing | R574 registers 3, 1, 2, 1, 1 and 6 s. Advancing five seconds gives the three one-second waits in registration order, then two and three. |
| No advance | R574 stays at zero for 200 yields with 1 ms and 1 s alarms. |
| Send after a delay | R575 observes one expiry at 29,999 + 1 ms, still one after 300 s. |
| Cancel before the send | R575 cancels twice at 29 s and immediately after a second start. Both timers stay stopped. |
| Cancel after the send | R575 keeps the admitted tick behind hold and reports AlreadyFired. |
| Scope exit | R575 stops the inner timer and rejects both kinds of late start. |
| Full mailbox | R576 forwards to a capacity-one mailbox, retains hold, queued and tick in order or cancels the parked tick. |
| Closed target | R576 keeps two ticks, ends both timers cleanly and reports one closed rejection on an observed repeat. |
| Exponential schedule | R577 checks 1, 2, 4, 5 and 5 s. |
| No count limit | R577 takes 1,000 one-second delays and the next one. |
| Schedule on all targets | R577 checks the portable integer boundaries on JVM, Scala.js and Scala Native. MoonBit Wasm and Wasm GC are outside this build. |
| Count limit | R578 admits exactly three one-second ticks in one ten-second advance. TimerBoundaryTest also checks the 2 + 8 s split. |
| Backpressure delays the next send | R578 waits two seconds for space at second ten, then checks 9,999 + 1 ms from admission. |
| Replace by key | R579 replaces Poll at 5 s by Poll at 2 s and retains the independent 3 s expiry. |
| Stale message after replacement | R579 replaces four queued ticks and sees a, new, new. |
| Stale message after cancel | R579 removes shutdown from four entries and sees a, b, poll. |
| Scheduled sends keep admitted messages | R579 cancels plain and keyed sends due together. Only plain survives. |
| Actor end stops timers | R579 stops both keys, advances 60 s without rejection and refuses a late start. |
| Typed keys | R579 compiles the correct key and rejects a key of the wrong type. |

Local macOS verification ran actors and actorsTck with testFull on JVM,
Scala.js (Node) and Scala Native. All 127 TCK tests passed on each target.
JVM Cucumber-Scala exercises the two session journeys. The shared
`@case.j2.schedule` still compares only the delay sequence. These results
make no GraalVM Native Image or Wasm claim.

### Pinned fixtures and API choices

The source comparison uses
[the runtime tests](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/actors/runtime)
and [schedule_test.mbt](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/actors/schedule_test.mbt)
by inspection.

- R573–574 cover `clock_test.mbt` and the waits in `clock_wbtest.mbt`.
  Cleanup is still closing at 59 s and times out at 60 s. A child inherits
  the 3 s deadline. Nested waits produce 2, 3 and 4 s. Forty actors yield
  five times each before the 1,001 ms wait. An early a consumes the first
  wait and b completes the second. Two concurrent two-second advances reach
  4 s. Registrations move from two to one to zero on interruption and expiry.
  Scope exit clears the last wait. The clock reads 0, 2,000 and 2,001 ms.
- R575–578 cover `timer_test.mbt`. A receive deadline falls between sends
  at 1 and 3 s. The callback reports “no tick” through `Abort[ActorError]`.
  A channel receives “number 7” twice through contramap at 1 ms on live time.
  Doubling up to 4 s gives attempts at 1, 3, 7, 11 and 15 s. Cancellation
  and scope exit leave a, a, b. A handler stops its own repeat after two ticks.
  For the 50 pairs of starts and immediate cancellations in `clock_wbtest.mbt`,
  `TimerScope.active` counts 50 live jobs. MoonBit counts 100 internal exit
  entries including cancelled ones. Scala releases registrations on completion.
  Both reach zero live waits and stop a final pair on exit.
- R577 checks fresh iterators, fixed versus doubling equality, tighter counts
  in both orders, doubling 100 against 199, 200 and 201, capping 101 at 100,
  and values on both sides of half the maximum signed 32-bit delay.
- R579 covers `keyed_timer_test.mbt` and the remaining white-box rows. Polls
  every 2 s span expiry at 5 s. Selection skips three removed ticks, frees
  bounded space, rejects a self-cancelled candidate and leaves the text
  queued on selector error. Close returns only the surviving tick. Drain
  reports one rejection. Only the live blocked key enters. The batch cases
  gate cancellation after 61 through 66 messages. Twenty singles and twenty
  two-tick keys keep 40 keys for 60 messages, drop to 58 messages on cancel,
  then release every key. Fifty replacements retain one alarm. A missing
  key is harmless.

Kyo programs use `ActorTestClock.run` with `Actors.receive` and scoped
fibers for controlled receives. The separate pure list runner belongs to
base actors. Scala has no unscoped actor constructor. Ordinary asks follow
the destination's clock. `ActorCleanup.Within` reports failure through the
actor's joined outcome. `TimerScope.run` supervises custom destinations and
has a typed closed-owner error. The existing convenience methods use Kyo
scope ownership. For a retained key table `tryStartRepeated` exposes closure,
including a schedule capped at one. Reference implementers forward
`sendTick` with its `TimerAdmission` so a parked producer releases advancement.

R580 adds isolated nested Kyo controls, nonnegative count snapshots, a cancellable registration wait, atomic
transfer to a waiting timed reader, interrupted reader reuse, and a cleanup
timeout that survives cancellation while preserving a primary program error.
These choices protect ownership when multiple fibers run at once.

### Owner decision under rule 4 — application completion on controlled time

On 2026-12-30 the owner accepted explicit barriers for application effects.
The [pinned clock](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/actors/runtime/clock.mbt)
infers settlement from 16 quiet scheduler rounds. That heuristic cannot
establish completion across parallel fibers. Scala automatically orders actor
alarms, waits for admission or a registered blocked sender and rearms after
admission. The 40-hop test waits for the final actor, and nested receive tests
await registration before moving on. Use `advanceAndAwait` when subsequent
deadlines depend on those effects. This decision does not relax deadline
order, tie order, backpressure, cleanup or cancellation.

## J2.12 — Composable receive programs and deterministic testing

[The receive journey](website/docs/journeys/receive-programs.md) covers six
requirements and 14 scenarios in the [pinned actors specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/actors/spec.md).
The public `ReceiveContract` runs the following cases against the Scala binding.
These cases are separate from the shared MoonSpec score.

Local `testFull` runs passed all 57 actor unit and law tests and 164 actor
TCK tests on each of JVM, Scala.js and Scala Native. The TCK count includes
37 receive cases. All 29 JVM acceptance tests passed, including the Cucumber
runner with four new scenarios in `receive_programs.feature`.

| Pinned scenario or runtime rows | Named Scala evidence |
| --- | --- |
| Receive actors and results | R581 Finite actor and observed completion, No receive outside a receive value, Async work between receives. The finite example uses 1, 2, 3, join 6 and rejected 4 from `counter.mbt`. |
| Receive combinators | R582 Two independent steps, State loop, Recover from a step error, Count and closure and Recovery has a boundary. `ReceiveLaws` checks identity, reuse and associativity. |
| Receive test runner | R583 Unit test of a protocol and Reuse a description concurrently in `ReceiveTimeCases`. The login gives ann:7 with x then y remaining. |
| Stack-safe receives | R584 Long loops and Deep composition in `ReceiveDepthCases` exercise all seven `stack_test.mbt` rows with 100,000 inputs, including live forward and backward accumulation and nested recovery. |
| FIFO receive and polling | R585 Receive order, Timeout preserves the mailbox and Poll after close check `mailbox.mbt` and `receive_test.mbt`, including both 10 ms timeout fixtures. |
| Selective receive | R586 Skip an earlier message, Match after waiting, Select timeout and Failed projection. The 20 ms acceptance fixture returns expired, skip, match. Count skipped mail before dequeue checks the 30 ms `select_test.mbt` fixture with one queued before A then B. |
| Nested limits and work | R587 Nested budget and equal budgets, Work between waits, `ReceiveBudgetLaws` and `ReceiveBoundaryTest` cover 10/12/5 ms, 60 ms work under a 30 ms limit, a fractional remainder and a delayed callback. |
| Script runner | R588 Login deadline, Batch before poll, Shared clock and Stop the script cover the seven `script_test.mbt` rows including a silent actor and an untouched 60-second timer. |
| Recovery and lifetime | R582 and R589 Interrupted work, Join waits for cleanup and Unhandled step error check recovery, cancellation, cleanup and cause identity. `ReceiveStateLaws` checks outcome precedence. |

### Scala binding and remaining differences

The [pinned receive API](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/actors/runtime/receive.mbt)
maps to `next`, `flatMap` with deferred `eval`, `andThen` and typed
`ReceiveEnd` results. The existing `ActorInbox` callback remains available
to the owning program. No actor context, handle or reference provides a
mailbox reader. Observed runtimes also implement `ReceiveRuntime`. Custom
`RuntimeEvents` providers must expose both factory interfaces.

A fixed run uses no clock or actor of its own. Scripts return outcomes
and leftovers. To drive asynchronous work on a shared clock, Scala uses
an explicit registration barrier under the J2.11 owner decision. R588
adds split advances and cleanup on exhaustion so the test can stop before
an ask expires. Scripted work runs in a scoped fiber so a virtual sleep
can resume at an advance boundary. R588 rejects relative durations at
script alarm registration. Starting at five seconds, a one-second ask under
a three-second barrier finishes at six seconds and leaves a timer due at
seven seconds pending. R587 resolves equal nested deadlines in favor of the outer
limit and checks the monotonic instant at admission so a delayed callback
cannot consume late mail. R589 publishes one outcome after cleanup.

The pinned `select_test.mbt` row for an unrecovered step error also fails
the owner scope. At the close of J2.12 Scala kept the failure local on direct
ambient starts and left `actors` partial; in J2.14 below the owner approved a
Rule 4 decision retaining that ambient isolation (`R80` / `R589`) while
providing full structured sibling supervision through `ScopeRuntime.scope`
(`R608` / `R609`).

## J2.13 — Named actors, immutable directories, and lifetime addressing

[The named-actors journey](website/docs/journeys/named-actors.md) covers 13
requirements (requirements 2–14) and all 30 pinned scenarios in the
[pinned actors specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/actors/spec.md),
plus all rows in `pkgs/actors/policy_test.mbt`, `pkgs/actors/runtime/directory_test.mbt`,
and `tests/actors-acceptance/directory.mbt`. Local `testFull` runs passed all
81 actor unit/law/boundary tests and 181 actor TCK tests on each of JVM,
Scala.js, and Scala Native, plus JVM Cucumber acceptance and `DirectoryGuideSyncTest`.
These cases are separate from the 50-case shared MoonSpec score.

| Pinned requirement / upstream fixtures | Named Scala evidence |
| --- | --- |
| Optional named discovery (`directory_test.mbt`, `directory.mbt`) | `DirectoryContract` R590 (`Discover a named actor`, `Wrong discovery protocol`, `Observed named actor lifecycle`), `ActorDirectoryConsumerBoundaryTest`, `named_actors_directories.feature`. |
| Actor name rules (`name.mbt`, `policy_test.mbt`, `directory.mbt`) | `ActorNameLaws` and `DirectoryContract` R591 (`Valid names and boundaries`, `Invalid names`, `Case-sensitive lookup`), including 128/129 ASCII and supplementary Unicode code-point boundaries and compile-negative diagnostic fabrication checks (`InvalidActorName`, `InvalidCodePoint`). |
| Directory isolation (`directory_test.mbt`, `directory.mbt`) | `DirectoryContract` R592 (`Same name in separate directories`), `named_actors_directories.feature`. |
| Actor lifetime addressing (`address.mbt`, `directory_test.mbt`) | `ActorNameLaws`, `DirectoryContract` R593 (`Anonymous actor identity`, `Distinct scopes`), `ActorDirectoryConsumerBoundaryTest` verifying genuinely private `ActorAddress` constructor. |
| Atomic name reservation (`scope.mbt`, `actor.mbt`, `directory_test.mbt`) | `ActorScopeStateLaws`, `ActorScopeBoundaryTest`, `DirectoryContract` R594 (`Concurrent duplicate starts`, `Initialization still running`, `Failed initialization`, `PendingStart.cancel`, `Escaped actor scope`), `named_actors_directories.feature`. |
| Name reuse and stale references (`directory_test.mbt`, `directory.mbt`) | `ActorScopeStateLaws`, `ActorScopeBoundaryTest`, `DirectoryContract` R595 (`Replacement with the same name`, `Closing actor still owns resources`), `named_actors_directories.feature`. |
| Exact address resolution (`directory_test.mbt`, `directory.mbt`) | `DirectoryContract` R596 (`Resolve an old address after reuse`, `Close after lookup`, `Escaped directory`). |
| Immutable directory values (`directory.mbt`, `directory_test.mbt`) | `DirectoryLaws`, `DirectoryContract` R597 (`Preserve an earlier directory`, `Anonymous member`). |
| Directory union laws (`directory_test.mbt` 16-subset matrix) | `DirectoryLaws`, `DirectoryContract` R598 (`Composition laws` + 16-subset matrix, `Same reference through both inputs`, `Different protocol union`), `ActorDirectoryConsumerBoundaryTest`. |
| Directory reference removal (`directory_test.mbt`, `directory.mbt`) | `DirectoryLaws`, `DirectoryContract` R599 (`Remove an old lifetime`, `Repeated and absent removal`, `Directory difference`). |
| Explicit directory name conflicts (`directory.mbt`, `directory_test.mbt`) | `DirectoryLaws`, `DirectoryContract` R600 (`Same name from separate scopes`, `Remove a conflict member`), `ActorDirectoryConsumerBoundaryTest` verifying genuinely private `NameConflict` constructor. |
| Directory operations preserve actor lifetimes (`directory_test.mbt`, `directory.mbt`) | `DirectoryContract` R601 (`Remove a live actor`, `Removal preserves the name reservation`, `Compose across owner scopes`). |
| MoonBit directory operator forms (`directory_test.mbt`) | `DirectoryContract` R602 (`Supported composition example`), `DirectoryGuideExamples` (cross-compiled on JVM, Scala.js, and Scala Native), `DirectoryGuideSyncTest` (verifying `website/docs/journeys/named-actors.md` matches the compiled fixture verbatim), `ActorDirectoryConsumerBoundaryTest` rejecting heterogeneous `dir + ref`. |

### Scala API mapping and behavioral notes

- **Explicit owner scopes (`ScopeRuntime` / `ActorScope`):** Because `Actors`
  is a stateless singleton over Kyo's ambient `Scope`, per-scope name ownership
  is provided by `ScopeRuntime.openScope` / `ScopeRuntime.scope` (mixed into
  `LocalRuntime`, `Actors`, and `RuntimeEvents.runtime`). Anonymous actors
  continue to start directly on `ActorRuntime` and `ReceiveRuntime` without
  scope or directory setup. Custom `RuntimeEvents` providers must expose
  `ActorRuntime & ReceiveRuntime & ScopeRuntime`.
- **Startup cancellation under Kyo RC7 (`PendingStart.cancel`):** In Kyo
  `1.0.0-RC7`, `Scope.run` executes async finalizers on a detached fiber when
  an enclosing fiber is interrupted, so `Fiber.interruptAwait` on `startWith`
  returns before detached async cleanup completes. `ActorScope.beginWith`
  returns `PendingStart[M]` with an explicit `cancel: Unit < Async` that
  cancels initialization, runs all registered `ActorSetup` LIFO cleanup,
  commits terminal state, releases the name reservation, and awaits completion
  before returning so immediate name reuse is deterministic on JVM, Scala.js,
  and Scala Native.
- **Idiomatic Scala 3 types:** `ActorName` and `CodePoint` are zero-allocation
  opaque types; `InvalidActorName`, `InvalidCodePoint`, `ActorAddress`, and
  `NameConflict[M]` have genuinely `private` constructors; `Lookup[M]` uses
  `case Missing[M]() extends Lookup[M]` to stay invariant in `M`; `Directory.size`
  returns `ActorCount`; `Directory.addresses` returns `Set[ActorAddress]`;
  `ActorSetup` adds cancellation-safe `acquireRelease` alongside `onStop`
  returning `RegistrationOutcome`.
- **Remaining `actors` gaps:** Automatic request responders, serialized service
  actors, typed message destinations, scoped pub/sub topics, and the existing
  actor-local sibling failure isolation difference kept `actors` marked
  `partial` in J2.13 and are completed in J2.14 below.

## J2.14 — Request responders, serialized services, destinations, topics, structured ownership, and full `actors` parity

[The actor services, destinations, and topics journey](website/docs/journeys/actor-services-topics.md)
completes the pinned [`actors` specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/actors/spec.md)
(`R603`–`R612`), adding automatic request responders (`RequestActor[Req, Res]`),
serialized heterogeneous services (`ServiceRef[S]`), zero-queue contravariant
destinations (`Destination[-M]`), lock-safe scoped pub/sub topics (`Topic[M]` /
`TopicSubscription`), structured sibling supervision (`ScopeRuntime.scope` /
`scopeWith`), two-phase mailbox termination (`Phase.ProcessingEnded` +
`ActorEnd.MailboxClosed`), and cumulative bounded cleanup (`CleanupFailed` /
`CleanupTimedOut`). Together with J2.2 (`R76`–`R80`), J2.12 (`R581`–`R589`),
and J2.13 (`R590`–`R602`), all **38 requirements** and **88/90** portable
pinned `actors` scenarios are verified across JVM, Scala.js, and Scala Native
(with the 2 MoonBit-only `wasm-gc` scenarios explicitly excluded below). Local
`testFull` runs verify **102 actor unit/law/boundary tests** (27 suites) and
**240 actor TCK tests** (7 suites) on each of JVM, Scala.js, and Scala Native,
plus **41 JVM acceptance tests** (including Cucumber-Scala journeys and
`DirectoryGuideSyncTest`). These local Scala proofs sit alongside the unchanged
50-case shared MoonSpec comparison (`@case.j2.counter`).

### Complete 38-requirement, 90-scenario pinned `actors` parity inventory

| Pinned requirement group (38 total) | Pinned scenarios (90 total) | Local requirements & executable Scala evidence (JVM, Scala.js, Scala Native) |
| --- | --- | --- |
| Typed actors & serialized private state (reqs 1, 15) | 4 (`Counter with default settings`, `Wrong message type`, `Concurrent producers`, `Independent actors`) | `R76`, `R611`: `ServiceAndTopicContract`, `ActorServicesConsumerBoundaryTest`, `ActorContract`, `actors.feature`, `actor_services_destinations_topics.feature`. |
| Optional naming, rules, isolation, lifetime addressing, reservation, reuse, resolution, immutable directories, union/removal/conflict laws, operators (reqs 2–14) | 30 (all 30 directory scenarios) | `R590`–`R602` (J2.13): verified across the 16 grouped cases of `DirectoryContract` (covering all 30 scenarios by requirement group), `ActorNameLaws`, `DirectoryLaws`, `ActorScopeStateLaws`, `ActorScopeBoundaryTest`, `ActorDirectoryConsumerBoundaryTest`, `DirectoryGuideExamples`, `DirectoryGuideSyncTest`, `named_actors_directories.feature`. |
| Composable receive programs, combinators, deterministic test runner, stack safety, FIFO/polling, selective receive (reqs 16–21) | 14 (all 14 receive scenarios) | `R581`–`R589` (J2.12): `ReceiveContract` (37 cases including 100,000-step depth cases), `ReceiveLaws`, `ReceiveStateLaws`, `ReceiveBudgetLaws`, `ReceiveBoundaryTest`, `receive_programs.feature`. |
| Mailbox bounds, admission outcomes/cancellation, self messaging, batch fairness (reqs 22–24) | 8 (`Full mailbox`, `Non-matches still occupy capacity`, `Unbounded opt-in`, `Cancel a blocked producer`, `Cancel after admission`, `Non-waiting send on full and closed`, `Reenqueue keeps FIFO order`, `Full self mailbox`) + busy-actor & chained-receive fairness (`admission_test.mbt:267,311`) | `R77`, `R611`: `ServiceAndTopicContract`, `ActorContract`, `MailboxLaws`, `actor_services_destinations_topics.feature`, covering `actor_test.mbt` and `admission_test.mbt` fixtures. |
| Typed one-shot request/reply, deadlines, caller cancellation, indefinite wait (reqs 25–26) | 7 (`Concurrent requests`, `Duplicate or late reply`, `Different replies in one protocol`, `Admission consumes the deadline`, `Actor fails before replying`, `Cancel a caller`, `Explicit indefinite wait`) | `R78`, `R611`: `ServiceAndTopicContract`, `ActorContract`, `ask_test.mbt` fixtures on `ActorTestClock`. |
| Automatic request responder (req 27) | 2 (`No explicit reply plumbing`, `Expected rejection`) + handler failure propagation | `R603`: `ServiceAndTopicContract`, `ActorServicesConsumerBoundaryTest`, `ServiceAndTopicGuideExamples`, `actor_services_destinations_topics.feature`, `service_test.mbt`. |
| Serialized service invocation & service lifecycle (reqs 28, 31) | 4 (`Heterogeneous return types`, `Ask error permits later calls`, `Tell failure reaches owner`, `Close a service with queued calls`) + drain/cancel & bounded timeout | `R604`–`R605`: `ServiceAndTopicContract`, `ActorServicesConsumerBoundaryTest`, `ServiceAndTopicGuideExamples`, `actor_services_destinations_topics.feature`, `service_test.mbt`. |
| Typed message destinations (req 29) | 2 (`Map an event to a protocol`, `Ask a custom destination`) + reply/channel/forwarding `ActorRef` adaptation | `R606`: `ServiceAndTopicContract`, `ActorScopeBoundaryTest` (`J214-6`, `J214-C8`), `ActorServicesConsumerBoundaryTest`, `ServiceAndTopicGuideExamples`, `actor_services_destinations_topics.feature`, `ask_test.mbt`. |
| Close & pending messages, drain & cancel, observe termination (reqs 30, 32, 35) | 5 (`Close with work in flight`, `Repeated close`, `Drain processes admitted work`, `Cancel during a wait`, `Independent joiners`) | `R79`, `R612`: `ServiceAndTopicContract`, `ActorContract`, `ActorScopeBoundaryTest` (`J214-C15`), `actor_services_destinations_topics.feature`, `close_test.mbt`. |
| Structured actor ownership, initialization & cleanup bounds, pre-cleanup ask wakeup, `MailboxClosed` (reqs 33–34) | 7 (`Idle actor on normal scope exit`, `Parent completes normally`, `Failure cancels siblings`, `Recovered receive`, `Escaped scope handle`, `Initialization failure`, `Cleanup exceeds its budget`) + nested failure boundary, cleanup failure wrapping, and `MailboxClosed` | `R608`–`R610`: `ServiceAndTopicContract`, `ActorScopeStateLaws`, `ActorScopeBoundaryTest` (`J214-2`–`J214-4`, `J214-C1`–`J214-C6`, `J214-C9`–`J214-C10`, `J214-C14`, `J214-C17`, covering `close_test.mbt:184,389,481,537,748`, `lifetime_test.mbt:142`), `actor_services_destinations_topics.feature`. |
| Scoped publish and subscribe (req 36) | 3 (`Fan-out to actors`, `Scope removes subscriptions`, `Subscriber backpressure and partial delivery`) + snapshot stability, closed pruning, custom errors, topic close | `R607`: `ServiceAndTopicContract`, `TopicStateLaws`, `ActorScopeBoundaryTest` (`J214-5`, `J214-C7`, including 100-cycle `lifetime_wbtest.mbt:62`), `ActorServicesConsumerBoundaryTest`, `ServiceAndTopicGuideExamples`, `actor_services_destinations_topics.feature`, `topic_test.mbt`. |
| Checked actor policy values & supported runtime targets (reqs 37–38) | 4: 1 (`Capacity and count boundaries`) + 1 (`Runtime acceptance matrix`) + **2 excluded** (`Actor runtime on wasm-gc`, `Unsupported runtime target`) | `R612`: `ServiceAndTopicContract`, `PolicyTest`, `MailboxLaws`, `actor_services_destinations_topics.feature`, and cross-target `testFull` on JVM, Scala.js, and Scala Native. |

### Owner Rule 4 parity decisions and target exclusions

Under Rule 4 of the porting policy, the repository owner approved the following
explicit Scala decisions for marking `actors` as `ported`:

1. **Ambient vs. structured failure isolation (`R80`/`R589` vs. `R608`/`R609`):**
   Direct ambient starts on `ActorRuntime` / `ReceiveRuntime` (`Actors.start`,
   `Actors.startReceive`) retain actor-local failure isolation and
   primary-over-cleanup precedence for source and behavioral compatibility with
   J2.2 and J2.12. Structured `ScopeRuntime.scope` / `scopeWith` enforces the
   full pinned supervision semantics: immediate sibling cancellation at
   processing end, scope-body interruption, owner-scope failure propagation,
   exact cumulative bounded cleanup, and `CleanupFailed` / `CleanupTimedOut`
   wrapping with primary cause.
2. **Error/end payloads omit redundant `ActorAddress`:** `ActorError` (`Closed`,
   `DestinationClosed`, `TimedOut(limit)`, `Failed(cause)`) and `ActorEnd`
   (`Completed`, `MailboxClosed`, `Cancelled`, `Failed(cause)`) omit redundant
   `ActorAddress` fields because callers already hold `ref.address` or
   `actor.address` and all runtime events carry `ActorAddress`.
3. **Target exclusions (2/90 scenarios):** `Actor runtime on wasm-gc` and
   `Unsupported runtime target` are MoonBit-specific `wasm-gc` host scenarios
   with no Scala counterpart. Scala's `Runtime acceptance matrix` verifies all
   unit, law, boundary, TCK, and guide examples across JVM, Scala.js, and Scala
   Native.
4. **Kyo `1.0.0-RC7` structured scope integration:** `ScopeRuntime.scope[E, A]`
   takes `body: ActorScope => A < (Async & Scope & Abort[E])` (and `scopeWith`
   accepts isolatable effects such as `Env[R]`), registers an idempotent
   `Scope.acquireRelease` close backstop inside `Scope.run`, awaits both
   `context.scope` and ambient `context.runtime` children strictly before actor
   cleanup runs, executes `acquireRelease` releases uninterruptibly in LIFO
   order while checking exact cumulative nanosecond deadlines via a private
   `CleanupBudgetExpired` sentinel, and uses deregistrable `SharedSignal`
   waiters so cancelled `join` or `PendingStart.await` callers never poison
   shared completion or retain callbacks. `CleanupTimedOut` retains its
   one-argument `new CleanupTimedOut(limit)` / `CleanupTimedOut(limit)`
   constructors, `copy`, and `unapply(e): Some[TimeLimit]` extractor alongside
   `val primary: Option[Throwable]`.

## J2.15 — Supervised elastic worker pools, rendezvous placement, and named service directories

[The elastic workers journey](website/docs/journeys/elastic-workers.md) delivers
slice 1 of 2 for the pinned [`actor-workers` specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/actor-workers/spec.md)
(`R613`–`R619`), adding checked elastic and supervision domain types, pure
`WorkerSupervisor` and `ManagedPoolState` state machines, scoped
`ManagedPool[Q, A]` via the additive `ManagedWorkerPlatform` capability trait
(mixed into `Actors`, leaving `ActorPlatform` source-compatible), portable
unsigned 64-bit SplitMix64 rendezvous placement (`Membership`, `Rendezvous`),
safe membership handoffs with key fencing, single-use `FirstAvailable` credits
and independent growth, full managed bounded admission and single-authority
`Clock.Deadline` timing, and isolated `ServiceDirectory[Q, A]` routing. Local
`testFull` runs verify **138 actor unit/law/boundary tests** (34 suites) and
**268 actor TCK tests** (10 suites) on each of JVM, Scala.js, and Scala Native,
plus **55 JVM acceptance tests** (including 205 Cucumber-Scala scenarios and
`ElasticWorkerGuideSyncTest`), 36 Playwright browser tests, and a clean
Docusaurus/Scaladoc build (5,412 tests across 90 projects). These local Scala
proofs sit alongside the unchanged 50-case shared MoonSpec comparison
(`@case.j2.workers`).

| Pinned `actor-workers` requirement (J2.15 slice) | Local requirements & executable Scala evidence (JVM, Scala.js, Scala Native + JVM BDD) |
| --- | --- |
| Supervised worker lifetimes & restart windows (buffered final reply, sliding restart window, unexpected idle exit, temporary startup failure, handshake timeout, `stopGrace` kill fallback) | `R613`: `WorkerSupervisorLaws`, `ManagedPoolBoundaryTest` (`J215-2`, `J215-3`), `ElasticWorkerContract`, `elastic_workers_and_service_pools.feature`. |
| Elastic pool supervision (bounds validation, sustained contention growth, cold-slot contention for both Atlas/Luna orders, no useful growth, failed growth rollback, idle retirement above minimum preserving `idleSince` across `Cold`) | `R614`: `RendezvousAndPolicyLaws`, `ManagedPoolStateLaws`, `RendezvousAndPolicyContract`, `ElasticWorkerContract` (`J215-7`, `J215-8`), `elastic_workers_and_service_pools.feature`. |
| Rendezvous placement & portable unsigned 64-bit selection (1,008-key addition/removal law, pinned MoonBit FNV-1a vectors, lowest-ID tie-breaking, checked `SlotId` / `Membership`) | `R615`: `RendezvousAndPolicyLaws`, `RendezvousAndPolicyContract`, `elastic_workers_and_service_pools.feature`. |
| Safe membership changes & key fencing (in-flight key fencing, priority ordering, cancellation, stale submission re-lookup, shutdown during resize settling all callers once) | `R616`: `ManagedPoolStateLaws`, `ManagedPoolBoundaryTest` (`J215-4`, `J215-5`), `ElasticWorkerContract`, `elastic_workers_and_service_pools.feature`. |
| Managed first-available credits & independent growth (single-use ready credits, duplicate/consumed command refusal/ignore, independent growth under sustained demand, cancelled running caller detaching without credit) | `R617`: `ManagedPoolStateLaws`, `ManagedPoolBoundaryTest` (`J215-5`), `ElasticWorkerContract`, `elastic_workers_and_service_pools.feature`. |
| Full managed admission, deadlines & queue limits (work limit, bounded producers + FIFO promotion, admission cutoff precedence, single-authority `Clock.Deadline`, expiry during startup/dispatch/handoff/execution, simultaneous reply vs deadline) | `R618`: `ManagedPoolBoundaryTest` (`J215-6`), `ElasticWorkerContract` (`J215-15`), `elastic_workers_and_service_pools.feature`. |
| Isolated named service directories (`ServiceName`, `ServiceDirectory.of`, duplicate service & aliased pool rejection, unknown service rejection, overload isolation, clean shutdown) | `R619`: `RendezvousAndPolicyLaws`, `ServiceDirectoryContract` (`J215-9`), `ElasticWorkerGuideExamples`, `ElasticWorkerGuideSyncTest`, `elastic_workers_and_service_pools.feature`. |

### Owner Rule 4 intentional strengthenings and remaining scope

Under Rule 4 of the porting policy, the repository owner approved three explicit
Scala design choices in J2.15:

1. **Additive `ManagedWorkerPlatform` capability trait (`J215-12`):**
   `managedPool(...)` lives on `ManagedWorkerPlatform` (mixed into `Actors`)
   rather than modifying `ActorPlatform`, keeping existing external
   `ActorPlatform` implementations 100% source-compatible (verified in
   `ElasticWorkerContract`).
2. **Explicit `ServiceError.DuplicatePool` rejection (`J215-9`):**
   `ServiceDirectory.of` rejects distinct service names aliasing the same
   `ManagedPool` instance with `ServiceError.DuplicatePool(existing, duplicate)`
   (in addition to `ServiceError.DuplicateService`), strengthening service
   admission and queue isolation into a construction-time invariant.
3. **Typed `ManagedPoolError.TimedOut(TimeLimit)` & forward-compatible builders (`J215-10`):**
   Per-call timeout failures carry the configured `TimeLimit` value
   (`ManagedPoolError.TimedOut(limit)`), and `WorkerSpec` / `ManagedSession` use
   private constructors with `with*` / `ManagedSession.of` / `inMemory` builders
   so J2.16 additions preserve source compatibility.

`actor-workers` stayed `partial` in [openspec/port.yaml](openspec/port.yaml)
until Wave J2.16 delivered the remaining four extension requirements below.

## J2.16 — Coalescing waiting reads, progressive replies, idempotent retries, and session heartbeats

[The elastic workers journey](website/docs/journeys/elastic-workers.md#opt-in-coalescing-of-waiting-reads-and-idempotent-retries-j216)
delivers slice 2 of 2 (`R620`–`R623`) for the pinned
[`actor-workers` specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/actor-workers/spec.md),
bringing `actor-workers` to **100% parity (15/15 requirements, 43/43 pinned
scenario names preserved verbatim)** across JVM, Scala.js, and Scala Native and
promoting `actor-workers` from `partial` to `ported` in
[openspec/port.yaml](openspec/port.yaml).

| Pinned `actor-workers` scenario (all 43 verbatim titles) & pinned upstream test rows | Local requirement & executable Scala evidence (JVM, Scala.js, Scala Native + JVM BDD) |
| --- | --- |
| 1. `Independent calls` (`workers.mbt`) | `R100`, `R102`: `ActorContract` (`R100` / `R102` independent routing slots), `ActorPlatformContract`, `actors.feature`. |
| 2. `Backpressure` (`workers.mbt`) | `R100`, `R101`: `ActorContract` (`R101` bounded rejection), `ActorPlatformContract`, `actors.feature`. |
| 3. `A short read arrives during a long build` (`workers.mbt`) | `R101`: `ActorContract` (`R101` interactive priority ahead of batch), `ElasticWorkerContract`, `actors.feature`. |
| 4. `One session fails` (`workers.mbt`) | `R102`: `ActorContract` (`R102` isolated slot failure), `ElasticWorkerContract`, `actors.feature`. |
| 5. `An exit arrives before the final reply` (`workers.mbt`) | `R613`: `WorkerSupervisorTest`, `ElasticWorkerContract`, `elastic_workers_and_service_pools.feature`. |
| 6. `A worker times out` (`workers.mbt`) | `R102`, `R613`: `ActorContract`, `ElasticWorkerContract` (`R613` `TimedOut(limit)`), `actors.feature`. |
| 7. `Restart window` (`workers.mbt`) | `R613`: `WorkerSupervisorTest`, `ElasticWorkerContract`, `elastic_workers_and_service_pools.feature`. |
| 8. `Closed pool` (`workers.mbt`) | `R103`, `R616`: `ActorContract`, `ElasticWorkerContract`, `actors.feature`. |
| 9. `In-memory worker` (`workers.mbt`) | `R102`, `R613`: `ActorContract`, `ElasticWorkerContract` (`ManagedSession.inMemory`), `actors.feature`. |
| 10. `Invalid limits` | `R614`: `RendezvousAndPolicyTest`, `RendezvousAndPolicyContract`, `elastic_workers_and_service_pools.feature`. |
| 11. `Sustained independent demand` | `R614`: `ManagedPoolStateTest`, `ElasticWorkerContract`, `elastic_workers_and_service_pools.feature`. |
| 12. `No useful growth` | `R614`: `RendezvousAndPolicyTest`, `ElasticWorkerContract`. |
| 13. `Failed growth` | `R614`: `ElasticWorkerContract` (`R614` candidate rollback preserves membership and restart budget). |
| 14. `Idle capacity` | `R614`: `ManagedPoolStateTest` (`J215-8`), `ElasticWorkerContract` (retiring above minimum preserves `idleSince`). |
| 15. `Addition and removal` | `R615`: `RendezvousAndPolicyLaws`, `RendezvousAndPolicyContract`, `elastic_workers_and_service_pools.feature`. |
| 16. `Portable selection` | `R615`: `RendezvousAndPolicyLaws`, `RendezvousAndPolicyContract` (pinned MoonBit UTF-8 FNV-1a vectors & unsigned SplitMix64). |
| 17. `Work in flight` | `R616`: `ElasticWorkerContract`, `elastic_workers_and_service_pools.feature` (key fencing). |
| 18. `Stale submission` | `R616`: `ManagedPoolBoundaryTest`, `ElasticWorkerContract` (re-lookup on revision change). |
| 19. `Stop during resize` | `R616`: `ManagedPoolStateTest` (`J215-4`), `ManagedPoolBoundaryTest`, `ElasticWorkerContract`, `elastic_workers_and_service_pools.feature`. |
| 20. `Cold start and variable job duration` | `R550`, `R617`: `ActorPlatformContract`, `ElasticWorkerContract`, `available_workers.feature`. |
| 21. `No credit during cancellation or retirement` | `R617`: `ManagedPoolStateTest` (`J215-C9`), `ElasticWorkerContract` (detached caller retains deadline). |
| 22. `Shared queue priority` | `R550`, `R617`: `ActorPlatformContract`, `ElasticWorkerContract`. |
| 23. `Duplicate and late offers` | `R617`: `ManagedPoolStateTest` (`J215-5`), `ManagedPoolBoundaryTest` (`deliverReservationForTest`). |
| 24. `Lost reservation` | `R617`: `ManagedPoolStateTest` (`J215-5`), `ManagedPoolBoundaryTest` (`beforeReserveAccept`). |
| 25. `Independent growth` | `R617`: `ElasticWorkerContract` (`FirstAvailable` elastic growth under sustained demand). |
| 26. `Work limit reached` | `R551`, `R618`: `ActorPlatformContract`, `ElasticWorkerContract`. |
| 27. `Bounded producers` | `R551`, `R618`: `ActorPlatformContract`, `ElasticWorkerContract` (FIFO producer promotion). |
| 28. `Shutdown at capacity` | `R553`, `R618`: `ActorPlatformContract`, `ElasticWorkerContract`. |
| 29. `Admission expires first` | `R552`, `R618`: `ActorPlatformContract`, `ElasticWorkerContract`, `elastic_workers_and_service_pools.feature`. |
| 30. `Deadline during transfer` | `R618`: `ManagedPoolBoundaryTest` (`J215-6`), `ElasticWorkerContract` (single-authority `Clock.Deadline` across transfer). |
| 31. `Deadline during execution` | `R552`, `R618`: `ActorPlatformContract`, `ElasticWorkerContract`, `ManagedPoolCoalescingAndHeartbeatBoundaryTest` (`J216-C5`). |
| 32. `Independent recipients` | `R620`: `RetryAndHeartbeatLaws`, `CoalescingAndRetryContract`, `ManagedPoolCoalescingAndHeartbeatBoundaryTest` (`J216-A3`–`A5`, `J216-C14`), `elastic_workers_and_service_pools.feature` (`@j216.coalesce`). |
| 33. `All callers leave` | `R620`: `RetryAndHeartbeatLaws`, `CoalescingAndRetryContract`, `ManagedPoolCoalescingAndHeartbeatBoundaryTest` (`J216-A3`–`A4`), `elastic_workers_and_service_pools.feature` (`@j216.coalesce`). |
| 34. `Different context` | `R620`: `CoalescingAndRetryContract` (`FirstAvailable` + `Keyed` auth/freshness + colliding `KeyHash` `sameKey` guard, `J216-A13`, `J216-C14`), `elastic_workers_and_service_pools.feature` (`@j216.coalesce`). |
| 35. `Independent service isolation` | `R619`: `ServiceDirectoryContract` (`J215-9`), `ElasticWorkerGuideExamples`, `ElasticWorkerGuideSyncTest`, `elastic_workers_and_service_pools.feature` (`@j215.directory`). |
| 36. `Unknown service rejected` | `R619`: `RendezvousAndPolicyLaws`, `ServiceDirectoryContract`, `elastic_workers_and_service_pools.feature` (`@j215.directory`). |
| 37. `Ordered partial progress before completion` | `R621`: `RetryAndHeartbeatLaws`, `ProgressiveAndHeartbeatContract`, `ElasticWorkerGuideExamples`, `elastic_workers_and_service_pools.feature` (`@j216.progress`). |
| 38. `Late partial update after timeout` | `R621`: `ProgressiveAndHeartbeatContract` (`J216-A7`), `ManagedPoolCoalescingAndHeartbeatBoundaryTest` (`J216-A6`, `J216-C4` natural exit before buffered reply), `elastic_workers_and_service_pools.feature` (`@j216.progress`). |
| 39. `Default policy never replays` | `R622`: `CoalescingAndRetryContract`, `elastic_workers_and_service_pools.feature` (`@j216.retry`). |
| 40. `Opt-in retry respects deadline and budget` (pinned rows: `delay_for(-1)` -> `RetryCount.of(-1)` rejected; `delay_for(0)` -> `RetryCount.of(0)` rejected; `delay_for(1)` -> `delayFor(RetryCount.first)` == step 1; `delay_for(5)` -> `delayFor(RetryCount.of(5))` clamped to final step — Rule 4 decision #1) | `R622`: `RetryAndHeartbeatTest`, `RetryAndHeartbeatLaws` (`J216-A15`), `CoalescingAndRetryContract` (`maxRetries + 1`, clamping, `ServiceDirectory.callWithRetry`, `J216-C17`), `ManagedPoolCoalescingAndHeartbeatBoundaryTest` (`J216-A8`, `J216-A10`, `J216-C11`, `J216-C14`), `elastic_workers_and_service_pools.feature` (`@j216.retry`). |
| 41. `Non-retryable failure stops immediately` (plus worker `Abort.panic` non-retryability) | `R622`: `CoalescingAndRetryContract` (`TransientNetworkError` vs identical-message `IllegalArgumentException`, `J216-C17`), `ManagedPoolCoalescingAndHeartbeatBoundaryTest` (`J216-A9`, `J216-C9` `Interrupted` & 2-slot `Transient`), `elastic_workers_and_service_pools.feature` (`@j216.retry`). |
| 42. `Default local sessions send no probes` | `R623`: `WorkerSupervisorTest`, `RetryAndHeartbeatTest`, `ProgressiveAndHeartbeatContract` (`J216-A16`), `elastic_workers_and_service_pools.feature` (`@j216.heartbeat`). |
| 43. `Missed remote heartbeats trigger supervised recovery` | `R623`: `WorkerSupervisorTest`, `RetryAndHeartbeatLaws` (`J216-A14`, `J216-C14`), `ProgressiveAndHeartbeatContract` (`J216-A12`, `J216-A14`, `J216-C15`), `ManagedPoolCoalescingAndHeartbeatBoundaryTest` (`J216-C1`–`C3`, `J216-C14`), `elastic_workers_and_service_pools.feature` (`@j216.heartbeat`). |

### Owner Rule 4 intentional strengthenings (J2.16)

Under Rule 4 of the porting policy, the repository owner approved four Scala
design decisions in J2.16:

1. **Checked `RetryCount` on `RetryBudget.delayFor(attempt: RetryCount)` (`J216-A15`):**
   Replaces raw `Int` attempt indices with checked positive 1-based
   `RetryCount` (`RetryCount.first`, saturating `.next`, `RetryCount.of`),
   matching `RestartBudget.backoffFor(RestartCount)`.
2. **Checked `MissedProbeLimit` & `ActorCount` heartbeat counters (`J216-A15`):**
   `HeartbeatSpec.of(interval: TimeLimit, maxMissed: MissedProbeLimit)` rejects
   raw integers at compile time, and `WorkerSupervisor.missedHeartbeats` exposes
   checked `ActorCount` (via `ActorCount.increment`) rather than raw `Int`.
3. **Additive source-compatible extension methods (`J216-A2`):**
   Existing abstract signatures of `ManagedWorkerPlatform.managedPool`,
   `ManagedPool.call`, and `ManagedSession.of` / `inMemory` stay unchanged so
   external implementations compile without modification; J2.16 adds
   `managedPoolWithCoalescing`, `progressivePool`, `callWithRetry`, and
   `ManagedSession.withProbe`.
4. **Kyo fiber interruption semantics during retry backoff and calls (`J216-A8`):**
   External Kyo fiber interruption cancels waiting work / detaches active work
   and propagates Kyo `Panic(Interrupted)` to the interrupted fiber while
   leaving zero leaked alarms on `ActorTestClock`; internal/explicit
   cancellation settles waiting recipients with `ManagedPoolError.Cancelled`.

## J2.17 — Complete eventing bridges

[The shipment journey](website/docs/journeys/eventing.md) now covers the four pinned eventing specifications of
[`moonrockz/moon-lander` at the framework pin](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs).
`eventing-bridges`, `eventing-mediator`, `eventing-actors` and `eventing-hosting` are **ported**: 53 of their 54
scenarios have a test with the pinned name on JVM, Scala.js and Scala Native, and one is excluded.

| Pinned scenario | Capability | Requirement and test |
| --- | --- | --- |
| 1. `Concurrency conflict classification` | `eventing-bridges` | `R656`: `StoreErrorTest` |
| 2. `Non-retryable store error classification` | `eventing-bridges` | `R656`: `StoreErrorTest` |
| 3. `Concurrency conflict log properties` | `eventing-bridges` | `R657`: `StoreErrorTest` |
| 4. `Codec error log properties` | `eventing-bridges` | `R657`: `StoreErrorTest` |
| 5. `Valid epoch-millisecond reading` | `eventing-bridges` | `R658`: `PolicyTest` |
| 6. `Negative clock reading` | `eventing-bridges` | `R658`: `PolicyTest` |
| 7. `Attempt count boundaries` | `eventing-bridges` | `R659`: `PolicyTest` |
| 8. `Invalid backoff bounds` | `eventing-bridges` | `R659`: `PolicyTest` |
| 9. `Non-positive backoff multiplier` | `eventing-bridges` | `R659`: `PolicyTest` |
| 10. `Exponential saturation and overflow safety` | `eventing-bridges` | `R659`: `PolicyTest` |
| 11. `Fixed backoff policy` | `eventing-bridges` | `R659`: `PolicyTest` |
| 12. `Failure limit boundaries` | `eventing-bridges` | `R660`: `PolicyTest` |
| 13. `Stop after reaching failure limit` | `eventing-bridges` | `R660`: `PolicyTest` |
| 14. `Retry forever with backoff` | `eventing-bridges` | `R660`: `PolicyTest` |
| 15. `Enrich logger with stream and projection context` | `eventing-bridges` | `R661`: `TelemetryTest` |
| 16. `Enrich logger with metadata identifiers only` | `eventing-bridges` | `R661`: `TelemetryTest` |
| 17. `Logger-backed observer records lifecycle events` | `eventing-bridges` | `R662`: `TelemetryTest` |
| 18. `Combining observers fans out in order` | `eventing-bridges` | `R662`: `TelemetryTest` |
| 19. `Construct and enrich a stream command` | `eventing-mediator` | `R663`: `BridgeTest` |
| 20. `Accepted command returns stored events and records telemetry` | `eventing-mediator` | `R664`: `NotifyCases` |
| 21. `No-op and rejected commands do not publish events` | `eventing-mediator` | `R664`: `NotifyCases` |
| 22. `Store failure propagates and records telemetry` | `eventing-mediator` | `R664`: `NotifyCases` |
| 23. `Context metadata enrichment` | `eventing-mediator` | `R664`: `NotifyCases` |
| 24. `Per-event sequential publication preserves stream order` | `eventing-mediator` | `R665`: `NotifyCases` |
| 25. `Per-event concurrent dispatch and batch publication` | `eventing-mediator` | `R665`: `NotifyCases` |
| 26. `Post-commit publish failure under PropagateError` | `eventing-mediator` | `R665`: `NotifyCases` |
| 27. `Post-commit publish failure under RecordAndContinue` | `eventing-mediator` | `R665`: `NotifyCases` |
| 28. `Pure decider step through sync mediator middleware` | `eventing-mediator` | `R666`: `BridgeTest` |
| 29. `Rejection mapped to MediatorError` | `eventing-mediator` | `R667`: `BridgeTest` |
| 30. `Reactor dispatches commands with causal lineage` | `eventing-mediator` | `R668`: `BridgeTest` |
| 31. `Reactor emits zero commands` | `eventing-mediator` | `R668`: `BridgeTest` |
| 32. `Sequential command execution and warm state query` | `eventing-actors` | `R669`: `DecideCases` |
| 33. `Startup hydration from existing stream and snapshot` | `eventing-actors` | `R669`: `SnapshotCases` |
| 34. `External write resolved by re-hydration retry` | `eventing-actors` | `R670`: `DecideCases` |
| 35. `Retry ceiling exhausted` | `eventing-actors` | `R670`: `DecideCases` |
| 36. `Stop after reaching terminal state` | `eventing-actors` | `R671`: `DecideCases` |
| 37. `Post-commit fan-out skips no-ops and rejections` | `eventing-actors` | `R671`: `DecideCases` |
| 38. `Deterministic Receive test with in-memory store` | `eventing-actors` | `R672`: `SnapshotCases` |
| 39. `Poll schedule and immediate Wake` | `eventing-actors` | `R673`: `ProjectCases` |
| 40. `Exponential backoff and recovery on transient store errors` | `eventing-actors` | `R673`: `ProjectCases` |
| 41. `Failure limit or non-retryable codec error stops projection actor` | `eventing-actors` | `R673`: `ProjectCases` |
| 42. `Graceful stop cancels timers and drains current batch` | `eventing-actors` | `R673`: `ProjectCases` |
| 43. `Reactor handler dispatches commands per stored event` | `eventing-actors` | `R674`: `ProjectCases` |
| 44. `Scope outlives start hook and releases workers on exit` | `eventing-hosting` | `R676`: `HostCases` |
| 45. `Four-target execution including wasm-gc` | `eventing-hosting` | **Excluded**: Kyo has no wasm-gc target. The other targets run each suite. |
| 46. `Virtual clock on wasm-gc and wall clock on event-loop targets` | `eventing-hosting` | `R677`: `SnapshotCases` |
| 47. `Background startup and coalesced wake signals` | `eventing-hosting` | `R678`: `HostCases` |
| 48. `Startup catch-up before host ready` | `eventing-hosting` | `R678`: `HostCases` |
| 49. `Runner factory failure aborts service start` | `eventing-hosting` | `R678`: `HostCases` |
| 50. `Idle worker exits immediately on stop` | `eventing-hosting` | `R679`: `HostCases` |
| 51. `In-flight batch drains and saves checkpoint` | `eventing-hosting` | `R679`: `HostCases` |
| 52. `Terminal failure stops host under StopHost` | `eventing-hosting` | `R680`: `HostCases` |
| 53. `Terminal failure isolates worker under StopServiceOnly` | `eventing-hosting` | `R680`: `HostCases` |
| 54. `Hosted reactor processes events and stops cleanly` | `eventing-hosting` | `R681`: `HostCases` |

`StoreErrorTest`, `PolicyTest` and `TelemetryTest` are in `moon-lander-eventing`, and `BridgeTest` is in
`moon-lander-eventing-mediator`. The `…Cases` are in the public test kit, except `SnapshotCases`. Those cases need a
snapshot store or the clock of the runtime, so they are in the memory binding of this repository and an external store
does not run them. `SparseBridgeTest` runs the contract over a store that leaves gaps between global positions. `BaseIsolationTest`, `MediatorIsolationTest` and `ActorsIsolationTest` prove that a module does not
bring the other ones (`R655`). Laws check the pure parts of the two actors: `DeciderMemoryLaws` and `ProjectionStateLaws`.
The JVM journeys are `@j217.decide` and `@j217.host` in `eventing.feature`.

### Owner decisions under rule 4 (J2.17)

1. **A failed snapshot save keeps the commit (`R675`).** The source replies with the store error, so the caller cannot
   tell a lost command from a stored one. Here the caller gets `Accepted`, and the observer gets
   `Telemetry.SnapshotFailed` at Warning. The next commit tries again.
2. **The log records have the texts, the levels and the names of the source (`R662`, `R680`).** This changes the records
   of version 0.1.0.
3. **The synchronous mediator scenario runs through one Kyo pipeline (`R666`).** `EventBridge.preview` with only immediate
   work does not suspend. J2.7 ported the synchronous mediator in the same way.

### Differences from the source

| Source | Scala |
| --- | --- |
| One published module with four packages | Three modules with one package. The hosted services are in the actor module |
| One error type for each policy value | One `PolicyError` |
| A snapshot is used as it is | The actor compares it with the version of its stream, and reads the full stream if the snapshot is ahead. This is one more read |
| The command is reported after the snapshot save | It is reported before the fan-out and the save |
| A factory of a runner can fail with each error | `BuildFailed` holds an `EventStoreError`. An exception is a defect and stops the host |
| Messages to the projection actor | A `RunningProjection` handle with `wake`, `stop`, `join` and `status` |
| The status has the last error and the last batch size | The status has the phase, the position and the number of events. The observer gets the errors and the sizes |
| `Stop` replies just before the end | `stop` returns after the end |
| `BatchProcessed` adds the batches of one pass | It comes for each batch, and an empty poll is a batch of zero events that saves no checkpoint |
| A reactor makes an actor handler | `ActorReactions.projection(reactor, destination)(message)` changes a failed delivery into a storage error, so the checkpoint stays |

### What is not proven

External event stores, GraalVM Native Image and Wasm have no run here. The shared examples of J2.5 did not change, so the
pair with MoonBit still covers only retry delays and one shipment.

## J3.1 — SignalR protocol, payload codecs, and typed hubs evidence

The [SignalR hub journey](website/docs/journeys/signalr.md) covers Slice J3.1
(`signalr-protocol`, `signalr-payload-codecs`, and core `signalr-hubs`) from the
pinned upstream revision `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. The J3.1
tests run locally and are outside the 50 shared MoonSpec cases in the J1 and J2 inventories.

| Pinned upstream fixture | Scala evidence |
| --- | --- |
| `pkgs/signalr/framing.mbt`, `depth_test.mbt`, `limits.mbt` | `SignalRProtocolContract` R110, `SignalRLaws`, `SignalRProtocolTest`, `signalr.feature` cover `0x1E` framing across split surrogate pairs, per-message UTF-8 `SizeLimit`, iterative `DepthLimit` (64/65), and 3,000-level deep serialization. |
| `pkgs/signalr/handshake_test.mbt`, `negotiate_test.mbt`, `identifiers_test.mbt` | `SignalRProtocolContract` R111–R112, `SignalRLaws`, `SignalRProtocolTest` cover JSON v1 handshake, negotiate v0/v1/redirect/refused, Unicode scalar identifier bounds, and `[REDACTED]` token privacy across `toString`, parse errors, and truncated JSON errors. |
| `pkgs/signalr/messages_test.mbt`, `protocol_state_test.mbt`, `keep_alive_test.mbt` | `SignalRProtocolContract` R112–R114, `SignalRLaws`, `HubRuntimeTest` cover strict message types 1–7, exclusive `Outcome`, opposite-side ID independence, same-direction `streamId` collision rejection, streaming/uploads/cancel, and Kyo virtual-time (`Clock.withTimeControl`) keep-alive/timeout boundaries. |
| `pkgs/signalr/hub_value_test.mbt`, `codec_test.mbt`, `timestamp_test.mbt` | `SignalRProtocolContract` R115–R116, `CodecLaws`, `SignalRProtocolTest`, `signalr.feature` cover `HubValue`, insertion-ordered `HubMap`, 100-ns .NET UTC `Timestamp`, RFC 4648 Base64, camelCase, numeric/string enums, JS safe 64-bit integers + text opt-in, strict non-rounding integers, smart-constructor paths, and positional `Arguments`. |
| `pkgs/hubs/handler_test.mbt`, `membership_test.mbt`, `runtime/runtime_test.mbt` | `SignalRHubContract` R117–R119, `HubLaws`, `HubRuntimeTest`, `signalr.feature` cover `HubContract` uniqueness, `HubBuilder` completeness, error redaction, all 9 `Target` variants, `Membership` cleanup, `Recorder`, `SingleClient.invoke`, `onConnected`/`onDisconnected` guards, sequential invocation order, streaming backpressure, upload cleanup, and `SlowClient` broadcast eviction. |

Documented idiomatic Scala divergences from the pinned MoonBit packages:

1. **Core `TimeLimit` reuse:** `moon-lander-signalr` reuses `moonrockz.lander.core.TimeLimit` directly instead of defining a second `TimeLimit` type.
2. **Same-direction `streamId` disjointness:** `ProtocolState` additionally rejects incoming `streamIds` colliding with open incoming `received` invocations or open outgoing `started` invocations so `StreamItem`/`Completion` frames in one direction cannot hijack `SingleClient.invoke`.
3. **Pure zero-I/O protocol classpath:** `moon-lander-signalr` depends only on `moon-lander-core` (no `kyo-core`); Kyo `Clock`/`Async` execution (`KeepAliveLoop` and in-memory `HubRuntime`) lives in `moon-lander-hubs`.
4. **One record of the handshake:** the pinned `keep_alive.mbt` keeps its own `handshake_done` flag next to the protocol state. Here `ConnectionTimes` holds only times, and it makes the `KeepAlive` deadlines from `ProtocolState` when the timer looks. A connection whose protocol ended while `onConnected` still runs gets no ping, and its timer sleeps (`SignalRProtocolContract` R114 and `HubSessionLifecycleTest` R114).

Parity is partial. The HTTP/WebSocket server (`signalr-server`), the network client
(`signalr-client`), and HTTP credential extraction (`signalr-authentication`) are
covered by the J3.2 section below. Live ASP.NET Core `.NET 10`/`.NET 11` and
`@microsoft/signalr` compatibility runs (`signalr-compatibility`) are the J3.3 stage B
section below. No performance comparison is claimed.

## J3.2 — SignalR server, client, and authentication evidence

The [network journey](website/docs/journeys/signalr-network.md) covers Slice J3.2
(`signalr-server`, `signalr-client`, `signalr-authentication`, and the hosted hub
service of `signalr-hubs`) as R120–R144 from the pinned upstream revision
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. The J3.2 tests run locally and are
outside the 50 shared MoonSpec cases in the J1 and J2 inventories.

| Pinned upstream fixture | Scala evidence |
| --- | --- |
| `pkgs/signalr/server/routing_test.mbt`, `http_test.mbt`, `http_hostile_test.mbt` | `RequestTest` and `RequestLaws` cover the target split, route totality and `HttpResponse` validation (R128), and `SignalRServerContract` R120, R126 and R127 cover routing, the admission check and the fallback. `Http1Test`, `WebSocketWireTest`, `WireLaws`, `ConnectionLoopTest` and `HubServerTest` R129–R130 cover the HTTP/1.1 and RFC 6455 codec that this port owns. |
| `pkgs/signalr/server/server_test.mbt`, `behavior_test.mbt`, `order_test.mbt`, `manual_clock_test.mbt`, `hostile_test.mbt` | `SignalRServerContract` R121–R125 cover negotiate versions with fixed entropy, attach once by token, expiry one millisecond before and at the limit on Kyo virtual time, session limits, and drain with `503` during a stop. |
| `pkgs/signalr/server/auth_test.mbt` | `SignalRAuthContract` R131–R135 cover the bearer header and the `access_token` query, the authenticator result, user addressing, hub policies, and redaction of tokens in events, failures and `toString`. `SignalRAuthContract`, `SignalRClientContract` and `HubRuntimeTest` R135 cover a text that the peer sends after the handshake: the server and the client replace each token of the connection in the error of a Close message, a Completion or an upload stream, and in the detail of a protocol violation. `HubRuntimeTest` R135 covers the error of a client result or an upload item that does not decode on the server, with the secrets given to `HubRuntime.connect`, and `SignalRClientContract` R135 covers the same error on the client. Both include a codec whose error holds the text in its cause and a codec that throws. |
| `pkgs/signalr/client/client_native_test.mbt`, `calls_native_test.mbt`, `manual_clock_native_test.mbt`, `urls_test.mbt` | `SignalRClientContract` R136–R143, `ClientModelTest`, `MailboxTest`, `HubConnectionTest`, `WireSocketTest`, `UpgradeTest` and `KyoNetTransportTest` cover start with and without negotiation, redirects, invoke, send, streams, client methods, cancellation, keep-alive and close on virtual time, the access token, and limits. |
| `pkgs/hubs/hosting/hosting_test.mbt` | `HubHostingTest` R144 covers a stop request that drains two connected clients and a bind failure that fails the start hook. |

`SignalRNetworkContract` runs one set of 19 cases through two fixtures: `MemoryNetwork`
on JVM, Scala.js and Scala Native, and `LiveNetwork` (a loopback `HubServer` and
`KyoNetTransport`) on the JVM. `signalr_network.feature` runs six JVM scenarios over
loopback sockets.

| Part | JVM | Scala.js (Node) | Scala Native |
| --- | --- | --- | --- |
| Request, route and redaction values (`moon-lander-signalr`) | Run locally | Run locally | Compiled locally; run in CI on Linux |
| `HubEndpoint`, the codec and `ConnectionLoop` over an in-memory link | Run locally | Run locally | Compiled locally; run in CI on Linux |
| `HubConnection` over a scripted transport | Run locally | Run locally | Compiled locally; run in CI on Linux |
| The four TCK contracts over `MemoryNetwork` | Run locally | Run locally | Compiled locally; run in CI on Linux |
| `HubServer`, `HubHosting`, `KyoNetTransport`, `LiveNetwork`, the acceptance feature | Run locally over loopback sockets on the NIO backend | No listener and no transport in this slice | No listener and no transport in this slice |

The timers of R124 and R141 have memory evidence only, on a virtual clock. R123
(expiry), R137 (redirect), R140 (cancellation) and R143 (limits) have their boundary
cases in memory and one loopback run each in the acceptance feature. R144 has JVM
evidence only, because `moon-lander-hosting` is a JVM dependency of the listener
module. The listener supports the NIO backend of `kyo-net` and refuses any other
backend at bind unless the program forced one by name.

Scala Native tests do not link on the Windows host of this port, so their run is the
Scala Native job of CI on Linux. The wire tests ran locally on Windows and in the Linux
JVM job of CI. The R130 check that a closed connection gives
its descriptor back reads the open-descriptor count of the process, which Windows does
not give, so that check asserts nothing there and runs on Linux in CI. The raw socket
client of the wire tests writes and reads frames with the codec of this port, and since
J3.3 the client transport does too. The checks that do not share it are the frame bytes
of RFC 6455 in `WebSocketWireTest`, and `KyoNetTransportTest`, whose server writes and
reads frame bytes by hand and takes SHA-1 and Base64 from the JDK.

Differences from the pinned MoonBit packages:

1. **Response type name:** `HttpReply` and `HttpReplyError` are `HttpResponse` and `HttpResponseError`.
2. **Connection limit:** a connection beyond the limit is closed at accept. The source makes it wait. `kyo-net` accepts through a callback and gives no way to pause.
3. **Request bounds:** a body is bounded at 64 KiB (`413`) and a head at 16 KiB (`431`). An HTTP/1.1 request without exactly one `Host` header gets `400`.
4. **Authenticator failure:** an unexpected failure of the authenticator gives `500`. Token text that `AccessToken` refuses gives `401` without a call of the authenticator.
5. **Hosted bind failure:** the host fault names the service and the phase. The address goes to `ServerEvent.BindFailed`, because `Fault.Hook` holds no address.
6. **Hosted drain:** `HubHosting.service` drains at the `Lifetime.Stopping` event of the host. It gives the drain report and the bound server to callbacks, because `moon-lander-hosting` has no logger dependency.
7. **Client handlers:** client methods are a value given before the start, so a server call cannot arrive before its handler.
8. **Start step timeout:** each step of a client start (negotiate, open, handshake) is bounded, and so is each call of the access token function. A token function that fails gives the typed failure of its step.
9. **Targets:** the listener and the client transport are JVM-only. The cores run on three targets. The `moonx` policy has no Scala equivalent; only "a failed bind names the address" is kept.
10. **Codec ownership:** the listener owns a minimal HTTP/1.1 and RFC 6455 codec over `kyo-net`, because the `kyo-http` server upgrades before a handler runs and so cannot refuse an upgrade with an HTTP status ([getkyo/kyo#2297](https://github.com/getkyo/kyo/issues/2297)).
11. **Names:** `RequestAdmission` (not `Admission`), because `kyo.Admission` exists. `ClientError.Protocol` is dropped and `ClientError.EncodeFailed` is added.
12. **Client stream items:** items of a server stream are buffered without a bound on the client.
13. **Negotiation identifiers:** weak entropy gives `500`. The WebSocket closes with code 1000 after the hub Close message.
14. **Policy failure:** a hub policy that throws gives `500`, as a failed authenticator does.
15. **Header values:** `HttpResponse.make` and `HttpRequest.parse` refuse a header value with a character beyond U+00FF, because a header is written as one byte for each character.
16. **Redirect token:** a redirect with no token keeps the token function of the program, as in the source and in the .NET and JavaScript clients, so the redirect host gets that token.
17. **Client WebSocket:** on the JVM the client reads and writes WebSocket frames itself over `kyo-net`, with the codec of the listener, because a `kyo-http` WebSocket cannot read a message in fragments ([getkyo/kyo#2302](https://github.com/getkyo/kyo/issues/2302)). `kyo-http` sends the negotiate request only.
18. **Close after a refusal (R603):** after the listener refused a request or a WebSocket frame, it reads and drops the input of the client for `ListenerOptions.linger` (1 second), or until the client ends its side. Without that, a close with unread input reset the connection, and on Windows a client that read 50 ms late lost the close code `1009` in 91 of 160 runs.

This slice also corrected six J3.1 defects in `moon-lander-hubs`. A cancelled
invocation was not interrupted, because `interruptDiscard` with no argument is only a
function value. A wait for the end of a session (`FramePipe.awaitClosed`) lost the
disconnect cause when the waiting fiber was interrupted. With more than one call at a
time, a second stream that waited for a slow client lost its wake-up and never ended.
The reader loop of a session kept about 100 bytes for each chunk it read until the
session ended. A client that read while its session closed could miss the last frame,
such as a handshake refusal, because the queue was checked for a frame and for its
close in two steps. One `HubRuntimeTest` case for R119 raced its own assertion.

A later audit of R119 found that the hub kept the life of a session in flags. A stop
could lose an `onDisconnected`, `onDisconnected` could run beside a running handler, a
stop could return before it ended, and an interrupt of the closing fiber left the
session half closed. One fiber now owns each session, and `HubSessionLifecycleTest` and
`SessionPhaseLaws` hold the evidence for R533. As in the pinned `run_session`, `onDisconnected`
runs after all calls ended and has 5 seconds. The source at once cancels an
`onConnected` that suspends. Kyo can interrupt at any step, so here a close lets it finish for up to
5 seconds. The source fixes its time. Here `HubOptions.onConnectedGrace` and
`HubOptions.onDisconnectedTimeout` set the two, with 5 seconds as the default. Also as there,
1,024 calls of one connection can wait for their turn, and then the session reads no new
message until a call starts.

The client had the same fault. Its reader, its timer and `stop` could each end the
connection, so the timer could close the WebSocket before `stop` wrote its Close message,
and the server then saw a lost connection. One fiber now owns each connection and writes
the Close message before it closes the WebSocket. `ConnectionPhaseLaws` and the R141 cases
of `HubConnectionTest` hold the evidence. As in the source, a stop fails each open call
before the Close message is written. The source gives that message 1 second; here it has
the handshake timeout. The source also sends a Close message after a server timeout; here
a silent server gets none.

The source passes an encoded message as a plain string. Here `toFrame` gives a `HubFrame`,
which only the encoders can make, so a text without its `0x1E` cannot take its place.

Parity is partial. No Scala.js or Scala Native network evidence, no TLS, no CORS, no
automatic reconnect, no MessagePack, no Server-Sent Events and no long polling are
claimed. Live peer runs are the J3.3 stage B section below.

## J3.3 stage A — fragmented messages and TLS for the JVM client

J3.3 has three stages. Stage A changes the JVM client transport; the compatibility suite
with real peers (`signalr-compatibility`) is stage B, in the next section.

A trial of 2026-12-30 ran the J3.2 sample hub and a scratch ASP.NET Core hub of the same
shape against real peers, by hand, on one Windows ARM64 host. The server of this port
passed eleven checks with `@microsoft/signalr` 10.0.11 and 11.0.0 in Node.js and Bun and
with the .NET clients 10.0.14 and 11.0.0. The JVM client lost its socket to ASP.NET Core
10 and 11 at the first message of a few kilobytes: ASP.NET Core sends such a message in
two WebSocket frames, and a `kyo-http` 1.0.0-RC7 WebSocket ends on a continuation frame
([getkyo/kyo#2302](https://github.com/getkyo/kyo/issues/2302)).

`KyoNetTransport` replaces `KyoHttpTransport`. `kyo-http` still sends the negotiate
request. The WebSocket is `wire.WireSocket` of `moon-lander-signalr-client`, a shared
source, over a `kyo-net` connection on the JVM. It uses the frame codec that the
listener already had, which moved to `moon-lander-signalr` (`wire.WebSocketWire`). With
it the JVM client passed the same eleven checks against ASP.NET Core 10 and 11, by hand.
That run is not automated and is no parity claim; stage B makes it one.

| Requirement | Evidence |
| --- | --- |
| R152 fragmented messages | `WireSocketTest` over an in-memory link on JVM, Scala.js and Scala Native: two fragments, bytes one at a time, a Ping between fragments, the message bound over all fragments, a read that was interrupted between two fragments, and a close that the server never answers. `KyoNetTransportTest` on the JVM: two fragments on a real socket, and a close with no answer that ends the connection of the server. |
| R154 WebSocket over TLS | `KyoNetTransportTest` on the JVM against a `SSLServerSocket` of the JDK with a certificate that `keytool` makes for the test: a trusted certificate connects, an unknown one fails, and a trusted one for another host fails. |

Nine mutations of the socket, the handshake and the link each failed a test: a close that
keeps the link, no Pong, no accept key check, a failed handshake that keeps the link, no
joining of fragments, no answer to a Close frame, a request head that takes any
character, a reader that keeps its state through an interrupt, and a link that never
shuts its connection.

The upgrade request refuses a request target, a host and a token with a character that
is not visible ASCII, because the head is written as one byte for each character. A path
with such a character must be percent-encoded by the program.

Not proven: `wss` through an HTTP proxy (not supported), a custom trust store (not an
option yet), an IPv6 host, a connection that arrives after its link was closed, an
interrupt in the last step of an open, after its handshake succeeded, and the `epoll`
backend, which nothing here ran. `kyo-http` decides the trust of an `https`
negotiate request, and no test covers that path.

Known defect of `kyo-net` 1.0.0-RC7: when the TCP connect of a TLS client does not
complete at once, a failed handshake leaves the connection open. On Linux with a delay
of 5 ms on the loopback interface, 20 of 20 refused certificates left a connection open
through `connectTls`, and 20 of 20 through `HttpClient`, which sends the negotiate
request. Without the delay none did. That is why the two refused-certificate tests of
R154 take the ten seconds of the read limit of their server on macOS.

## J3.3 stage B — compatibility with real peers

Stage B ports the compatibility suite of the source (`signalr-compatibility`, R145 to
R150), adds upload streams to the client (R153), changes how the hub runtime treats an
upload stream that its handler has not read (R155), and makes a hub method declare the
upload stream that it takes (R156). `mise run check:signalr` runs the suite. The [guide](website/docs/journeys/signalr-compatibility.md) tells how to run and
read it.

The CI job `signalr` ran the suite on 2026-12-30 on commit `70c9fc8` (Ubuntu on x64,
run 52778993735 of the workflow `CI`, the tools of the pins). The nine pairs took 93
seconds after the builds and gave the table below. A local run of the same commit on
Windows 11 ARM64 (.NET runtimes 10.0.16 and 11.0.1, Node.js 24.14.1, Bun 1.4.5) gave
the same table in 130 seconds with the builds.

| Pair | Server | Client | Passed | Not run |
| --- | --- | --- | --- | --- |
| `ours-jvm` | This port, JVM | This port, JVM | 19 | none |
| `dotnet10-client` | This port, JVM | `Microsoft.AspNetCore.SignalR.Client` 10.0.14 | 18 | `regular-cancel` |
| `dotnet11-client` | This port, JVM | `Microsoft.AspNetCore.SignalR.Client` 11.0.0 | 19 | none |
| `official10-node` | This port, JVM | `@microsoft/signalr` 10.0.11 in Node.js | 18 | `regular-cancel` |
| `official10-bun` | This port, JVM | `@microsoft/signalr` 10.0.11 in Bun | 18 | `regular-cancel` |
| `official11-node` | This port, JVM | `@microsoft/signalr` 11.0.0 in Node.js | 18 | `regular-cancel` |
| `official11-bun` | This port, JVM | `@microsoft/signalr` 11.0.0 in Bun | 18 | `regular-cancel` |
| `aspnet10-jvm` | ASP.NET Core, .NET 10 | This port, JVM | 17 | `regular-cancel`, `server-stop` |
| `aspnet11-jvm` | ASP.NET Core, .NET 11 | This port, JVM | 18 | `server-stop` |

`regular-cancel` needs .NET 11 on the .NET side, and the official JavaScript client has
no call for it. `server-stop` needs our server, because an ASP.NET Core hub sends no
Close message when it stops. The report of each run names these with the reason. The CI
job `signalr` runs the same task on Ubuntu for each push to `main` and for each pull
request that changes a SignalR input.

| Requirement | Without a peer | With peers |
| --- | --- | --- |
| R145 baseline | `CompatLaws`, `signalr_compatibility.feature` | Every pair passes its scenarios |
| R146 one list | `CompatLaws` (the nineteen names, the nine and fifteen pairs), `ReportTest`, the feature | The report lists each pair |
| R147 real peers | `ReportTest` and the feature: a runtime or a package of another major version, and a partner that names none | The runtime line of each .NET program and the package line of each official JavaScript client |
| R148 payloads | `SampleTest` | `payload-round-trip`, `payload-from-server` |
| R149 task | `ReportTest`, the feature, and `RunnerTest`, which runs one pair with small Java programs in place of the peers | The CI job |
| R150 pins | `PinsTest`, `RunnerTest`, the feature | The CI job installs from the pins and restores in locked mode |
| R153 uploads from the client | `SignalRClientContract`, `HubConnectionTest`, `UploadOwnershipTest` | `upload-stream` |
| R155 uploads that wait | `HubRuntimeTest` and `KeepAliveTest` on JVM, Scala.js and Scala Native | `upload-stream` with 200 items at once, `close-reconnect` |
| R156 streams that a method takes | `UploadContractTest` and `HubRuntimeTest` on JVM, Scala.js and Scala Native | `upload-stream` for a method that takes one stream; no pair sends a wrong number |

The full scenario list found three faults in `moon-lander-hubs`, and this stage fixed
them: an upload stream longer than `maxUploadItems` closed the connection, a client was
timed out while its messages waited behind a busy handler, and the Close message of a
client timeout did not allow a reconnect. The fix brought more changes of the hub
runtime, which [`design.md`](openspec/changes/archive/2026-12-30-add-signalr-compatibility/design.md) (SRV-1) of the change
explains: a call of a method that takes
an upload stream starts at once and is not counted by `parallelCalls`; the pause of the
client timeout is one value of `ConnectionTimes` (`PeerSilence`); the end of a session or of its transport
closes the upload buffers; a handler that reads an upload whose connection ended gets a
failure and no clean end; calls that have not answered hold at most `maxUploadStreams`
upload streams; a stream that takes the ID of an ended one gives nothing to the call
that still reads the first; a handler reads only the stream of its own call; and a
handler is bound with the upload streams that its contract declares. Thirty-four
mutations of the hub runtime, the contract, the client, the runner and `KeepAlive` each
failed a test.

A probe of 2026-12-30 with `@microsoft/signalr` against the ASP.NET Core hub of this
repository (.NET runtimes 10.0.16 and 11.0.1, two parallel invocations for each client)
measured what R156 follows and where this port differs. The probe is not in the
repository, and no scenario of the suite sends a wrong number of streams, so the
ASP.NET Core column has that one measurement behind it:

| Case | ASP.NET Core | This port |
| --- | --- | --- |
| A stream for a method that takes none | `An unexpected error occurred invoking 'add' on the server. HubException: Client sent 1 stream(s), Hub method expects 0.` | The same text |
| No stream for a method that takes one | `... Client sent 0 stream(s), Hub method expects 1.` | The same text |
| Two streams for a method that takes one | `Failed to invoke 'sum' due to an error on the server.` | The text with the two numbers |
| Two upload calls that have not answered | Do not use up the parallel limit | The same |
| An upload call while two regular calls use up the limit | Waits, and the hub reads no message | Starts at once |
| Upload calls that have not answered | No bound found | At most `maxUploadStreams` streams, then an error on the call |

`ConnectionTimes` holds a `PeerSilence` where it held `lastReceived`, `KeepAlive` gains
the case `Busy`, `MethodInfo` gains the field
`uploads`, `BindError` gains the case `OtherUploads`, and `readUpload` now fails for a
stream that the call does not have, also in `Recorder`. These change the public API of
`moon-lander-signalr` and `moon-lander-hubs`.

Differences from the source, with the full list in `design.md` (PORT-1) of the change:

- One server of ours where the source has two, and nine pairs where the source has 24.
  Stage C adds the six pairs of the Scala.js client.
- Hubs bind port 0 and print it; the source uses fixed ports.
- One more scenario, `fragments`.
- The official JavaScript client reports its package version, and the runner checks it.
- The server bounds an upload stream at `maxUploadItems` and makes the client wait; the
  source queue has no bound. The client sends one item at a time and keeps no buffer.
- The client ends an upload stream with an error when its invocation ends first.
- A hub method declares its upload stream (`UploadMethod.call`), and the hub bounds the
  streams that calls hold.
- Pairs run one after another; the source runs four at once.
- The silent server leg comes with stage C, and the signal leg is not ported.

Not proven: the shutdown hook that ends a peer process when the runner is stopped, the
order of the release of an upload stream and the answer to a cancel (two steps of one
fiber that no test can part), TLS between the pairs, and a pair under load. Stage C adds
the pairs of the Scala.js client and the browser. Scala Native has no
network side. `fragments` cannot see whether a peer split a message; it sends one that
ASP.NET Core splits. A handler that waits for another message of its own client while it
leaves a full upload unread stops its connection until the transport ends or the hub
stops, as with ASP.NET Core.

## J3.3 stage C — the Scala.js client and its pairs

Stage C gives the client its transport on Scala.js (`FetchTransport`, R151 and R157),
runs the scenario list for it in Node.js, in Bun and in a page of Chromium, and adds the
silent server leg of the source (R158). The suite now runs sixteen pairs and three
silent runs. The [network guide](website/docs/journeys/signalr-network.md) tells how to
use the transport, and the [compatibility guide](website/docs/journeys/signalr-compatibility.md)
how to run and read the suite.

The CI job `signalr` ran the suite on 2026-12-30 on commit `ef435b8` (Ubuntu on x64, run
52831807636 of the workflow `CI`, the tools of the pins, Chromium of Playwright 1.66.0).
The sixteen pairs and the three silent runs took 191 seconds after the builds and gave
the table below. A local run on Windows 11 ARM64 (.NET runtimes 10.0.16 and 11.0.1,
Node.js 24.14.1, Bun 1.4.5) gave the same table in about 200 seconds with the builds and
the link.

| Run | Server | Client | Passed | Not run |
| --- | --- | --- | --- | --- |
| `ours-jvm` | This port, JVM | This port, JVM | 19 | none |
| `ours-node` | This port, JVM | This port, Scala.js in Node.js | 19 | none |
| `ours-bun` | This port, JVM | This port, Scala.js in Bun | 19 | none |
| `ours-chromium` | This port, JVM | This port, Scala.js in a page of Chromium | 17 | `keep-alive-timeout`, `close-reconnect` |
| `dotnet10-client` | This port, JVM | `Microsoft.AspNetCore.SignalR.Client` 10.0.14 | 18 | `regular-cancel` |
| `dotnet11-client` | This port, JVM | `Microsoft.AspNetCore.SignalR.Client` 11.0.0 | 19 | none |
| `official10-node`, `official10-bun` | This port, JVM | `@microsoft/signalr` 10.0.11 | 18 each | `regular-cancel` |
| `official11-node`, `official11-bun` | This port, JVM | `@microsoft/signalr` 11.0.0 | 18 each | `regular-cancel` |
| `aspnet10-jvm`, `aspnet10-node`, `aspnet10-bun` | ASP.NET Core, .NET 10 | This port, JVM and Scala.js | 17 each | `regular-cancel`, `server-stop` |
| `aspnet11-jvm`, `aspnet11-node`, `aspnet11-bun` | ASP.NET Core, .NET 11 | This port, JVM and Scala.js | 18 each | `server-stop` |
| `silent-jvm`, `silent-node`, `silent-bun` | The silent server | This port, JVM and Scala.js | 3 checks each | none |

The Scala.js client is one linked script with no module. Node.js, Bun and the page load
the same file, which is what the source asks of its js client. The page gets the origin
of the hub, because the hub program serves it through `ServerOptions.fallback`. The hub
with the short client timeout listens on another port, so the page cannot negotiate with
it and does not run the two scenarios of that hub.

| Requirement | Without a peer | With peers |
| --- | --- | --- |
| R151 client targets | `WebHostTest`: a start through a host of the test while the globals `fetch` and `WebSocket` fail | `ours-node`, `ours-bun` and `ours-chromium` with one linked file |
| R157 web transport | `SocketLifeLaws` over each order of five of its nine events; `FetchTransportTest` with a host of the test; `WebHostTest` with a `fetch` and a `WebSocket` of the test in place of the globals | `user` (the token in the URL) on the seven Scala.js pairs |
| R145 Scala.js client and ASP.NET Core | `CompatLaws` for what the page leaves out | The four pairs of the Scala.js client with the two hubs |
| R146 sixteen pairs | `CompatLaws`, `RunnerTest`, `signalr_compatibility.feature` | The report lists each pair |
| R158 silent server | `SilentServerTest` (the JVM client against the silent server, and the checks against the wrong server), `RunnerTest`, `ReportTest`, the feature | `silent-jvm`, `silent-node`, `silent-bun` |

Sixteen mutations of the transport, of its adapter to the globals and of the suite each
failed a test.

An adversarial review of the design probed Node.js 24.14.1 and Bun 1.4.5 before the
transport was written, and the transport follows what it measured:

| Measured | What the transport does |
| --- | --- |
| `close(1003)` throws in Node.js: a script may close with 1000 or 3000 to 4999 only | A message that is not text closes with 1000, and the reader gets the end |
| A WebSocket that does not open gives `error` and then `close(1006)`, for a refused upgrade and for no server | One failure, `NotOpened`, with no status |
| After a close toward a server that sends no Close frame, no `onclose` came in 13 seconds | A close ends the socket at once |
| Bun keeps `bufferedAmount` of a socket that ended, Node.js resets it | A write looks at the life of the socket before the unsent amount |
| The error of a rejected `fetch` holds the URL (Bun: `path`; Node.js: `cause` and message) | Only the `name` of an error is read |
| `process.exit` right after a `fetch` and a WebSocket aborted Node.js on Windows in 5 of 5 runs | The client program sets `process.exitCode` and lets the process end; ten short runs passed |

Differences from the source:

- Sixteen pairs where the source has 24: one server of ours, no native client, and the
  browser as one pair.
- The browser pair runs seventeen scenarios where the source completes one invocation in
  Chromium. It does not run the two scenarios of the hub on another port.
- The silent leg runs for three clients of ours, not for the clients of Microsoft and
  not in a browser.
- The transport waits while more than 1 MiB waits unsent. The source has no such bound.
- On Scala.js a WebSocket that the server refused gives no status, a received message
  has no size bound of the transport, and an interrupted negotiate is not stopped.
- `TransportFailure` has the new case `NotOpened`.

Not proven: a browser other than Chromium, a page of another origin than its hub (the
server sends no CORS header), the browser pair against ASP.NET Core, the close codes, a
binary message and the unsent amount of a real host (the connection core does not use
the code, no hub of the suite sends binary data, and no scenario writes 1 MiB; tests
with a host of the test cover the three), the end of a socket whose own step throws (no
test can make a step throw), `chromium.mjs` beyond the one pair that runs it, a silent run in
a browser, and a Scala Native transport.
Parity of `signalr-compatibility` and of `signalr-client` stays `partial`: the pairs and
the targets of the source that have no counterpart here are listed above.

## J3.4 — a signal stops a host as ASP.NET Core does

A signal is the reason of a stop and never its exit code. A host that SIGINT or SIGTERM
stopped with no fault ends with 0. The compatibility suite proves it with six signal runs,
against a hub that a host of this port runs and against the ASP.NET Core hubs of .NET 10
and .NET 11. The [worker guide](website/docs/journeys/worker.md#stop-a-running-worker), the
[parent guide](website/docs/journeys/parent.md#take-the-signals-of-your-process) and the
[compatibility guide](website/docs/journeys/signalr-compatibility.md#the-signal-leg) tell
how to use and read it.

### Owner decision under rule 4 — exit code 0 for a signal stop (2026-12-31)

The pinned source ends a signalled program with 130 or 143 on native and with -2 or -15 on
wasm, where Moonrun ends the process by the signal itself. The owner said that these codes
came from limits of the signal handling of MoonBit, and that ASP.NET Core SignalR is the
guide where the source compromised. A probe of 2026-12-31 measured ASP.NET Core 10.0.14
and 11.0.0 on Linux arm64 with the stock program shape (`builder.Build()`, `MapHub`,
`app.Run()`) and one connected client:

| Case | ASP.NET Core |
| --- | --- |
| SIGINT, SIGTERM or SIGQUIT with an idle connection | `ApplicationStopping`, `OnDisconnectedAsync(null)`, `ApplicationStopped`, `Run` returns, exit code 0, in 15 to 60 ms |
| What the client reads | The socket ends with no hub Close message and no WebSocket Close frame |
| A hub method that waits with `Context.ConnectionAborted` | Cancelled, then the same stop, exit code 0 |
| A hub method that ignores the token | Abandoned: the process ends in under 60 ms with the exit code 0 |
| A process that was started with SIGINT ignored | It ignores SIGINT and keeps its client, and still stops on SIGTERM |

The owner chose one rule for each run, of a worker and of an embedded host alike:

- `Outcome.status` is 2 for a usage or configuration fault, 1 for any other fault, the code
  of the application, or 0. The outcome still records the signal in `signal`, and as the
  reason when it came first.
- A second signal still ends the process at once with 130, 131 or 143. `SignalKind.status`
  is now `SignalKind.haltStatus`, and only that path reads it.
- A run reads the signal reader of its parent until its outcome is made, and not after.
  A signal during reporting, finalization or completion changes neither the selected code
  nor the outcome. A reader that hands each signal out one time keeps it for the parent.

The result of these scenarios differs from the source. Each keeps its source name.

| Requirement | Scenarios | Source | Here |
| --- | --- | --- | --- |
| R37 | Pending stop before the first service | Status of the signal | 0, and the outcome records Terminate |
| R41 | Graceful termination | 130 or 143 | 0 |
| R42 | Late signal, Preserve signal status | The signal replaces the status | The status of the fault stays (1) |
| R45, R46 | Synchronous parent signal, Pending signal, No competing listeners, A late signal changes only status | 130 or 143 | 0. The late signal of R46 changes nothing: the name of the scenario stays |
| R47 | Returned preflight outcomes | A pending signal selects its code | The code of the preflight outcome |
| R48 | Custom finalizer, Reporter failure, Signal during finalization, Signal during completion | A signal replaces the code, also a late one | The code of the finalizer or of the failure. A late signal is not read |
| R363 | Synchronous worker cancellation, Parent termination signal, A parent that publishes Quit | 130, 143, 131 | 0 |
| R364 | A first signal of the process, Repeated external reads | The code of the signal | 0 |
| R365, R366 | Consumed signal stays authoritative, Each run keeps its own first signal, Finalizer after worker stop | The code of the signal for the finalizer and for the result | 0 for the finalizer, and its own code for the result |
| R367 | Public consumer evidence | 130 | 0 |
| R368 | A callback polls a parent signal without yielding, A later signal preserves the first reason | 143, and 130 over the requested 7 | 0, and 7 |
| R369, R370 | Pending enclosing signal, Completed or failed run, Reporter raises, Late signal and cancellation, Default and embedded consumers | The code of the signal for the callback and for the result | 0 for the callback. A callback that fails gives 1 |

Unchanged: R364 "Existing default signal policy" (a second signal ends the process with
its own code), R370 "A callback that fails keeps each nonzero code" (130 and 143 are codes
of the finalizer there), and each scenario with no signal.

### The signal runs (R159)

The source sends SIGINT and SIGTERM to its two servers and expects 130 and 143. This port
sends them to one server of its own and to two ASP.NET Core hubs, and expects 0 from each.

| Run | Server | The client reports |
| --- | --- | --- |
| `signal-int-ours`, `signal-term-ours` | `signalrpeers.SignalHubProgram`: `HubHosting.service` in a `ServicePlan`, run with `ProcessSignals.platform` | `signal-connected`, `signal-reconnect-after-close` |
| `signal-int-aspnet10`, `signal-term-aspnet10` | The fixture hub on .NET 10 | `signal-connected`, `signal-reconnect-after-loss` |
| `signal-int-aspnet11`, `signal-term-aspnet11` | The fixture hub on .NET 11 | `signal-connected`, `signal-reconnect-after-loss` |

The client is `@microsoft/signalr` 11 in Node.js with automatic reconnect
(`signalr-peers/js/hold.mjs`), as in the source. The source accepts a reconnect for any
cause. This port names the cause, because the two servers differ there: our hub drains and
sends a Close message that allows a reconnect, and ASP.NET Core ends the socket. The client
reads the frames of its socket to tell the two apart. Its reconnect callback alone cannot:
the package also reconnects with no error after a clean close of the socket.

The first real run found a defect in the JVM adapter of J1.20. `ProcessSignals.platform`
asked whether the handler from before equals `SIG_IGN`, and `equals` ran code of that
handler. The handler of a `KyoApp` is a proxy that takes each call with an argument for its
signal, so each `KyoApp` that took the signals of its process ended at once with 130 on
Linux and macOS. The adapter now compares by identity (`ProcessSignalsTest` R41 "the
handler from before is never called"). No test of J1.20 ran the adapter inside a `KyoApp`.

The other two targets do not have this defect, by the sources of Kyo 1.0.0-RC7 and with no
test of ours: a `KyoApp` of Scala.js installs no signal handler
(`OSSignalPlatformSpecific.scala` of `js-wasm` is a no-op), and the one of Scala Native
installs a handler with `signal`, which the `sigaction` of the adapter replaces and never
calls. No test runs a Scala.js or Scala Native host inside a `KyoApp`.

Differences from ASP.NET Core that stay:

- The JVM keeps SIGQUIT for its thread dump, so a JVM host does not stop on it.
- A JVM host of this port that inherits an ignored signal refuses to start
  (`StartFailed(SignalOwnership)`, `WorkerProcessTest`). A Node.js or Scala Native host
  installs its handler over the ignored signal and stops on it, as the source does (the
  J1.20 table above); no test starts one with an ignored signal. ASP.NET Core starts and
  ignores that signal. So the three targets differ here, and none does what ASP.NET Core
  does. The suite starts each server of a signal run through
  `env --default-signal=INT,TERM` (through `perl` since J3.5).
- A client of our hub reads a Close message, and a client of ASP.NET Core a lost
  connection.
- A host of this port ends at once with 130, 131 or 143 on a second signal. The probe did
  not reach a second signal in ASP.NET Core: the process had ended.

Differences from the source:

- The exit code 0 where the source expects 130 or 143 (the owner decision above).
- Six signal runs with one server of ours where the source has two servers, and two
  ASP.NET Core hubs as the reference where the source has none in this leg.
- The suite sends signals on Linux only. Windows and macOS report each signal run as not
  run, count none as passed, and `--require-signal-runs` makes that a failure on Linux.
  J3.5 below changes this: the runs now run on Linux, macOS and Windows.

### Where it ran (rule 3)

Each row ran on 2026-12-31 with no failure, on the branch after its rebase onto `main`.
CI is the evidence for Linux x64 and for the other Scala Native projects.

| Check | Windows ARM64 development machine | Linux ARM64 under WSL (Ubuntu 26.04) |
| --- | --- | --- |
| `hostingJVM` | 15 | In CI |
| `hostingTckJVM` | 62 | In CI |
| `hostingJS` on Node.js | 23 | In CI |
| `hostingTckJS` on Node.js | 62 | In CI |
| `hostingNative` | Not run there | 18 |
| `hostingTckNative` | Not run there | 62 |
| `WorkerProcessTest` (real signals) | 5, the Linux and macOS leaves do not run there | 12 |
| `signalrCompatJVM` | 83 | In CI |
| `signalrCompatJS` on Node.js | 52 | In CI |
| The four `@j34.signal` scenarios of the feature | Passed | In CI |
| Every JVM project of `mise run test:jvm` | 1,668 tests | In CI |
| Every Scala.js project of `mise run test:js` | 1,559 tests | In CI |
| `mise run check:signalr`, all 25 runs | Not run: the signal runs need Linux | 16 of 16 pairs, 3 of 3 silent runs, 6 of 6 signal runs |

The Linux run used the ASP.NET Core runtimes 10.0.16 and 11.0.1 and Node.js 24.14.1, and
the task added `--require-signal-runs` by itself. In it our hub gave
`signal-reconnect-after-close` and each ASP.NET Core hub `signal-reconnect-after-loss`, for
SIGINT and for SIGTERM, and each server ended with 0.

Mutations, each caught by the named test and then taken back:

| Mutation | Caught by |
| --- | --- |
| The signal decides `Outcome.status` again | `OutcomeLaws` R42 |
| The run keeps the reader of its parent after the outcome | `EnclosingContract` R47 R48 (a retained control is asked after the signal) |
| A second signal ends Node.js with 0 | `ProcessSignalsTest` of Scala.js |
| A second signal halts the JVM with 0 | `WorkerProcessTest` "Existing default signal policy" (Linux) |
| `!=` on the handler from before | `ProcessSignalsTest` R41 of the JVM |
| The signal goes out before `signal-connected` | `RunnerTest` R159 |
| The input of the server closes before the client ends | `RunnerTest` R159 "Server that ignores the signal" |
| The input of the server closes after the client ended | `RunnerTest` R159 "a server that drops its client and does not end" |
| The exit code of the server is not judged | `RunnerTest` R159 "Server that ends with another code" |
| A run that is not run counts as passed | `ReportTest` R159 |
| `--require-signal-runs` is ignored | `ReportTest` R159 "Signal runs that are required" |
| The two reconnect checks are swapped | `CompatLaws` R159 |

Not proven here: a host of Scala.js or Scala Native inside a `KyoApp`, a Node.js or Scala
Native host that inherits an ignored signal, a signal run on macOS or Windows, and what
ASP.NET Core does on a second signal.

### Scenario names that differ from the source

| Capability | Source name | Name here | Why |
| --- | --- | --- | --- |
| `signalr-client` | Cancel an invocation with a .NET 10 server | Cancel an invocation at a .NET 10 server | Wording |
| `signalr-client` | Deep negotiate or hub message closes the client connection | Deep message closes the client connection | Wording |
| `signalr-client` | Send with no reply | Send with no response | Wording |
| `signalr-client` | Same source on three js hosts | Same program on three hosts | Node.js, Bun and Chromium run one linked script |
| `signalr-client` | Browser WebSocket | Host with only the two globals | The transport needs `fetch` and `WebSocket` and nothing else of a browser |
| `signalr-client` | Native WebSocket | Scala Native program | Since J3.6, on Linux. R613 has the rules of its network backend |
| `signalr-compatibility` | Record to a .NET client | Record to a peer and back | Each pair runs it, not only the .NET client |

Parity of `host-lifecycle`, `enclosing-host-controls`, `signalr-client` and
`signalr-compatibility` stays `partial`. For `signalr-compatibility` the open points are
the 24 pairs of the source against sixteen here, a second server, a signal leg that runs
on Linux only (J3.5 below runs it on macOS and Windows too), and the one scenario name
above.

## J3.5 — the signal runs on macOS and Windows

The owner said on 2026-12-31 that a signal leg on Linux only is not enough, and that the
aim of `signalr-compatibility` is the whole matrix of the source. This slice is the first
answer: the signal runs of J3.4 now run on Linux, macOS and Windows, and CI runs the suite
on the three systems. The second server and the remaining pairs need the Scala Native
listener, which is a later slice. The
[compatibility guide](website/docs/journeys/signalr-compatibility.md#the-signal-leg) tells
how to run the leg and how to read it.

### The runs of each system

| System | Runs | How the server starts | How the signal comes |
| --- | --- | --- | --- |
| Linux, macOS | Six: SIGINT and SIGTERM for each of the three servers | Through `perl`, which sets SIGINT and SIGTERM to their default action and then becomes the server | `kill -INT` or `kill -TERM` with the process ID of the server |
| Windows | Three: Ctrl+C for each server. The three terminate runs are reported as not run | Through `ConsoleEvents host`, in a hidden console of its own with Ctrl+C turned on | `ConsoleEvents send ctrl-c` with the process ID of that host, which sends the event to the console of the server |
| Another system | None. Each run is reported as not run | | |

J3.4 started each server through `env --default-signal`, which only GNU has. A shell is
no substitute, because a POSIX shell that is not interactive cannot set a signal back
that it inherited as ignored. Perl is on Linux and on macOS, and `exec` keeps the process
ID, the arguments and the streams.

The task reads its system with `uname` and adds `--require-signal-runs linux`, `macos` or
`windows`. A runner that reads another system than the task fails each signal run with
both names, so a wrong reading cannot skip the leg in CI.

### What Windows does

Windows has no signals. A probe of 2026-12-31 on Windows 11 ARM64 measured the stock
ASP.NET Core program (10.0.16 and 11.0.1) and the hub of this port on the JVM (25.0.5),
each with one connected client of `@microsoft/signalr` 11 in Node.js 24.14.1:

| Event | ASP.NET Core | Hub of this port on the JVM |
| --- | --- | --- |
| Ctrl+C | Exit code 0 in 120 to 200 ms, the client reads a lost connection | Exit code 0 in 460 to 490 ms, the client reads a Close message |
| Ctrl+Break | Exit code 0 in 120 to 170 ms, the client reads a lost connection | No stop in 20 s: the JVM keeps it for its thread dump |
| Close of the console | `0xC000013A` in 110 to 180 ms, the client reads a lost connection | `0xC000013A` in 113 ms, the client reads a lost connection |
| End of the standard input | Exit code 0 | Exit code 0, the client reads a Close message |
| Ctrl+C, started by a parent that ignores Ctrl+C | No stop in 20 s | No stop in 20 s |
| Shutdown event, injected as a thread on `CtrlRoutine` of `kernel32` | Exit code 0, the client reads a lost connection | Not measured |
| Close of the console, injected the same way | `0xC000013A` | Exit code 0, where a real close gives `0xC000013A` |

Four facts decide the design of `signalr-peers/dotnet/ConsoleEvents`:

- A console event goes to each process of a console. The runner is a JVM and must not get
  the event, so each server gets a console of its own.
- A program inherits "ignore Ctrl+C" from its parent. The host turns Ctrl+C on before it
  starts the server. The tools of this repository start their children with it ignored,
  so the first probe saw no stop at all.
- A process that leaves a console before its own handler took the event can be ended by
  that event with `0xC000013A`: 2 of 6 runs of the probe. The host waits for its own
  handler before it leaves the console of the server.
- A lookup of a child by the process ID of its parent is not sound: on the probe machine
  17 live processes named a parent that had ended. So the sender asks the host through
  two named events, and the host sends to the console of the server that it started.

The host starts the server as a member of a job that ends with the host, in one call. No
step lies between the start and the job, so a host that fails or is ended leaves no
server.

### Owner decision that is open: the terminate runs on Windows

.NET takes the shutdown of the system as SIGTERM, and Windows documents no call that
sends that event to one program. The close of the console is no substitute, because
ASP.NET Core ends with `0xC000013A` for it. The probe found one way that works: a remote
thread on the handler routine of `kernel32` with the shutdown event, after which ASP.NET
Core ends with 0. Windows does not document that routine, the call starts a thread in
another process, and an injected close gives another result than a real one for the JVM,
so a run through it shows what the handler does and not what becomes of the process. This
slice does not use it, and Windows reports the three terminate runs as not run with the
reason. The owner decides whether the suite should use the injected call.

### Differences from the source

- The source sends its signals with `kill` on Linux and macOS and has no leg on Windows.
  Here the leg runs on the three systems, with Ctrl+C on Windows.
- Windows runs no terminate run (see above).
- No run for SIGQUIT or Ctrl+Break: the one server of this port is a JVM, which keeps
  both for its thread dump. They come with the Scala Native hub.
- A console close on Windows ends a JVM host with `0xC000013A` before its stop completes.
  ASP.NET Core does the same, so this is recorded in the
  [worker guide](website/docs/journeys/worker.md#stop-a-running-worker) and the
  [parent guide](website/docs/journeys/parent.md#take-the-signals-of-your-process) and
  not changed.

### Where it ran (rule 3)

Each row ran on 2026-12-31 with no failure. No macOS machine is at hand, so CI is the
only evidence for macOS, and for Windows and Linux on x64.

| Check | Windows ARM64 development machine | Linux ARM64 under WSL (Ubuntu 26.04) |
| --- | --- | --- |
| `signalrCompatJVM` | 87, the leaf with the parent that ignores the signals does not run there | `RunnerTest` 29, with that leaf for SIGINT and SIGTERM |
| `signalrCompatJS` on Node.js | 55 | In CI |
| `acceptance`, with the two `@j35.signal` scenarios | 33 | In CI |
| `scala-cli test scripts/ci` | 23, with the leaf that reads the matrix of the job | In CI |
| `ConsoleEvents check` | 3 of 3 checks, three times | Does not run there: the program ends with 2 |
| Every JVM project of `mise run test:jvm` | 1,722 tests in 32 projects | In CI |
| Every Scala.js project of `mise run test:js` | 1,605 tests in 30 projects | In CI |
| `mise run check:signalr`, each run | 16 of 16 pairs, 3 of 3 silent runs, 3 of 3 signal runs, 3 signal runs not run | 16 of 16 pairs, 3 of 3 silent runs, 6 of 6 signal runs |

Both suite runs used the ASP.NET Core runtimes 10.0.16 and 11.0.1 and Node.js 24.14.1, and
the task added `--require-signal-runs` with its system by itself. On Windows our hub gave
`signal-reconnect-after-close` and each ASP.NET Core hub `signal-reconnect-after-loss` for
Ctrl+C, and each server ended with 0, as on Linux for SIGINT. The Linux run was before
the changes of the review below, and the Windows run after them.

CI ran the suite on the three systems for pull request #87 on 2026-12-31, at the commit
`76ba706`, which holds the changes of the review. These are the first runs on macOS and
on x64. Since then the owner asked that no pull request waits for the machines of macOS
and Windows unasked: a pull request runs the suite on Linux, the labels
`ci:signalr-macos` and `ci:signalr-windows` add the other two, and `main` runs them each
night. The jobs of that day were:

| Job of CI | Result |
| --- | --- |
| `SignalR peers (ubuntu-latest)`, Linux x64 | 16 of 16 pairs, 3 of 3 silent runs, 6 of 6 signal runs, with `--require-signal-runs linux` |
| `SignalR peers (macos-latest)`, macOS ARM64 | 16 of 16 pairs, 3 of 3 silent runs, 6 of 6 signal runs, with `--require-signal-runs macos` |
| `SignalR peers (windows-latest)`, Windows x64 | `ConsoleEvents check` 3 of 3, then 16 of 16 pairs, 3 of 3 silent runs, 3 of 3 signal runs, 3 signal runs not run, with `--require-signal-runs windows` |
| `macOS JVM and acceptance`, selected with `ci:macos` | Passed. It runs `mise run test:jvm`, which holds `signalrCompatJVM/testFull` with the leaf of the parent that ignores the signals. The line of that leaf was not read from its log |
| `Linux JVM and acceptance`, `Build and check docs` and the other jobs | Passed: 18 checks in all, none failed |

Mutations, each caught by the named test or check and then taken back:

| Mutation | Caught by |
| --- | --- |
| Windows sends an interrupt with `kill` | `CompatLaws` R169, `RunnerTest` R169 "Ctrl+C on Windows" |
| A terminate run has a plan on Windows | `ReportTest` R169 "Terminate runs on Windows" and "Only a terminate run on Windows", `CompatLaws` R169 |
| The system of the task is not compared with the one that the runner reads | `ReportTest` R159 "Signal runs that are required", `CompatLaws` R169 |
| A run that the runner refused is reported as not run | `ReportTest` R159 "Signal runs that are required" |
| A run that the runner refused leaves the exit code at 0 | `ReportTest` R159 "Signal runs that are required" |
| The name `Mac OS X` is not read as macOS | `ReportTest` R159 "Host that is not Linux" |
| macOS has no way to send a signal | `CompatLaws` R169, `ReportTest` R159, `RunnerTest` R159 |
| A server starts without `perl` on Linux and macOS | `RunnerTest` R159 "a signal run starts its server with default signals" |
| `perl` leaves both signals ignored, or sets only SIGINT back | `RunnerTest` R169 "Server whose parent ignores the interrupt" (Linux) |
| A server starts without `ConsoleEvents host` on Windows | `RunnerTest` R169 "Ctrl+C on Windows" |
| The launch through `host` loses the directory or the environment of the server | `RunnerTest` R169 "Ctrl+C on Windows" |
| The sender gets its arguments in another order | `RunnerTest` R169 "Ctrl+C on Windows" |
| `--require-signal-runs macos` is read as Linux | `RunnerTest` R149 R158 (the arguments) |
| `--pins` takes any word as a system | `RunnerTest` R149 R158 (the arguments) |
| `host` does not turn Ctrl+C on | `ConsoleEvents check`: `ctrl-c-reaches-the-program`, the sender ends with 7 |
| `host` sends to its own console | `ConsoleEvents check`: `ctrl-c-reaches-the-program`, the host does not end |
| `host` does not wait for its own handler | `ConsoleEvents check`: `ctrl-c-reaches-the-program`, the host ends with `0xC000013A`, 3 of 3 runs |
| The job does not end its processes | `ConsoleEvents check`: `end-of-the-host-ends-the-program` |

### What the review found

An independent review of the change found no fault of the first rank. What it changed:

- The design still described a server that starts suspended and then joins the job. The
  design now describes the one call of the code.
- The leaf with the parent that ignores the signals slept one second in place of waiting
  for the program, and covered SIGINT only. It now waits for a line of the program and
  covers both signals.
- The last line of a report counted a run that the runner refused as "not run" while the
  task ended with 1. It now counts it as failed.
- The feature had no guard for its `@j35.signal` scenarios, and the task left the signal
  runs out without a word on a system that it does not know. The acceptance test now
  counts the scenarios, and the task fails on such a system in CI.
- Two senders at once give a server two events. The runner starts one for each run, and
  the console program now says so.

Not proven here: a terminate run on Windows, a run for SIGQUIT or Ctrl+Break, and two
senders for one host. macOS has the runs of CI above and no other. The leaf with the
parent that ignores the signals runs on macOS only in the job `macOS JVM and acceptance`,
which the label `ci:macos` selects.

Parity of `signalr-compatibility` stays `partial`. The open points are the 24 pairs of
the source against sixteen here, a second server, the terminate runs on Windows, and the
scenario name of J3.4.

## J3.6 — the client on Scala Native

The source has a native client and runs its native pairs on Linux and macOS. This slice
gives `moon-lander-signalr-client` a network on Scala Native: the new module
`moon-lander-signalr-client-net` with `KyoNetTransport` for Linux. The suite gets three
pairs (`ours-native`, `aspnet10-native`, `aspnet11-native`) and the silent run
`silent-native`, so it has nineteen pairs and four silent runs. The
[module guide](website/docs/modules/signalr-client-net.md) tells how to link a program,
and the [network guide](website/docs/journeys/signalr-network.md#the-client-transport-on-scala-native)
how the transport behaves.

### Where the client runs

| System | The client | The suite |
| --- | --- | --- |
| Linux | Runs, on `epoll` | The four native runs run |
| macOS | Refuses negotiate and the open with the cause `UnsupportedNetBackend`, and makes no connection | The four native runs are not run, with Kyo issue 2283 as the reason |
| Windows | Does not link: `kyo-net` has no Scala Native backend there, and its C sources need `sys/socket.h` | The four native runs are not run, with the reason |

A run that did not run is not counted as passed. `--require-signal-runs` of J3.5 is now
`--require-runs`, because it names the system for the native runs too.

**macOS.** The published `kyo-net_native0.5_3` 1.0.0-RC7 holds stubs in the place of its
`kqueue` bindings, because Kyo generates them on Linux, which has no `sys/event.h`. So no
Scala Native program opens a connection on macOS with it. The program of this port links
there with the OpenSSL of Homebrew, and then each connection fails. This is
[getkyo/kyo#2283](https://github.com/getkyo/kyo/issues/2283), and
[getkyo/kyo#2292](https://github.com/getkyo/kyo/pull/2292) is open for it. The owner
decided on 2027-01-01 to ship the client for Linux and to add macOS with the Kyo release
that holds the fix. The client refuses macOS by itself and does not ask `kyo-net`, so a
new version of Kyo cannot turn macOS on with no evidence here. To turn it on, change
`NetHost.transport`, `ClientPlan.of`, the link condition in `build.sbt` and the tests that
name macOS, and run the suite there.

**Windows.** [Issue 99](https://github.com/moonrockz/moon-lander-scala/issues/99) tracks
it. The source has no native pairs on Windows.

### The network backend

`kyo-net` prefers `io_uring` on a Linux machine that has it. A close there keeps the
descriptor of a connection whose peer does not read: with 8 MiB queued it was still open
after 3 seconds in 3 of 3 runs, and `epoll` freed it within 300 ms in 3 of 3. So the
client takes `epoll`. `kyo-net` chooses one time for a process, and a program can have
used it before, so the rule has three parts (R613):

- When nothing chose a backend, the client names `epoll` before `kyo-net` loads.
- When `kyo-net` read its name already, that name decides. Where it read none, `io_uring`
  decides: if it can run on this machine or the process holds one, the client refuses.
- A refused name does not load `kyo-net`.

`judge` is the pure rule, and a table tests it. Each case of R613 needs a process of its
own, so the native client program has a self-check, `mise run check:signalr-backend`, with
expected outcomes that are written down and do not come from `judge`. CI runs it on a
machine with a ring and on one without.

### Differences from the source

- macOS has no native run yet (see above).
- The module is one of its own. `kyo-http` and `kyo-net` bring C sources that need
  OpenSSL, and a program that uses the connection core only must not get them.
- The trusted certificates on Scala Native are the files of OpenSSL and of the system, and
  `SSL_CERT_FILE` and `SSL_CERT_DIR` add to them (R154).
- The suite still has no server on Scala Native. It is the next slice, and with it the 24
  pairs of the source.

### Where it ran (rule 3)

Each row ran on 2027-01-01 with no failure.

| Check | Windows ARM64 development machine | Linux ARM64 under WSL (Ubuntu 26.04) | CI |
| --- | --- | --- | --- |
| `signalrClientNetNative` | Does not link there | 17 | Linux x64 in the job `Scala Native (protocols)`; macOS ARM64: 9, with the refusal in the place of the cases that connect |
| `signalrCompatNative` | Does not link there | 58 | Linux x64 in the same job; macOS ARM64: 58 |
| `mise run check:signalr-backend` | Not for this system | 3 of 3 with a ring, 3 of 3 without | Linux x64: 3 of 3 with a ring, 3 of 3 without |
| `mise run check:signalr` | 16 of 16 pairs, 3 of 3 silent runs, 3 of 3 signal runs; 3 signal runs and 4 native runs not run | `ours-native` and `silent-native`: 19 scenarios and 3 checks | Linux x64: 19 of 19 pairs, 4 of 4 silent runs, 6 of 6 signal runs. macOS ARM64: 16 of 16, 3 of 3, 6 of 6, and 4 native runs not run |
| `mise run test:jvm`, with `acceptance` | 1,935 tests in 33 projects | | Linux x64: 1,865 in 32 projects, before the merge of #96 and #98 |
| `mise run test:js` | 1,804 tests in 32 projects | | |
| `mise run test:native:protocols` | 841 tests in 15 projects, without the two that do not link, before that merge | | Linux x64: 915 in 17 projects, before that merge and without the last test of `NetHostTest` |

The CI run is 53149420036 at the commit `c4bdaca`. In it `ours-native` passed 19 scenarios,
`aspnet10-native` 17 and `aspnet11-native` 18, as the JVM pairs do. The macOS tests of the
two Scala Native projects ran on a branch for this purpose, last in run 53158455821.
No job of CI repeats them, because the macOS machines are few.

### Mutations

Each was caught by the named test or check and then taken back:

| Mutation | Caught by |
| --- | --- |
| The client accepts `io_uring` | `check:signalr-backend --ring ready`: `after-http` and `io-uring` |
| The probe of the ring always says no | Not a fault of its own: `after-http` is still refused, because the process holds a ring |
| A project is missing from the Scala Native list of a task | The CI contract in `scripts/ci`, "every Scala Native project runs in exactly one half" |
| A native run has a plan on macOS | `CompatLaws` R614, `ReportTest` R614 "macOS", the `@j36.report` scenario for macOS |
| macOS gets the reason of Windows | `CompatLaws` R614, `ReportTest` R614 "macOS", the same scenario |

### What the reviews found

An adversarial review of the proposal found that it did not hold at first. What it
changed, before any code:

- The design judged one name in each case. A program that used `kyo-http` first would
  have run on `io_uring`. The rule now knows which name decides.
- The design said that a program can limit its trust with `SSL_CERT_FILE`. It cannot: the
  variable adds certificates only.
- The self-check took its expected outcomes from `judge`, which it tests. They are
  written down now.
- Two cases of R613 would never have run in CI, because that job has liburing. The
  self-check now runs in two jobs.
- A refused native run would have been counted as a signal run. Native runs have a type
  and a count of their own.

An independent review of the code gave 14 findings. All are closed:

- The backend name was a `String`, and `judge` took a name that `kyo-net` no longer read.
  The name now has a type, and a state says which one decides.
- The exit code of the self-check was an `Int`, so a failed case could end with 0. The end
  of a program is an enum now.
- The self-check passed its HTTP case when no HTTP call had happened. It now proves the
  call first.
- The probe of the ring can say no when the process reached a limit. A ring that the
  process holds now decides too.
- TLS on macOS had no evidence. The client does not run there now.

### What is not proven

- musl and a Linux system other than Ubuntu.
- A limit of locked memory that makes the ring probe fail on an old kernel. The check of
  the rings that the process holds covers it by design, and no such machine ran it.
- A failed TLS handshake leaves its TCP connection open, as on the JVM (J3.3 stage A).

`signalr-client` and `signalr-compatibility` stay `partial`. The open points are the
native client on macOS, the 24 pairs of the source against nineteen here, a second server
on Scala Native, the terminate runs on Windows, and the scenario name of J3.4. A native
client on Windows would go further than the source.

## J3.7 — the server on Scala Native

The server of the source runs as a native program, and its suite runs each client against
it. This slice gives `moon-lander-signalr-server` a listener on Scala Native: the new
module `moon-lander-signalr-server-net` with `HubServer` and `HubHosting` for Linux. The
suite gets eleven pairs (`native-hub-…`) and two signal runs (`signal-int-native-hub`,
`signal-term-native-hub`), so it has thirty pairs, four silent runs and eight signal runs.
Each of the 24 pairs of the source has a counterpart. The
[module guide](website/docs/modules/signalr-server-net.md) tells how to link a program,
and the [network guide](website/docs/journeys/signalr-network.md#the-listener-on-scala-native)
what a server needs.

| Requirement | Evidence |
| --- | --- |
| R129, R144 on both targets | `HubServerContract` and `HubHostingContract` in `modules/signalr-server/.jvm-native`, run by the JVM and by `signalrServerNetNative` on Linux, and `LiveSignalRNetworkTckTest` on both |
| R670, the backend | `NetBackendTest`, and `mise run check:signalr-backend` with a bind in each case and the new case `server-first` |
| R671, memory | `ServerHostTest`, `HubServerTest` of Scala Native, and the loads `sessions` and `messages` of `mise run check:signalr-load` |
| R672, pending connections | A law against a model that looks at each entry, a case with 200,000 entries in `RequestTest`, and the load `negotiations` |
| R146, R159, R169, R614 | `CompatLaws`, `ReportTest`, `RunnerTest`, and the runs below |

### What the pairs did not show

A trial server passed each test and each pair, and ran out of memory after 3,888
connections with a heap of 1 GB. There were two causes, and the trial and the review of the
design each found one:

- **Cancelled timers.** `Clock.live` of Kyo keeps a cancelled timer until its time. The
  collectors of Scala Native do not move objects, so one small object that lives keeps the
  memory around it from use. 50,000 cancelled timers held 1,185 MB, and 109 MB with a clock
  that drops them at once. The listener binds with such a clock (`ServerHost.clockFor`).
- **A walk over each pending connection.** `Negotiations.expire` looked at every pending
  connection for each negotiate request and each connect request, on every target. The JVM
  server of J3.2 had this fault too: its work for one request grew with the number of the
  others. The registry now keeps the pending connections in the order of their time.

The load run is the check for both. Each load failed without its cure:

| Load | Limits | With the cures | Without its cure |
| --- | --- | --- | --- |
| `sessions`, 10,000 | 512 MB, 100 seconds | 196 MB. Passes at 256 MB too | Ended at 1 GB after 2,675 |
| `messages`, 100,000 | 512 MB, 80 seconds | 255 MB. Passes at 256 MB too | Ended at 1 GB after about 26,000 and 34,000 |
| `negotiations`, 30,000 | 4 GB, 30 seconds | 10 to 14 seconds, 1.9 GB. Passes at 2 GB too | 61 seconds |

These are numbers of the CI machine (runs 53260623168 and 53262875185). Each limit has a
factor of two to each side.

A pending connection costs about 50 KB on Scala Native. A limit of 1 GB is not enough for
30,000 of them in each run: one of seven ended after 20,598. The guide tells an operator to
limit the rate of these requests. The layout of the registry makes no difference here: four
of them gave the same spread.

### Differences from the source

- The server runs on Linux only. macOS waits for
  [getkyo/kyo#2283](https://github.com/getkyo/kyo/issues/2283), and Windows has no backend
  ([issue 99](https://github.com/moonrockz/moon-lander-scala/issues/99)). `bind` refuses
  macOS and takes no port.
- The second server of the source runs on wasm, and the second one here on the JVM.
- The choice of the backend moved to `moon-lander-signalr-net`, which has no public type.
  `kyo-net` chooses one time for a process, so the client and the server must not have a
  rule each.

### Where it ran (rule 3)

Each row ran on 2027-01-02 with no failure.

| Check | Windows ARM64 development machine | Linux ARM64 under WSL | CI, Linux x64 |
| --- | --- | --- | --- |
| `signalrNetNative`, `signalrServerNetNative` | Do not link there | 6 and 50 | In the job `Scala Native (protocols)` |
| `mise run check:signalr-backend` | Not for this system | 4 of 4 without a ring | 4 of 4 with a ring, 4 of 4 without |
| `mise run check:signalr` | Not run for this slice | Not run to its end: the machine ran out of memory | 30 of 30 pairs, 4 of 4 silent runs, 8 of 8 signal runs |
| `mise run test:jvm`, with `acceptance` | 2,373 tests in 36 projects | | The job `Linux JVM and acceptance` |
| `mise run test:js` | 2,209 tests in 35 projects | | |
| `mise run test:native` | | | 2,258 tests in 37 projects |

The suite and the Scala Native tests of CI are of run 53259502918. Later commits changed
the load run, its texts and a merge of `main`.

### What the review found

An independent review of the code found one fault of the first rank and three of the
second. Each is corrected:

- The registry kept its keys in a queue and left the key of an attached connection in it.
  One abandoned negotiate request then held the keys of each later connection. The order
  now holds pending connections only, and an entry is either pending or attached.
- The load run could pass with steps missing, when a client thread ended with an error.
  It now counts the steps.
- The numbers of steps and of clients were two plain integers that could be exchanged.
- The arguments of the load run had no test.

### Mutations

| Mutation | Caught by |
| --- | --- |
| The clock of the listener keeps cancelled timers | `sessions` and `messages` of `check:signalr-load` |
| A request looks at each pending connection | `negotiations` of `check:signalr-load` |

## J4.1 — Authorization evidence

The [authorization journey](website/docs/journeys/authorization.md) ports the pinned
`pkgs/core/authorization` engine and `tests/authorization-acceptance` boundary checks at
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. These are local Scala proofs outside the locked
33-case MoonSpec kit (`conformance/lock.json`).

| Pinned source under `pkgs/core/authorization` & `tests/authorization-acceptance` | Scala evidence (JVM, JS, Native + JVM BDD) |
| --- | --- |
| `names.mbt`, `provider.mbt`, `provider_test.mbt` | R130–132 in `AuthUnitTest`, `AuthLaws`, `AccessProviderContract`, and `SignInProviderContract` cover all 12 opaque identifiers, RFC 6749 `Scope`, exact `Kind`, compile-time `Identity` vs `Access` separation, contravariant Kyo providers, atomic `Profile.fromVerified` JSON mapping, and zero-leakage diagnostics. |
| `policy.mbt`, `decision.mbt`, `policy_wbtest.mbt`, `laws_wbtest.mbt` | R133–137 in `AuthUnitTest`, `AuthLaws`, and `AuthPolicyContract` cover acyclic implication diamonds, two-pass same-tenant resource hierarchies, iterative 5,000-node stack safety, deterministic UTF-16 `GrantId` single-witness selection, all 13 `Reason` precedences, delegated `Agent`/`Service` actor vs grantor isolation, and safe `Decision` audit evidence. |
| `embedded_wbtest.mbt`, `worker_wbtest.mbt` | R138 in `AuthUnitTest` (`AuthGuard`) and `authorization.feature` (`AuthSteps`) verify lazy zero-effect enforcement across `moon-lander-hosting`, `moon-lander-mediator`, `moon-lander-actors`, request-supplied target checks, live policy revocation on queued work, and Kyo virtual-time mid-stream expiry. |

Documented Scala divergences and remaining parity scope:

1. **Timestamps & provider effects:** Scala models Unix seconds with zero-allocation `opaque type EpochSecond = Long` (with overflow-safe `EpochSecond.fromInstant` via `toJava.getEpochSecond`) and contravariant Kyo provider traits `SignInProvider[-S]` / `AccessProvider[-S]` plus `AuthGuard` boundary helpers.
2. **Typed claim helper & `CanEqual`:** In addition to `Profile.fromVerified` over `kyo.Structure.Value` (decoded via `kyo-schema-json`), Scala provides `Profile.fromVerifiedTyped` over immutable `Set`s enforcing the same profile and interval checks, with redacted `Access`/`Policy` `toString` and `CanEqual` instances.
3. **Open scope (`partial`):** Concrete HTTP OIDC PKCE sign-in clients, Ed25519/JWT cryptographic verifiers, OAuth 2.0 introspection transports, and SignalR hub admission/stream integration (`admission_wbtest.mbt`, `hub_wbtest.mbt`, deferred to J3.3 `signalr-authentication`) remain outside J4.1, so `authorization` stays `partial` in [openspec/port.yaml](openspec/port.yaml).

## J4.2 — OpenRPC documents evidence

The [OpenRPC journey](website/docs/journeys/openrpc.md) ports the pinned `pkgs/openrpc` library
(`openrpc-documents`) at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. These are local Scala proofs
outside the locked 33-case MoonSpec kit (`conformance/lock.json`).

| Pinned source under `pkgs/openrpc` & `tests/openrpc-acceptance` | Scala evidence (JVM, JS, Native + JVM BDD) |
| --- | --- |
| `json/number.mbt`, `json/parse.mbt`, `json/write.mbt`, `domain/types.mbt` | R160–163 in `OpenRpcUnitTest`, `OpenRpcLaws`, `OpenRpcCodecContract`, and `openrpc.feature` cover `DocumentVersion` (`1.3.2`/`1.4.x`), exact arbitrary-precision `JsonNumber` with zero-mantissa short-circuiting and `maxNumberLength`, duplicate-free `JsonValue.Obj`, strict iterative RFC 8259 CST with duplicate decoded key spans, ownership-checked value-only `replaceValue`, UTF-16 canonical writing, unpaired surrogate rejection, and bounded fallible `Structure.Value` interop. |
| `schema/model.mbt`, `schema/pattern.mbt`, `schema/validation.mbt`, `reference/schema_index.mbt`, `reference/resolution.mbt` | R164–166 in `OpenRpcUnitTest`, `OpenRpcLaws`, `OpenRpcReferenceContract`, and `openrpc.feature` cover draft-07 schema-document validation, 4-URI dialect gating (`UnsupportedDialect`/`Incomplete`), draft-07 `$ref` sibling short-circuiting, literal-data isolation (`default`/`const`/`enum`/`examples`/`x-*`/error `data`), explicit `validateSchema`, RFC 3986 §5.2 resolution, single-pass UTF-8 fragment percent-decoding, RFC 6901 pointers, plain-name `$id` anchors, recursive schemas, and explicit zero-I/O `ResourceSet` boundaries. |
| `normative.mbt`, `artifact.mbt`, `artifact.generated.mbt`, `validation.mbt` | R167–168 in `OpenRpcUnitTest`, `OpenRpcValidationContract`, and `openrpc.feature` cover all five facets (`Model`, `SchemaDocument`, `References`, `Normative`, `Artifact`), exact 1.3.2 vs 1.4.x field tables and required rules (non-downgraded 1.3.2 `Link.name`, 1.4.x `Example.name`/`value`, 1.3.2-only normative `ComponentKey`), pruned pinned 1.3.2/1.4 metaschema evaluation, frozen 3-item `Discrepancy` downgrades, upstream deterministic finding ordering, pre-truncation `Failed` preservation under `maxFindings`, non-BMP UTF-16 spans, and profile-gated `ValidatedDocument`. |

Documented Scala divergences and remaining parity scope:

1. **Zero `ujson`, zero `kyo-core`:** `moon-lander-openrpc` depends only on `moon-lander-core` and `kyo("kyo-schema-json")`, providing bounded fallible iterative conversion (`JsonValue.toStructureValue` / `JsonValue.fromStructureValue`) to Kyo's `Structure.Value` alongside its own exact-number RFC 8259 JSON + CST layer.
2. **Pluggable `OpenRpcDriver` & `Test[Any]` TCKs:** `moon-lander-openrpc-tck` defines `Test[Any]` black-box contracts parameterized by `OpenRpcDriver` so alternate implementations can run the full conformance kit without requiring `Async`.
3. **Open scope (`partial`):** External Ajv qualification harness, full generated ECMA-262 Unicode General Category / Script property-name tables (basic `\p{...}` syntax is checked cross-platform), and `openrpc-rollout` (publication pipeline, public-registry consumers, Smithy migration) remain outside J4.2, so `openrpc-documents` is `partial` and `openrpc-rollout` stays `not-started` in [openspec/port.yaml](openspec/port.yaml).

## J4.3 — Notebooks evidence

The [notebooks journey](website/docs/journeys/notebooks.md) ports the four pinned `pkgs/notebooks`
capabilities (`dib-source-roundtrip`, `configured-dib-codec`, `notebook-file-trees`,
`notebook-source-conversion`) at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. These are local Scala
proofs outside the locked 33-case MoonSpec kit (`conformance/lock.json`).

| Pinned source under `pkgs/notebooks` | Scala evidence (JVM, JS, Native + JVM BDD) |
| --- | --- |
| `navigation.mbt`, `cell.mbt`, `mime_query.mbt`, `metadata.mbt` | `NotebooksUnitTest`, `NotebookLaws`, `NavigationContract`, and `notebooks.feature` cover iterative `Cursor` / `Node` / `NodePath` / `Control`, heterogeneous `CellView`, case-sensitive `MimeTyped` lookup, exact RFC 8259 `JsonNumber` / `JsonCodec`, and bounded `Structure.Value` interop. |
| `dib/model.mbt`, `dib/codec.mbt`, `dib/configured.mbt`, `dib/navigation.mbt` | R170–R175 in `NotebooksUnitTest`, `NotebookLaws`, `DibCodecContract`, and `notebooks.feature` cover `Normalized` vs `Lossless` framing (including issue #109 empty cells, blank boundary lines, and BOM), nested `kernelInfo` / `polyglot_notebook` / `dotnet_interactive` namespaces, protective `#!meta` header emission, `UnrepresentableSource`, open `KernelDescriptor`, and immutable `Codec`. |
| `nbformat/*.mbt`, `files/model.mbt`, `files/conversion.mbt`, `files/dib/format.mbt`, `files/ipynb/format.mbt` | R176–R179 in `NotebooksUnitTest`, `NotebookLaws`, `TreeFormatContract`, and `notebooks.feature` cover `nbformat` v4.0–4.5+ metadata/cell/output validation and unknown preservation, all six `TreePath` rules, `FileTree` parent inference and collision checks, DIB `#!file`/`#!tree` projection with quoted paths, Jupyter VFS v1, and `FileTrees.convertTree`. |
| `conversion/conversion.mbt` | R180–R183 in `NotebooksUnitTest`, `ConversionContract`, and `notebooks.feature` cover `Converter.toJupyter` and `Converter.toDib`, unused-default `kernelspec` short-circuiting, `kernelspec` -> `language_info` fallback, `LossPolicy.Reject` (`NonEmptyChunk[Loss]`) vs `LossPolicy.SourceOnly`, `UnsupportedCell`, and `UnrepresentableSource` precedence over `Lossy`. |

Documented Scala divergences and remaining parity scope:

1. **Zero `ujson`, zero `kyo-core`, zero host I/O:** `moon-lander-notebooks` depends only on `moon-lander-core` and `kyo("kyo-schema-json")`, delegating JSON parsing and encoding directly to `kyo.Json` (`kyo.Structure.Value`) with duplicate-key, Unicode-scalar, and explicit depth/node/number bounds validation alongside zero-cost opaque domain types (`KernelName`, `AliasKernelName`, `LanguageName`, `CellIndex`, `LineNumber`, `CellId`, `CellName`, `TreePath`, `MimeType`, `AttachmentName`, `DirectiveName`, `JsonPath`, etc.).
2. **Typed error ADTs & Kyo `Abort` helpers:** Every fallible boundary returns a closed `Result[E, A]` ADT (`dib.FormatError`, `nbformat.FormatError`, `TreeError`, `DibTreeError`, `IpynbTreeError`, `TreeConversionError[E1, E2]`, `ConversionError`) with companion `*Kyo` methods returning `A < Abort[E]`.
3. **Open scope (`partial`):** Non-JSON DIB document metadata codecs (`#!meta yaml`, `#!meta toml`, `#!meta ion`) are outside J4.3—those header markers remain reserved in `KernelName` validation and in-cell header protection, and return `FormatError.UnsupportedMetadataFormat` when encountered as a document header—so all four `J4-notebooks` capabilities are recorded as `partial` in [openspec/port.yaml](openspec/port.yaml).
