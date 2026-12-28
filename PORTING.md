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
   Moon-Lander owns them. A capability can be `ported` with no shared case, and a shared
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
| **J2** | Compose in-process messaging, typed actors, and `eventing-scala` bridges | `mediator` (+ TCK), `actors` (+ TCK), `eventing` (+ TCK) | [J2.1 typed mediator](website/docs/journeys/mediator.md), [J2.2 typed actors](website/docs/journeys/actors.md), [J2.3 actor work](website/docs/journeys/actor-work.md), [J2.4 eventing](website/docs/journeys/eventing.md), [J2.5 shared cases](website/docs/journeys/messaging-parity.md) and [J2.6 mediator parity](website/docs/journeys/mediator-parity.md) available. |
| **J3** | Host & connect real-time hubs with SignalR wire compatibility | `hubs`, `signalr`, `signalr-server`, `signalr-client` (+ TCK) | [J3.1 SignalR JSON protocol, payload codecs, and typed hubs](website/docs/journeys/signalr.md) and [J3.2 hub server, typed client, and authentication](website/docs/journeys/signalr-network.md) available (JVM listener and client transport; cores on JVM, Scala.js and Scala Native). The peer matrix remains planned for J3.3. |
| **J4+** | Independent ecosystem slices: Authorization, Plugins (+ TCK), OpenRPC (+ TCK), Notebooks, Sigstore (+ TCK) | `auth` (+ TCK), `plugins`, `openrpc`, `notebooks`, `sigstore` | [J4.1 authorization](website/docs/journeys/authorization.md) available; Plugins, OpenRPC, Notebooks, Sigstore planned |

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
| First reason survives another request or fault, late signal changes status | `engine_wbtest.mbt` lines 569, 726 and 779 | `OutcomeLaws`, `ServiceContract` R39, `WorkerProcessTest` |
| Timeout ends hook dispatch and retains signal status, usage or binding faults exit 2 | `shutdown_timeout_wbtest.mbt` lines 2 and 220, `run_wbtest.mbt` line 312 | `ServiceContract` R40 and `WorkerProcessTest` R42 |

The Scala tests use Kyo promises for asynchronous releases and virtual time
for the 99 ms and 100 ms observations. The upstream suite exercises its own
runtime. There is no paired virtual-clock boundary or Kyo supervision case in
the pinned report. Linux JVM process tests qualify only the worker on the
pinned JDK. See J1.7 below for enclosing controls.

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
| Idle timer polling, a parent flag and a late signal are observable without a current task. | `foreign_probe.js_wbtest.mbt` lines 9, 25 and 49 | `ForeignCallbackTest` uses a real Node timer and two Scala.js workers. The observed hook reasons and statuses are Signal(Interrupt) with 130 and Signal(Terminate) with 143. `ForeignThreadTest` separately covers JVM polling. |
| Finalization precedes one completion. A late signal can change only the final code. | `console/console_wbtest.mbt` | `EnclosingContract` R47–R48, including TERM during drain (143, 143) and during completion (0, 143) |
| Help, usage and configuration failure bypass services. | `configuration.mbt` lines 204–228 and `run.mbt` lines 140–165 | `ConfiguredHostTest` exercises returning JVM launch with and without pending Interrupt. |

Kyo virtual time qualifies the 49/50 ms watcher boundary, service expiry
and bounded log close independently. There is no paired upstream
virtual-clock, per-sink uncertainty or Kyo scope-drain trace in the shared
kit. The Node worker evidence does not qualify browsers. The external
reader leaves signal handling with the parent. Native process signal
installation and non-Linux worker escalation remain unverified.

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

