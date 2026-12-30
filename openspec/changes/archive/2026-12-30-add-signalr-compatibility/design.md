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
/** A hub method with one upload stream of `U`. Only `UploadMethod.call` makes one. */
final class UploadMethod[A, U, R] private (val method: HubMethod[A, R], val item: Codec[U])

def invoke[A, U, R](method: UploadMethod[A, U, R], arguments: A, items: Stream[U, Async])(using
    Tag[Emit[Chunk[U]]]
): R < (Async & Abort[ClientError])
```

One upload stream for each method covers the source contract (`sum`). A method with two upload streams is not in this change.

The invocation carries the stream ID. A producer fiber sends each item as a `StreamItem` and the end as a `Completion`. It takes the next item from the stream of the program only after the socket took the item before, so a slow socket slows the program and no item waits in a buffer of the client. (The source lets 32 items of one connection wait. One item at a time needs no bound and no second number to tune.)

Lifecycle. Before this change `ProtocolState.uploadsOut` held stream IDs with no owning invocation, and only `endUpload` removed one. Three things change:

- `ProtocolState` holds each outgoing upload as `UploadOut.Sending(owner)` or `UploadOut.Ending`. A received `Completion` of the invocation moves its uploads to `Ending`: no item goes out any more, and the end of the stream is still owed. `UploadOwnershipTest` states that an upload stream takes no item after its invocation completed, that its end still goes out one time, and that a completion touches only the uploads of its own invocation.
- A call with an upload stream runs on a fiber of its own (`uploadCall`), which no interrupt reaches. It writes the invocation, starts the producer of the items, and ends when the hub answered or when the caller left, whichever comes first. The caller only waits for the answer, and a `Sync.ensure` tells the call that the caller left. Kyo can interrupt a fiber between any two steps, so a call that the caller's own fiber wrote step by step could stop after the invocation and before the producer was registered, with a stream that nobody ends. `HubConnectionTest` interrupts 3000 callers after differing numbers of steps and finds one end for each stream on the wire. A defect of a write, such as a socket that throws, is given to the caller from each of the three fibers of the call, because the caller would wait for an answer that cannot come. A write of an item that throws is no fault of the source, so the stream does not end as `SourceFailed` for it.
- The producer only sends items and says how the stream has to end (`UploadEnd.Whole`, or `Cut` with an `UploadCut` of `NotEncoded`, `SourceFailed` or `Abandoned`; the producer can stop early only with an `UploadCut`, so it cannot stop with a clean end). A second fiber, which nothing interrupts, waits for the result of the producer and writes that end. A Kyo fiber gives its result only when it released all that it held, so no item can follow the end of its stream, and an interrupt cannot fall between the state step of the end and its write. The hub needs that end: our server counts each open upload stream against `maxUploadStreams`, and a hub method of .NET 10 that still reads has no cancel that would tell it. The official clients always send the end too.

A source that throws ends the stream with an error and not with a clean end, which would let the hub answer with a part of the stream. The error text holds nothing of what was thrown. The producer stops when the stream takes no item any more.

An earlier draft of this design held the producer in an enum (`NotStarted`, `Running`, `Stopped`) inside the pending entry. The bracket makes those states unnecessary, because the fiber is made and released in one place.

### SCN-1. One scenario list as data (Call)

```scala
enum Needs derives CanEqual:
  case Baseline // every pair
  case RegularCancel // not with a .NET 10 side, not with `@microsoft/signalr`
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

A pair with `@microsoft/signalr` 10.x has two reasons to skip `RegularCancel`. The report gives the one that holds for every version of that client (it has no call for it), not the .NET 10 one.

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
| Official client | `node client.mjs signalr-10 <args>` or `bun …` | `package <version>`, then result lines |

Client arguments: `<hub URL> <short hub URL> <peer> <run key> <scenario ID>…`, as in the source. Every hub binds port 0 on `127.0.0.1` and prints the bound ports, so two runs on one machine do not collide. (The source uses fixed ports.)

