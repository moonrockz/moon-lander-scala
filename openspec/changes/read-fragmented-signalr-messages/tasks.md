# Tasks

## 1. Vertical tracer bullet: the JVM client reads fragments from a real hub

- [x] 1.1 Move `wire.WebSocketWire`, `Sha1` and `acceptKey` to `moon-lander-signalr` (`moonrockz.lander.signalr.wire`) with `WebSocketWireTest`, and make `Http1`, `ConnectionLoop` and the server and TCK tests import it; verify with `sbt "signalrJVM/testFull; signalrServerJVM/testFull; signalrTckJVM/Test/compile"` (`N > 0`).
- [x] 1.2 Add the state type `WireSocket.Phase` and the socket over `wire.ClientLink` (`Upgrade`, `HandshakeKey`, `WireEntropy`, `WireSocket`), and `KyoNetTransport` with its `NetLink` state; remove `KyoHttpTransport`, its test and its line in `scripts/standards/known-flags.txt`; add `kyo("kyo-net")` to the JVM side of `signalrClient`; verify with `sbt "signalrClientJVM/compile; signalrClientJS/compile; signalrClientNative/compile"`.
- [x] 1.3 Move `LiveNetwork` and `SignalRNetworkSteps` to `KyoNetTransport` and run the J3.2 contract and the acceptance feature on it; verify with `sbt "signalrClientJVM/testFull; signalrTckJVM/testFull; acceptance/testFull"`.
- [x] 1.4 Run the J3.2 sample client with `KyoNetTransport` against scratch ASP.NET Core hubs on .NET 10 and 11 by hand (eleven checks, a stream of 200 items, an echo of 10 kB) and record the result in the design.

## 2. The socket: handshake, fragments, close, and limits

- [x] 2.1 Add `UpgradeTest` for the request head, each rule of a `101` answer, refusals, status lines, prefixes and the head bound; verify with `sbt "signalrClientJVM/testFull; signalrClientJS/testFull"`.
- [x] 2.2 Add `MemoryLink` and `WireSocketTest` for R152 (two fragments, bytes one at a time, a Ping between fragments, the bound over all fragments, a close that the server never answers under `Clock.withTimeControl`), both close orders, a server that reads nothing, the end of the connection, a binary message, a masked server frame, a refused upgrade, a wrong accept key, the end before the answer, and an interrupt of the handshake; verify with `sbt "signalrClientJVM/testFull; signalrClientJS/testFull"`.
- [x] 2.3 Check that the tests can fail: nine mutations of `WireSocket`, `Upgrade` and `KyoNetTransport`, each restored afterwards; verify with `sbt "signalrClientJVM/testFull"` for each.

## 3. The JVM transport: real sockets and TLS

- [x] 3.1 Add `KyoNetTransportTest` against a server on plain Java sockets that writes and reads frame bytes by hand: two fragments and the close handshake, a refused upgrade with its status, a port with no listener, and the backend rule; verify with `sbt "signalrClientJVM/testFull"`.
- [x] 3.2 Add the TLS cases of R154 against a `SSLServerSocket` with a certificate that `keytool` makes for the test: trusted, unknown, and for another host; verify with `sbt "signalrClientJVM/testFull"`.

## 4. Documents, review and delivery

- [x] 4.1 Update `website/docs/journeys/signalr-network.md` (the client transport section, the platform table, the examples), `PORTING.md` (the stage A section, the J3.2 rows, difference 17) and `openspec/port.yaml`; verify with `mise run check:docs` and `mise run validate`.
- [x] 4.2 Run the independent code review and fix its findings: the request head refuses text beyond visible ASCII, one finalizer of the open ends the socket, an interrupted read ends the socket, `MaskKey` has a type, and the tests end real connections.
- [ ] 4.3 Run the `Strict` gate (`mise run format`, `lint`, `validate`, `build`, `test:jvm`, `test:js`, `check:docs`) and check the changed Scala files with `scala-cli fmt --check`; Scala Native runs in CI.
- [ ] 4.4 Sync the specs, archive the change, and open the pull request against `main` with the labels `ci:js` and `ci:native`; close issue #29 when it merges.