1. **Per-sink timeout accounting:** Scala `LogClose.TimedOut` reports `SinkCounts(confirmed, lost, unsettled)` separately so callers distinguish confirmed destination failures (`lost`) from deadline-interrupted records (`unsettled`), preserving `confirmed + lost + unsettled == admitted`. Upstream folds abandoned records into `DestinationReport.undelivered`.
2. **Deadline freeze boundary:** Scala freezes `LogClose.TimedOut` at exact `limits.deadline` (preserving R47's virtual-clock boundary), whereas upstream adds up to 1,000 ms post-cancel grace (`500ms + 500ms`).
3. **Success predicate:** Scala `Delivery.successful` treats `failures`, `timedOut`, `full`, and `oversized` as unsuccessful (preserving existing host exit codes) while excluding `reentrant`; upstream `SessionReport::delivery_failed()` excludes all admission drops and retention failures.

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

- **Section path.** `LoggingSettings.bind` takes the path of the section, which starts each
  failure path. Before, each path started with `logging`.
- **Caller defaults.** The binder takes defaults. A present section keeps the default level,
  the category rules, the console, the files and each queue limit of the defaults for the
  keys that it does not set. Before, the binder had fixed defaults.
- **Unknown keys.** `UnknownKeys.Allow`, `Reject` and `RejectExcept(paths)`. Before, every
  unknown key failed.
- **Rules-only binding.** `LoggingSettings.bindRules` reads `level` and `categories` and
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
| `bind_session_settings(config, base_dir~, key~, defaults?, unknown~)` raises | `LoggingSettings.bind(section, base, path, defaults, unknown)(locate)` returns `Result` | The caller gives the node. Errors are values. |
| `bind_filter_rules(config, key~, default_level~)` | `LoggingSettings.bindRules(section, path, defaultLevel)` | The same. |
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
choice of formatter, and no file destination. The status changes when `logging-sinks` adds
one for each and `ObjectJsonFilesTest` passes there, or when the owner accepts the JVM-only
destination in writing.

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
slices. The log of the `Scala Native` slice prints no count for each project, so the Native
counts above come from the WSL run.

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

What stays open. `RollingWriter` in
`modules/lander/src/main/scala/moonrockz/lander/JvmLogging.scala` has its own copy of the
rules and does not call the plan. A reading of its code finds these differences. No test of
this slice runs the writer against the plan:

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

Also open in `logging-sinks`: the pinned scenarios about written files, the ownership marker
and its lock, a file destination for Scala.js and Scala Native, the console sink, the text
formats and the failure type of a session. `openspec/port.yaml` keeps `logging-sinks` at
`partial`.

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
| None | `RollingPolicy.dated` and `RollingPolicy.byteLimit`, visible only inside `moonrockz.lander` | The JVM writer reads them until it calls the plan. |
| Only the package makes a `RollingError` | The cases of `RollingError` and `StemRule` have public constructors | Scala enum cases. A test compares a failure with a value that it makes. |
| `SessionSettings::new(files=...)` rejects two equal file sets | `FileSettings(...)` is public, and `LoggingSettings` takes files only from the binder | The typed session settings belong to a later slice of `logging-sinks`. |

## Hosting, core and logging parity campaign

J1.13 is the first slice of a campaign to move seven J1 capabilities to `ported`, J1.14 is
the second, J1.15 is the third, J1.16 is the fourth and J1.17 is the fifth. The
table records a reading of the pinned specifications against `main` at `9057624`. The
counts are scenarios. They come from reading tests, not from a run, and some count a test
that runs on one target or asserts part of a scenario. Treat them as a plan and check each
one in its own slice.

| Capability | Pinned scenarios | Asserted by a test today | Main work left |
| --- | --- | --- | --- |
| `time-limits` | 25 | 25 after J1.13 | None. `ported` since J1.13. |
| `object-json-properties` | 10 | 10 after J1.16, one of them on the JVM only | A rolling file destination for Scala.js and Scala Native in `logging-sinks`, or the owner's decision below. |
| `logging-configuration` | 9 | 9 after J1.15 | None. `ported` since J1.15. |
| `logging` | 51 | 50 after J1.14. One has no Scala equivalent. | None. `ported` since J1.14. |
| `logging-sinks` | 59 | 25. J1.17 adds the 37 tests of the pure rolling package, which these scenarios do not count. | The JVM writer on the rolling plan, file and console sinks for Scala.js on Node and Scala Native, and a fuller failure type. |
| `enclosing-host-controls` | 27 | 22 | A `Quit` signal and signal installers beyond the Linux JVM. |
| `host-lifecycle` | 121 | 44 | The command line model, host environment inputs, a cross-target entry point and process adapters. |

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
  waits for `logging-sinks`. The recommendation is to wait.
- **The JVM writer and the rolling plan.** J1.17 lists eight cases where `RollingWriter`
  differs from the pinned plan, among them a new day when files of that day exist and
  retention when the active file is not among the newest files that are kept. The owner takes the plan in each case, or
  names the cases where the writer keeps its rule. The recommendation is the plan.
- **A log time outside 1970 to 9999.** The plan of J1.17 uses the nearest day. The JVM writer
  fails the write. Upstream cannot hold such a time. The owner picks one rule for both.
- **Whole numbers as `Double`.** A Scala `Double` that holds 3 prints as `3.0`. Upstream
  prints `3`. Accept the mapping (counts are `Int` or `Long`), or print a whole `Double`
  with no fraction, which also needs a JSON writer for nested values.
- **First or last write.** `ServicePlan.run` keeps the first application exit code and the
  first signal. Upstream keeps the last of each.
- **Command line.** Upstream requires subcommands, application options, `--version`,
  `--isolated`, `--project` and argument overrides. Port the argument model, or define a
  smaller one and record the rest as a difference.
- **Console and file text.** The Scala console line, escapes and context block differ from
  the upstream text formats.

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

Both capabilities remain partial. The Scala API uses immutable vectors and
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
outcome. A failed actor leaves siblings running. Async initialization, bounded async
cleanup, supervision, names, directories, receive programs, services, responders,
general destinations and topics remain open. Coordination, runtime events, scheduling,
workers and eventing bridges have separate entries. J2.5 pairs a counter example. Wasm, GraalVM Native Image and performance remain unqualified.

## J2.3 — Refresh a workspace board

The [board journey](website/docs/journeys/actor-work.md) combines four partial
bindings from the pinned actor packages. Scala owns these local contracts.
J2.5 pairs four examples. No Wasm, WasmGC,
process transport or GraalVM Native Image qualification is claimed.

| Source capability and pinned examples | Local evidence and limits |
| --- | --- |
| `actor-coordination`, `tests/actors-acceptance/coordination.mbt` | R90–93 cover checked IDs, bounded fan-out, all four policies, shared monotonic deadlines, cancellation and ordered map-reduce. External cancellation can return before the Kyo scope finishes draining. Tests await individual releases. |
| `actor-runtime-events`, `tests/actors-acceptance/events.mbt` | R94–96 cover opt-in observation, lifecycle order, rejected and discarded work, subscriber loss and scope exit. Read-only queues replace arbitrary destinations. No implicit child inheritance or Ion/JSON payloads. |
| `actor-scheduling`, `pkgs/actors/runtime/timer_test.mbt` and `keyed_timer_test.mbt` | R97–99 cover fixed and capped doubling delays, counts, backpressure, cancellation and stale keyed ticks with virtual time. No receive runner, global timer tie ordering or general destinations. |
| `actor-workers`, `tests/actors-acceptance/workers.mbt` | R100–103 cover fixed routes, bounded rejection, priority, cancellation, local session isolation, expiry and shutdown. No elastic or first-available dispatch, remote supervision, kill/exit protocol, backoff budgets, idle retirement, blocked admission, coalescing, named pools, progress, retries or heartbeat. |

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
and lists gaps. All remain partial pending evidence for each applicable
requirement and target. No paired difference surfaced in these examples.

## J2.6 — Distinguish mediator exits

The [requirement map](website/docs/journeys/mediator-parity.md) accounts for
14 immediate and 18 async headings. R254 pins the portable kit separately
from the MoonBit runner and framework. R255 pairs nested middleware and immediate
recovery. R256 distinguishes subscriber and call deadlines from cancellation
using entry signals and Kyo virtual time. R257 retains the previous 44 IDs and
adds six, giving 33 J1 and 17 J2 examples. Both mediator capabilities remain
partial. Scala uses one dispatch effect and explicit grouping. Wasm drivers
and exact representation equivalence remain outside the evidence.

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

Parity is partial. The HTTP/WebSocket server (`signalr-server`), the network client
(`signalr-client`), and HTTP credential extraction (`signalr-authentication`) are
covered by the J3.2 section below. Live ASP.NET Core `.NET 10`/`.NET 11` and
`@microsoft/signalr` compatibility runs (`signalr-compatibility`) remain `not-started`
for J3.3. No live peer execution or performance comparison is claimed.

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
| `pkgs/signalr/server/auth_test.mbt` | `SignalRAuthContract` R131–R135 cover the bearer header and the `access_token` query, the authenticator result, user addressing, hub policies, and redaction of tokens in events, failures and `toString`. `SignalRAuthContract`, `SignalRClientContract` and `HubRuntimeTest` R135 cover a text that the peer sends after the handshake: the server and the client replace each token of the connection in the error of a Close message, a Completion or an upload stream, and in the detail of a protocol violation. |
| `pkgs/signalr/client/client_native_test.mbt`, `calls_native_test.mbt`, `manual_clock_native_test.mbt`, `urls_test.mbt` | `SignalRClientContract` R136–R143, `ClientModelTest`, `MailboxTest`, `HubConnectionTest` and `KyoHttpTransportTest` cover start with and without negotiation, redirects, invoke, send, streams, client methods, cancellation, keep-alive and close on virtual time, the access token, and limits. |
| `pkgs/hubs/hosting/hosting_test.mbt` | `HubHostingTest` R144 covers a stop request that drains two connected clients and a bind failure that fails the start hook. |

`SignalRNetworkContract` runs one set of 19 cases through two fixtures: `MemoryNetwork`
on JVM, Scala.js and Scala Native, and `LiveNetwork` (a loopback `HubServer` and
`KyoHttpTransport`) on the JVM. `signalr_network.feature` runs six JVM scenarios over
loopback sockets.

| Part | JVM | Scala.js (Node) | Scala Native |
| --- | --- | --- | --- |
| Request, route and redaction values (`moon-lander-signalr`) | Run locally | Run locally | Compiled locally; run in CI on Linux |
| `HubEndpoint`, the codec and `ConnectionLoop` over an in-memory link | Run locally | Run locally | Compiled locally; run in CI on Linux |
| `HubConnection` over a scripted transport | Run locally | Run locally | Compiled locally; run in CI on Linux |
| The four TCK contracts over `MemoryNetwork` | Run locally | Run locally | Compiled locally; run in CI on Linux |
| `HubServer`, `HubHosting`, `KyoHttpTransport`, `LiveNetwork`, the acceptance feature | Run locally over loopback sockets on the NIO backend | No listener and no transport in this slice | No listener and no transport in this slice |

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
client of the wire tests writes and reads frames with the codec of this port; the
frame bytes of RFC 6455 in `WebSocketWireTest` and the `kyo-http` client in
`LiveNetwork` and the acceptance feature are the checks that do not share it.

Differences from the pinned MoonBit packages:

1. **Response type name:** `HttpReply` and `HttpReplyError` are `HttpResponse` and `HttpResponseError`.
2. **Connection limit:** a connection beyond the limit is closed at accept. The source makes it wait. `kyo-net` accepts through a callback and gives no way to pause.
3. **Request bounds:** a body is bounded at 64 KiB (`413`) and a head at 16 KiB (`431`). An HTTP/1.1 request without exactly one `Host` header gets `400`.
4. **Authenticator failure:** an unexpected failure of the authenticator gives `500`. Token text that `AccessToken` refuses gives `401` without a call of the authenticator.
5. **Hosted bind failure:** the host fault names the service and the phase. The address goes to `ServerEvent.BindFailed`, because `Fault.Hook` holds no address.
6. **Hosted drain:** `HubHosting.service` drains at the `Lifetime.Stopping` event of the host. It gives the drain report and the bound server to callbacks, because `moon-lander-hosting` has no logger dependency.
7. **Client handlers:** client methods are a value given before the start, so a server call cannot arrive before its handler.
8. **Start step timeout:** each step of a client start (negotiate, open, handshake) is bounded.
9. **Targets:** the listener and the client transport are JVM-only. The cores run on three targets. The `moonx` policy has no Scala equivalent; only "a failed bind names the address" is kept.
10. **Codec ownership:** the listener owns a minimal HTTP/1.1 and RFC 6455 codec over `kyo-net`, because the `kyo-http` server upgrades before a handler runs and so cannot refuse an upgrade with an HTTP status ([getkyo/kyo#2297](https://github.com/getkyo/kyo/issues/2297)).
11. **Names:** `RequestAdmission` (not `Admission`), because `kyo.Admission` exists. `ClientError.Protocol` is dropped and `ClientError.EncodeFailed` is added.
12. **Client stream items:** items of a server stream are buffered without a bound on the client.
13. **Negotiation identifiers:** weak entropy gives `500`. The WebSocket closes with code 1000 after the hub Close message.
14. **Policy failure:** a hub policy that throws gives `500`, as a failed authenticator does.
15. **Header values:** `HttpResponse.make` and `HttpRequest.parse` refuse a header value with a character beyond U+00FF, because a header is written as one byte for each character.
16. **Redirect token:** a redirect with no token keeps the token function of the program, as in the source and in the .NET and JavaScript clients, so the redirect host gets that token.

This slice also corrected six J3.1 defects in `moon-lander-hubs`. A cancelled
invocation was not interrupted, because `interruptDiscard` with no argument is only a
function value. A wait for the end of a session (`FramePipe.awaitClosed`) lost the
disconnect cause when the waiting fiber was interrupted. With more than one call at a
time, a second stream that waited for a slow client lost its wake-up and never ended.
The reader loop of a session kept about 100 bytes for each chunk it read until the
session ended. A client that read while its session closed could miss the last frame,
such as a handshake refusal, because the queue was checked for a frame and for its
close in two steps. One `HubRuntimeTest` case for R119 raced its own assertion.

Parity is partial. No Scala.js or Scala Native network evidence, no TLS, no CORS, no
automatic reconnect, no MessagePack, no Server-Sent Events and no long polling are
claimed. Live peer runs remain `not-started` for J3.3.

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