```scala
opaque type Port = Int // 1 to 65535, made by `Port.parse`
/** A version of a .NET runtime or of the official JavaScript package, made by `RuntimeVersion.parse` from `major.minor.patch`. */
final case class RuntimeVersion private (major: Int, minor: Int, patch: Int)

enum ReportLine derives CanEqual:
  case Ready(port: Port, shortPort: Port)
  case Runtime(version: RuntimeVersion)
  case Package(version: RuntimeVersion)
  case Passed(id: ScenarioId)
  case Failed(id: ScenarioId, reason: String)
  case Other(text: String)

enum Failure derives CanEqual:
  case ScenarioFailed(scenario: Scenario, reason: String)
  case NoResult(scenario: Scenario)
  case NoScenario
  case WrongRuntime(expected: DotNet, found: RuntimeVersion)
  case NoRuntime(expected: DotNet)
  case WrongPackage(expected: DotNet, found: RuntimeVersion)
  case NoPackage(expected: DotNet)
  case NotStarted(side: Side, program: Program, reason: String)
  case NoClient(reason: String)
  case ServerNotReady(detail: String)
  case ServerExit(code: FaultCode) // no value for the exit code 0
  case ClientExit(code: FaultCode)
  case TimedOut(step: Step)

enum Verdict derives CanEqual:
  case Passed(skipped: Vector[(Scenario, SkipReason)])
  case Failed(first: Failure, rest: Vector[Failure])

object Judge: // pure
  def verdict(pair: Pair, asked: Vector[Scenario], serverLines: Vector[ReportLine], clientLines: Vector[ReportLine]): Verdict
  def report(pair: Pair, asked: Vector[Scenario], verdict: Verdict): Vector[String]
  def summary(verdicts: Vector[Verdict], only: Option[Vector[Scenario]]): String
  def exitCode(verdicts: Vector[Verdict]): Int
```

`Failure` also has `NotExpected(scenario)`: a result line for a scenario that the client was not asked for fails the pair, so a client cannot pass a scenario that the list says it does not support. A scenario that failed one time failed, also when another line says that it passed.

The partner says what it is. A .NET program writes its runtime, and the official JavaScript client writes the `VERSION` of the package that it loaded. A line of another major version, or no line, fails the pair, so an install that took another package cannot pass in the name of the pinned one.

A run that `--scenario` limits says so: a pair reports `pass ours-jvm: 1 of 19 scenarios`, and the last line names the scenarios. Nobody can take that report for the report of a whole run.

A program that the system cannot start, such as a runtime that is not installed, is the failure `NotStarted` of its pair. The other pairs still run.

The run of one pair takes its two processes and its limits as values (`PairLaunch`, `RunLimits`), so `RunnerTest` runs it with small Java programs in place of the peers: a server that does not listen, one that ends before it listens, one that ends with another exit code, a client that hangs, and a program that does not exist. A deadline is an `Until`, the read of a client ends as `ClientRead.Ended` or `ClientRead.TimedOut`, and a `Launch` always has a program.

One pair is one function, and each step gives the data of the next, so the run has no state field:

| Step | Holds | Ends in a failure when |
| --- | --- | --- |
| Start the server | The process, in a `Scope` | The program does not start, or no `ready` line within 60 seconds |
| Start the client | Both processes and the ports | The program does not start |
| Read the client | The result lines | No end within 60 seconds plus 15 seconds for each scenario |
| Judge | The verdict | Never |
| Stop the server | The exit code | After a passed `ServerStop`, the server does not end with the code 0 within 10 seconds |

The release of a process ends its whole tree (`ProcessHandle.descendants`, then the process) and waits for the end, whatever the step met. Each hub program also ends when its standard input ends, so a runner that is killed leaves no hub behind. Each driver bounds one scenario at 15 seconds itself.

The runner sets `DOTNET_ROLL_FORWARD=LatestPatch`, `DOTNET_CLI_TELEMETRY_OPTOUT=1` and `DOTNET_NOLOGO=1` for each .NET process, as the source does, and builds the fixtures with `signalr-peers/dotnet` as the working directory, because `dotnet` reads `global.json` from there upward.

Pairs run one after another. `KeepAliveTimeout` and `CloseReconnect` measure a timeout of a few seconds, and cold processes that start together starve each other (`build.sbt` records the same effect for the acceptance suite). The source runs four at once; a `--parallel` option is not in this change, because the whole matrix takes about two minutes on the development host, with the builds.

The silent server leg of the source is not in this stage. It runs each client of the source against a server that stays silent (`mute`: upgrade and nothing; `quiet`: handshake and nothing; a cancel of a call that gets no answer), and the source says that its JavaScript builds need it most, because a wait on a promise cannot be cancelled there without an abort signal. Stage C brings the Scala.js client and the leg with it. For the JVM client the three behaviours are proven without a peer: `SignalRClientContract` R136 (no handshake response fails the start at the handshake timeout), R141 (a silent server gives a timeout), R140 (a cancelled invocation ends), and `WireSocketTest` and `KyoNetTransportTest` of stage A (a close that the server never answers).

