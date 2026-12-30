# Tasks

## 1. One scenario from Node.js to our hub

- [x] 1.1 Link `signalrCompatJS` as a script with no module into `signalr-peers/scala-js/linked` (ignored by Git), with a first `FetchTransport` and `JsClientProgram`, and make the runner start `ours-node`; verify with `sbt "signalrCompatJS/fastLinkJS; signalrCompatJVM/run --pair ours-node --scenario invoke"`. If the link with no module fails, stop and report.

## 2. The life of a socket and the transport

- [x] 2.1 Add `SocketLife`, its events and its pure step with `SocketLifeLaws` (WEB-2); verify with `sbt "signalrClientJS/testFull"`.
- [x] 2.2 Add `WebHost`, `WebSocketHandle`, `TransportFailure.NotOpened` and the final `FetchTransport` on the step of 2.1 (WEB-1, WEB-2), with `FetchTransportTest` for R151 and R157 (WEB-3); verify with `sbt "signalrClientJS/testFull; signalrClientJVM/testFull; signalrTckJVM/testFull; signalrClientNative/Test/compile"`.

## 3. The Scala.js client program and its pairs

- [x] 3.1 Move the argument parser to shared source, add `ProgramHost` and `PageArguments` with its law, and end a process without `process.exit` (PROG-1); verify with `sbt "signalrCompatJVM/testFull; signalrCompatJS/testFull"` and ten runs of `sbt "signalrCompatJVM/run --pair ours-node --scenario invoke"`.
- [x] 3.2 Make `signalrCompatJVM/run` depend on the link, remove `Pair.runnable` and `Pair.scalaJsClient`, and start the Scala.js client in Node.js and Bun (MATRIX-2), with `CompatLaws` and `RunnerTest`; verify with `sbt "signalrCompatJVM/testFull"` and `sbt "signalrCompatJVM/run --pair ours-node --pair ours-bun --pair aspnet10-node --pair aspnet11-node --pair aspnet10-bun --pair aspnet11-bun"`.

## 4. The browser pair

- [x] 4.1 Add `Pages.respond` with its test, `--page` of `HubProgram`, `Pair.OursInChromium` with `SkipReason.OtherOrigin`, `signalr-peers/js/chromium.mjs` with the pinned `playwright` package, and the pin check of `PinsTest` (BROWSER-1); verify with `sbt "signalrCompatJVM/testFull"` and `sbt "signalrCompatJVM/run --pair ours-chromium"`.

## 5. The silent server leg

- [x] 5.1 Add `RunCheck`, `SilentCheck` and `Run`, and make `ReportLine`, `Judge` and the report take them, with `CompatLaws` and `ReportTest` (SILENT-1); verify with `sbt "signalrCompatJVM/testFull; signalrCompatJS/testFull"`.
- [x] 5.2 Add `Driver.runSilent`, the `silent` arguments of both client programs, `SilentProgram`, and the three silent runs of the runner with `RunnerTest` (R158); verify with `sbt "signalrCompatJVM/testFull"` and `sbt "signalrCompatJVM/run --pair silent-jvm --pair silent-node --pair silent-bun"`.

## 6. Task, CI and the feature

- [x] 6.1 Change `mise-tasks/check/signalr` and the CI job `SignalR peers` (RUN-3), and the scenarios of `signalr_compatibility.feature` for sixteen pairs and the silent leg; verify with `mise run lint:ci`, `sbt "acceptance/testFull"` and `mise run check:signalr`.

## 7. Port parity, review and delivery

- [x] 7.1 Update `PORTING.md` (the stage C section, the pair table, the differences of PORT-1), `openspec/port.yaml`, `CONTEXT.md` and the guides (`signalr-network.md`, `signalr-compatibility.md`); verify with `mise run validate` and `mise run check:docs`.
- [x] 7.2 Run the independent code review and fix its findings.
- [x] 7.3 Run the `Strict` gate (`mise run format`, `lint`, `validate`, `build`, `test:jvm`, `test:js`, `check:docs`) and `mise run check:signalr` locally, reading each log for error lines; Scala Native and the `signalr` slice run in CI.
- [x] 7.4 Sync the specs, archive the change, and open the pull request against `main` with the labels `ci:js`, `ci:native` and `ci:signalr`.
