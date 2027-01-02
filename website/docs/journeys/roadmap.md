---
sidebar_position: 1
---

# User Journey Roadmap

We deliver `moon-lander-scala` incrementally through complete vertical **user journeys**,
following Moonbase's user-journey delivery practice.

```mermaid
journey
    title Journey 1 — Build and run a configured, observable Kyo app
    section Author
      Define AppName and TimeLimit: 5: Developer
      Declare layered config and profiles: 4: Developer
      Attach structured logging and diagnostics: 4: Developer
    section Verify
      Run kyo-test property laws and TCKs: 5: Developer
      Run Cucumber-Scala user-journey specs: 5: Developer
    section Operate
      Start hosted app and drain gracefully on signal: 5: Operator
```

## Delivery Waves

| Wave | User Journey | Modules |
| --- | --- | --- |
| **J0** | Walking skeleton (sbt 2, Kyo, `kyo-test`, `cucumber-scala`, Docusaurus, Mission Control factory) | `core`, `acceptance`, `website/` |
| **J0.1** | Prioritize Scala CLI automation and pinned upstream conformance evidence | Repository scripts, CI and acceptance |
| **J1** | Build & run a configured, observable headless Kyo app | `core`, `diagnostics`, `config` (+ TCK), `logging`, `hosting` (+ TCK), `lander` |
| **J2** | In-process messaging, typed actors, and `eventing-scala` bridges | `mediator` (+ TCK), `actors` (+ TCK), `eventing`, `eventing-mediator`, `eventing-actors` (+ TCK) |
| **J3** | Real-time hubs & SignalR wire compatibility | `hubs`, `signalr`, `signalr-server`, `signalr-client` (+ TCK) |
| **J4+** | Authorization, Plugins (+ TCK), OpenRPC (+ TCK), Notebooks (+ TCK), Sigstore (+ TCK) | Dedicated modules per capability |

## J0.1 — Automate a checkout with the JDK

Scala CLI now runs CI selection, pass reuse and the aggregate gate.
Run `mise run lint:ci` for local fixtures and Kyo laws, and
`mise run test:acceptance` for the Cucumber-Scala retry scenarios.