The signal leg of the source (`SIGINT` and `SIGTERM` to the hub program, exit codes 130 and 143) is not ported. `moon-lander-hosting` has the signal port only; its JVM adapter and the launcher are private to `moon-lander` (`WorkerSignals`, `Worker.launch`), so the leg would test fixture code. The R41 process tests of `moon-lander` cover the exit codes, `HubHostingTest` covers the drain on a stop request, and `ServerStop` covers the Close message that a client sees.

### PEER-1. The .NET fixtures (Call)

`signalr-peers/dotnet/Directory.Build.props` sets `TargetFrameworks` to `net10.0;net11.0`, `RollForward` to `LatestPatch`, locked restore, warnings as errors, and no packing. `Client` pins `Microsoft.AspNetCore.SignalR.Client` to `[10.0.14]` for `net10.0` and `[11.0.0]` for `net11.0`. `global.json` pins the SDK of the mise pin with `rollForward: disable`.

`LatestPatch` lets a build run on a later patch of its own major and minor version, never on a later major version. Each .NET program prints its runtime version first, and the runner fails the pair when the major version is not the expected one (R147).

### PEER-2. The JavaScript fixtures (Call)

`signalr-peers/js/package.json` names `signalr-10` (`npm:@microsoft/signalr@10.0.11`) and `signalr-11` (`npm:@microsoft/signalr@11.0.0`), with `package-lock.json`. `npm ci` installs them; Bun only runs the programs.

### PIN-1. Toolchain pins (Owner)

`.config/mise/config.toml` gains `dotnet = ["11.0.101", "10.0.405"]` and `bun = "1.4.5"`, the versions of the source at the pin and of this host. Node.js stays at 24.14.1; the source uses 26.15.0, and nothing in the suite needs it.

`Pins.check` compares the SDK of `global.json` with the first `dotnet` pin of mise, which is the one that `dotnet` resolves to, and gives both versions when they differ (R150). The task asks for the check first (`signalrCompatJVM/run --pins`), before `npm ci` and the builds, because `dotnet` alone would name only the version that it cannot find. Each run of the runner checks again, so a run that skips the task cannot use another SDK without a word.

```scala
opaque type SdkVersion = String // `11.0.101`, made by `SdkVersion.parse`
final case class GlobalJson(text: String)
final case class MiseConfig(text: String)
enum PinFault derives CanEqual:
  case NoGlobalJsonSdk, NoMisePin
  case Drift(globalJson: SdkVersion, mise: SdkVersion)
```

### CI-1. A CI slice of its own, selected by path (Owner)

`scripts/ci` gains the slice `signalr`. It runs for a pull request that changes a SignalR input (`signalr-peers/`, `modules/signalr*/`, `modules/hubs/`, `mise-tasks/check/signalr`), as `Policy.browserInput` selects the browser slice; for a pull request with the label `ci:signalr`; and for each push to `main`. A change of `modules/core/`, of the build files or of the mise pins alone does not select it: the push to `main` runs it for those, and the label is there for a pull request that wants it earlier. The job runs on `ubuntu-latest`: setup with `java sbt node dotnet bun`, `npm ci`, `mise run check:signalr`, `ci-ok` requires it when it was selected. Each other job names its tools, so only this job installs the SDKs and Bun.

`mise run check` does not run the suite, because the `Strict` gate would then need two .NET SDKs and Bun on every machine. `mise run test:jvm` and `test:js` run the unit suites of the new module, which need no peer.

The source runs its suite on each push and pull request, on Ubuntu and macOS. Alternatives here: the same, which adds the SDK installs and the pair runs to changes that cannot affect SignalR; or the label only, which lets a SignalR change merge without the suite.

### EVID-1. Where each requirement is proven (Call)

