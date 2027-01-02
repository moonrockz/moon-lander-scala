# Domain Context & Vocabulary

Shared domain terms for `moonrockz/moon-lander-scala` (aligned with `moonrockz/moon-lander` and
[Moonbase](https://github.com/moonrockz/moonbase)).

| Term | Meaning |
| --- | --- |
| **Application (`AppName`)** | Validated, immutable identifier for an application built on Moon-Lander. |
| **Host** | Runtime lifecycle container that loads configuration, starts hosted services, handles shutdown signals, and drains resources cleanly within a `TimeLimit`. |
| **Service plan** | Immutable registrations for a run. Each eligible service receives cleanup even after partial startup. |
| **Stop reason** | First terminal cause accepted in a run. Later faults can change the exit status. A signal is a stop reason and never an exit status. |
| **Public text (`PublicText`)** | Text that a program chose to show to people about a failure. An exception has none. |
| **Run control** | Per-run authority to request an application or embedder stop. Its read-only token permits synchronous polling. |
| **Signal probe** | Parent-owned reader of the current signal: interrupt, terminate or quit. Each child retains its first observed signal. |
| **Process signals (`ProcessSignals`)** | The signals of the operating system for a program that owns its process. One run has them at a time: the first signal asks for a stop, which ends with the status of the outcome, and the second ends the process with the status of that signal. |
| **Completion** | One handoff of an immutable outcome and selected code after reporting. A later signal changes neither of them. |
| **Log close** | Frozen per-sink delivery counts at acknowledgement or deadline, or an indication that no session opened. |
| **TimeLimit** | Validated positive finite duration used for timeouts, shutdown budgets, and deadlines (bridged cleanly to Kyo `Duration`). |
| **Diagnostic** | Structured, typed error/warning/info record with stable code, severity, source span/location, and pluggable rendering. |
| **Key path (`KeyPath`)** | A checked sequence of field names, written as a dotted path such as `greeting.name`. |
| **Origin** | The source that supplied a field's winning value, including its file path or environment variable when applicable. |
| **Primary file** | The optional application TOML file, replaced by a required file when the operator passes `--config`. |
| **Deployment environment** | A case-sensitive name that selects one adjacent file, such as `check.Production.toml`. |
| **Active profile** | A selected name retained in the resolved order even if it has no adjacent file. |
| **Configuration Profile** | Opt-in ordered configuration overlay (e.g. `postgres`, `metrics`) with recorded provenance and secret redaction. |
| **Actor** | Scoped consumer that processes one typed message at a time and owns its current state. |
| **Actor reference** | Send-only access to a single actor lifetime. Its owner keeps a handle that can shut the actor down. |
| **Mailbox admission** | Acceptance of a message into the actor's FIFO queue. A bounded mailbox counts queued messages and excludes the active handler. |
| **Runtime event** | An optional observation of an actor starting, ending or missing a message. A channel has no application publishing operation. |
| **Payload policy** | A typed choice of which message data an undelivered event can disclose. Omission is the default. |
| **Reply port** | Typed destination for the first answer to one request. The port expires on reply, abandonment or actor termination. |
| **Branch** | A typed input with a stable identity in a single scatter-gather operation. |
| **Gather state** | Immutable snapshot of a coordination run. Each event produces the next snapshot and ordered actions. |
| **Gather report** | Completion status and one outcome per branch in submission order. |
| **Fan-out limit** | Maximum concurrent branches for one coordination run. |
| **Worker slot** | One fixed position with at most one active session call. Routed pools queue by slot. First-available pools share the two FIFO priority tiers. |
| **Managed worker pool (`ManagedPool[Q, A]`)** | Supervised, fixed or elastic pool of `ManagedSession` workers with per-slot restart budgets, backoff, idle retirement, bounded admission, single-authority deadlines, and clean shutdown (`ManagedWorkerPlatform`). |
| **Rendezvous placement (`Membership`, `Rendezvous`)** | Portable unsigned 64-bit SplitMix64 highest-random-weight mapping from `KeyHash` to `SlotId` with lowest-ID tie-breaking, moving only keys owned by an added or removed slot. |
| **Key fencing** | Safe handoff invariant that holds queued work for a key while an in-flight call for that same key settles on its previous slot after a membership revision change. |
| **Service directory (`ServiceDirectory[Q, A]`)** | Immutable registry mapping unique checked `ServiceName`s to distinct, isolated `ManagedPool` instances without sharing queues, permits, or slots. |
| **First-available dispatch** | Assignment of the next independent job to the session that has been ready longest. |
| **Queue limits** | Separate pool-wide bounds for pending calls awaiting dispatch and blocked producers awaiting admission. |
| **Scheduled send** | A scope-owned send. Cancellation stops future admissions and keeps already admitted messages. |
| **Fixed delay** | Time from admission of one tick to the next attempt. A blocked tick postpones the following delay. |
| **Receive program** | A reusable description of what a single consumer reads, how it continues and which value it produces. |
| **Receive projection** | The value a synchronous selector extracts from a matching message. Skipped messages retain their order and capacity cost. |
| **Receive completion** | The outcome visible to every joiner after cleanup, carrying the final value, mailbox closure, cancellation or a failure cause. |
| **Actor name (`ActorName`)** | Checked, case-sensitive identifier of 1–128 ASCII characters (letter first, then letters, digits, `_`, `-`, or `.`) that an actor scope can reserve for one actor at a time. |
| **Actor address (`ActorAddress`)** | Opaque, immutable, process-unique lifetime identity carrying an optional `ActorName` and diagnostic text, granting no send or lifecycle authority. |
| **Actor scope (`ActorScope`)** | Explicit scope-owned lifetime container that atomically reserves actor names, tracks live and initializing actors, and cancels/joins their cleanup on scope exit. |
| **Actor directory (`Directory[M]`)** | Immutable finite set of typed `ActorRef[M]` send references keyed by exact `ActorAddress` whose operations never affect actor ownership or lifetimes. |
| **Name conflict (`NameConflict[M]`)** | Immutable ambiguity result returned by `Directory.lookup` when two or more distinct actor addresses in a directory share the same `ActorName`. |
| **Request responder (`RequestActor[Req, Res]`)** | Scope-owned request/response actor that answers each caller automatically from one async handler without protocol enums or explicit reply plumbing. |
| **Serialized service (`ServiceRef[S]`)** | Scope-owned actor that executes typed closures sequentially against one private state value with heterogeneous per-call return types and zero state or closure leakage on close. |
| **Message destination (`Destination[-M]`)** | Send-only contravariant abstraction over actors, replies, Kyo channels, and custom callbacks whose `contramap` adapts messages synchronously before admission without extra queues. |
| **Scoped topic (`Topic[M]`)** | Typed publish/subscribe fan-out channel delivering events to a snapshot of subscriber `Destination[M]` values whose subscriptions detach automatically when their owning `ActorScope` exits. |
| **Actor test clock** | A virtual clock that orders actor deadlines by due time and registration. Tests can await application work between deadlines. |
| **Keyed timer** | Actor-owned scheduled send whose key permits replacement and removal of stale queued ticks. |
| **Decider actor** | A mailbox that serializes commands for one event stream and owns its hydrated state and version. |
| **Reactor** | A pure mapping from an event to zero or more commands, in emission order. |
| **Projection checkpoint** | The last global position saved after successful processing of a batch. |
| **Hub completion (`HubMessage.Completion`)** | SignalR Hub Protocol type 3 wire message terminating an invocation, server stream, or upload stream with exclusively `NoResult`, `Result`, or `Error` (distinct from host **Completion**). |
| **Hub contract (`HubContract`)** | Immutable declaration of a hub name and its unique case-sensitive hub methods and client methods with typed argument and result codecs. |
| **Target (`Target`)** | Plain inspectable value identifying which open hub connections receive a client invocation (all, caller, others, connections, groups, or users). |
| **Hub endpoint (`HubEndpoint`)** | Transport-free decision for one HTTP request at a hub path: a response, or an upgrade that binds one hub session. |
| **Negotiation** | Server record made by `POST <hub path>/negotiate` that holds a connection ID, a connection token, and the identity. One WebSocket can attach to it before it expires. |
| **Request admission (`RequestAdmission`)** | Program decision to admit or deny one HTTP request before routing, for example by its `Origin` header (distinct from actor mailbox admission). |
| **Authenticator** | Program code that maps the credentials of a request to an identity or a refusal. A refusal is `401` with no upgrade. |
| **Hub connection (`HubConnection`)** | Typed client side of one hub session: start, invoke, send, stream, client methods, and close information. |
| **Client transport (`ClientTransport`)** | The two operations a hub connection needs from a network: a negotiate request and an open WebSocket. |
| **Compatibility pair (`Pair`)** | One server and one client of the SignalR compatibility suite, where at least one side is Moon-Lander and the other is Moon-Lander or a peer. A pair of two peers does not exist. |
| **Compatibility run (`Run`)** | Two processes of the compatibility suite and what the client is asked for: a compatibility pair with scenarios of the list, a silent run, or a signal run. |
| **Silent run** | A compatibility run of a Moon-Lander client against the silent server, which accepts a WebSocket and then sends nothing or only the handshake response. It makes the silent checks (`SilentCheck`) and no scenario of the list. |
| **Signal run** | A compatibility run that sends a stop signal to a server while the official JavaScript client holds a connection to it: SIGINT or SIGTERM on Linux and macOS, and Ctrl+C on Windows. The server is a hub that a Moon-Lander host runs, or an ASP.NET Core hub as the reference. It makes the signal checks (`SignalCheck`), and the server has to end with the exit code 0. A system gives each run a plan (`SignalPlan`) with the way of its signal, or the reason why the run starts no process (`NotRun`). Windows has no plan for a terminate run. |
| **Native run (`NativeRun`)** | A compatibility run whose client or server is the Scala Native program of Moon-Lander. Linux gives it a plan (`ClientPlan`, or `SignalPlan` for a signal run). Each other system gives the reason why it starts no process (`NativeNotRun`), and the report does not count it as passed. |
| **Load run (`Load`)** | A run of the hub program of Scala Native under a heap limit, while plain sockets make many sessions, messages or negotiate requests. It fails when the program ends, an answer is missing, or a connection stays open. It is no compatibility run (`Run`). |
| **Peer** | Real SignalR software of Microsoft that a compatibility pair runs against: an ASP.NET Core hub, the .NET client, or `@microsoft/signalr` in Node.js or Bun. |
| **Compatibility scenario (`Scenario`)** | One check of the compatibility suite, described one time as data with what it needs from a pair. Every client program runs it against the same hub contract (distinct from a Gherkin scenario). |
| **Hub drain (`DrainReport`)** | Bounded stop of a hub: new requests get `503`, open invocations may finish, and the report counts the connections it closed and the invocations it cancelled at the time limit. |
| **User Journey** | End-to-end human goal modeled as a Mermaid `journey` diagram with stable step keys traced through OpenSpec requirements, Gherkin `.feature` scenarios (`cucumber-scala`), and verification evidence. |
| **TCK (Technology Compatibility Kit)** | Reusable black-box conformance suite verifying that any implementation or adapter satisfies a contract's behavioral, boundary, and error invariants. |
| **Functional Core / Kyo Shell** | Pure, immutable, total domain models paired with explicit Kyo effect boundaries (`Abort`, `Env`, `Emit`, `Clock`, `Resource`, `Async`). |
