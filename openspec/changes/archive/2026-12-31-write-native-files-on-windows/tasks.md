# Tasks

## 1. The adapter

- [x] 1.1 Move the calls of POSIX behind `NativeCalls`. Verify with `sbt "loggingNative/testFull; loggingTckNative/testFull"` on Linux.
- [x] 1.2 Add the calls of Windows. Verify with `mise run test:windows-native:hosting` on Windows.
- [x] 1.3 Test a junction, the lock of a JVM, a network share and a long path.

## 2. The checks

- [x] 2.1 Run the two logging projects in the CI slice `windows-native`. Verify with `mise run lint:ci`.

## 3. Records

- [x] 3.1 Write R351, the J1.22 section of `PORTING.md` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