| Requirement | Without a peer (`testFull`, acceptance) | With peers (`check:signalr`) |
| --- | --- | --- |
| R145 baseline | `CompatLaws`: no regular cancel toward .NET 10; `signalr_compatibility.feature` | Every pair passes its scenarios |
| R146 one list | `CompatLaws`; `ReportTest` and the feature for a missing pair and a missing result; the counts of nine and fifteen pairs | The run report lists each pair |
| R147 real peers | `ReportTest` and the feature for a wrong runtime, a wrong package, and a partner that names none | Runtime line of each .NET process, package line of each official JavaScript client |
| R148 payloads | `SampleTest`: the wire text of the .NET fixture is read as the sample, and the sample is written as that text | `PayloadRoundTrip`, `PayloadFromServer` |
| R149 task | `ReportTest` and the feature for the report text and the exit code; `RunnerTest` for the process tree, the arguments, and each way a run of one pair fails without a scenario result, with the exit code of a client that ends with a fault after its last scenario | The CI job |
| R150 pins | `PinsTest`, `RunnerTest` and the feature for the drift check, also on the files of the repository; `publish / skip` of the module | The CI job installs from the pins and restores in locked mode |
| R153 uploads | `SignalRClientContract` over `MemoryNetwork`; `HubConnectionTest` for the slow socket, the hub that answers first, the caller that is interrupted, 3000 callers that are interrupted after differing numbers of steps, the source that fails, and a defect of the socket at each write of a call; `UploadOwnershipTest` | `UploadStream` |
| R155 uploads that wait | `HubRuntimeTest` on JVM, Scala.js and Scala Native: a burst of 50 items into a buffer of 2, two uploads whose items interleave, an upload beside a call that holds the only lane, three client timeouts while an item or the end of a stream waits, a client that goes away, a transport that ends in the middle of a chunk, a stop of the runtime, a drain that reaches its limit, a handler that still reads, `onDisconnected` behind an upload handler, and the reconnect hint of a client timeout. `KeepAliveTest` for the pause of the timeout, with a law over each order of five steps | `UploadStream` (200 items at once from the official clients), `CloseReconnect` |
| R156 streams that a method takes | `UploadContractTest` for the declaration and for each number of streams from 0 to 3 on each kind of method; `HubRuntimeTest` for a stream that is sent to a method that takes none while another call holds the only lane, for the limit of held streams, for a stream ID that a call still reads and whose new items reach no handler, for a cancelled call that gives back its stream, for a binding with another number of streams, for the recorder, and for a read of the stream of another call or of the own stream after the answer | A scratch client sent a wrong number of streams to the ASP.NET Core 10 and 11 hubs of the suite and read the error text. No scenario of the list sends one |
| R152 fragments (stage A) | Proven in stage A | `Fragments` against ASP.NET Core adds the real peer |

`PORTING.md` gets one table with a row for each pair and the scenarios it ran and skipped, with the date, commit and host of the run. The first table comes from a local run; a later commit of the same pull request replaces it with the run of the CI job. It states that Scala Native has no network side.

### SRV-1. What the full scenario list changed in the server (Call)

The trial did not run upload streams or timeouts. The full list found three things in `moon-lander-hubs`. R155 and R156 state the new rules, and each has a unit test in `HubRuntimeTest`:

1. **An upload stream longer than the buffer closed the connection.** The session closed a client that sent more than `maxUploadItems` items before the handler read them ("exceeded buffer limit"). The official clients send a whole stream at once, so `sum` of 200 items failed. Now the reader waits until the buffer has room and reads no other message of that connection meanwhile. The stream stays bounded, which R119 asks for, and a fast client is slowed and not closed. The source uses a queue without a bound.
2. **The client timeout does not count while the reader waits for a handler**, because the silence is then the one of the hub: the messages of the client wait unread. The source does the same while a session is paused.
3. **The Close message of a client timeout allows a reconnect** (`allowReconnect = true`), as ASP.NET Core and the source send it. A client that was only late can connect again.

More changes follow from the first, and the reviews of this change asked for each:

