# Tasks

## 1. Pending connections (LISTEN-4)

- [x] 1.1 Write the case with 200,000 pending connections and the law against a model that looks at each entry; see the case fail on time
- [x] 1.2 `Negotiations` keeps its keys in the order of `add`, and `expire` takes from the front

## 2. Shared sources of the listener (LISTEN-1, LISTEN-2)

- [x] 2.1 `moon-lander-signalr-net`: `NetBackend` and `SystemEntropy` out of `NetHost`, with their tests; the client uses them
- [x] 2.2 `HubServer` and `HubHosting` move to `.jvm-native`; `ServerHost` of the JVM keeps today's rule
- [x] 2.3 `HubServerContract`, `HubHostingContract` and `RawClient` move to the tests of `.jvm-native`; the JVM keeps its own cases
- [x] 2.4 `LiveNetwork` moves to `modules/signalr-tck/.jvm-native`

## 3. The listener on Scala Native (LISTEN-1, LISTEN-3)

- [x] 3.1 `moon-lander-signalr-server-net` with its `ServerHost`, the typed refusal, and the case for a system without a backend
- [x] 3.2 `clockFor` with its tests: no cancelled timer stays, the clock of a caller stays
- [x] 3.3 The shared cases, the hosted hub and the live network contract pass on Linux

## 4. The suite (LISTEN-5)

- [x] 4.1 `OurServer`, the thirty pairs, the eight signal runs, and `NativeRun` for a native side, with their tests
- [x] 4.2 The hub programs and `Pages` are shared, and one linked program takes its role
- [x] 4.3 `backend-check` covers a bind, and a server with a client in one process

## 5. The load run (LISTEN-6)

- [x] 5.1 The load client and the task `check:signalr-load`
- [x] 5.2 Each load fails without its cure, and passes with it
- [ ] 5.3 The heap limit measured on the CI machine, with its margin

## 6. Lists and words (LISTEN-8)

- [x] 6.1 Root aggregate, `checkTestCounts`, `test:native:protocols`, the CI contract, the release list
- [x] 6.2 `PORTING.md`, `openspec/port.yaml`, `CONTEXT.md`, the module pages and the guides, with the limits of memory
- [x] 6.3 The table in the Purpose of `signalr-compatibility` gets the second server when the specs are synced

## 7. Finish

- [x] 7.1 Independent code review, and its findings
- [ ] 7.2 Full verification: JVM, Scala.js, Scala Native, the suite on Linux, the website
- [ ] 7.3 Sync the specs, archive the change, open the PR
