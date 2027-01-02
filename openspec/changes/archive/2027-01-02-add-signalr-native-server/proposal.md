# SignalR Server on Scala Native (J3.7)

## Why

The hub runtime and the HTTP and WebSocket codecs of `moon-lander-signalr-server` run on Scala Native, but only the JVM binds a socket. So a Scala Native program cannot serve a hub. The owner decided on 2026-12-31 to aim for the 24 pairs and the two servers of the source, and J3.6 added the client. This change adds the second server.

A trial of 2027-01-01 compiled the JVM listener for Scala Native with a new random source and a new backend check, and ran it on Linux ARM64 (WSL, Ubuntu 26.04):

| Check | Result |
| --- | --- |
| The tests of the listener, of the hosted hub and of the live network contract | 46 of 46 |
| The eleven pairs with our server: our four clients, Chromium, two .NET clients, four official JavaScript clients | 11 of 11 |
| SIGINT and SIGTERM to the hosted hub program | 2 of 2, exit code 0 |
| 5,214 connections that the client reset | The process stays up, and its descriptors stay flat |
| Steady traffic with a heap limit of 1 GB | **Out of memory after 3,888 connections** |

The last row is the reason why this change is more than a build setting. The JVM hub served 58,029 connections of the same load with about 74 MB of live memory.

## What Changes

```mermaid
journey
    title J3.7 Serve a SignalR hub from a Scala Native program
    section Serve
      j37.native Bind a hub server in a Scala Native program on Linux: 5: Developer
      j37.host Run it as a hosted service that a signal stops with 0: 5: Operator
    section Last
      j37.steady Keep its memory bounded under steady traffic: 5: Operator
      j37.pending Take many negotiate requests that no client follows: 5: Operator
    section Prove
      j37.pairs Run the scenario list of every client against it: 5: Developer
      j37.report Read in the report why Windows and macOS do not run it: 3: Operator
```

- New module `moon-lander-signalr-server-net` (Scala Native only): `HubServer` and `HubHosting` for Linux, with the names, the package and the rules of the JVM.
- New module `moon-lander-signalr-net` (Scala Native only): the choice of the network backend and the random source of the system. The client of J3.6 has them today, and the server needs the same. The client module uses it too.
- The listener takes cancelled timers out of the queue of the clock at once, so they do not hold memory until their time limit.
- A negotiate request costs the same with many pending connections as with one, on each target. The review of this design found that each request walked all of them.
- `moon-lander-signalr-compat` runs its eleven pairs with our server against both servers, thirty pairs in all, and both signal runs of our hub program against both, eight in all. A new load run checks the memory.
- `PORTING.md`, `openspec/port.yaml` and the guides.

### Out of Scope

- macOS, which waits for a Kyo release ([Kyo issue 2283](https://github.com/getkyo/kyo/issues/2283)), and Windows, where `kyo-net` has no backend ([issue 99](https://github.com/moonrockz/moon-lander-scala/issues/99)). The reasons are those of the client.
- TLS in the listener. The JVM listener has none either: a proxy ends TLS.
- A change of Kyo or of the garbage collector of Scala Native.
- The memory of other long waits in a Scala Native program, such as the timers of actors. The design names the cause, so a later change can use it.
- The server of the source on wasm.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `signalr-server`: R129 names Scala Native. R670 (network backend of the Scala Native listener), R671 (memory under steady traffic) and R672 (cost of a pending connection) are new.
- `signalr-hubs`: R144 gets a scenario for Scala Native.
- `signalr-compatibility`: R146 lists thirty pairs, R159 and R169 eight signal runs, and R614 covers the Scala Native server.

## Tracking

Wave J3, after J3.6 (#101). The source is the requirement "Server targets" of `openspec/specs/signalr-server` of `moonrockz/moon-lander` at the `PORTING.md` pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, and its compatibility suite.

## Impact

- `modules/signalr-server`: the listener and the hosted service move to sources that the JVM and the new module share. The JVM artifact keeps its API and its behaviour.
- `modules/signalr`: the registry of negotiated connections, with the same API.
- `modules/signalr-server-net` and `modules/signalr-net` (new, Scala Native, published), `modules/signalr-client-net` (its private `NetHost` gets smaller). Domain code stays free of I/O.
- `modules/signalr-compat`, `build.sbt`, `.config/mise/config.toml`, `mise-tasks/check/signalr`, `scripts/ci`, `scripts/release/verify.sh`, `website`.
- A program that uses the new module needs the OpenSSL headers and libraries, as with the client, although the listener has no TLS: `kyo-net` compiles its C sources in each program.
- `conformance/lock.json`, `conformance/reference.json`, the TCK features and `scripts/qualification/` stay untouched.
