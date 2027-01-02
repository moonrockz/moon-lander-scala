---
sidebar_position: 13
---

# Prove SignalR compatibility with real peers (J3.3)

The server and the client of [J3.2](signalr-network.md) speak the SignalR hub
protocol. This journey proves it against the SignalR software of Microsoft: an
ASP.NET Core hub, the .NET client, and `@microsoft/signalr`, each for .NET 10
and for .NET 11. One list of scenarios runs on each pair of a Moon-Lander side
and a real peer, and one task runs the list.

```bash
mise run check:signalr
```

The task needs the two .NET SDKs and Bun that `.config/mise/config.toml` pins.
`mise install` installs them. The task itself installs the JavaScript packages
and the Chromium of Playwright, and links the Scala.js client. On Linux
it also links one Scala Native program with our client and our hub, which needs
Clang and the OpenSSL headers. `mise run check`
does not run the suite; CI runs it for a change of a SignalR module and for
each push to `main`.

## The pairs

A pair is one server and one client, and at least one of them is ours.

| Pair | Server | Client |
| --- | --- | --- |
| `ours-jvm` | Moon-Lander `HubServer` | Moon-Lander client, JVM |
| `ours-native` | Moon-Lander `HubServer` | Moon-Lander client, Scala Native on Linux |
| `ours-node`, `ours-bun` | Moon-Lander `HubServer` | Moon-Lander client, Scala.js in Node.js and in Bun |
| `ours-chromium` | Moon-Lander `HubServer` | Moon-Lander client, Scala.js in a page of Chromium |
| `dotnet10-client` | Moon-Lander `HubServer` | .NET client 10.0.14 on a .NET 10 runtime |
| `dotnet11-client` | Moon-Lander `HubServer` | .NET client 11.0.0 on a .NET 11 runtime |
| `official10-node`, `official10-bun` | Moon-Lander `HubServer` | `@microsoft/signalr` 10.0.11 in Node.js and in Bun |
| `official11-node`, `official11-bun` | Moon-Lander `HubServer` | `@microsoft/signalr` 11.0.0 in Node.js and in Bun |
| `aspnet10-jvm`, `aspnet10-native`, `aspnet10-node`, `aspnet10-bun` | ASP.NET Core hub on .NET 10 | Moon-Lander client on the JVM, on Scala Native, and on Scala.js in Node.js and in Bun |
| `aspnet11-jvm`, `aspnet11-native`, `aspnet11-node`, `aspnet11-bun` | ASP.NET Core hub on .NET 11 | Moon-Lander client on the JVM, on Scala Native, and on Scala.js in Node.js and in Bun |

The server of these nineteen pairs runs on the JVM. On Linux our server also runs
as a Scala Native program, and each pair with our server then runs one more time
against it. Its name gets the prefix `native-hub-`:

| Pair | Server | Client |
| --- | --- | --- |
| `native-hub-ours-jvm`, `native-hub-ours-native`, `native-hub-ours-node`, `native-hub-ours-bun` | Moon-Lander `HubServer`, Scala Native | Moon-Lander client on the JVM, on Scala Native, and on Scala.js in Node.js and in Bun |
| `native-hub-ours-chromium` | Moon-Lander `HubServer`, Scala Native | Moon-Lander client, Scala.js in a page of Chromium |
| `native-hub-dotnet10-client`, `native-hub-dotnet11-client` | Moon-Lander `HubServer`, Scala Native | .NET client 10 and 11 |
| `native-hub-official10-node`, `native-hub-official10-bun`, `native-hub-official11-node`, `native-hub-official11-bun` | Moon-Lander `HubServer`, Scala Native | `@microsoft/signalr` 10 and 11 in Node.js and in Bun |

These are thirty pairs: eleven for each of our two servers, and eight with ASP.NET
Core.

