# SignalR Client on Scala Native (J3.6)

## Why

The connection core of `moon-lander-signalr-client` runs on Scala Native, but no transport gives it a network there. So a Scala Native program cannot reach a hub, and the source has a native client. The owner decided on 2026-12-31 to aim for the 24 pairs and the two servers of the source. This change adds the client. The listener is the next change.

A trial of 2027-01-01 linked the JVM transport for Scala Native with two small changes and ran the 19 scenarios on Linux ARM64 (WSL, Ubuntu 26.04, Clang 23):

| Client | Server | Passed |
| --- | --- | --- |
| Native | The JVM hub program of this port | 19 of 19 |
| Native | A trial listener on Scala Native | 19 of 19 |
| JVM | The same trial listener | 19 of 19 |

The same program refused a certificate that it does not trust and one for another host. It completed negotiate and the upgrade when `SSL_CERT_FILE` named the certificate.

## What Changes

```mermaid
journey
    title J3.6 Connect a Scala Native program to a SignalR hub
    section Call
      j36.native Connect a Scala Native program to a hub on Linux: 5: Developer
      j36.secure Connect it to a wss hub whose certificate the system trusts: 4: Developer
    section Prove
      j36.pairs Run the scenario list for it against our server and ASP.NET Core 10 and 11: 5: Developer
      j36.silent Run it against a server that stays silent: 4: Developer
    section Operate
      j36.report Read in the report why Windows and macOS run no native pair: 3: Operator
```

- New module `moon-lander-signalr-client-net` (Scala Native only): `KyoNetTransport` for Linux, on `kyo-http` and `kyo-net`. It has the name, the package and the rules of the JVM transport, and it runs on `epoll`.
- `moon-lander-signalr-client`: the parts of `KyoNetTransport` that both targets share move to a source directory that the JVM and the new module compile. The JVM artifact and its API stay as they are.
- `moon-lander-signalr-compat` gets a Scala Native client program, three pairs (`ours-native`, `aspnet10-native`, `aspnet11-native`) and the silent run `silent-native`. The suite then has nineteen pairs and four silent runs.
- On Windows and macOS the suite reports the three native pairs and `silent-native` as not run, each system with its own reason. They do not fail the task there. The task names the system that must run them, as it does for the signal runs, so its option `--require-signal-runs` becomes `--require-runs`.
- `mise run check:signalr` links the native client on Linux.
- CI: the new module and the native tests of the suite join one half of `Scala Native` on Linux. The Windows half and a local `mise run test:native` on Windows leave both out, and the CI contract names that exception.
- `PORTING.md`, `openspec/port.yaml` and the guides: what runs where, what a program has to install and link, and the open points.

### Out of Scope

- Scala Native on macOS. The published `kyo-net` 1.0.0-RC7 opens no connection there ([Kyo issue 2283](https://github.com/getkyo/kyo/issues/2283)). The owner decided on 2027-01-01 to ship the client for Linux and to add macOS with the Kyo release that holds the fix.
- Scala Native on Windows. `kyo-net` 1.0.0-RC7 has no backend there, and its C sources do not compile there. The source runs its native pairs on Linux and macOS only. A transport for Windows needs a backend in Kyo or sockets of our own ([issue 99](https://github.com/moonrockz/moon-lander-scala/issues/99)).
- The Scala Native listener and its pairs. They are the next change.
- A TLS library other than OpenSSL, and a trust store of the program.
- MessagePack, Server-Sent Events, long polling and automatic reconnect.
- The `kyo-net` backend `io_uring`, as on the JVM.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `signalr-client`: R151 names Scala Native, R154 covers the native transport, and R613 (network backend of the native transport) is new.
- `signalr-compatibility`: R146 lists nineteen pairs, R158 adds the native client, R159 and R169 have the new name of the option, and R614 (systems of the native client) is new.

## Tracking

Wave J3, after J3.5 (#87). The source is the requirements "Native WebSocket" and "Client targets" of `openspec/specs/signalr-client` of `moonrockz/moon-lander` at the `PORTING.md` pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, and its compatibility suite, which CI runs on Linux and macOS.

## Impact

- `modules/signalr-client`: sources move, with no change of behaviour on the JVM. The module gets no new dependency on any target. Domain code stays free of I/O.
- `modules/signalr-client-net` (new, Scala Native, published): depends on `signalr-client`, `kyo("kyo-http")` and `kyo("kyo-net")`.
- `modules/signalr-compat` (JVM, Scala.js, and now Scala Native; not published).
- `build.sbt`, `mise-tasks/check/signalr`, `.config/mise/config.toml`, `.github/workflows/ci.yml`, `.github/actions/signalr-peers`, `scripts/ci`.
- A program that uses the new module needs the OpenSSL headers and libraries to build, and the OpenSSL libraries to run. Where the liburing headers are installed, it links liburing too. A program that uses only the connection core does not.
- `conformance/lock.json`, `conformance/reference.json`, the TCK features and `scripts/qualification/` stay untouched.
