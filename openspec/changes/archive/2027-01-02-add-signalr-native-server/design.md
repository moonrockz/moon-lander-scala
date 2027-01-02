# Design

## Context

`HubEndpoint` and `ConnectionLoop` are shared sources over the port `ByteLink` (take, put, flushed, close). On the JVM `HubServer` binds a `kyo-net` listener and gives each connection to `ConnectionLoop`, and `HubHosting` makes a hosted service of it. J3.6 brought `kyo-net` to Scala Native for the client, with the rules for its backend.

### What the trial of 2027-01-01 showed

Linux ARM64, Scala Native 0.5.12 with its default collector, Kyo 1.0.0-RC7, 12 clients at once. "Limit" is `GC_MAXIMUM_HEAP_SIZE=1G`.

| Program | Load | Result |
| --- | --- | --- |
| Hub, as on the JVM | Mixed: negotiate, WebSocket, WebSocket with a reset | Out of memory after 3,888 connections with the limit, 4,315 MB without |
| Hub | One response of `404` for each connection | Out of memory after 11,698 to 17,534 |
| Hub, handshake timeout of 1 second in place of 15 | The same | 53,168 connections, 872 MB |
| Hub, clock that removes cancelled timers | The same | 53,198 connections, **169 MB** |
| The same | WebSocket only | 22,307 connections, 237 MB |
| The same | Mixed | 26,439 connections, 883 MB |
| The same | Negotiate only | 9,382 connections, 1,130 MB |
| `kyo-net` listener with no hub | One response | 25,226 connections, 314 MB |

One timer alone, 50,000 rounds of `Async.timeout(15.seconds)` around work that ends at once:

| Clock | Timers in the queue after it | Memory |
| --- | --- | --- |
| `Clock.live` of Kyo | 50,000, each one cancelled | 1,185 MB |
| The same with `setRemoveOnCancelPolicy(true)` | 0 | 109 MB |

### The cause

Kyo puts each sleep into a `ScheduledThreadPoolExecutor`. A cancelled task stays in its queue until its time comes, on each target, because that is the default of this class. The task itself is small: 50,000 cancelled tasks whose callable had 20 KB of its own took 217 MB, so the callable is let go.

The collectors of Scala Native do not move objects. One small live object keeps the memory around it from being used again. A program of 20 lines with no Kyo shows it: 50,000 rounds that each make 20 KB of garbage take 9 MB, and with one object of 32 bytes kept for each round 198 to 333 MB. That is about 6 KB for each kept object. `commix` gave the same numbers as the default `immix`.

The server arms three to five timers for each connection, and one more for each frame that it writes. Each one stays for up to 15 seconds, so an open connection that only works makes the same fault: 50 connections that invoke again and again ended the server after 34,800 invocations. With the clock of LISTEN-3 the same load stayed at 239 MB for 398,539 invocations.

### Negotiate requests that no WebSocket follows

The adversarial review found a second fault, which the clock does not cure: with a limit of 1 GB the server ended after 9,300 to 9,500 negotiate requests in 15 seconds. `Negotiations.expire` walks every pending connection on each request, so the work and the garbage of one request grow with the number of the others. The JVM server has the same fault, without the memory.

The numbers are those of one run each. Later repeats showed a wide spread near the limit (LISTEN-6).

| Registry, 8 clients, no WebSocket | Requests each second | With a limit of 1 GB |
| --- | --- | --- |
| As it is | 494 | Out of memory after 9,261 |
| `expire` looks at the oldest entry only | 4,996 | 102,717 requests in 25 seconds, 1,125 MB |

Not explained yet: a cancelled Kyo sleep costs about 20 KB and the plain program only 6 KB for each object. The cure does not depend on the answer, and the load run of LISTEN-6 decides if it is enough.

## Goals / Non-Goals

Goals: a Scala Native program on Linux serves a hub with the behaviour of the JVM server, every client of the suite proves it, and its memory stays bounded by the work that it has and not by the work that it had.

Non-goals: see "Out of Scope" in the proposal.

## Decisions

### LISTEN-1. A module of its own (Call)

`moon-lander-signalr-server-net`, `crossProject(NativePlatform)`, package `moonrockz.lander.signalr.server`, for the reasons of NATIVE-2 of J3.6: `kyo-net` compiles C sources that need OpenSSL in each program that has it on its class path. A program that uses the endpoint core only, as the TCK does, must not get them.

It depends on `signalr-server`, `hosting`, `signalr-net` and `kyo("kyo-net")`. It does not need `kyo-http`.

`HubServer.scala` and `HubHosting.scala` move to `modules/signalr-server/.jvm-native`, which the JVM project and the new module compile. What differs in the main sources is one file for each target:

```scala
/** What the listener needs of its target. */
private[server] object ServerHost:
  /** The transport of `kyo-net`, or the reason why the listener does not run on it. */
  def transport: Transport < (Sync & Abort[ServerError])

  /** The clock of a listener whose caller has `clock`. */
  def clockFor(clock: Clock): Clock
```

