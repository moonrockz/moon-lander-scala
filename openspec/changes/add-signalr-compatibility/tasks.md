# Tasks

## 1. Vertical tracer bullet: one invoke on four pairs, in CI

- [ ] 1.1 Wire `signalrCompat` in `build.sbt` (`CrossType.Pure` with `.jvm` sources, `TestCountPlugin`, `publish / skip := true`, forked JVM `run`, root aggregate, `checkTestCounts`, `test:jvm`, `test:js`) and add the build outputs of the peers to `.gitignore`; verify with `sbt "signalrCompatJVM/Test/compile; signalrCompatJS/Test/compile; show signalrCompatJVM/publish/skip"` and `mise run lint`.
- [ ] 1.2 Add the state types first: `DotNet`, `JsHost`, `OurClient`, `Partner`, `Pair`, `Needs`, `Scenario` (with `Invoke` only), `ScenarioId`, `Support`, `SkipReason`, `Port`, `RuntimeVersion`, `ReportLine`, `Failure`, `Verdict`, and the pure `support` and `judge`, with `CompatLaws` for the pair counts and tests of `judge` for a passed result, a failed result and a missing result; verify with `sbt "signalrCompatJVM/testFull; signalrCompatJS/testFull"` (`N > 0`).
- [ ] 1.3 Add the runner core: a process in a `Scope` whose release ends the whole tree, the `ready` and client time limits of RUN-2, hub programs that end with their standard input, and the class path through `CLASSPATH` (or an argument file if that fails), with a test that starts a child that never answers and sees it ended; verify with `sbt "signalrCompatJVM/testFull"`.
- [ ] 1.4 Add the scenario hub contract with `add`, the shared driver for `Invoke`, `HubProgram` (port 0, `ready` line) and the JVM `ClientProgram`, and run the pair of our server with our JVM client; verify with `sbt "signalrCompatJVM/run --pair ours-jvm"`.
- [ ] 1.5 Pin `dotnet` and `bun` in `.config/mise/config.toml`; add `signalr-peers/dotnet` (`Hub`, `Client`, `Directory.Build.props`, `global.json`, lock files) and `signalr-peers/js` (`package.json`, `package-lock.json`, `client.mjs`) for `invoke` only; add `mise run check:signalr`; verify with `mise run check:signalr --pair dotnet11-client --pair aspnet11-jvm --pair official11-node` (the names the runner prints).
- [ ] 1.6 Add the slice `signalr` to `scripts/ci` (the path rule, the label, the push rule, tests, `ci_scope.feature`), the job to `.github/workflows/ci.yml` with an explicit tool list for each job, and the slice to the table in `README.md`; verify with `mise run lint:ci` and one run of the job on the pull request.
- [ ] 1.7 Create `website/docs/journeys/signalr-compatibility.md` with the journey outline and the matrix, wire `website/sidebars.ts` and `website/docs/journeys/roadmap.md`; verify with `mise run check:docs`.

## 2. Upload streams from the client

- [ ] 2.1 Make `ProtocolState` record the invocation that owns each outgoing upload and drop the uploads of an ended invocation, with a law that no outgoing upload outlives its invocation; verify with `sbt "signalrJVM/testFull; signalrJS/testFull"`.
- [ ] 2.2 Add `UploadMethod`, the `Producer` state and `HubConnection.invoke` with an upload stream (the bound of 32 items for one connection, the producer stopped when the invocation ends), and the cases of R153 to `SignalRClientContract` over `MemoryNetwork`, including a completion that arrives before the producer starts; verify with `sbt "signalrTckJVM/testFull; signalrTckJS/testFull; signalrClientNative/Test/compile"`.
- [ ] 2.3 Add the upload section to `website/docs/journeys/signalr-network.md`; verify with `mise run check:docs`.

## 3. The whole scenario list on the nine pairs

- [ ] 3.1 Complete `Scenario` (19 cases), `support` and `CompatLaws` (R145, R146); verify with `sbt "signalrCompatJVM/testFull; signalrCompatJS/testFull"`.
- [ ] 3.2 Complete the scenario hub (all methods of SCN-2, the short hub, the token as user) and the `Sample` codec with a round trip test against the wire text of the source (R148); verify with `sbt "signalrCompatJVM/testFull; signalrCompatJS/testFull"`.
- [ ] 3.3 Complete the shared Scala driver for the 19 scenarios and run our server with our JVM client; fix each defect in the module that owns it, with a unit test there; verify with `mise run check:signalr --pair ours-jvm`.
- [ ] 3.4 Complete the ASP.NET Core hub and the .NET client for both target frameworks (runtime line, `/short`, token as user, `slow` from .NET 11 only) and run the two pairs of our server with the .NET clients and the two pairs of our JVM client with the hubs; verify with `mise run check:signalr` and those four `--pair` names.
- [ ] 3.5 Complete `client.mjs` for `@microsoft/signalr` 10.x and 11.x and run the four pairs in Node.js and in Bun; verify with `mise run check:signalr` and those four `--pair` names.

## 4. Runner rules and the silent server

- [ ] 4.1 Complete the runner (`--pair`, `--scenario`, `--parallel`, the report with skipped scenarios and reasons, the exit code, the wrong runtime check, the SDK drift check, the `DOTNET_*` variables) with tests for `judge`, the report text and the drift check (R146, R147, R149, R150); verify with `sbt "signalrCompatJVM/testFull"`.
- [ ] 4.2 Add `signalr_compatibility.feature` and its steps to `modules/acceptance` for the scenarios of R145 to R150 that need no peer (missing pair, missing result, one failed scenario, wrong runtime, SDK drift, regular cancel toward .NET 10); verify with `sbt "acceptance/testFull"`.
- [ ] 4.3 Add `silent-server.mjs` and the silent leg for our JVM client; verify with `mise run check:signalr`.

## 5. Port parity, review and delivery

- [ ] 5.1 Update `PORTING.md` (the stage B section, the pair table from a local run with its date, commit and host, the differences of PORT-1), `openspec/port.yaml` and `CONTEXT.md` (pair, scenario, peer); replace the table with the run of the CI job in a later commit of the pull request; verify with `mise run validate` and `mise run check:docs`.
- [ ] 5.2 Run the independent code review and fix its findings.
- [ ] 5.3 Run the `Strict` gate (`mise run format`, `lint`, `validate`, `build`, `test:jvm`, `test:js`, `check:docs`) and `mise run check:signalr` locally, reading each log for error lines; Scala Native and the `signalr` slice run in CI.
- [ ] 5.4 Sync the specs, archive the change, and open the pull request against `main` with the labels `ci:js`, `ci:native` and `ci:signalr`.
