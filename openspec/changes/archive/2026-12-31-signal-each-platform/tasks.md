# Tasks

## 1. The signals of a process

- [x] 1.1 Add `SignalKind.Quit`, `SignalHold` and `SignalHoldTest`. Move `WorkerSignals` to `ProcessSignals` in `modules/hosting/.jvm`. Verify with `sbt "hostingJVM/testFull; lander/testFull"`.
- [x] 1.2 Add the Node.js adapter and its tests. Verify with `sbt "hostingJS/testFull"`.
- [x] 1.3 Add the Scala Native adapter, its C file and its tests. Verify with `sbt "hostingNative/testFull"` on Linux.
- [x] 1.4 Extend `WorkerProcessTest` to macOS and Windows. Verify with `sbt "acceptance/testFull"`.

## 2. The pinned scenarios

- [x] 2.1 Add `EnclosingParityContract`, `CompletionTest` and `PublicControlsTest`. Verify with `sbt "hostingTckJVM/testFull; hostingTckJS/testFull; hostingTckNative/testFull"`.
- [x] 2.2 Run the worker fixture as the pinned launcher does, with an owner that gets real signals.

## 3. Records

- [x] 3.1 Write R360 to R371, the J1.20 section of `PORTING.md`, the status in `openspec/port.yaml` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