`SecureEntropy` stays a public object with this name on both targets.

The tests follow the pattern of `KyoNetTransportContract` of J3.6:

- The cases of both targets become the abstract classes `HubServerContract` and `HubHostingContract` in `.jvm-native`, with `RawClient`. A target gives its count of open descriptors.
- `HubServerTest` of the JVM keeps the two cases about the NIO class and `checkBackend`, and counts descriptors with the management bean. The one of Scala Native counts `/proc/self/fd`.
- On Scala Native these cases are declared on Linux only. On macOS one case takes their place: the bind is refused and no port is bound.
- `LiveNetwork` moves to `modules/signalr-tck/.jvm-native`. `signalr-tck` also runs on Windows, where `kyo-net` does not link, so its Scala Native project does not compile that directory. `signalr-server-net` does, in its tests, with `signalr-tck` and `signalr-client-net` as test dependencies.

### LISTEN-2. One place for the backend rule (Call)

The client and the server must agree: `kyo-net` has one transport for a process, so two copies of the rule could choose in two ways. `NetHost` of the client splits. The choice of the backend, `judge` and `getentropy` go to `moon-lander-signalr-net`, package `moonrockz.lander.signalr.net`, as `NetBackend` and `SystemEntropy`, `private[signalr]`. It gives a typed refusal, and each user turns it into its own error:

- the client into `TransportFailure.Unreachable("UnsupportedNetBackend")`, as today,
- the server into `ServerError.UnsupportedBackend`, whose text names the remedy.

The rule is the one of NATIVE-5: `epoll` only, chosen by us when the program chose nothing. For a server the reason is stronger: `io_uring` holds the descriptor of a closed connection whose peer never reads, and any client can do that on purpose.

Alternatives: `signalr-server-net` depends on `signalr-client-net` (each server would compile `kyo-http`), and the same source in both modules (two artifacts with one class).

### LISTEN-3. Cancelled timers leave the queue (Call)

`ServerHost.clockFor` gives the listener a clock whose executor has `setRemoveOnCancelPolicy(true)`. It replaces `Clock.live` only. Another clock of the caller, such as the one of `Clock.withTimeControl`, stays as it is, so "time limits follow the `Clock` of the caller" still holds: both read the time of the system.

- One clock for the process, made at the first bind, with two daemon threads, as `Clock.live` has. It does not end with a server, because a handler can keep a timer of it.
- On the JVM `clockFor` gives its argument back. The queue is the same there, but a moving collector makes a cancelled task cost about 100 bytes.
- The handlers of the hub run on this clock too, because the endpoint starts in it. So a handler that calls `Async.timeout` gets the same cure.

`Clock.withTimeShift` and `Clock.withTimeOffset` make a clock that is not `Clock.live` but sleeps on its executor. It stays as it is, and so do its cancelled timers. R671 therefore speaks of a caller that did not replace the clock, and the guide says so.

When Kyo sets this policy itself, `clockFor` goes away. The change there is one line, and the owner decides if this repository reports it.

Alternatives: a timer wheel of our own in `Deadline` (more code for what one setting does), a shorter handshake timeout (it changes the behaviour and only makes the problem smaller), and a guide that tells each program to do it (a default that fails under load).

### LISTEN-4. Pending negotiated connections (Call)

All entries of `Negotiations` have one timeout, so the one that was added first expires first. The registry keeps its pending entries in a map that is ordered by the time of `add`, with a number that keeps two of one millisecond apart. `expire` takes expired entries from the front and stops at the first one that is not. It is shared code, so the JVM server and the Scala.js build get it too.

An entry has one of two states: pending, with its identity and its place in the order, or attached, with its connection ID. `attach` takes the place out of the order, and `release` removes the entry. So the order holds pending connections only, and nothing of a connection stays after it ended. The first version kept the keys in a queue and left the key of an attached connection in it. The code review found that one abandoned negotiate request then held the keys of each later connection until its own timeout.

Two requests can add their entries in another order than they read the clock, and the clock of the system can go back. The map is ordered by the time and not by the call, so each entry still expires at its time.

This change does not limit the number of pending connections. The measured load of 4,088 abandoned requests each second is above what this listener serves of complete sessions. The guide names the numbers and tells an operator to limit the rate in front of the server and to set `GC_MAXIMUM_HEAP_SIZE`.

### LISTEN-5. The suite (Call)

`HubProgram`, `SignalHubProgram` and `Pages` move to the sources that the JVM and Scala Native share. `Pages` serves the page of the Chromium pair.

Our server becomes a value with two cases, so no pair with our server can leave open which one it is:

```scala
/** The server of this port in a run. */
enum OurServer:
  case Jvm, Native

enum Pair:
  case Ours(server: OurServer, client: OurClient)
  case OurServerWith(server: OurServer, partner: Partner)
  case OurClientWith(client: OurClient, hub: DotNet)
  case OursInChromium(server: OurServer)
```

