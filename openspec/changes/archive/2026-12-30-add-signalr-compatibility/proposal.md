# SignalR Compatibility with ASP.NET Core and the Official Clients (J3.3, stage B)

## Why

J3.1 and J3.2 proved the Scala SignalR server against the Scala client only, and stage A of J3.3 (#62) made the JVM client able to read what an ASP.NET Core hub sends. No automated test runs either side against the SignalR software of Microsoft, so `PORTING.md` claims no compatibility with it. A trial by hand on 2026-12-30 passed eleven checks in each direction, but a trial is not evidence that stays true: a later change can break a peer and nothing would say so.

Stage B makes each compatibility claim rest on a scenario that runs in CI, for the pairs that have the JVM on our side. It also gives the client the upload streams that the scenario list needs and the J3.2 client lacks.

## What Changes

```mermaid
journey
    title J3.3 stage B Prove SignalR compatibility with ASP.NET Core and the official clients
    section Call
      j33.uploads Send an upload stream from the client: 4: Developer
    section Prove
      j33.scenarios Describe each scenario one time and run it on every pair: 5: Developer
      j33.peers Run real ASP.NET Core hubs, .NET clients and official JavaScript clients: 5: Developer
      j33.payloads Send typed payloads to a peer and back: 4: Developer
    section Operate
      j33.task Run the suite with one task and read which pair and scenario failed: 5: Operator
      j33.pins Pin the peer toolchain and refuse drift: 4: Operator
```

- Change `moon-lander-signalr` (pure, JVM / Scala.js / Scala Native): a hub method with an upload stream in the contract (`UploadMethod`), and `ProtocolState` records which invocation owns an outgoing upload and keeps the end of the stream owed when the invocation ends first.
- Change `moon-lander-signalr-client` (JVM / Scala.js / Scala Native): `HubConnection.invoke` with an upload stream, which ends with an error when the invocation ends first or the source fails.
- Change `moon-lander-hubs` (JVM / Scala.js / Scala Native), for what the scenario list found: an upload stream longer than its buffer makes the client wait and no longer closes the connection; the client timeout does not count while the reader waits for a handler; the Close message of a client timeout allows a reconnect; the end of the transport ends a session whose reader waits; a call of a method that takes an upload stream starts at once, beside the calls that wait for their turn; a method declares the upload stream that it takes, and a call with another number of streams is refused; and calls that have not answered hold at most `maxUploadStreams` upload streams.
- Add `moon-lander-signalr-compat` (`modules/signalr-compat`, JVM / Scala.js, not published): the scenario list as data, the scenario hub contract with its typed sample payload, the scenario driver for the Scala client (shared source), the JVM hub program, the JVM client program, and the JVM runner that starts each pair and reads its report. The Scala.js side holds the shared sources and their tests; its client program is stage C.
- Add the peer fixtures under `signalr-peers/` (not Scala, not published):
  - `signalr-peers/dotnet/Hub` and `signalr-peers/dotnet/Client`, each built for `net10.0` and `net11.0`, with locked NuGet packages and a `global.json`.
  - `signalr-peers/js/` with `@microsoft/signalr` 10.x and 11.x under two aliases, and one client program for Node.js and Bun.
- Add the task `mise run check:signalr`, pin `dotnet` (two SDKs) and `bun` in `.config/mise/config.toml`, and add the CI slice `signalr` to `scripts/ci` and `.github/workflows/ci.yml`.
- Extend `modules/acceptance` (JVM `cucumber-scala`) with `signalr_compatibility.feature` for the runner rules that need no peer (`@j33.*`), outside `features/tck/` and without `@tck`.
- Add the guide `website/docs/journeys/signalr-compatibility.md`, wire `website/sidebars.ts` and `website/docs/journeys/roadmap.md`, and update `PORTING.md`, `openspec/port.yaml` and `CONTEXT.md`.

### Out of Scope

- The Scala.js client transport, the six pairs of the Scala.js client, and the browser check. They are stage C; R151 and the count of fifteen pairs come with it.
- A network listener or a client transport on Scala Native. The matrix has no Scala Native side.
- The MoonBit wasm server of the source matrix (`moonx`), and a MoonBit SignalR peer.
- The signal leg of the source suite (`SIGINT` and `SIGTERM` to the hub program). The signal adapter is private to `moon-lander`; the R41 process tests cover the exit codes.
- The silent server leg of the source suite. It comes with the Scala.js client in stage C; tests without a peer cover the same three behaviours of the JVM client.
- MessagePack, Server-Sent Events, Long Polling, stateful reconnect, automatic client reconnect, and multi-node backplanes.
- TLS in the fixtures. Every pair runs on plain HTTP on the loopback address.
- A performance comparison with ASP.NET Core.
- The interrupt window that is left at the end of `ClientTransport.open` (#62). It needs a change of that port and gets a change of its own.
- `conformance/lock.json`, `conformance/reference.json`, `modules/acceptance/src/test/resources/features/tck/`, and `scripts/qualification/`.

## Capabilities

### New Capabilities

- `signalr-compatibility`: one scenario list as data, the pairs it runs on, real peers on their own runtimes, typed payload round trips, the task and its failure report, and the pinned peer toolchain (R145–R150).

### Modified Capabilities

- `signalr-client`: adds upload streams from the client (R153). R136–R143, R152 and R154 do not change.
- `signalr-hubs`: adds upload streams that wait for their handler, and the reconnect hint of a client timeout (R155), and the upload streams that a method takes, with their limit (R156). R117–R119 and R533 do not change.

## Tracking

Wave J3 Slice J3.3 ports `openspec/specs/signalr-compatibility` from `moonrockz/moon-lander` at the `PORTING.md` pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. Stage A (#62) delivered R152 and R154. Stage B delivers R145–R150, R153 and R155; stage C delivers R151. The differences from the source are listed in decision PORT-1 of [design.md](design.md). Issue: moonrockz/moon-lander-scala#38.

## Impact

- `modules/signalr`: `UploadMethod` in the contract, `UploadStreams` on `HubMethod` and `MethodInfo`, a check of the number of upload streams in `HubContract.checkCall`, and the owner of an outgoing upload in `ProtocolState`. No new dependency. `MethodInfo` has one more field.
- `modules/signalr-client`: `HubConnection.invoke` with an upload stream, and its tests in `signalr-tck`.
- `modules/hubs`: the reader of a session waits for room in an upload buffer, a call with an upload stream starts at once, and the end of a session or of its transport closes the upload buffers. `HubRuntime.UploadCutShort` is new. A call of a method that takes an upload stream no longer counts against `parallelCalls`, and `maxUploadStreams` also bounds the streams that calls which have not answered hold. A handler that reads a stream of another call, or reads after its call answered, now gets a failure where it got a clean end.
- `modules/signalr`: `KeepAlive` holds what the peer timeout counts in one `PeerWatch` value, with `paused` and `resumed`. Its fields `handshakeDone` and `lastReceivedMillis` are gone.
- New sbt module `signalrCompat` (`CrossType.Pure` with `.jvm` platform sources, `TestCountPlugin` enabled, `publish / skip := true`): depends on `signalrServer` and `signalrClient`. It joins the root aggregate, `checkTestCounts`, `test:jvm` and `test:js`.
- New directories `signalr-peers/dotnet` and `signalr-peers/js`, with lock files. No lint task reads C# or JavaScript today, and this change adds none; `.gitignore` gains the build outputs there (`bin/`, `obj/`, `node_modules/`).
- `.config/mise/config.toml`: `dotnet = ["11.0.101", "10.0.405"]`, `bun = "1.4.5"`, and the task. `mise run check` does not run it; the CI slice does.
- CI: one new job on `ubuntu-latest` that installs the two SDKs and Bun. It runs for a pull request that changes a SignalR input (`signalr-peers/`, `modules/signalr*`, `modules/hubs/`, the task file) or has the label `ci:signalr`, and for each push to `main`. The other jobs name their tools and do not install the SDKs.
