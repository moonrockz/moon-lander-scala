# Design

## Context

`HubConnection` and the WebSocket `wire.WireSocket` are shared sources over two ports: `ClientTransport` (negotiate, open) and `ClientLink` (take, put, flushed, close). The JVM has `KyoNetTransport`, which sends negotiate with `kyo-http` and carries the WebSocket over a `kyo-net` connection. `kyo-http` and `kyo-net` 1.0.0-RC7 are published for Scala Native.

### What the trial of 2027-01-01 showed

| Fact | Evidence |
| --- | --- |
| The JVM transport compiles for Scala Native when its random source and its backend check change | The trial copy, linked on Linux ARM64 in 80 seconds |
| The native client passes the 19 scenarios against the JVM hub | `exit 0`, 19 `pass` lines |
| TLS works, and fails closed | Trusted by `SSL_CERT_FILE`: status 200 and an open socket. Unknown certificate and wrong host: `HttpConnectException` and `NetTlsHandshakeException`, and the server reported the alert `unknown ca` |
| `kyo-net` has no Scala Native backend for Windows | `IoBackendPlatform.registered` holds `io_uring`, `epoll` and `kqueue` |
| `kyo-http` and `kyo-net` in `signalr-client` break its Scala Native tests on Windows | `signalrClientNative/Test/nativeLink` on Windows 11: `sys/socket.h` and `openssl/ssl.h` not found |
| `kyo-net` always compiles a shim that includes `openssl/ssl.h` | `kyo_net_boringssl.c` has no header gate; `kyo_net_openssl.c` has one |
| `java.security.SecureRandom` is not in the library of Scala Native 0.5.12 | The trial read `/dev/urandom` in its place |
| `kyo.Flag.get("kyo.net.backend")` is public and gives the value that `kyo-net` uses | Source of `kyo-config` 1.0.0-RC7 |

Not proven by the trial: macOS, Linux x64, an ASP.NET Core hub as the server, a silent server, and `io_uring` on Scala Native.

## Goals / Non-Goals

Goals: a Scala Native program on Linux and macOS connects to a hub with the behaviour of the JVM client, the suite proves it against our server and both ASP.NET Core hubs, and no other program gets a new system dependency.

Non-goals: see "Out of Scope" in the proposal.

## Decisions

### NATIVE-1. Linux and macOS only (Owner)

The source runs its native pairs on Linux and macOS. `kyo-net` has no backend for Windows, so a Windows client would need sockets of our own. This change does not add them. The owner can ask for them later as a change of its own, and nothing here stands in its way: the port `ClientLink` is the place for it.

### NATIVE-2. A module of its own (Call)

`kyo-http` and `kyo-net` bring C sources that each program with them on its class path compiles, also when it calls nothing of them. In `signalr-client` they would stop the Windows link of the tests that run there today, and each Linux or macOS program with the core only would need OpenSSL.

So the transport goes to `modules/signalr-client-net`, artifact `moon-lander-signalr-client-net`, for Scala Native only. The package stays `moonrockz.lander.signalr.client`, so a program reads the same on both targets.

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
  /** The reason why the WebSocket does not run on the backend that `kyo-net` chose. */
  def refused(transport: Transport): Maybe[TransportFailure] < Sync
```

The JVM project and the new module add that directory to their sources. `signalrClientNative` and `signalrClientJS` do not.

### NATIVE-4. The random source (Call)

Scala Native calls `getentropy`, which glibc 2.25, musl 1.1.20 and macOS 10.12 have in the C library. It takes at most 256 bytes for each call, opens no file, and the client asks for 4 or 16. If the call fails, the effect panics: a client must not send a predictable masking key. Alternative: `/dev/urandom`, which opens a file for each frame or keeps one open for the process.

### NATIVE-5. The backend (Call)

The close of a connection has to free its descriptor at once. On the JVM `epoll` does that and `io_uring` did not. On Scala Native `kyo-net` prefers `io_uring` to `epoll` when the program was linked with liburing and the kernel permits it.

- macOS: `kqueue` is the only backend. Nothing to check but the system.
- Linux: before the first use of `kyo-net` the transport sets the system property `kyo.net.backend` to `epoll` when neither the property nor the variable `KYO_NET_BACKEND` is set. It then reads `Flag.get("kyo.net.backend")`. When the value is not `epoll`, because the program chose another one or used `kyo-net` before, the open fails with `TransportFailure.Unreachable("UnsupportedNetBackend")`.
- Each other system: the same failure.

`kyo-net` has one transport for a process, so the choice also holds for other code of the program that uses `kyo-net` or `kyo-http`. The guide says so, and says how to choose the backend by name.

### NATIVE-6. TLS (Call)

The rules of R154 hold: the trust store of the platform decides, and the host name must match. On Scala Native the library is the OpenSSL that the program links. Its default paths are the trust store, and `SSL_CERT_FILE` and `SSL_CERT_DIR` change them. A store that cannot be loaded fails the open; it never turns the check off.

### NATIVE-7. Link settings (Call)

The artifact cannot carry link settings to a program, so the guide gives them: `-lssl -lcrypto`, and on macOS the directories of Homebrew `openssl@3`. In this repository one sbt setting finds them: the variable `OPENSSL_PREFIX` when it is set, Homebrew on macOS, and the system directories on Linux. It applies to the new module and to the native client program only, so no other project needs OpenSSL.

### NATIVE-8. The suite (Call)

`OurClient` gets the case `Native`. The matrix follows from it, and a law pins nineteen pairs. Where a run can start is a fact of the run and the system, so it is one pure function and not a filter in the runner:

```scala
/** Whether a run can start on a system. */
enum Runs:
  case Here
  case NotHere(reason: NotRun)
```

The runner already has this for signal runs. This change extends `NotRun` with the native client and uses the same path in the report, the summary and the exit code. `--require-signal-runs <system>` becomes `--require-runs <system>`: on that system each run that it supports must run. So a wrong reading of the system in CI fails and cannot skip a native pair.

The native program reads the same arguments as the others through `ClientArguments`, writes its lines through `ReportLine`, and waits half a second for a Close frame in the silent run, as the JVM program does.

### NATIVE-9. Evidence (Call)

| Claim | Evidence |
| --- | --- |
| The core and the WebSocket on Scala Native | The shared tests of `signalr-client` and `signalr-tck`, as before |
| The transport over a real socket | `KyoNetTransportContract` in the new module: fragments and the close handshake, a refused upgrade, no listener, an interrupt of an open, a close with no answer, and the end of a connection right after a Close frame. The server of the test is a plain `ServerSocket` and shares no code with the client |
| TLS | A certificate that the `openssl` program makes, served by the TLS listener of `kyo-net`: trusted, unknown, and for another host |
| The backend rule | A table test of the pure decision, and one leaf that reads the real choice |
| Real peers | Three pairs and the silent run on Linux in CI for each change of a SignalR module, and on macOS by label and each night |

The JVM keeps its own test class. The cases that both targets can run move to shared test sources with the sources that they test.

## Risks

- `kyo-http` 1.0.0-RC7 leaves the TCP connection open when the client refuses a certificate. This is known on the JVM and reported upstream. It holds on Scala Native too until a test shows otherwise, and the guide says so.
- macOS is not tried. The first task group runs the pair `ours-native` there in CI. If it fails, the change stops and the owner decides.
- The Linux job of the SignalR peers gets longer by the link of one program: 80 to 100 seconds on the development machine.