- Names: the pairs with the JVM server keep their names. With the Scala Native server a name gets the prefix `native-hub-`, such as `native-hub-dotnet10-client`.
- `SignalServer.Ours(server: OurServer)` gives `signal-int-native-hub` and `signal-term-native-hub`.
- The matrix has 11 pairs for each of our servers and 8 with ASP.NET Core: thirty. Two silent servers would test the client twice, so the silent runs stay four.
- `NativeRun` of J3.6 is "a run whose client is the native one". It becomes "a run with a native side", of a client or of a server, and covers a signal run too. Its three reasons stay.
- One linked program holds all of them and takes the role as its first argument, because each link takes 60 to 100 seconds.

### LISTEN-6. The load run (Call)

The functional tests and all pairs passed on the program that runs out of memory. So a check for it is a part of this change, and it has to fail first without LISTEN-3 and LISTEN-4.

The new task `check:signalr-load` starts the linked hub with `GC_MAXIMUM_HEAP_SIZE` set, one time for each of three loads:

| Load | What it does | Shows the fault of |
| --- | --- | --- |
| `sessions` | 10,000 connections, each with a complete WebSocket session and one answer | Timers of connections that ended |
| `messages` | 100,000 invocations on 50 connections, 20 at once on each | Timers of connections that live |
| `negotiations` | 30,000 negotiate requests that no WebSocket follows | The walk over the pending connections |

- Each client of the first two loads negotiates first, as the clients of Microsoft do.
- The client is a program of the JVM in `signalr-compat`, on plain sockets. It shares no code with the server, and its own timers cannot end it.
- The task runs in the Linux job of the SignalR peers, which each pull request with a change of a SignalR module selects.
- A load fails when the server ends, when an answer is missing, when the clients made fewer steps than the load has, or when the server still holds a connection at the end. The run counts the sockets of the hub process in `/proc/<pid>/fd`, before and after the load, so the hub program needs no code for it.
- The count is fixed and the time is not. A slow machine makes fewer timers live at once, so the load also states its rate, and fails when it took so long that the fault could not show.
- The heap limit comes from a measurement with and without the cure on the CI machine, with a margin of two to each side. If no such limit exists, the design was wrong, and the work stops there.

Measured on the CI machine, with four cores and 16 GB:

| Load | Limits | With the cure | Without it |
| --- | --- | --- | --- |
| `sessions` | 512 MB, 100 seconds | Passes at 256 MB, at 267 to 322 each second | Ends at 1024 MB after 2,675 |
| `messages` | 512 MB, 80 seconds | Passes at 256 MB, at 2,160 to 2,460 each second | Ends at 1024 MB after 1,295 and 1,709 bursts of 20 |
| `negotiations` | 4096 MB, 30 seconds | Passes at 2048 MB, in 10 to 14 seconds | Takes 61 seconds |

- The first two show their fault by the memory. The hub did not pass at 128 MB.
- The third one shows it by the time. The hub has to hold 30,000 pending connections there, and the memory that they pin is different in each run. At 512 and 768 MB some runs ended and some did not, with each of four layouts of the registry, also the queue of the first version. At 1024 MB one run of seven ended. At 2048 MB each run passed, with 1.7 GB in use, which is about 50 KB for each pending connection.
- The first form of `messages` sent one invocation at a time. The CI machine was too slow for it: it made 1,200 to 1,800 each second, and the fault at 1024 MB needs about 2,300. So each client sends 20 at once.

### LISTEN-7. Evidence (Call)

| Claim | Evidence |
| --- | --- |
| The listener on a real socket | The cases of `HubServerTest` and `HubHostingTest` on both targets, and `LiveSignalRNetworkTckTest` with the native client |
| Descriptors come back | The same case as on the JVM. On Scala Native it counts `/proc/self/fd` and fails when it cannot, and on the JVM it takes what the JVM counts |
| The backend rule | The table test of `judge`, and the cases of `backend-check` for a bind |
| Real clients | Eleven pairs and two signal runs on Linux in CI |
| Memory | LISTEN-6, and a test that the clock of the listener keeps no cancelled timer |
| Cost of a negotiate request | A law: the registry agrees with a model that looks at every entry. A case with 200,000 pending connections and a time limit. It takes less than a second, and minutes when each request walks them |

### LISTEN-8. Lists of projects (Call)

Both new projects join the root aggregate, `checkTestCounts`, `test:native:protocols`, the CI contract with its exception for Windows, the release list and the module guides, as in NATIVE-10. `signalr-server-net` gets a page. `signalr-net` has no public type, so it has no Scaladoc and no page: `apiDocs / skip` leaves it out, and the page of each module that uses it names it.

## Risks

- The pinning of memory is a property of the collector, so a hub program can meet it with its own long-lived objects. The guide says it, with the numbers.
- The suite gets eleven pairs and two signal runs longer on Linux. The trial ran nine pairs and two signal runs in 70 seconds.
- `signalr-net` is one more artifact that a user never names. It exists so that the rule exists one time.
