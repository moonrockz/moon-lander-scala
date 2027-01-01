# Design

## Context

`HubConnection` and the WebSocket `wire.WireSocket` are shared sources over two ports: `ClientTransport` (negotiate, open) and `ClientLink` (take, put, flushed, close). The JVM has `KyoNetTransport`, which sends negotiate with `kyo-http` and carries the WebSocket over a `kyo-net` connection. `kyo-http` and `kyo-net` 1.0.0-RC7 are published for Scala Native.

### What the trial of 2027-01-01 showed

| Fact | Evidence |
| --- | --- |
| The JVM transport compiles for Scala Native when its random source and its backend check change. Nothing else of it changed | The trial copy, linked on Linux ARM64 in 80 seconds. It kept everything in one module, so it did not try the split of NATIVE-2 |
| The native client passes the 19 scenarios against the JVM hub | `exit 0`, 19 `pass` lines |
| TLS works, and fails closed | Trusted by `SSL_CERT_FILE`: status 200 and an open socket. Unknown certificate and wrong host: `HttpConnectException` and `NetTlsHandshakeException`, and the server reported the alert `unknown ca` |
| `kyo-net` has no Scala Native backend for Windows | `IoBackendPlatform.registered` holds `io_uring`, `epoll` and `kqueue` |
| `kyo-http` and `kyo-net` in `signalr-client` break its Scala Native tests on Windows | `signalrClientNative/Test/nativeLink` on Windows 11: `sys/socket.h` and `openssl/ssl.h` not found |
| `kyo-net` always compiles a shim that includes `openssl/ssl.h` | `kyo_net_boringssl.c` has no header gate; `kyo_net_openssl.c` has one |
| `java.security.SecureRandom` is not in the library of Scala Native 0.5.12 | The trial read `/dev/urandom` in its place |
| `Flag("kyo.net.backend", "")` reads the name that the program chose before `kyo-net` loads. `Flag.get` gives the name that `kyo-net` read, and nothing before it loads. Neither gives the backend: an empty or unknown name lets `kyo-net` choose | Probe program of 2027-01-01, linked with and without liburing |
| A name that `kyo-net` read stays for the process. Setting the property after an HTTP call changes nothing | Same probe |
| `io_uring` holds the descriptor of a closed connection whose peer never reads, and `epoll` frees it at once | Same probe, 8 MiB queued, 3 of 3 runs each: still open after 3 seconds, and released within 300 ms |
| `getentropy` is in glibc and takes at most 256 bytes | 4, 16 and 256 bytes give 0, 257 gives -1; about 0.3 microseconds for each call |
| `SSL_CERT_FILE` and `SSL_CERT_DIR` add to the trusted certificates and take none away | `ctx_load_system_ca` in `kyo_ssl_common.h`; 112 certificates by default and 113 with one file |
| With the liburing headers on the machine, a link without `-luring` fails | `undefined reference to io_uring_queue_init` |
| `java.security.MessageDigest` is not in the library of Scala Native 0.5.12 | Link error `Unknown type` |

Not proven yet by the trial: macOS, Linux x64, musl, an ASP.NET Core hub as the server, a silent server, and the shared tests of `signalr-compat` on Scala Native.

### What CI showed on 2027-01-01

Run 53129360545, commit `0c638d4`:

- Linux x64 with liburing: 19 of 19 pairs, 4 of 4 silent runs, 6 of 6 signal runs, and the three cases of the backend check with `--ring ready`. So `io_uring` is permitted on that runner.
- macOS ARM64: the program links with the OpenSSL of Homebrew, and then each connection fails with `UnsupportedNetBackend`. The published `kyo-net_native0.5_3` 1.0.0-RC7 holds stubs in the place of its `kqueue` bindings, because Kyo generates them on Linux, which has no `sys/event.h`. So no Scala Native program opens a connection on macOS with the published artifact. This is [Kyo issue 2283](https://github.com/getkyo/kyo/issues/2283), and [pull request 2292](https://github.com/getkyo/kyo/pull/2292) is open for it.

The reason is outside this repository, so task 1.4 stopped there. The owner decided on 2027-01-01 to ship the client for Linux now and to turn macOS on with the Kyo release that holds the fix.

## Goals / Non-Goals

Goals: a Scala Native program on Linux connects to a hub with the behaviour of the JVM client, the suite proves it against our server and both ASP.NET Core hubs, and no other program gets a new system dependency.

Non-goals: see "Out of Scope" in the proposal.

## Decisions

### NATIVE-1. Linux only for now (Owner)

The source runs its native pairs on Linux and macOS. The aim stays the whole matrix on each system, and two systems wait:

- macOS waits for a Kyo release with the fix of issue 2283. Until then the client refuses macOS by itself, with the cause `UnsupportedNetBackend`, and the suite reports the native runs there as not run with that issue as the reason. The client does not pass the question to `kyo-net`, because a later Kyo would then turn macOS on with no evidence of this repository. Turning it on is a change of `NetHost.transport`, `ClientPlan.of`, the link condition in `build.sbt` and the tests that name macOS. The OpenSSL setting of the build already finds Homebrew, which the run of 2027-01-01 proved.
- Windows has no backend in `kyo-net`. [Issue 99](https://github.com/moonrockz/moon-lander-scala/issues/99) tracks it. The port `ClientLink` is the place for a transport of our own, if Kyo gets no backend.

Alternatives for macOS: hold this change until the Kyo release (programs on Linux would wait too, with no need), and replace the generated class with the stubs by one of our own (it depends on an internal name of Kyo and on the order of the class path).

### NATIVE-2. A module of its own (Call)

`kyo-http` and `kyo-net` bring C sources that each program with them on its class path compiles, also when it calls nothing of them. In `signalr-client` they would stop the Windows link of the tests that run there today, and each Linux or macOS program with the core only would need OpenSSL.

So the transport goes to `modules/signalr-client-net`, artifact `moon-lander-signalr-client-net`, for Scala Native only. The build declares it as `crossProject(NativePlatform)`, so its project is `signalrClientNetNative` and the CI contract, which looks for that form, finds it. The package stays `moonrockz.lander.signalr.client`, so a program reads the same on both targets.

Alternatives: the dependencies for Scala Native only when the build runs on Linux or macOS (the published artifact would still carry them, because a release is built on Linux), and the JVM transport in the new module too (it moves a published class for no gain).

### NATIVE-3. Shared sources, not a copy (Call)

`KyoNetTransport.scala` splits in two:

- `modules/signalr-client/.jvm-native/src/main/scala`: the transport, `NetLink` and the failures. They use only `kyo`, `kyo-http`, `kyo-net` and `java.util.concurrent.atomic`.
- One file for each target, `NetHost`, with what differs:

```scala
/** What the transport needs of its target. */
private[client] object NetHost:
  /** Random bytes of the operating system, for masking keys and handshake keys. */
  val entropy: WireEntropy

  /** What has to hold before negotiate, which loads `kyo-net` through `kyo-http`. */
  def beforeNegotiate: Unit < (Sync & Abort[TransportFailure])

  /** The transport of `kyo-net`, or the reason why this client does not run on it. */
  def transport: Transport < (Sync & Abort[TransportFailure])
```

On the JVM `transport` is the check that the class has today and `beforeNegotiate` does nothing, so a refused backend fails at the open there, as now. On Scala Native `beforeNegotiate` is `transport` with its result dropped.

The JVM project and the new module add that directory to their sources. sbt does not add it by itself, and `signalrClientNative` and `signalrClientJS` do not get it.

### NATIVE-4. The random source (Call)

Scala Native calls `getentropy`, which glibc 2.25, musl 1.1.20 and macOS 10.12 have in the C library. It takes at most 256 bytes for each call, opens no file, and the client asks for 4 or 16. If the call fails, the effect panics: a client must not send a predictable masking key. Alternative: `/dev/urandom`, which opens a file for each frame or keeps one open for the process.

### NATIVE-5. The backend (Call)

The close of a connection has to free its descriptor at once. On the JVM `epoll` does that and `io_uring` did not. On Scala Native `kyo-net` prefers `io_uring` to `epoll` when the program was linked with liburing and the kernel permits it.

- Linux: `NetHost.transport` runs these steps.
  1. If `kyo-net` did not load yet and the program chose no name, set the system property to `epoll`. An empty variable counts as no name.
  2. Judge the name. It is the one that `kyo-net` read, or the one that the program chose when `kyo-net` did not load yet. A property that changed after the load has no effect, so it does not count. If the result is a refusal, fail, and do not load `kyo-net`.
  3. Build the transport. If the build throws `NetBackendUnavailableException`, fail with the same refusal.
  4. Judge the name that `kyo-net` read. Another fiber can have loaded it after step 1.
- Each other system: a refusal, and `kyo-net` is not loaded.

The judgement is a pure function of the name and of whether `io_uring` can run here:

```scala
enum Ring:
  case Ready, Missing

enum NamedBackend:
  case Unnamed, Epoll, IoUring, Kqueue
  case Unknown(text: String)

def judge(backend: NamedBackend, ring: => Ring): Maybe[TransportFailure] = backend match
  case Epoll => Absent
  case IoUring | Kqueue => Present(refused)
  // `kyo-net` takes the best backend that it finds.
  case Unnamed | Unknown(_) => if ring == Ring.Missing then Absent else Present(refused)
```

Which name decides is a state of its own, `Deciding`: `Open(chosen)` before `kyo-net` loaded and `Settled(read)` after it. One function reads it, so the chosen name cannot be judged where the read one decides.

`refused` is `TransportFailure.Unreachable("UnsupportedNetBackend")`. `Ring` comes from `kyo_uring_probe_available`, the C function of `kyo-net` that its own choice asks. The client declares it as an external function. A program linked without liburing has it too, and it says no there. The client asks it with the smallest depth that `kyo-net` uses, 256, each time that it judges no name or an unknown one. `kyo-net` chooses `epoll` itself when a deeper ring fails or the build of `io_uring` fails; the client then refuses a program that would have been fine, and names the remedy. The function can also say no where `kyo-net` already runs on a ring, when the process reached a limit, for example by the rings that it holds. So where `kyo-net` read its name already, an `io_uring` descriptor in `/proc/self/fd` decides too. It is not a public API of Kyo: when a later version drops it, the link fails and no check goes missing.

So a program that used `kyo-http` first, for example in its access token function, still connects where `epoll` is the only choice. Where `io_uring` is there too, such a program has to name `epoll` itself, and the failure and the guide say so. `kyo-net` has one transport for a process, so the choice also holds for other code of the program that uses `kyo-net` or `kyo-http`.

Alternative: accept `io_uring`. It keeps the descriptor of a closed connection whose peer never reads, on Scala Native as on the JVM, so a client that reconnects to a stuck server would run out of them.

### NATIVE-6. TLS (Call)

The rules of R154 hold: an unknown certificate and a wrong host name fail the open. On Scala Native the library is the OpenSSL that the program links. The trusted certificates are the files that this OpenSSL uses by default and the bundle files of the system. `SSL_CERT_FILE` and `SSL_CERT_DIR` add to them. They cannot take any away, so a program cannot limit its trust to a private authority with them. The guide says each of these. Where no certificate can be loaded, each open fails; the check is never turned off.

### NATIVE-7. Link settings (Call)

The artifact cannot carry link settings to a program, so the guide gives them:

- `-lssl -lcrypto`.
- `-luring` as well on a Linux machine that has the liburing headers. `kyo-net` compiles its `io_uring` code when it finds them.

In this repository one sbt setting finds them: the variable `OPENSSL_PREFIX` when it is set, Homebrew on macOS, and the system directories on Linux, with `-luring` when `/usr/include/liburing.h` is there. It applies to the new module and to `signalrCompatNative` only, so no other project needs OpenSSL.

### NATIVE-8. The suite (Call)

`OurClient` gets the case `Native`. The matrix follows from it, and a law pins nineteen pairs. Where a run can start is a fact of the run and the system, so the plan decides it, as `SignalPlan.of` does today, and not a filter in the runner:

- `ClientPlan.of(host, rule, asked: Asked.Listed): Either[NativeNotRun, ClientPlan]` is the only way to a `ClientPlan`, and the runner takes a `ClientPlan` where it takes an `Asked.Listed` today. So no pair and no silent run starts without the decision.
- `NativeRun` is an `Asked.Listed` whose client is the native one. `NativeRun.of` is the only way to it.
- `NativeNotRun` has the cases `NoBackend(run: NativeRun)`, `BlockedByKyo(run: NativeRun)` for macOS, and `OtherSystem(run: NativeRun, expected, found)`. Two systems wait for two different things, so each has a reason of its own. It is a type of its own next to `NotRun` of the signal runs, so no reason of one kind can name a run of the other.
- `SuiteResult` gets the case `NativeDidNotRun(notRun: NativeNotRun)`. Each match on `SuiteResult` then fails to compile until it decides the case. The report, the summary ("4 native runs not run") and the exit code name native runs by themselves.
- `SignalSystem`, `SignalHost` and `SignalRuns` become `SuiteSystem`, `SuiteHost` and `RequiredRuns`, because they are no longer about signals only.

`--require-signal-runs <system>` becomes `--require-runs <system>`: on that system each run that it supports must run. So a wrong reading of the system in CI fails and cannot skip a native pair. The option is a part of this repository only, so the old name goes away.

The native program reads the same arguments as the others through `ClientArguments`, writes its lines through `ReportLine`, and waits half a second for a Close frame in the silent run, as the JVM program does.

### NATIVE-9. Evidence (Call)

| Claim | Evidence |
| --- | --- |
| The core and the WebSocket on Scala Native | The shared tests of `signalr-client` and `signalr-tck`, as before |
| The transport over a real socket | `KyoNetTransportContract` in the new module: fragments and the close handshake, a refused upgrade, no listener, an interrupt of an open, a close with no answer, and the end of a connection right after a Close frame. The server of the test is a plain `ServerSocket` and shares no code with the client. It takes its SHA-1 from the `openssl` program, because Scala Native has no `MessageDigest` and the one of the client is the code under test |
| TLS | A certificate that the `openssl` program makes, served by the TLS listener of `kyo-net`: trusted, unknown, and for another host. The client trusts it through `SSL_CERT_FILE`, set with `setenv` before the open, as a program does, and not through a setting of `NetTlsConfig`, which would go around the trust files |
| The backend rule | A table test of `judge`, and the self-check of the native client program |
| Real peers | Three pairs and the silent run on Linux in CI for each change of a SignalR module |

`kyo-net` reads its backend once for a process, so one test program cannot show the cases of R613. The native client program has a mode `backend-check <case>` with one process for each case: no name, no name after an HTTP call, and `io_uring` by name. It connects to a listener of its own.

- The expected outcome of each case is written down for a machine with a ring and for one without. It does not come from `judge`, which is the code under test.
- The case after an HTTP call first checks that this call reached the server and that `kyo-net` read no name with it. Without that the client would choose by itself, and the case would show nothing.
- Where the connection has to succeed, the program reads `/proc/self/fd`: an `io_uring` descriptor there fails the case. A first step shows that this reading finds one when `io_uring` runs by name.
- The caller states which machine it is, with `--ring ready` or `--ring missing`, and the program fails when the machine is another one. Without the option it takes what it finds, so a developer needs no liburing.
- CI runs the cases in two jobs: with `--ring ready` in the Linux job of the SignalR peers, which installs `liburing-dev`, and with `--ring missing` in the job of the Scala Native tests, which does not.

A test that blocks in `java.net` runs on `OwnThread`, which is JVM-only today. It moves to sources that the JVM and Scala Native share.

The JVM keeps its own test class. The cases that both targets can run move to shared test sources with the sources that they test.

### NATIVE-10. Lists of projects (Call)

- `signalrClientNetNative` and `signalrCompatNative` join the root aggregate, `checkTestCounts` and `test:native:protocols`.
- On macOS both link, and the tests that open a connection are not registered. One test takes their place there: negotiate and the open are refused, and no connection reaches a listener.
- Neither links on Windows. So `test:windows-native:protocols` leaves both out, and `test:native:protocols` gets a `run_windows` that prints what it leaves out and starts `test:windows-native:protocols`. So `mise run check` still passes on a Windows machine, with the heap limit of that script, and no third list exists.
- The CI contract compares the lists, and reads `run` and `run_windows` by themselves. It names these two projects as the only exceptions and fails for any other difference.
- Both still compile on Windows with `mise run build`, because the C sources compile at the link.
- The new artifact gets a module guide, an entry in `website/modules.ts` and a place in `scripts/release/verify.sh`.

## Risks

- `kyo-http` 1.0.0-RC7 leaves the TCP connection open when the client refuses a certificate. This is known on the JVM and reported upstream. It holds on Scala Native too until a test shows otherwise, and the guide says so.
- Kyo can release the fix for macOS without a notice here. [Issue 47](https://github.com/moonrockz/moon-lander-scala/issues/47) tracks what this repository waits for in Kyo.
- The Scala Native job took 25 of its 30 minutes with the two new projects, so its limit is now 45 minutes.
- The Linux job of the SignalR peers gets longer by the link of one program: 80 to 100 seconds on the development machine.
