# Design

## Context

See [proposal.md](proposal.md) for motivation. This section records only what shapes the approach.

This is stage B of J3.3. The owner decided on 2026-12-30 that J3.3 comes in three pull requests and that the JVM client runs its WebSocket on `kyo-net`. Stage A (#62) delivered that transport (`KyoNetTransport`, R152, R154) and reported the `kyo-http` defect (getkyo/kyo#2302). Stage C brings the Scala.js transport and its six pairs.

Observed in the repository at `origin/main` (`2d2efd0`):

- `moon-lander-signalr-server` has a JVM listener (`HubServer`), and `moon-lander-signalr-client` has the connection core (`HubConnection`) on three targets and one transport, `KyoNetTransport`, on the JVM. Both sides read and write WebSocket frames with `wire.WebSocketWire` of `moon-lander-signalr`.
- `HubConnection` has `invoke`, `send` and `stream`. It has no call with upload streams, although `ProtocolState.call` takes a number of uploads and the server reads them.
- `scripts/ci` selects CI slices from pull request labels (`ci:js`, `ci:native`) and, for the browser slice, from changed paths.
- No `dotnet` and no `bun` is pinned in `.config/mise/config.toml`. Node.js is pinned at 24.14.1.

### Trial run of 2026-12-30

Before this design I ran each direction once on this host (Windows 11 ARM64, .NET runtimes 10.0.16 and 11.0.1, Node.js 24.14.1, Bun 1.4.5) with the J3.2 sample `chat` hub and a scratch ASP.NET Core hub of the same shape. The sources are scratch files and are not part of this change. Eleven checks ran per pair: start, invoke, a text with non-ASCII characters, non-blocking send, a server stream of 200 items, a broadcast, a client result, an unknown method, invalid arguments, a stream cancel, and stop.

| Server | Client | Result |
| --- | --- | --- |
| Our `HubServer` | `@microsoft/signalr` 10.0.11 in Node.js and in Bun | 11 of 11 |
| Our `HubServer` | `@microsoft/signalr` 11.0.0 in Node.js and in Bun | 11 of 11 |
| Our `HubServer` | .NET client 10.0.14 on runtime 10.0.16 | 11 of 11 |
| Our `HubServer` | .NET client 11.0.0 on runtime 11.0.1 | 11 of 11 |
| Our `HubServer` | Our client, `KyoHttpTransport` (also 20 kB messages) | all passed |
| ASP.NET Core 10 and 11 | Our client, `KyoHttpTransport` | 5 of 11: the stream of 200 items ends the socket |

The failure has one cause, and I confirmed each step of it:

1. ASP.NET Core sends a hub message in two WebSocket frames when the message crosses a buffer segment. A raw socket client saw `fin=0 opcode=1 len=38` followed by `fin=1 opcode=0 len=3804` for one echo of 2 kB, from the .NET 10 hub and from the .NET 11 hub. It also sends several hub messages in one WebSocket message; the client core already splits those.
2. `kyo-http` does not join fragments. `WebSocketCodec.readFrameWith` ends the socket on opcode `0` ("Unknown opcode"), in 1.0.0-RC7 and on `main` (`1bbe276592`). Its Scaladoc says that fragments reach the caller as separate frames.
3. Against the same hub, `java.net.http.WebSocket` of the JDK gave the message as parts `(38, last = false)` and `(14404, last = true)`, sent an `Authorization` header on the upgrade, and reported a refused upgrade as `WebSocketHandshakeException` with the status `404`.
4. Stage A put the WebSocket of the JVM client on `kyo-net` with the frame codec of the listener. With it the J3.2 client passed the eleven checks against both hubs by hand.

Our server needs no change for the checks that ran. What the trial did not show:

- It did not run groups, users, upload streams, typed payloads or timeouts.

### The source suite

The source runs 24 pairs (two servers of its own, native and wasm) from one runner script. Each client program takes `<hub URL> <short hub URL> <peer> <run key> <scenario IDs>` and prints `pass <id>` or `fail <id>: <reason>` for each scenario; the runner reads those lines and ignores the exit code. The hub contract has 16 server methods, 3 client methods and one sample record. The source design notes three limits that this port keeps: `@microsoft/signalr` has no regular cancel, .NET 10 has none either, and ASP.NET Core sends no Close message on a graceful stop.

## Goals / Non-Goals

**Goals:**

- Every compatibility statement in `PORTING.md` names pairs and scenarios that `mise run check:signalr` ran.
- Our JVM client works against ASP.NET Core 10 and 11 in CI, including messages in fragments and upload streams.
- One scenario list in Scala decides what each pair runs. A pair or scenario that did not run is a failure or a stated skip, never silence.
- The peers are pinned, so a run on a developer machine and a run in CI use the same versions.

**Non-Goals:**

- The Scala.js transport and its pairs (stage C), a Scala Native transport, MessagePack, Long Polling, Server-Sent Events, automatic reconnect, TLS in the fixtures.
- A performance comparison.

## Decisions

### MATRIX-1. Nine pairs in this stage, fifteen with stage C (Owner)

Our sides are the JVM server and three clients: the JVM client, and the Scala.js client in Node.js and in Bun. The partners are the two ASP.NET Core hubs, the two .NET clients, and `@microsoft/signalr` 10.x and 11.x, each in Node.js and in Bun. A pair has at least one side of ours.

```scala
enum DotNet derives CanEqual { case V10, V11 }
enum JsHost derives CanEqual { case Node, Bun }
enum OurClient derives CanEqual { case Jvm, Js(host: JsHost) }
enum Partner derives CanEqual:
  case DotNetClient(version: DotNet)
  case OfficialJs(version: DotNet, host: JsHost)

enum Pair derives CanEqual:
  case Ours(client: OurClient) // our server, our client: 3
  case OurServerWith(partner: Partner) // our server, a partner client: 6
  case OurClientWith(client: OurClient, hub: DotNet) // an ASP.NET Core hub, our client: 6
```

A pair of two partners has no case, so the suite cannot list it. The types hold all fifteen pairs. This stage runs the nine that have no Scala.js client: `Pair.Ours(OurClient.Jvm)`, the six of `OurServerWith`, and `OurClientWith(OurClient.Jvm, hub)` for both hubs. `Pair.runnable` gives those nine, a law pins both numbers, and stage C makes the two lists equal.

Alternatives: add Scala Native sides (no transport exists there), or run the Scala.js client in one host only (the source requirement names Node.js, Bun and a browser).

### CLI-3. Upload streams from the client (Call)

The scenario list needs a client that sends an upload stream, and the source client has one. The contract states the upload, so a call with a wrong number or type of streams does not compile:

```scala
/** A hub method with one upload stream of `U`. */
final case class UploadMethod[A, U, R](method: HubMethod[A, R], item: Codec[U])

def invoke[A, U, R](method: UploadMethod[A, U, R], arguments: A, items: Stream[U, Async])(using
    Tag[Emit[Chunk[U]]]
): R < (Async & Abort[ClientError])
```

One upload stream for each method covers the source contract (`sum`). A method with two upload streams is not in this change.

The invocation carries the stream ID. A producer fiber sends each item as a `StreamItem` and the end as a `Completion`. At most 32 upload items of one connection wait for the socket, as in the source; a producer waits for room, so a slow socket slows the producer.

Lifecycle. Today `ProtocolState.uploadsOut` holds stream IDs with no owning invocation, and only `endUpload` removes one. Two things change:

- `ProtocolState` records which invocation owns each outgoing upload, and the step that ends an invocation (completion, cancel, close) drops its uploads. A law states that no outgoing upload outlives its invocation.
- The pending entry of the invocation holds the producer in one state:

```scala
private enum Producer derives CanEqual:
  case NotStarted
  case Running(fiber: Fiber[Unit, Any])
  case Stopped
```

The entry is stored as `NotStarted` before the invocation is sent. The starter moves it to `Running` with a compare-and-set; when it finds `Stopped`, because the completion came first, it interrupts the fiber it just made. The step that ends the invocation moves the entry to `Stopped` and interrupts what `Running` held. So a producer never runs for an ended invocation.

### SCN-1. One scenario list as data (Call)

```scala
enum Needs derives CanEqual:
  case Baseline // every pair
  case DotNet11 // not with a .NET 10 side, not with `@microsoft/signalr`
  case OurServer // only where the server is ours

enum Scenario(val id: ScenarioId, val needs: Needs) derives CanEqual:
  case Invoke, Send, ServerStream, UploadStream, StreamCancel, RegularCancel,
    Others, Group, OthersInGroup, User, ClientResult, PayloadRoundTrip,
    PayloadFromServer, InvalidArguments, UnknownMethod, Fragments,
    KeepAliveTimeout, CloseReconnect, ServerStop

enum SkipReason derives CanEqual:
  case NeedsDotNet11, OfficialJsHasNoRegularCancel, AspNetCoreSendsNoCloseOnStop

enum Support derives CanEqual:
  case Runs
  case Skipped(reason: SkipReason)

def support(pair: Pair, scenario: Scenario): Support
```

(The enum cases carry their ID and need; the listing above shortens them.) `ScenarioId` is an opaque type that only the list makes, so a result line with an unknown ID cannot become a scenario. `ServerStop` is the last scenario of a pair, because it ends the server.

Nineteen scenarios: the eighteen of the source and `Fragments` (an echo of 8000 characters, R152), which the trial showed to be necessary.

Laws (`CompatLaws`, `kyo-test-prop`): every pair runs at least one scenario; `support` never skips a `Baseline` scenario; a pair with a .NET 10 side never runs `RegularCancel`; only pairs with our server run `ServerStop`.

### SCN-2. The scenario hub and the sample payload (Call)

The hub `scenarios` has the methods of the source contract: `add`, `log`, `wasSeen`, `counter` (stream), `sum` (upload), `endless` (stream), `slow`, `join`, `toOthers`, `toGroup`, `toOthersInGroup`, `toUser`, `ask`, `echo`, `echoText`, `sendSample`, `shutdown`; and the client methods `note`, `receiveSample` and the client call `confirm`. `echoText` is new, for `Fragments`.

```scala
enum Priority derives CanEqual { case Low, Normal, High }
final case class Sample(
    userName: String, // "ana é 😀"
    priority: Priority, // a number on the wire: High is 2
    data: Chunk[Byte], // 00 01 fe ff, base64 on the wire
    sentAt: Timestamp, // "2026-12-01T10:15:00.1234567Z", seven fraction digits
    total: Long, // 9007199254740991
    grid: Vector[Vector[Int]] // [[1,2],[],[-3]]
)
```

The codec uses `Codec.record6`, `Codec.enumNumbers`, `Codec.bytes`, `Codec.timestamp`, `Codec.int64` and `Codec.vector`. A second hub with a client timeout of 3 seconds serves `KeepAliveTimeout` and `CloseReconnect` (ASP.NET Core: the path `/short`; ours: a second listener). The user of a connection is its raw token, on both servers, so `User` needs no identity provider.

### RUN-1. The runner is a JVM program of the new module (Call)

`moon-lander-signalr-compat` holds the scenario list, the contract, the driver, the programs and the runner. The runner is a `main` on the JVM and uses the `Scenario` enum directly; the acceptance module tests its rules without a process.

Alternative: a `scala-cli` project under `scripts/`, as `scripts/ci` and `scripts/tck` are. It could not share the Scala scenario list with the fixtures, so the list would cross a JSON step as in the source.

The module is not published and its JVM `run` is forked. The driver is shared source: the same code drives the JVM client and the Scala.js client.

### RUN-2. Process protocol and the life of one pair (Call)

| Program | Command | Reports |
| --- | --- | --- |
| Our hub | `java … HubProgram` (class path in the `CLASSPATH` variable) | `ready <port> <short port>` |
| ASP.NET Core hub | `dotnet Hub/bin/Release/net10.0/Hub.dll` | `runtime <version>`, then `ready <port> <port>` |
| Our JVM client | `java … ClientProgram <args>` | result lines |
| Our Scala.js client | `node main.js <args>` or `bun main.js <args>` | result lines |
| .NET client | `dotnet Client/bin/Release/net10.0/Client.dll <args>` | `runtime <version>`, then result lines |
| Official client | `node client.mjs signalr-10 <args>` or `bun …` | result lines |

Client arguments: `<hub URL> <short hub URL> <peer> <run key> <scenario ID>…`, as in the source. Every hub binds port 0 on `127.0.0.1` and prints the bound ports, so two runs on one machine do not collide. (The source uses fixed ports.)

```scala
opaque type Port = Int // 1 to 65535, made by `Port.parse`
/** A .NET runtime version, made by `RuntimeVersion.parse` from `major.minor.patch`. */
final case class RuntimeVersion private (major: Int, minor: Int, patch: Int)

enum ReportLine derives CanEqual:
  case Ready(port: Port, shortPort: Port)
  case Runtime(version: RuntimeVersion)
  case Passed(id: ScenarioId)
  case Failed(id: ScenarioId, reason: String)
  case Other(text: String)

enum Failure derives CanEqual:
  case ScenarioFailed(scenario: Scenario, reason: String)
  case NoResult(scenario: Scenario)
  case NoScenario
  case WrongRuntime(expected: DotNet, found: RuntimeVersion)
  case NoRuntime(expected: DotNet)
  case ServerNotReady(detail: String)
  case ServerExit(code: Int)
  case TimedOut(step: Step)

enum Verdict derives CanEqual:
  case Passed(skipped: Vector[(Scenario, SkipReason)])
  case Failed(first: Failure, rest: Vector[Failure])

def judge(pair: Pair, lines: Vector[ReportLine]): Verdict // pure
```

One pair is one function, and each step gives the data of the next, so the run has no state field:

| Step | Holds | Ends in a failure when |
| --- | --- | --- |
| Start the server | The process, in a `Scope` | No `ready` line within 60 seconds |
| Start the client | Both processes and the ports | Never |
| Read the client | The result lines | No end within 60 seconds plus 15 seconds for each scenario |
| Judge | The verdict | Never |
| Stop the server | The exit code | After a passed `ServerStop`, the server does not end with the code 0 within 10 seconds |

The release of a process ends its whole tree (`ProcessHandle.descendants`, then the process) and waits for the end, whatever the step met. Each hub program also ends when its standard input ends, so a runner that is killed leaves no hub behind. Each driver bounds one scenario at 15 seconds itself.

The runner sets `DOTNET_ROLL_FORWARD=LatestPatch`, `DOTNET_CLI_TELEMETRY_OPTOUT=1` and `DOTNET_NOLOGO=1` for each .NET process, as the source does, and builds the fixtures with `signalr-peers/dotnet` as the working directory, because `dotnet` reads `global.json` from there upward.

Pairs run one after another by default. `--parallel <n>` runs up to four at once on a developer machine. CI uses the default, because `KeepAliveTimeout` and `CloseReconnect` measure a timeout of a few seconds and cold processes that start together starve each other (`build.sbt` records the same effect for the acceptance suite).

One more leg runs after the pairs, as in the source: each of our clients against a server that stays silent (`mute`: upgrade and nothing; `quiet`: handshake and nothing; a cancel of a call that gets no answer). It is also where `ClientSocket.close` meets a peer that never answers.

The signal leg of the source (`SIGINT` and `SIGTERM` to the hub program, exit codes 130 and 143) is not ported. `moon-lander-hosting` has the signal port only; its JVM adapter and the launcher are private to `moon-lander` (`WorkerSignals`, `Worker.launch`), so the leg would test fixture code. The R41 process tests of `moon-lander` cover the exit codes, `HubHostingTest` covers the drain on a stop request, and `ServerStop` covers the Close message that a client sees.

### PEER-1. The .NET fixtures (Call)

`signalr-peers/dotnet/Directory.Build.props` sets `TargetFrameworks` to `net10.0;net11.0`, `RollForward` to `LatestPatch`, locked restore, warnings as errors, and no packing. `Client` pins `Microsoft.AspNetCore.SignalR.Client` to `[10.0.14]` for `net10.0` and `[11.0.0]` for `net11.0`. `global.json` pins the SDK of the mise pin with `rollForward: disable`.

`LatestPatch` lets a build run on a later patch of its own major and minor version, never on a later major version. Each .NET program prints its runtime version first, and the runner fails the pair when the major version is not the expected one (R147).

### PEER-2. The JavaScript fixtures (Call)

`signalr-peers/js/package.json` names `signalr-10` (`npm:@microsoft/signalr@10.0.11`) and `signalr-11` (`npm:@microsoft/signalr@11.0.0`), with `package-lock.json`. `npm ci` installs them; Bun only runs the programs.

### PIN-1. Toolchain pins (Owner)

`.config/mise/config.toml` gains `dotnet = ["11.0.101", "10.0.405"]` and `bun = "1.4.5"`, the versions of the source at the pin and of this host. Node.js stays at 24.14.1; the source uses 26.15.0, and nothing in the suite needs it. The runner compares `global.json` with the first `dotnet` pin and fails with both versions when they differ (R150).

### CI-1. A CI slice of its own, selected by path (Owner)

`scripts/ci` gains the slice `signalr`. It runs for a pull request that changes a SignalR input (`signalr-peers/`, `modules/signalr*/`, `modules/hubs/`, `modules/core/`, the build files, the workflow, the mise pins), as `Policy.browserInput` selects the browser slice; for a pull request with the label `ci:signalr`; and for each push to `main`. The job runs on `ubuntu-latest`: setup with `java sbt node dotnet bun`, `npm ci`, `mise run check:signalr`, `ci-ok` requires it when it was selected. Each other job names its tools, so only this job installs the SDKs and Bun.

`mise run check` does not run the suite, because the `Strict` gate would then need two .NET SDKs and Bun on every machine. `mise run test:jvm` and `test:js` run the unit suites of the new module, which need no peer.

The source runs its suite on each push and pull request, on Ubuntu and macOS. Alternatives here: the same, which adds the SDK installs and the pair runs to changes that cannot affect SignalR; or the label only, which lets a SignalR change merge without the suite.

### EVID-1. Where each requirement is proven (Call)

| Requirement | Without a peer (`testFull`, acceptance) | With peers (`check:signalr`) |
| --- | --- | --- |
| R145 baseline | `support` laws: no .NET 11 feature toward .NET 10 | Every pair passes its scenarios |
| R146 one list | `CompatLaws`; `judge` for a missing pair and a missing result; the counts of nine and fifteen pairs | The run report lists each pair |
| R147 real peers | `judge` for a wrong runtime | Runtime lines of each .NET process |
| R148 payloads | Codec round trip of `Sample` against the wire text of the source | `PayloadRoundTrip`, `PayloadFromServer` |
| R149 task | `judge` and the report text for one failure; exit code rule | The CI job |
| R150 pins | The drift check on fixture files; `publish / skip` of the module, read in task 1.1 | The CI job installs from the pins and restores in locked mode |
| R153 uploads | `SignalRClientContract` over `MemoryNetwork`; the `ProtocolState` law | `UploadStream` |
| R152 fragments (stage A) | Proven in stage A | `Fragments` against ASP.NET Core adds the real peer |

`PORTING.md` gets one table with a row for each pair and the scenarios it ran and skipped, with the date, commit and host of the run. The first table comes from a local run; a later commit of the same pull request replaces it with the run of the CI job. It states that Scala Native has no network side.

### PORT-1. Differences from the source (Call)

1. One server of ours (JVM) where the source has two (native and wasm). Nine pairs in this stage and fifteen with stage C, where the source has 24.
2. Our client in this stage is the JVM client; the Scala.js client joins in stage C. The source has a native client and a js client.
3. The scenario list is a Scala enum that the runner uses directly; the source prints it as JSON for a script.
4. Hubs bind port 0 and print the port; the source uses fixed ports.
5. One more scenario, `Fragments`.
6. The pinned toolchain requirement names the pins of `.config/mise/config.toml` and not fixed version numbers, because the source text already differs from the source pins (11.0.100 and 10.0.403 in the text, 11.0.101 and 10.0.405 in the file).
7. "No roll forward to a later runtime" is stated as "a runtime of its own major version", which is what `LatestPatch` and the runtime check enforce in the source too.
8. Node.js 24.14.1, not 26.15.0.
9. The signal leg is not ported (RUN-2).
10. The suite runs in CI for a SignalR change and on `main`, on Ubuntu; the source runs it on each push and pull request, on Ubuntu and macOS (CI-1).
11. `npm ci` installs the JavaScript packages; the source uses `bun install`. A .NET program reports its runtime on standard output; the source hub has a `/runtime` path. `--scenario` takes IDs of the list only.
12. Pairs run one after another by default; the source runs four at once.

## Performance and ergonomics

- The suite is not on a hot path. One pair starts two processes; the whole matrix is expected to take a few minutes after the builds. The first CI runs will give the real number, and the guide will state it.

## Risks / Trade-offs

- [The full scenario list finds server defects that the trial did not] → The trial covered 11 checks and no groups, users, uploads or payloads. Each defect becomes a failing pair, then a unit test and a fix in the module that owns it, inside this change.
- [The official client in Node.js uses the `ws` package, not the built-in `WebSocket`] → That is the client as its users run it.
- [Timing in real processes] → Each wait is a bound on a failure, not a condition of a pass, except `KeepAliveTimeout` and `CloseReconnect`, which measure a timeout of 1 to 5 seconds as the source does. Pairs run one after another in CI for that reason.
- [Not tried yet: Bun with packages that npm installed under an alias beyond the trial, and the `CLASSPATH` variable under a forked sbt 2 `run`] → Each is the first step of the task that needs it, and each has a fallback: `bun install`, an argument file.
- [CI time and flakiness of installs] → The slice runs on demand and on `main`, not on every pull request.

## Open Questions

The Owner decisions above are MATRIX-1, PIN-1 and CI-1. One more question is for the owner:

- Should `moon-lander` make its signal adapter public, so a later change can port the signal leg?