- **A call of a method that takes an upload stream starts at once, on a fiber of its own.** It does not wait for its turn on a lane of `parallelCalls`. With the wait, a second upload call stayed in the queue while its items filled its buffer, the reader stopped, and the first call waited for its own items behind them: the connection stood still for good, with the timeout stopped. The same happened when a call without an upload held the only lane. A hub that relied on one call at a time for each connection now sees an upload handler beside another handler of the same connection.
- **A method declares the upload stream that it takes, and the hub goes by the declaration** (R156). `HubMethod` and `MethodInfo` carry `UploadStreams.NoStream` or `OneStream`, and only `UploadMethod.call` declares a stream. A first version went by the stream IDs that the client sent, so a client could send a stream ID with any method and run it beside the lanes. Now a call with another number of streams than its method takes keeps no item, waits for its turn like a call with no stream, and is refused with the text of ASP.NET Core: `An unexpected error occurred invoking '<method>' on the server. HubException: Client sent 1 stream(s), Hub method expects 0.`
- **Calls that have not answered hold at most `maxUploadStreams` upload streams** (R156). The limit counted only the streams that are open on the wire, and a stream leaves that count at its end, while its handler can still run. So a client that sent invocation and end of stream in pairs ran any number of handlers at one time. Now a session has one map of the streams that its calls hold. A call takes its place in it before it starts and gives it back before its answer goes out, also the answer to a cancel, so a client that waits for each answer never finds the place taken. Each entry says whether the client still sends the stream (`HeldUpload.Receiving`) or the stream ended on the wire (`Ended`). Items go only to a stream that is received: the ID of an ended stream is free on the wire, and a later stream that takes it is another stream, so nothing of it reaches the buffer that the first call still reads. A call that finds no room is refused with an error, and the connection stays open: a client that waits could not stop the reader, and a close would end a connection for a race that the client cannot see. A stream ID that a call still reads is refused in the same way. More open streams on the wire than the limit still close the connection, as before.
- **A handler reads the upload stream of its own call** (R156). Each call holds the buffers of its streams, and `readUpload` looks nowhere else. Before, it looked in a map of the session: a stream ID that was not there read as a clean end, also after the call answered, and a later call with the same ID replaced the buffer under a handler that still read.
- **A handler is bound with the upload streams of its contract** (R156). `HubBuilder` refuses another number with `BindError.OtherUploads`, because the runtime goes by the contract: a handler bound for a stream that the contract does not declare would be refused on each call. `Recorder.readUpload` fails for a stream that it was not given, as the runtime does, so a handler that reads a wrong stream ID fails in its unit test too.
- **The pause of the client timeout is a state of `KeepAlive`** (`PeerWatch.AwaitingHandshake`, `Counting(since)`, `Paused`), in the one atomic value that already held the time of the last message. A first draft kept a second atomic reference for the reader, and the two could disagree: after the wait, a reader that reads again with an old time of the last message was timed out at once. `resumed(now)` gives the client its whole timeout again, and `KeepAliveTest` states the rules without a clock.
- **The end of the session and the end of the transport close the upload buffers.** A reader that waits for room sees neither, because it reads nothing. Closing the buffers ends its wait, and it goes on to the next read, where it finds the end. So the reader stays the one place that names the cause of a close by the client. A Close message in the chunk that the reader works on still names the cause; a chunk that the reader had not taken when the transport ended is dropped with the input. A transport that ends while the reader is in the middle of a chunk leaves a later upload call of that chunk with a buffer that nothing closed. The reader starts no wait on a closed input, and it closes the buffer whose item it could not deliver, so the handler never reads a later item behind a gap.
- **A handler that reads from a closed buffer gets a failure**, `HubRuntime.UploadCutShort`, and no clean end of the stream. Before, a closed buffer read as the end of the upload, which was harmless only because nothing closed a buffer under a handler.

Not changed: while the reader waits for room it also reads no `CancelInvocation`, no Close message and no client result of that client. So a handler that waits for another message of its own client while it leaves its upload unread stops its connection, until the transport ends or the hub stops.

What ASP.NET Core does, measured on 2026-12-30 with a scratch client of `@microsoft/signalr` against the hubs of the suite on the runtimes 10.0.16 and 11.0.1, with `MaximumParallelInvocationsPerClient = 2`:

| Question | ASP.NET Core 10 and 11 | This hub |
| --- | --- | --- |
| Do running upload calls use up the limit of parallel calls? | No. With two upload calls open, `add` answers and a third upload call starts and answers | No |
| Does an upload call start while other calls use up that limit? | No. It waits, like `add` does, until a call ends | Yes, up to `maxUploadStreams` |
| A method that takes no stream gets one | `An unexpected error occurred invoking 'add' on the server. HubException: Client sent 1 stream(s), Hub method expects 0.` | The same text |
| A method that takes one stream gets none | `... Client sent 0 stream(s), Hub method expects 1.` | The same text |
| A method that takes one stream gets two | `Failed to invoke 'sum' due to an error on the server.` | `... Client sent 2 stream(s), Hub method expects 1.` |

