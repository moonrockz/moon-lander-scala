# Tasks: Stop on a Signal as ASP.NET Core Does (J3.4)

## 1. Status rule of the host

- [ ] 1.1 `Outcome.status` without the signal; `SignalKind.haltStatus`; the adapters of the JVM and of Scala.js read it
- [ ] 1.2 `Reporting.finish(outcome)` with no second look; remove `Enclosing.select` and the override in `Enclosing.launch`
- [ ] 1.3 `RunState.detach`: the run gives the reader back when its outcome is made
- [ ] 1.4 `LifecycleLaws`: the status of an outcome does not depend on its signal
- [ ] 1.5 `ServiceContract` and `EnclosingContract` for R37, R42, R43, R45 to R48, and a leaf for a consuming reader that keeps a late signal
- [ ] 1.6 The tests of the pinned scenarios R362 to R370 on the three targets, and `ForeignCallbackTest`
- [ ] 1.7 `WorkerProcessTest`, `ConfiguredHostTest` and the tests of `modules/lander` for R41 and R42

## 2. Signal runs of the SignalR suite

- [ ] 2.1 Run model: `StopSignal`, `SignalServer`, `SignalCheck`, `Run.Signal`, `Asked.Signal`; laws in `CompatLaws`
- [ ] 2.2 Report: `SuiteResult`, `NotRunReason`, `SignalRuns`, the failures `SignalNotSent` and `SignalIgnored`, the summary and the exit code; `ReportTest`
- [ ] 2.3 Runner: the steps of a signal run, `env --default-signal`, `--require-signal-runs`, the runtime check for an ASP.NET Core hub; `RunnerTest` with fixture programs
- [ ] 2.4 `SignalHubProgram` in a package outside `moonrockz.lander`
- [ ] 2.5 `signalr-peers/js/hold.mjs` and the fixture hub of ASP.NET Core
- [ ] 2.6 `mise-tasks/check/signalr` and `Policy.signalrInput`, with `ScopeTest`
- [ ] 2.7 `signalr_compatibility.feature` and its steps for R159

## 3. Records and guides

- [ ] 3.1 `PORTING.md`: the section of this change, the rows of J1 that name a signal code, the scenario names that differ from the source
- [ ] 3.2 `openspec/port.yaml`: the notes of the four capabilities
- [ ] 3.3 Guides: `worker.md`, `parent.md`, `signalr-compatibility.md`; `CONTEXT.md` (signal run)

## 4. Verification

- [ ] 4.1 Mutations of the design, each with a failing test
- [ ] 4.2 Independent code review, and its findings fixed
- [ ] 4.3 `Strict` gate on Windows: format, lint, validate, build, JVM and Scala.js tests, `check:docs`
- [ ] 4.4 Linux in WSL: `WorkerProcessTest`, the hosting tests of Scala Native, the six signal runs
- [ ] 4.5 Sync the specs, archive the change, rebase onto `main` after #74, open the pull request
