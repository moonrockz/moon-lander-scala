# Tasks

## 1. The build

- [x] 1.1 Link Scala Native test programs on Windows. Verify with `mise run test:windows-native:hosting` and `mise run test:windows-native:protocols`.
- [x] 1.2 Add the CI slice `windows-native`. Verify with `mise run lint:ci`.

## 2. The console events

- [x] 2.1 Take the three console events in `moonrockz_lander_signals.c`. Verify with `mise run test:windows-native:hosting` on Windows and `sbt "hostingNative/testFull"` on Linux.
- [x] 2.2 Send real events to a child process with a console of its own.

## 3. Records

- [x] 3.1 Write the scenarios of R364, the J1.21 section of `PORTING.md`, the status in `openspec/port.yaml` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