ASP.NET Core reads no message of a connection while its limit of parallel calls is used up. This hub reads on while calls wait for a lane, so that a running call can get an answer, an upload item or a cancel. That is why a call that reads an upload cannot wait here: its items would fill its buffer and stop the reader. The probe is a scratch file and is not in the repository; the numbers of streams of the first two rows have unit tests, and the text is in `UploadContractTest`.

### PORT-1. Differences from the source (Call)

1. One server of ours (JVM) where the source has two (native and wasm). Nine pairs in this stage and fifteen with stage C, where the source has 24.
2. Our client in this stage is the JVM client; the Scala.js client joins in stage C. The source has a native client and a js client.
3. The scenario list is a Scala enum that the runner uses directly; the source prints it as JSON for a script.
4. Hubs bind port 0 and print the port; the source uses fixed ports.
5. One more scenario, `Fragments`.
6. The pinned toolchain requirement names the pins of `.config/mise/config.toml` and not fixed version numbers, because the source text already differs from the source pins (11.0.100 and 10.0.403 in the text, 11.0.101 and 10.0.405 in the file).
7. "No roll forward to a later runtime" is stated as "a runtime of its own major version", which is what `LatestPatch` and the runtime check enforce in the source too.
8. Node.js 24.14.1, not 26.15.0.
9. The signal leg is not ported (RUN-2), and the silent server leg comes with stage C (RUN-2).
10. The suite runs in CI for a SignalR change and on `main`, on Ubuntu; the source runs it on each push and pull request, on Ubuntu and macOS (CI-1).
11. `npm ci` installs the JavaScript packages; the source uses `bun install`. A .NET program reports its runtime on standard output; the source hub has a `/runtime` path. The official JavaScript client reports its package version, which the source does not check. `--scenario` takes IDs of the list only.
12. Pairs run one after another; the source runs four at once.
13. The client sends one upload item at a time and keeps no buffer; the source lets 32 items of a connection wait (CLI-3).
14. The server holds `maxUploadItems` items of an upload stream and makes the client wait for room; the source queue has no bound (SRV-1).
15. A call of a method that takes an upload stream starts at once and does not count against `parallelCalls`; `maxUploadStreams` bounds the streams that calls hold, and a call beyond it is refused (SRV-1). ASP.NET Core makes such a call wait while other calls use up its limit, and has no bound of this kind.
16. The client ends an upload stream with an error when its invocation ends first (CLI-3).
17. A call with two upload streams of a method that takes one is refused with the text for a wrong number of streams; ASP.NET Core answers with a general failure text (SRV-1).

## Performance and ergonomics

- The suite is not on a hot path. One pair starts two processes; the whole matrix takes about two minutes on the development host, with the builds. The first CI run gives the number for Linux.
- An upload item that finds room in its buffer costs one `offer` and no change of the timer state. Only an item that waits stops and restarts the client timeout.

## Risks / Trade-offs

- [The full scenario list finds server defects that the trial did not] → It did: SRV-1 lists them. Each was a failing pair first, then a unit test and a fix in `moon-lander-hubs`, inside this change.
- [A handler that never reads its upload stream holds the reader of that connection] → The wait ends with the invocation, with the transport and with a stop of the hub. A handler that never ends is bounded by nothing in this port today, with or without an upload.
- [Upload calls run beside the calls of the lanes] → Only a method that declares an upload stream does, and `maxUploadStreams` (1024) bounds the streams that calls of one connection hold. The guide says that `parallelCalls` does not count them. A hub that needs fewer sets the option.
- [A client that sends many whole uploads without waiting for an answer finds no room] → It gets an error for the call that found none, and the connection stays open. With the default of 1024 that takes 1024 handlers that have not answered.
- [The official client in Node.js uses the `ws` package, not the built-in `WebSocket`] → That is the client as its users run it.
- [Timing in real processes] → Each wait is a bound on a failure, not a condition of a pass, except `KeepAliveTimeout` and `CloseReconnect`, which measure a timeout of 1 to 5 seconds as the source does. Pairs run one after another in CI for that reason.
- [Bun with packages that npm installed under an alias, and the `CLASSPATH` variable under a forked sbt 2 `run`] → Both work on this host; the CI job is the first run on Linux.
- [CI time and flakiness of installs] → The slice runs on demand and on `main`, not on every pull request.

## Open Questions

The Owner decisions above are MATRIX-1, PIN-1 and CI-1. One more question is for the owner:

- Should `moon-lander` make its signal adapter public, so a later change can port the signal leg?
