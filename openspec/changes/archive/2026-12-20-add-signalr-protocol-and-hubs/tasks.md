# Tasks

## 1. Vertical tracer bullet: build wiring, pure protocol core, and echo hub

- [x] 1.1 Wire `signalr` (pure, `dependsOn(core)` only), `hubs`, `signalrTck`, and `acceptance` in `build.sbt` and `.config/mise/config.toml` with `TestCountPlugin` and `checkTestCounts` guards across JVM, Scala.js, and Scala Native; verify with `sbt "checkKyoDependencies; checkTestCounts; signalrJVM/compile; hubsJVM/compile; signalrTckJVM/compile"`.
- [x] 1.2 Implement Unicode-scalar identifiers, redacted `ConnectionToken`/`AccessToken` (redacting values and parse errors), `DepthLimit`/`SizeLimit`/`CountLimit`, surrogate-safe `FrameBuffer`, iterative JSON reader/writer (without echoing raw input on syntax errors), handshake, negotiate, and `HubMessage` ADTs in `moon-lander-signalr`; verify with `sbt "signalrJVM/testFull"` (`N > 0`).
- [x] 1.3 Wire a tracer-bullet end-to-end handshake + typed invocation flow through `ProtocolState`, `HubContract`, `Hub`, and `signalr.feature` on JVM; verify with `mise run test:acceptance`.

## 2. Protocol state machine, streaming, uploads, cancellation, and protocol TCK

- [x] 2.1 Implement immutable `ProtocolState` (including opposite-direction ID independence and same-direction `streamId` vs `started` collision rejection), `MemoryPair`, and pure `KeepAlive` in `moon-lander-signalr`, plus Kyo virtual-time `KeepAliveLoop` in `moon-lander-hubs` covering `R110–R114`; verify with `sbt "signalrJVM/testFull; hubsJVM/testFull"`.
- [x] 2.2 Add `SignalRLaws` in `moon-lander-signalr` (`kyo-test-prop`: chunk-splitting framing associativity including mid-surrogate splits, `utf8Length` parity, JSON/message round-trips, limit and identifier smart-constructor laws, token redaction) and `SignalRProtocolContract` in `moon-lander-signalr-tck` (including `Clock.withTimeControl` boundary tests and same-direction `streamId` collision regression); verify with `sbt "signalrJVM/testFull; signalrTckJVM/testFull"`.

## 3. Payload values and .NET Web-default codecs

- [x] 3.1 Implement `HubValue`, `FiniteDouble`, `HubMap`, 100-ns .NET-compatible UTC `Timestamp`, pure Base64, `ValuePath`, `Codec[A]`, `Arguments[A]`, `EnumMapping`, and `record1`–`record6` in `moon-lander-signalr` covering `R115–R116`; verify with `sbt "signalrJVM/testFull"`.
- [x] 3.2 Add `CodecLaws` in `moon-lander-signalr` (`kyo-test-prop`) and TCK codec coverage in `moon-lander-signalr-tck` verifying round-trips, smart-constructor error paths, camelCase, numeric/string enums, Base64, 7-digit vs 8-digit timestamp precision, JS safe integers, and strict non-rounding numbers; verify with `sbt "signalrJVM/testFull; signalrTckJVM/testFull"`.

## 4. Typed hubs, addressing, Recorder, HubRuntime, and hub TCK

- [x] 4.1 Implement `HubContract`, `HubBuilder`, `Hub`, `Target`, `Membership`, `HubContext`, `CallerClients`, `Clients`, `SingleClient`, `GroupManager`, `Recorder`, and in-memory Kyo `HubRuntime` / `HubSession` (with `onConnected` failure / handshake timeout lifecycle guards, `CountLimit` default 128 slow-client eviction on broadcasts, `onStream` backpressure without `SlowClient` eviction, and bounded upload cleanup) in `moon-lander-hubs` covering `R117–R119`; verify with `sbt "hubsJVM/testFull"`.
- [x] 4.2 Add `HubLaws` in `moon-lander-hubs` (`kyo-test-prop`) and `SignalRHubContract` in `moon-lander-signalr-tck` covering binding errors, error redaction, all 9 `Target` variants, group cleanup, `SingleClient.invoke`, `Recorder`, lifecycle guards, sequential ordering, streaming backpressure, upload cleanup, and slow-client isolation; verify with `sbt "hubsJVM/testFull; signalrTckJVM/testFull"`.

## 5. BDD acceptance, docs, port parity, and cross-target Strict gate

- [x] 5.1 Complete `modules/acceptance/src/test/resources/features/signalr.feature`, `SignalRSteps`, and `@j31.*` / `@R110–R119` assertions in `CucumberAcceptanceTest`; verify with `mise run test:acceptance`.
- [x] 5.2 Write `website/docs/journeys/signalr.md`, wire `website/sidebars.ts` and `website/docs/journeys/roadmap.md`, and update `PORTING.md`, `openspec/port.yaml` (updating `signalr-protocol`, `signalr-payload-codecs`, and `signalr-hubs` statuses and `modules:` lists), and `CONTEXT.md` (adding disambiguated **Hub completion**); verify with `mise run check:docs` and `mise run port:status`.
- [x] 5.3 Run full `Strict` verification across JVM, Scala.js, and Scala Native (`mise run format`, `mise run lint`, `mise run validate`, `mise run build`, `mise run test:jvm`, `mise run test:js`, `mise run check:docs`; Scala Native main + test compiled via `mise run build`, Native binary linking deferred to Linux CI on Windows ARM64 host) with non-zero `kyo-test` counts on every new module.

## Workflow follow-up

- Run an independent `code-review` on the full diff against `origin/main` and close any findings.
- Sync specs and archive `add-signalr-protocol-and-hubs` via OpenSpec (`openspec archive`), then re-run `mise run validate` and `mise run factory:converge`.
- Commit with Conventional Commits (no AI attribution or `Co-Authored-By`), push the branch, and open an unmerged PR against `main`.
