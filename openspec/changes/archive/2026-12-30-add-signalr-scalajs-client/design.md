# Design

## Context

This is stage C of J3.3, the last one. Stage A (#62) gave the JVM client its WebSocket on `kyo-net`. Stage B (#64) added the suite of `moon-lander-signalr-compat`: one scenario list (19 scenarios), a runner that starts each pair as two processes, and nine pairs with the JVM on our side.

What is there:

- `moon-lander-signalr-client` is a cross project. `HubConnection` and the protocol run on the JVM, Scala.js and Scala Native over the port `ClientTransport` (`negotiate`, `open`) and `ClientSocket` (`receive`, `send`, `close`). `KyoNetTransport` in `.jvm` is the only network transport. A transport says with `headerAuthorization` whether its WebSocket takes a bearer header; with `false` the connection core puts the token in `access_token` (R142).
- `Matrix.scala` holds `OurClient.Js(host: JsHost)` with `JsHost.Node` and `JsHost.Bun`, and `Pair.all` has fifteen pairs. `Pair.runnable` gives the nine without a Scala.js client, and the runner answers "The Scala.js client has no network transport yet." for the others.
- `Driver.scala` is shared source: it runs the scenarios for any `ClientTransport`. `ClientProgram` and `HubProgram` are JVM programs in `.jvm/Programs.scala`.
- `ServerOptions.fallback` answers each request for a path that is not of the hub. The server sends no CORS header.
- `browser-tests/` runs Playwright 1.66.0 for the browser slice of CI. The job `SignalR peers` installs `java sbt node dotnet bun`.

### Trial of 2026-12-30

A first transport of about 100 lines (`fetch`, `WebSocket`, a mailbox for the events) and a Scala.js main for Node.js were linked with `signalrCompatJS/fastLinkJS` and started by the runner as `node main.js <arguments>` and `bun main.js <arguments>`. On Windows 11 ARM64 with Node.js 24.14.1 and Bun 1.4.5:

| Pair | Passed | Not run |
| --- | --- | --- |
| `ours-node` | 19 | none |
| `ours-bun` | 19 | none |
| `aspnet10-node` | 17 | `regular-cancel`, `server-stop` |
| `aspnet11-node` | 18 | `server-stop` |
| `aspnet10-bun` | 17 | `regular-cancel`, `server-stop` |
| `aspnet11-bun` | 18 | `server-stop` |

These are the numbers of the JVM client for the same servers. `fragments` passed, so both hosts put a message of ASP.NET Core in fragments together before `onmessage`. `user` passed, so both hubs read the token from `access_token`. The trial ran no browser and no silent server, and its transport has no test and no rule for an interrupt.

### The source

The source requirement "Client targets" of `signalr-client` says that the client runs on native and on js, that on js one program source runs in a browser, in Node.js and in Bun, and that it needs no Node.js module and no browser global other than `fetch` and `WebSocket`. Its one scenario runs one program in Chromium, Node.js and Bun against one server and completes the same invocation on each. The source suite also runs each of its clients against a server that stays silent, and says that its js builds need this most.

### Adversarial review of 2026-12-30

A reviewer probed Node.js 24.14.1 and Bun 1.4.5 against a hand-written RFC 6455 server and read the code. It ran no browser. What it found, and what this design does with it:

| Finding | Evidence | Decision |
| --- | --- | --- |
| A script may close a WebSocket only with 1000 or 3000 to 4999 | `close(1003)` throws `InvalidAccessError` in Node.js; an exception in `onmessage` ends a Node.js or Bun process with the exit code 1 | WEB-2: a message that is not text closes with 1000, and the transport gives the end itself |
| A WebSocket that does not open always gives `error` and then `close(1006)` | A refused port and a 403 on the upgrade, in both runtimes | WEB-2: one failure, `NotOpened`, for both |
| After a local `close` toward a server that sends no Close frame, `onclose` does not come | No event in 13 seconds in both runtimes | WEB-2: `close` ends the life at once |
| `bufferedAmount` falls to 0 after the end in Node.js and keeps its value in Bun | 20 MiB written to a server that does not read | WEB-2: the wait looks at the life first |
| The error of a rejected `fetch` holds the URL in Bun (`path`) and in Node.js (`cause`, message), and the `ErrorEvent` of a Bun WebSocket holds it too | Probes | WEB-2: only the `name` of an error is read, and nothing of an event |
| `fetch` cannot be stopped without `AbortController`, a third global | Platform | WEB-2: an interrupted negotiate drops its response |
| The hub program serves the hub with the short timeout on another port, so a page cannot negotiate with it | `Programs.scala`, `Runner.scala`, `Driver.scala` | BROWSER-1: the browser pair does not run the two scenarios of that hub |
| The JVM socket waits five seconds for the Close frame of the server | `WireSocket.close`, `SignalRTimeDefaults.CloseGrace` | SILENT-1: the JVM client of the silent leg waits half a second, and the window is six seconds |
| A silent run is no pair, and a silent check no scenario | `Report.scala`, `Runner.scala` | SILENT-1: the types `Run` and `Check` |
| `Pair.scalaJsClient` ends in a wildcard | `Matrix.scala` | MATRIX-2: it goes away |
| Node.js on Windows aborts when `process.exit` follows a `fetch` and a WebSocket within about 50 milliseconds | 5 of 5 runs, assertion in `src\win\async.c` | PROG-1: the program sets `process.exitCode` and lets the process end |
| The linked file is 7.4 MB, and the Kyo runtime reads `process`, `performance`, `setTimeout` and other globals | The linked file of the trial | R151 speaks of the transport only |

The module-less link, each behaviour in Chromium, and the timing of the JVM client against the silent server are not proven by the review. Tasks 1.1, 3.1 and 4.2 prove them or stop the stage.

## Goals / Non-Goals

Goals:

- A Scala.js program connects to a hub with `FetchTransport`, in a browser, in Node.js and in Bun.
- The six pairs of the Scala.js client in Node.js and Bun run in the suite, and one more pair runs the same linked program in Chromium.
- The silent server leg runs for each client of ours that is a process.
- `mise run check:signalr` and the CI job run all of it.

Non-goals: see "Out of Scope" in the proposal.

## Decisions

### WEB-1. One transport on `fetch` and `WebSocket` (Owner)

`FetchTransport` lives in `modules/signalr-client/.js`. It is the transport of every Scala.js host, because a browser, Node.js from 22 and Bun give the same two globals. `headerAuthorization` is `false`: the `WebSocket` of a browser takes no request header, and one rule for all three hosts keeps one program source.

The transport reaches its host through one port, so a test gives it a host of its own. The port takes the parsed URL and the token as values, so a URL text with a token exists only inside the host. What comes back has a type of its own too: a close code, an amount of unsent bytes and the name of an error are no plain numbers and texts.

```scala
/** The two things that the transport needs of its host. */
trait WebHost:
  /** `POST` to `url` with an empty body and the bearer token. The promise gives the status and the body. */
  def post(url: HubUrl, bearer: Option[AccessToken]): js.Promise[NegotiateHttpResponse]
  /** A new WebSocket to `url`. Its events go to `events`. */
  def webSocket(url: HubUrl, events: WebSocketEvents): WebSocketHandle

/** One WebSocket of the host. */
trait WebSocketHandle:
  def unsent: UnsentBytes
  def send(text: String): Unit
  /** Close with the code 1000, the one standard code that a script may send. */
  def close(): Unit

/** The close code that a host reports: 1000 to 4999. */
final case class EndCode private (value: Int)
/** The bytes that a WebSocket took and has not sent: zero or more. */
final case class UnsentBytes private (count: Double)
/** The `name` of an error of the host. Only `WebHost.nameOf` makes one. */
final case class ErrorName private[client] (text: String)

object WebHost:
  /** The globals `fetch` and `WebSocket` of a browser, of Node.js or of Bun. */
  val global: WebHost
```

`WebHost.global` is the one place that reads a global. Each callback of the host catches what its body throws, because an exception in `onmessage` ends a Node.js process, and a step of the transport that fails ends the socket.

`WebSocketEvents.text` and `WebSocketHandle.send` take a plain text. At the host each text is a valid WebSocket message, so there is no rule for a type to state here. The rule that a text holds hub frames belongs to `ClientSocket.send` and `ClientSocketEvent.Text` of the port, which are older than this change and plain too; a type for them is a change of its own.

Alternatives: the `ws` package or `node:http` (a Node.js module, which R151 forbids and a browser lacks), `scalajs-dom` (a dependency for two calls, and its types name browser objects that Node.js lacks), and a transport for each host (three sources to keep equal).

### WEB-2. The life of a socket is one value (Call)

```scala
/** The life of one WebSocket of the transport. `H` is the socket of the host. */
enum SocketLife[+H] derives CanEqual:
  /** The host has made no socket yet. */
  case Unmade
  /** The host made the socket and has not said that it is open. */
  case Opening(socket: H)
  /** The host opened the socket, and the fiber that waits for the open has not taken it. */
  case Opened(socket: H)
  /** The socket is open, and the program has it. */
  case Open(socket: H)
  /** The socket ended. `code` is the close code of the host, and none when the transport ended it. */
  case Ended(code: Option[EndCode])
```

One atomic reference holds it, with the socket of the host inside, so there is no second place that could disagree. Each event is a pure step `(SocketLife, SocketEvent) => (SocketLife, Vector[SocketEffect])`:

| Event | `Unmade` | `Opening` | `Opened` | `Open` | `Ended` |
| --- | --- | --- | --- | --- | --- |
| Host: made a socket | `Opening` | close the new one | close the new one | close the new one | close the new one |
| Host: opened | no change | `Opened`; wake the fiber that waits | no change | no change | no change |
| Fiber: takes the socket | no change | no change | `Open` | no change | no change |
| Host: text | no change | no change | the text goes to the reader | the text goes to the reader | no change |
| Host: data that is not text | no change | no change | `Ended(None)`; close; end to the reader | the same | no change |
| Host: error | no change (the close follows) | no change | no change | no change | no change |
| Host: closed with `code`, or made no socket | `Ended`; the open fails | `Ended(code)`; the open fails | `Ended(code)`; end to the reader | the same | no change |
| Fiber: its wait is over | `Ended(None)`; the open fails | `Ended(None)`; close; the open fails | `Ended(None)`; close; end to the reader | no change: the program has the socket | no change |
| Program: `close` | `Ended(None)`; the open fails | `Ended(None)`; close; the open fails | `Ended(None)`; close; end to the reader | the same | no change |

- The steps are pure, and `SocketLifeLaws` states them for every order of five of the nine events.
- A step and its effects run in one turn of the JavaScript thread, so no interrupt and no event comes between a new life and what follows from it.
- The wait for the open runs in a `Sync.ensure` whose finalizer sends "its wait is over". The fiber takes the socket in a step of its own before that. So a wait that ends by an interrupt at any step, also right after the host opened the socket, closes a socket that nobody took. An interrupt after the take and before the connection core owns the socket is the window of `ClientTransport.open` that each transport has; it is not closed here.
- The reader gets texts and the end from a mailbox. The end stays the oldest item (`Mailbox.takeKeeping`, one step), so each later read gives it too and no interrupt can lose it.
- `send` writes when the life is `Open` and gives `false` otherwise. A write that the host refuses gives `false`.
- A program `close` ends the life at once. Node.js and Bun send no `onclose` when the server answers no Close frame, so a wait for it would never end.
- A WebSocket that does not open gives `error` and then `close(1006)` for a refused upgrade and for a server that is not there. The transport cannot tell them apart, so `TransportFailure` gets the case `NotOpened`, and the start fails with `ClientError.WebSocketFailed(None, …)`. The JVM transport still gives the status of a refused upgrade (R136).
- Only the `name` of an error is read (`TypeError`, `SyntaxError`), never its message, its `cause` or another property, and nothing of an event object but `data` and `code`.
- Negotiate is `fetch` with `POST`, an empty body, the bearer header, `redirect: "manual"` and `cache: "no-store"`. The connection core follows a SignalR redirect itself (R137). A browser gives the status 0 for an HTTP redirect, and the start fails as for each status that is not 200. An interrupted negotiate cannot stop its `fetch` without `AbortController`, so the transport drops the response when it comes.
- `WebSocket.send` takes any amount and never waits. So a write waits while the life is `Open` and more than 1 MiB waits unsent, with a look every 10 milliseconds. This keeps the rule of R153 that a slow server slows the producer of an upload stream. The life is read first, because Bun keeps the unsent amount after the end.

Alternative for the write: no bound, as the official JavaScript client has none. It breaks the rule that the JVM transport keeps.

Not there on Scala.js: the bound of R152 for one received message (the host reads a whole message before it gives it), and the close code 1009. `ClientOptions.maxMessageSize` still bounds each hub message after the read.

### WEB-3. Tests of the transport without a network (Call)

- `SocketLifeLaws`: each cell of the table, and for each order of five of the nine events that the life never leaves `Ended`, the open has at most one answer, the reader gets at most one end behind its texts, and each socket of the host is held, was closed one time, or was ended by the host.
- `FetchTransportTest` gives the transport a `WebHost` of the test, written in Scala. Its WebSocket fires events when the test says so, and also inside `close()`, as Node.js does. It covers a socket that does not open, a rejected `fetch` whose message holds the URL, two reads after the end, an interrupt of the open before and after the host opened the socket, a host that makes no socket, a binary message, a close with no answer, a write that the host refuses, the wait of a write and its end when the socket ends, and a negotiate response that comes after an interrupt.
- `WebHostTest` puts a `fetch` and a `WebSocket` of the test in place of the globals. It proves what `WebHost.global` asks of them (the `POST`, the bearer header, no redirect, no cache, the `ws` URL, the close code 1000) and what it reads of their answers (the status and the body, the name of an error, text and other data, the close code). For R151 it runs a start through the host of the test while both globals fail each call. The tests of a class run at the same time and a global is one for all, so these checks are the steps of one test.

`HubConnection` itself is already covered on Scala.js by `SignalRClientContract` over `MemoryNetwork`. The real hosts are proven by the pairs. The close codes of a real host, a binary message of a real server and the unsent amount of a real host are not: `HubConnection` does not use the code, no hub of the suite sends binary data, and no scenario writes 1 MiB.

### PROG-1. One linked client program for three hosts (Call)

`ClientProgram.parse` moves to shared source (`ClientArguments.parse`), so the JVM program and the Scala.js program read the same arguments. `.js` gets `JsClientProgram`, the main of the linked file. It finds its host at the start:

```scala
/** Where the linked client program runs. */
enum ProgramHost:
  /** Node.js or Bun: arguments from `process.argv`, lines to `process.stdout`. */
  case Process(process: js.Dynamic)
  /** A page: arguments from the fragment of its URL, lines to `console.log`. */
  case Page(location: js.Dynamic)
```

`process` is a global of Node.js and Bun and no module, and only the fixture program uses it, not the transport. The file is linked with `fastLinkJS` as a script with no module (`ModuleKind.NoModule`), so `node`, `bun` and a `script` element load the same bytes. Its directory is fixed and ignored by Git: `signalr-peers/scala-js/linked/main.js`. `signalrCompatJVM/run` depends on the link, so the runner never starts an old file.

At its end a process sets `process.exitCode` and lets the runtime end, with a timer that does not hold the process open and ends it after two seconds if a handle is left. A call of `process.exit` right after a `fetch` and a WebSocket aborts Node.js on Windows. A page writes each result line with `console.log`, and at the end `exit <code>`.

The fragment of the page URL holds the arguments as one JSON array of texts, percent-encoded. `PageArguments` encodes and decodes it, with a law for the round trip.

### MATRIX-2. Sixteen pairs (Owner)

`Pair.runnable` and `Pair.scalaJsClient` go away: `Pair.all` runs. The browser gets a case of its own, because it runs against our server only:

```scala
enum Pair derives CanEqual:
  case Ours(client: OurClient)                       // 3
  case OurServerWith(partner: Partner)               // 6
  case OurClientWith(client: OurClient, hub: DotNet) // 6
  /** Our server and our Scala.js client in a page of Chromium. */
  case OursInChromium                                // 1
```

Each pair now has a client that can start, so `Failure.NoClient` and the `Either` of the client launch go away. `JsHost` stays the two hosts outside a browser, so no type can name the official client in a browser or a browser against an ASP.NET Core hub. A law pins sixteen. The names are `ours-node`, `ours-bun`, `aspnet10-node`, `aspnet10-bun`, `aspnet11-node`, `aspnet11-bun` and `ours-chromium`. Each match on `Pair` names every case, with no wildcard.

Alternative: `JsHost.Chromium`, which gives eighteen pairs. The two with an ASP.NET Core hub need a page from that hub or CORS in the fixture, and R151 asks for one server.

### BROWSER-1. The page comes from the hub (Call)

A page reaches a hub of another origin only with CORS headers, which the server does not send. So `HubProgram --page <linked script>` serves two more paths through `ServerOptions.fallback`: `/client.html`, a page with one `script` element, and `/main.js`, the linked file. `Pages.respond` is a pure function from a request and the two files to a response, with a unit test. Page and hub then have one origin, which is the way the server guide gives.

The hub with the short client timeout listens on another port, so it has another origin and the page cannot negotiate with it. `ours-chromium` does not run `keep-alive-timeout` and `close-reconnect`, with the new `SkipReason.OtherOrigin` in the report. Seventeen scenarios run in the page.

The client of `ours-chromium` is `node chromium.mjs <time limit> <arguments>` in `signalr-peers/js`. It starts Chromium with the `playwright` package (1.66.0, pinned in `package-lock.json`), attaches to the console before it opens `http://127.0.0.1:<port>/client.html#<fragment>`, copies each line of the console to its standard output, and ends with the code of the `exit` line. It ends with 1, and says why on its standard error, when the page throws, crashes, does not load `main.js`, or writes no `exit` line within the time limit that the runner gave it, which counts from the start of the program. The runner waits a moment for both outputs of a client that ended, and puts their last lines into the failure of a client that ended with a fault, so the reason is in the report. The pin check of the runner (`--pins`, which each run makes first) fails when `signalr-peers/js` and `browser-tests` pin different Playwright versions, with `PinsTest` for the rule.

Alternatives: CORS in `moon-lander-signalr-server` (a new feature of the server with its own rules for credentials, and not what the source does), no negotiation for the short hub in a page (the two scenarios would then test another start than on each other pair), and a Playwright spec in `browser-tests` (a second runner for one pair, with its own report).

### SILENT-1. The silent server and its three checks (Call)

`SilentProgram` (JVM, in `.jvm`) listens on two ports of the loopback address and writes `ready <mute port> <quiet port>`:

- `mute` accepts the WebSocket upgrade and sends nothing.
- `quiet` accepts the upgrade, answers the handshake request with `{}` and the record separator, and sends nothing more. It reads and drops what the client sends.

Neither answers a negotiate request: a client of a silent run skips negotiation, because the checks are about the WebSocket. The program is a plain socket server of the JDK with the upgrade of RFC 6455; it uses no module of this port for the server side, so a fault of our server cannot hide a fault of the client. `SilentServerTest` runs the three checks of the JVM client against it without a second process.

A silent run is no pair, and a silent check is no scenario of the list, so both get a type:

```scala
/** What a client program is asked to do and reports with one line. */
sealed trait RunCheck:
  def id: ScenarioId
enum Scenario(...) extends RunCheck   // the nineteen of the list
enum SilentCheck(val id: ScenarioId) extends RunCheck derives CanEqual:
  case MuteStart    // the start fails at the handshake timeout
  case QuietTimeout // the connection ends at the server timeout
  case QuietCancel  // a cancelled invocation ends, and the stop works

/** One run of the suite: two processes. */
enum Run derives CanEqual:
  case OfPair(pair: Pair)
  /** The silent server and a client of ours that is a process. */
  case Silent(client: OurClient)

/** What one run asks of its client. The checks go with the kind of the run. */
enum Asked derives CanEqual:
  case OfPair(pair: Pair, scenarios: Vector[Scenario])
  case Silent(client: OurClient, silent: Vector[SilentCheck])
```

`ReportLine.Passed` and `Failed` hold a `RunCheck`, and a law says that no two checks share an ID. A `--scenario` limits the pairs only, so a run that names one runs no silent run. The runner, `Judge` and the report take an `Asked`, so no call can ask a pair for a silent check or a silent run for a scenario. The two silent servers have a type each, `MuteServer` and `QuietServer`, so a client cannot take one for the other. `Driver.runSilent` runs the checks for any `ClientTransport` with a handshake timeout and a server timeout of two seconds each, and measures on the Kyo clock: not before the timeout, and within six seconds. The cancel check also says that the invocation still waited when the cancel came, that it ended by the cancel, and that the connection stayed open. Each client program takes `silent <mute URL> <quiet URL> <check>…` in place of the scenario arguments. The runner has three silent runs after the pairs, `silent-jvm`, `silent-node` and `silent-bun`, and `--pair silent-node` selects one. A run with no result line for a check fails, as a pair does (R146, R158).

The JVM socket waits for the Close frame of the server before it ends, five seconds by default, and the silent server sends none. The JVM client program of a silent run sets that wait to half a second, so its checks end at about two and a half seconds.

The browser has no silent run. The silent server is no hub of ours and serves no page, so a page would have another origin than it.

### RUN-3. The task and the CI job (Owner)

`mise-tasks/check/signalr` runs `npm ci` in `signalr-peers/js` and then installs Chromium with the Playwright of that directory (`npx --no-install playwright install chromium`), before the runner starts. The CI job `SignalR peers` installs it with its system packages (`--with-deps`), after `npm ci`. The link of the Scala.js client is part of `signalrCompatJVM/run` (PROG-1). `scripts/ci` already selects the slice for a change under `modules/signalr*/` and `signalr-peers/`.

### EVID-1. Where each requirement is proven (Call)

| Requirement | Without a peer | With peers |
| --- | --- | --- |
| R151 client targets | `FetchTransportTest` with a host of the test while the globals fail | `ours-node`, `ours-bun`, `ours-chromium` with one linked file |
| R157 web transport | `SocketLifeLaws`, `FetchTransportTest` | `user` (token in the URL) on the seven Scala.js pairs; a refused start is not run by a pair |
| R142 transport without headers | The existing contract tests, and `FetchTransportTest` | `user` on the seven Scala.js pairs |
| R145 Scala.js client and ASP.NET Core | `CompatLaws` for the skip of the browser pair | The four pairs `aspnet10-node`, `aspnet10-bun`, `aspnet11-node`, `aspnet11-bun` |
| R146 sixteen pairs | `CompatLaws`, `RunnerTest`, the feature | The report lists each pair |
| R158 silent server | `RunnerTest` with small programs in place of the clients; `ReportTest` | `silent-jvm`, `silent-node`, `silent-bun` |

### PORT-1. Differences from the source (Call)

1. Sixteen pairs where the source has 24: one server of ours, no native client, and the browser as one pair where the source has a single invocation in Chromium.
2. The browser pair runs seventeen scenarios, not one invocation. It does not run the two of the hub with the short timeout.
3. The transport waits while more than 1 MiB waits unsent; the source has no such bound.
4. The silent leg runs for three clients of ours, not for the clients of Microsoft and not in a browser.
5. The page of the browser pair comes from the hub program through `fallback`.
6. On Scala.js a WebSocket that the server refused gives no status, and a received message has no size bound of the transport.

## Performance and ergonomics

`FetchTransport` adds no dependency. The linked client is about 7 MB with `fastLinkJS`, and is not published. The seven new pairs and the silent leg add about one minute to the task on the development host (54 seconds for five pairs in the trial), and the link and the Chromium install add to the CI job.

## Risks / Trade-offs

- **Chromium in the CI job.** The install adds time and a download to `SignalR peers`. `PinsTest` keeps the Playwright version equal to the one of `browser-tests`.
- **`ModuleKind.NoModule`.** A dependency with a JavaScript import would not link. The linked file of the trial holds no `require` and no `import`. Task 1.1 links with no module first and stops the stage if it does not.
- **Timing of the silent checks.** They measure real time. The window is two to six seconds for a timeout of two.
- **Bun and the `WebSocket` global.** Bun has its own implementation, which differs from Node.js in three places that the review measured. The life of WEB-2 depends on none of them.
- **A page that never ends.** `chromium.mjs` ends with 1 at its time limit and closes the browser, and the runner ends the process tree as for each client.
- **The end of a Node.js process.** A handle that stays open delays the end by two seconds. Task 2.1 runs `ours-node` with one scenario ten times on Windows.

## Open Questions

- Should `signalr-compatibility` become `ported` in `openspec/port.yaml` after this stage? The differences of PORT-1 stay. Recommended: `partial` stays until the owner decides, with the differences listed.