The Scala Native program runs on Linux only. On macOS the published `kyo-net`
1.0.0-RC7 opens no connection from Scala Native
([getkyo/kyo#2283](https://github.com/getkyo/kyo/issues/2283)), and for Windows
it has no Scala Native backend
([issue 99](https://github.com/moonrockz/moon-lander-scala/issues/99)). On these
two systems the report lists its fourteen pairs, its silent run and its two signal
runs as not run. They do not count as passed and do not fail the task. On Linux
the task first checks, in a process for each case, which network backend the
client and the server take (`mise run check:signalr-backend`).

The Scala.js client is one linked script, `signalr-peers/scala-js/linked/main.js`.
Node.js, Bun and the page load the same file. For a pair with Chromium the hub
program serves a page and that script beside the hub, so page and hub have one
origin, and a small Playwright program starts Chromium and copies the lines of
the page. The hub with the short client timeout listens on another port, which
is another origin, so the page does not run `keep-alive-timeout` and
`close-reconnect`. The report says so.

## The silent leg

After the pairs, each client of this port that is a process runs against a
server that stays silent. The silent server is a plain socket server with no
code of our server in it.

| Run | Client |
| --- | --- |
| `silent-jvm` | Moon-Lander client, JVM |
| `silent-native` | Moon-Lander client, Scala Native on Linux |
| `silent-node`, `silent-bun` | Moon-Lander client, Scala.js in Node.js and in Bun |

| Check | The server | The client must |
| --- | --- | --- |
| `silent-mute-start` | Accepts the WebSocket and sends nothing | Fail its start at the handshake timeout of 2 seconds |
| `silent-quiet-timeout` | Answers the handshake and sends nothing more | End the connection as timed out at the server timeout of 2 seconds |
| `silent-quiet-cancel` | Answers the handshake and sends nothing more | End an invocation within 1 second of its cancel, and stop |

A timeout check passes when it ends not before 2 seconds and within 6. A page
has no silent run: the silent server is no hub and serves no page.

## The signal leg

Last, the suite stops a server with a signal while a client holds a connection
to it. The rule for the server comes from ASP.NET Core: a program that SIGINT
or SIGTERM stopped ends with the exit code 0 when its stop met no fault. On
Windows the same holds for Ctrl+C. The two ASP.NET Core hubs run as the
reference, so the suite fails when a new version of ASP.NET Core does something
else.

| Run | Server | Signal |
| --- | --- | --- |
| `signal-int-ours`, `signal-term-ours` | The scenario hub as a service of a Moon-Lander host that owns the signals of its process, on the JVM | SIGINT, SIGTERM |
| `signal-int-native-hub`, `signal-term-native-hub` | The same program on Scala Native, on Linux | SIGINT, SIGTERM |
| `signal-int-aspnet10`, `signal-term-aspnet10` | ASP.NET Core hub, .NET 10 | SIGINT, SIGTERM |
| `signal-int-aspnet11`, `signal-term-aspnet11` | ASP.NET Core hub, .NET 11 | SIGINT, SIGTERM |

The client is `@microsoft/signalr` 11 in Node.js with automatic reconnect. Each
run takes these steps:

1. The server says that it listens, and the client completes one invocation
   (`signal-connected`).
2. The runner sends the signal to the server, in the way of its system (see the
   table below).
3. The client says how it learned of the stop, and ends.
4. The server ends with the exit code 0.

| Server | The client must report | Because |
| --- | --- | --- |
| Moon-Lander | `signal-reconnect-after-close` | The hub drains and sends each client a Close message that allows a reconnect |
| ASP.NET Core | `signal-reconnect-after-loss` | The hub ends the connection with no Close message |

Both servers end with 0. They differ in what the client reads, and the suite
states that difference in place of hiding it.

Each system sends what it has:

| System | Interrupt runs (`signal-int-…`) | Terminate runs (`signal-term-…`) |
| --- | --- | --- |
| Linux, macOS | SIGINT with `kill` | SIGTERM with `kill` |
| Windows | Ctrl+C to the console of the server | Not run |
| Another system | Not run | Not run |

On Linux and macOS the runner starts each server through Perl, which puts
SIGINT and SIGTERM back to their default action first. A program inherits an
ignored signal from its parent, and a .NET program that inherited an ignored
SIGINT does not stop for it.

On Windows a console event goes to each process of a console, and a program
inherits "ignore Ctrl+C" from its parent. So the runner starts each server
through the fixture program `ConsoleEvents`, which gives it a hidden console of
its own with Ctrl+C turned on, and asks that program to send Ctrl+C. The name
of a run stays the same: `signal-int-ours` is the Ctrl+C run there, and a
failure text of it says SIGINT for Ctrl+C. The report shows an exit code as a
signed number, so `0xC000013A` reads `-1073741510`.

Windows runs no terminate run. .NET takes the shutdown of the system as
SIGTERM, and Windows has no documented call that sends that event to one
program. The close of the console is no substitute: ASP.NET Core does not stop
for it, and it ends with `0xC000013A`. The report lists the three runs as not
run, and they do not fail the task.

A system that the suite has no signals for reports each signal run as not run,
counts none as passed, and still ends with 0 when the other runs passed. A
request that only names runs that do not run ends with 1, because nothing ran.

The task tells the runner which system it read with `uname`:
`--require-runs linux`, `macos` or `windows`. A runner that reads another
system fails each signal run and each run of the Scala Native program, so a wrong
reading cannot skip them.
CI runs the suite on Linux for each change of a SignalR module, and on macOS and Windows each
night and for the labels `ci:signalr-macos` and `ci:signalr-windows`.

The hub program of the Moon-Lander runs is
`modules/signalr-compat/.jvm-native/src/main/scala/signalrpeers/SignalHubProgram.scala`.
The JVM and Scala Native compile the same file. It is outside the packages of the port and uses public names only, as your own
program does: `HubHosting.service` in a `ServicePlan`, run with
`signals = ProcessSignals.platform`, and `System.exit(outcome.status)`.

## The load run

The scenarios pass on a server that loses memory with each connection. So on Linux
one more task loads the hub of the Scala Native program, with a limit for its heap:

```bash
mise run check:signalr-load
mise run check:signalr-load --heap 1024 sessions
```

| Load | Steps | Heap limit | Time limit |
| --- | --- | --- | --- |
| `sessions` | 10,000 clients that negotiate, open a WebSocket, make one invocation and leave, 16 at once | 512 MB | 100 seconds |
| `messages` | 100,000 invocations on 50 connections, 20 at once on each | 512 MB | 80 seconds |
| `negotiations` | 30,000 negotiate requests that no WebSocket follows, 16 clients at once | 4096 MB | 30 seconds |

A load fails when the program ends, when an answer is missing, when a connection
stays open at the end, or when it took too long to show a loss of memory. CI runs
it in the Linux job of this suite. See [the listener on Scala
Native](signalr-network.md#the-listener-on-scala-native) for what the numbers mean
for a server of your own.

## The scenarios

Each scenario is described one time, in the `Scenario` enum of
`moon-lander-signalr-compat`. Every client program of the suite runs the same
list against the same hub contract.

| Scenario | What it checks |
| --- | --- |
| `invoke`, `send` | A call with a result, and a call with no answer |
| `server-stream`, `stream-cancel` | A stream of items in order, and a stream that the client cancels |
| `upload-stream` | 200 numbers from the client, summed by the hub |
| `regular-cancel` | A cancel of a call that is not a stream |
| `others`, `group`, `others-in-group`, `user` | Who receives a message of the hub |
| `client-result` | A call of the hub that the client answers |
| `payload-round-trip`, `payload-from-server` | The sample record, to the peer and back, and from the hub to a client method |
| `invalid-arguments`, `unknown-method` | An error for the call, and a connection that stays open |
| `fragments` | An echo of 8000 characters, which ASP.NET Core sends in more than one WebSocket frame |
| `keep-alive-timeout` | The client ends a connection as timed out when the server sent nothing for the server timeout of the client |
| `close-reconnect` | A client that sends its Pings too late is closed by the hub with a Close message that allows a reconnect |
| `server-stop` | A stop of the hub closes the client with a Close message |

Three scenarios do not run on every pair, and the report names each one that a
pair did not run, with the reason:

- `regular-cancel` needs .NET 11 on the other side. .NET 10 has no cancel of a
  regular invocation, and `@microsoft/signalr` has no call for it in any
  version.
- `server-stop` needs our server. An ASP.NET Core hub sends no Close message
  when it stops.

So a .NET 11 feature is used toward a peer only when the peer has it. In a
program of your own, tell the client which server it talks to with
`ClientOptions.server` (see [J3.2](signalr-network.md#invoke-send-and-stream)).

The sample record holds what a typed payload can go wrong on: camelCase names, an
enum as a number, bytes as base64, a timestamp with seven fraction digits, a
64-bit integer at the edge of the safe range of JavaScript, and a nested array
with an empty element.

```json
{"userName":"ana é 😀","priority":2,"data":"AAH+/w==","sentAt":"2026-12-01T10:15:00.1234567Z","total":9007199254740991,"grid":[[1,2],[],[-3]]}
```

## Run a part of the suite

Arguments after `--` go to the runner. Give `--pair` and `--scenario` any number
of times.

```bash
mise run check:signalr -- --pair aspnet11-jvm
mise run check:signalr -- --pair dotnet10-client --scenario group --scenario user
mise run check:signalr -- --pair silent-node --pair ours-chromium
mise run check:signalr -- --pair signal-term-ours --pair signal-term-aspnet11
mise run check:signalr -- --pair native-hub-dotnet11-client --pair signal-int-native-hub
```

`--pair` takes the name of a pair, of a silent run or of a signal run.
`--scenario` limits the pairs, so a run with `--scenario` and no `--pair` runs
no silent run and no signal run.

The task installs the JavaScript packages with `npm ci` and Chromium with
Playwright, builds the two .NET projects in locked mode, links the Scala.js
client and on Linux the Scala Native program, and then starts each pair: the hub program first, and
the client program when the hub printed its port. Every hub binds port 0, so two
runs on one machine do not collide.

A run of a part says so in its report, so nobody takes it for a whole run:

```text
pass dotnet10-client: 2 of 18 scenarios
  not run regular-cancel: .NET 10 has no cancel of a regular invocation
1 of 1 pairs passed, with only the scenarios group, user
```

## Read the report

A pair that passed gets one line, and one more for each scenario it did not run:

```text
pass aspnet10-jvm: 17 scenarios
  not run regular-cancel: .NET 10 has no cancel of a regular invocation
  not run server-stop: an ASP.NET Core hub sends no Close message when it stops
pass silent-node: 3 silent checks
pass signal-term-ours: 2 signal checks
30 of 30 pairs passed, 4 of 4 silent runs passed, 8 of 8 signal runs passed
```

On Windows each of the seventeen runs with our Scala Native program gets a line,
and the signal runs and the last line are these:

```text
not run ours-native: Kyo has no network backend for Scala Native on this system
…
pass signal-int-ours: 2 signal checks
not run signal-term-ours: the suite has no way to send the event of SIGTERM on Windows
pass signal-int-aspnet10: 2 signal checks
not run signal-term-aspnet10: the suite has no way to send the event of SIGTERM on Windows
pass signal-int-aspnet11: 2 signal checks
not run signal-term-aspnet11: the suite has no way to send the event of SIGTERM on Windows
16 of 16 pairs passed, 3 of 3 silent runs passed, 3 of 3 signal runs passed, 3 signal runs not run, 17 native runs not run
```

On macOS six signal runs run, and the seventeen native runs have another reason:

```text
not run ours-native: Kyo opens no connection from Scala Native on macOS yet (getkyo/kyo#2283)
```

A failure names the pair, the scenario, and the reason that the client gave. The
task then ends with the exit code 1.

```text
FAIL dotnet11-client: group: the note did not arrive
8 of 9 pairs passed
```

The suite never passes in silence. Each of these fails its pair:

| What happened | Report |
| --- | --- |
| The client gave no result line for a scenario | `group: the scenario did not run` |
| The client said that a scenario failed, and also that it passed | The reason of the failure |
| The client gave a result for a scenario that the pair does not run | `regular-cancel: the pair does not run this scenario` |
| The pair ran no scenario at all | `the pair ran no scenario` |
| A .NET program ran on a runtime of another major version | `a .NET 10 program ran on the runtime 11.0.1` |
| A .NET program did not print its runtime | `a .NET 10 program did not report its runtime` |
| An official JavaScript client loaded a package of another major version | `the official JavaScript client 10 loaded the package 11.0.0` |
| An official JavaScript client did not print its package | `the official JavaScript client 10 did not report its package` |
| A program is not installed | `the client program 'bun' did not start:` and the reason of the system |
| The hub did not print its port within 60 seconds | `the server did not start within its time limit` |
| The hub ended before it printed its port | `the server did not start:` and the last lines that it wrote |
| The client did not end in 60 seconds plus 15 seconds for each scenario | `the client did not end within its time limit` |
| The client reported no failed scenario and did not end with the exit code 0 | `the client ended with the exit code 3 and reported no scenario that failed; its last lines:` and what the client wrote last, such as `The page threw TypeError.` |
| The hub did not end with the exit code 0 after `server-stop` passed | `the server ended with the exit code 1 after it was stopped` |
| The server of a signal run ended with another exit code than 0 | `the server ended with the exit code 143 after it was stopped` |
| Server and client of a signal run still ran 15 seconds after the signal | `the server did not stop on SIGTERM: it still ran at the time limit` |
| The client of a signal run reconnected for the other cause | `signal-reconnect-after-close: the client did not report this` and `signal-reconnect-after-loss: the server of this run gives another result` |
| The connection of a signal run closed and no reconnect began | `signal-reconnect-after-close:` and the reason of the client |
| `kill` did not send the signal | `the signal was not sent:` and why |
| The runner reads another system than the task told it | `the signal run did not run: the task read Linux, and the runner read macOS`, and `the native run did not run:` with both systems |
| The program that sends the signal failed, such as a sender on Windows that found no host | `the signal was not sent: the program that sends it ended with the exit code 4` |

When a step fails or times out, the runner ends the whole process tree of the
pair before it goes on. The other pairs still run.

## Pinned peers

| What | Pinned in |
| --- | --- |
| .NET SDK 11.0.101 and 10.0.405, Bun 1.4.5, Node.js 24.14.1 | `.config/mise/config.toml` |
| The SDK that builds the fixtures | `signalr-peers/dotnet/global.json` |
| `Microsoft.AspNetCore.SignalR.Client` 10.0.14 and 11.0.0 | `Client.csproj` and `packages.lock.json` |
| `@microsoft/signalr` 10.0.11 and 11.0.0 | `signalr-peers/js/package.json` and `package-lock.json` |

Before it builds anything the task compares `global.json` with the first `dotnet`
pin of mise. When they differ it stops and names both versions:

```text
FAIL pins: signalr-peers/dotnet/global.json names the .NET SDK 11.0.102, and the first dotnet pin of .config/mise/config.toml is 11.0.101. Give both files the same version.
```

Each .NET build runs on a patch of its own major and minor version
(`RollForward=LatestPatch`), never on a later major version. The fixtures are
not published.

## What the suite found

The full list found three faults in the hub runtime, and this slice fixed them:

- A client that sent an upload stream faster than the handler read it was closed
  when 64 items waited. The official clients send a whole stream at once. The
  session now makes the client wait for room. See
  [upload streams](signalr-network.md#send-an-upload-stream).
- A client was timed out while its messages waited behind a busy handler.
- The Close message of a client timeout did not allow a reconnect.

The first fix brought two more rules, which the review of this slice asked for:

- A call with an upload stream starts at once and does not wait for its turn.
  With the wait, two uploads of one connection could stop each other for good.
- When a call ends before its upload stream, the client of this port ends the
  stream with an error, as the official clients end theirs. The hub can then
  forget the stream.

Stage A of this journey had already moved the JVM client to a WebSocket that
joins fragments, which `kyo-http` 1.0.0-RC7 does not
([getkyo/kyo#2302](https://github.com/getkyo/kyo/issues/2302)).

## What is not in this slice

- The Scala Native client and server on macOS and on Windows.
- A browser other than Chromium, the browser pair against an ASP.NET Core hub,
  and a page of another origin than its hub.
- A silent run in a browser.
- A terminate run on Windows, a signal run with SIGQUIT or Ctrl+Break, and a
  second signal that cuts a stop short. The host tests cover the second signal
  (`WorkerProcessTest`, and `ProcessSignalsTest` of Scala.js and Scala Native).
- TLS between the pairs. Every pair runs on plain HTTP on the loopback address.
- MessagePack, Server-Sent Events, long polling, and automatic reconnect.
- A comparison of speed with ASP.NET Core.
