# Tasks: Run the Signal Runs on macOS and Windows (J3.5)

## 1. One interrupt run on Windows, end to end

- [ ] 1.1 `SignalSystem`, `SignalHost`, `ConsoleEvent`, `SignalWay`, `NotRun`, `SignalRuns.Required(system)` and `SignalPlan.of`; laws in `CompatLaws`
- [ ] 1.2 `signalr-peers/dotnet/ConsoleEvents` with `host`, `send` and `check`, and its lock file
- [ ] 1.3 `Launches.ofSignal(asked, way, layout)` for `Console`, and `Runner.result` with `SignalPlan.of`; `RunnerTest`
- [ ] 1.4 `signal-int-ours` passes on Windows through `sbt "signalrCompatJVM/run --pair signal-int-ours"`

## 2. The systems of the signal leg

- [ ] 2.1 `withDefaultSignals` with `perl`; `RunnerTest` with a parent that ignores SIGINT, on Linux and macOS
- [ ] 2.2 Report: `SuiteResult.SignalNotRun(notRun)`, `Judge.reportOf`, `summaryOf` and `exitOf` for the three cases; `ReportTest`
- [ ] 2.3 `--require-signal-runs <system>` in `Runner.parse`, with `--pins`; `RunnerTest`
- [ ] 2.4 `mise-tasks/check/signalr`: the build and the check of the console program, and the system for the runner
- [ ] 2.5 `signalr_compatibility.feature` and its steps for R159 and R169

## 3. CI

- [ ] 3.1 The job `SignalR peers` as a matrix of three systems with `fail-fast: false`
- [ ] 3.2 A test of `scripts/ci` that reads the matrix from the workflow

## 4. Records and guides

- [ ] 4.1 `PORTING.md`: the section J3.5 with the measurement, the runs of each system, and what is not proven
- [ ] 4.2 `openspec/port.yaml`, `CONTEXT.md`, the compatibility guide and the roadmap
- [ ] 4.3 The guides of the worker and of the parent, and the comment of the JVM `ProcessSignals.platform`: a console close on Windows

## 5. Verification

- [ ] 5.1 Mutations of the design, each with a failing test or check
- [ ] 5.2 Independent code review, and its findings fixed
- [ ] 5.3 `Strict` gate on Windows: format, lint, validate, build, JVM and Scala.js tests, `check:docs`, and the whole suite with the three interrupt runs
- [ ] 5.4 Linux in WSL: the whole suite with the six signal runs through `perl`
- [ ] 5.5 Sync the specs, archive the change, open the pull request, and read the three systems of the job in CI