Run `mise run tck:compare` to [compare portable cases](../architecture/testing-and-tcks.md#reference-comparison)
against the reviewed MoonSpec report from upstream. The hooks, full check,
comparison and local release preparation run without a MoonBit toolchain.

The [shared roadmap](https://github.com/moonrockz/moonbase/blob/main/kb/plans/scala-ports.md)
also plans a Scala port of Mission Control. J0.1 can use its existing
released binaries while that work proceeds.

## J1 — Operate a headless application

| Step | Journey |
| --- | --- |
| J1.1 | [Run a configured greeting](hello.md) |
| J1.2 and J1.3 | [Validate typed settings and select deployment profiles](check.md) |
| J1.4 and J1.5 | [Diagnose a failure and configure structured logs](observe.md) |
| J1.6 | [Run hosted services and handle graceful shutdown](worker.md) |
| J1.7 | [Embed and control a host](parent.md) |
| J1.8 | [Configure a browser app and log to its console](browser.md) |
| J1.9 | [Evaluate configuration and logging](qualification.md) |
| J1.10 | [Deliver logs safely under bounded sink overload](observe.md#delivery-and-failure) |
| J1.11 | [Harden mixed-format configuration and nested binding](check.md#combine-yaml-json5-and-toml-layers-j111) |
| J1.12 | [Optimize browser adoption cost and measure cold startup](qualification.md#what-acme-costs) |
| J1.13 | [Write a time limit](time-limits.md) |
| J1.14 | [Write and route a log event](log-events.md) |
| J1.15 | [Configure logging settings](log-settings.md) |
| J1.16 | [Read named log properties](named-properties.md) |
| J1.17 | [Plan the next log file](rolling-plan.md) |
| J1.18 | [Write rolled log files](file-writer.md) |
| J1.19 | [Write rolled files on Node.js and Scala Native](file-writer.md#write-to-a-file-set-on-nodejs-or-scala-native) |
| J1.20 | [Take the signals of your process](parent.md#take-the-signals-of-your-process) |

J1.9 provides a manual adoption guide, per-target contract evidence and
browser measurements. Its tools run only on explicit request. J1.10 hardened
bounded sink overload isolation, J1.11 closed mixed-format YAML/JSON5/TOML
precedence, display redaction, secret-reference isolation, ordered format
layers, nested binding, and Kyo `Schema` interop, and J1.12 cut Acme's
production Scala.js bundle by 90.1% raw / 84.3% gzip while adding reproducible
package attribution and cold startup measurement.

J1.13 starts the parity campaign for the hosting, core and logging
capabilities. It covers every requirement of the pinned `time-limits`
specification, and `time-limits` is the first capability marked `ported` in
`openspec/port.yaml`. `PORTING.md` states when a capability can change from
`partial` to `ported`. J1.14 does the same for `logging`: every pinned
scenario with a Scala equivalent has a test on the JVM, Scala.js and Scala
Native, and `logging` is `ported`. J1.15 covers
`logging-configuration` in the same way: the binder takes caller defaults, a
section path and a policy for unknown keys, and it resolves log directories
with one rule on each target. A logging failure now has the diagnostic code
`config.decode` or `config.validation`, where it had `config.control`.
`logging-configuration` is `ported`. J1.16
gives each scenario of `object-json-properties` a test with the upstream
values. That capability stayed `partial` until J1.19: the rolling file
destination ran on the JVM only, and Moon-Lander requires the file tests on
each target with a file system. J1.17 is the first slice of
`logging-sinks`: the file names,
the next file action and the retention selection are pure values with a
test for each test of the upstream `rolling` package. J1.18 is the second
slice: one file writer for each target follows the plan through a file
system port, with a test for each of the 17 upstream file tests, and the JVM
file destination is that writer over a JVM adapter. J1.19 is the third
slice: Node.js and Scala Native each have an adapter for a real directory,
and one suite writes rolled files through a session on the JVM, on Node.js
and on Scala Native. With it `object-json-properties` is `ported`.
`logging-sinks` stays `partial`, and the slices from J1.22 continue it. J1.20
covers
`enclosing-host-controls`: a run can take the signals of its process on the
JVM, on Node.js and on Scala Native for Linux and macOS, with Quit as the
third signal, and each pinned scenario has a test with its name. J1.21 adds
the console events of Windows on Scala Native, and that capability is
`ported`. J1.22 writes log files on Scala Native for Windows. J1.23 writes the
console log on Node.js and Scala Native too, and gives the console and the text
files the layout of Moon-Lander for MoonBit. J1.24 gives the report of a session
the failed operation, the file and the error text of each destination, and keeps
a failed deletion of an old file apart from lost records. J1.25 runs the
acceptance programs that have a log session and no host as processes on the
JVM, on Node.js and on Scala Native, and on Linux a JVM writer and a Scala
Native writer now stop each other. J1.26 connects a host to a log session on the
JVM, on Node.js and on Scala Native, so the log of a program has its last hook
and its fault before the process ends. J1.27 lets a host take
its log settings from a file and from options such as `--log-level` on each of
them, and sends real signals to the programs. A local scenario for each other
pinned scenario is the next part of `logging-sinks`, and `host-lifecycle`
follows.

## J2 — Compose in-process messaging

Start with [J2.1 — Route commands and events through a typed mediator](mediator.md).
Continue with [J2.2 — Run a typed counter](actors.md) for bounded admission,
request deadlines and scoped shutdown. [J2.3 — Refresh a workspace board](actor-work.md)
adds bounded coordination, runtime events, timers and fixed in-memory workers.
[J2.4 — Schedule a shipment from an order](eventing.md) connects a typed sender,
a decider actor and a hosted reactor through `eventing-scala`. All four journeys
include public TCKs for JVM, Scala.js and Scala Native.

[J2.5 — Compare messaging behavior across languages](messaging-parity.md)
introduced 11 examples on MoonBit JS and Scala JVM.
[J2.6 — Distinguish mediator exits](mediator-parity.md) adds six more,
including cancellation after a subscriber failure.
[J2.7 — Add audit to shipment notifications](mediator-composition.md) covers
compile-time handler selection and grouping. Both mediator capabilities are
ported with two accepted differences for the async mediator. Concurrent
subscribers can start in any order, and external interruption takes precedence
over cleanup errors. Sequential delivery and all failure reports retain
registration order.

[J2.8 — Run independent exports on available workers](available-workers.md)
adds fixed first-available dispatch, bounded producer waiting and separate
admission and request deadlines.
[J2.9 — Collect a workspace board](coordination.md) covers the pure gather
state machine, cleanup and ordered reduction. Actor coordination is ported.
[J2.10 — Trace missing orders](runtime-events.md) covers scoped actor
subscribers, parent and child lifetimes, dead letters and payload redaction.
Runtime events are ported. Only a send racing cleanup after close may
report rejection on either side of the end event.
[J2.11 — Poll and renew a session](actor-scheduling.md) covers ordered
virtual deadlines, admission, bounded cleanup and keyed timers. Scheduling is ported. Tests use
explicit completion signals when subsequent deadlines depend on handler work.
[J2.12 — Run a receive program in a test and an actor](receive-programs.md)
covers typed results, selective reads, wait budgets and deterministic scripts.
[J2.13 — Name actors and compose typed directories](named-actors.md) covers
checked actor names, monotonic lifetime addresses, explicit owner scopes with
atomic reservation and cleanup, and immutable typed directories with explicit
name conflicts.
[J2.14 — Build actor services, destinations, topics, and structured scopes](actor-services-topics.md)
adds automatic request responders, serialized heterogeneous services, typed
send-only destinations, scoped publish/subscribe topics, structured sibling
supervision, bounded cumulative cleanup, and full 90-scenario `actors` parity.
`actors` is ported.
[J2.15 — Scale supervised worker pools and route named services](elastic-workers.md)
adds supervised `ManagedPool`s (`ManagedWorkerPlatform`), per-slot restart
budgets and idle retirement, elastic scaling with portable unsigned 64-bit
rendezvous placement, safe membership handoffs with key fencing, full managed
bounded admission and deadlines, and isolated `ServiceDirectory` routing.
[J2.16 — Extend managed workers with coalescing, progressive replies, retries, and heartbeats](elastic-workers.md#opt-in-coalescing-of-waiting-reads-and-idempotent-retries-j216)
adds opt-in coalescing of equivalent waiting reads (`managedPoolWithCoalescing`),
ordered progressive partial replies (`ProgressivePool` / `ProgressiveSession`)
with authoritative post-terminal suppression, opt-in idempotent retry policies
(`WorkerRetryPolicy.Idempotent`, `callWithRetry`) keeping `NoRetry` default and
never retrying worker panics, and optional idle session heartbeats
(`HeartbeatSpec`, `ManagedSession.withProbe`) with full 43-scenario parity.
`actor-workers` is ported.
[J2.17 — Complete the eventing bridges](eventing.md) splits the bridges into
three modules and adds snapshots for decider actors, a receive program for
tests, one report for each projection end, and the log records of the source.
The four eventing capabilities are ported, and only the wasm-gc target is excluded.

## J3 — Host and connect real-time SignalR hubs

Start with [J3.1 — Speak SignalR JSON protocol and run a typed hub](signalr.md)
for `0x1E` framing, depth/size bounds, .NET Web-default payload codecs, typed hub
contracts, inspectable target addressing, in-memory Kyo `HubRuntime` sessions,
virtual-time keep-alive boundaries, and public cross-platform TCKs.

[J3.2 — Serve a hub over HTTP and connect a typed client](signalr-network.md)
gives the hub an address: negotiate and WebSocket upgrade through `HubEndpoint`,
a JVM listener (`HubServer`), bearer-token authentication and policies, and the
typed `HubConnection` client.

[J3.3 — Prove SignalR compatibility with real peers](signalr-compatibility.md)
runs one scenario list between the JVM and Scala Native servers of this port, its
JVM, Scala.js and Scala Native clients, and ASP.NET Core hubs, .NET clients and
`@microsoft/signalr`, for .NET 10 and .NET 11, with `mise run check:signalr`.
Its signal leg (J3.4) stops a hosted hub and the ASP.NET Core hubs with SIGINT
and SIGTERM: each ends with the exit code 0. The leg runs on Linux and macOS,
and with Ctrl+C on Windows (J3.5). The client (J3.6) and the listener (J3.7) for
Scala Native run on Linux. macOS waits for a Kyo release, and Windows remains
planned.

## J4-auth — Enforce authorization across boundaries

[J4.1 — Authorize report access across boundaries](authorization.md) adds
`moon-lander-auth` and `moon-lander-auth-tck` across JVM, Scala.js, and Scala Native
for distinct sign-in and API access providers, validated entitlement-implication and
resource-hierarchy policies, unattended delegated work, safe audit decisions, and
reusable Kyo boundary guards across hosted commands, mediator senders, actors, and
streams.

## J4-openrpc — Read, edit, validate, and write OpenRPC documents

[J4.2 — Read, edit, validate, and write OpenRPC documents](openrpc.md) adds
`moon-lander-openrpc` and `moon-lander-openrpc-tck` across JVM, Scala.js, and Scala
Native for zero-I/O OpenRPC `1.3.2` and `1.4.x` documents: exact arbitrary-precision
JSON numbers, source-preserving CST and ownership-checked value edits, bounded Kyo
`Structure.Value` interop, draft-07 schema-document validation with dialect gating,
pure RFC 3986/6901 and plain-name `$id` reference resolution, five-facet profiled
validation with pruned pinned metaschemas, and profile-gated `ValidatedDocument` tokens.

## J4-notebooks — Author, project, and convert notebooks

[J4.3 — Author, project, and convert notebooks](notebooks.md) adds
`moon-lander-notebooks` and `moon-lander-notebooks-tck` across JVM, Scala.js, and Scala
Native for zero-I/O Polyglot `.dib` source notebooks (`Normalized` and `Lossless`),
immutable configured DIB codecs with open `KernelDescriptor` support, Jupyter `nbformat`
v4 validation and traversal, virtual `FileTree` projections (`#!file`/`#!tree` and Jupyter
VFS v1) with `FileTrees.convertTree`, and loss-aware source conversion (`Converter`).
