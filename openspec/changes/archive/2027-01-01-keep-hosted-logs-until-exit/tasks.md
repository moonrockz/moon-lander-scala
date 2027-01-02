# Tasks

## 1. The module

- [x] 1.1 Add `hostingLogging` with its laws. Verify with `sbt "hostingLoggingJVM/testFull; hostingLoggingJS/testFull; hostingLoggingNative/testFull"`.
- [x] 1.2 Run `ConfiguredHost` on it. Verify with `sbt "lander/testFull"` and `sbt "acceptance/testFull"`.

## 2. The programs

- [x] 2.1 Port the hosted programs and their tests. Verify with `sbt "logProgramsJVM/testFull; nodeLogPrograms/testFull; nativeLogPrograms/testFull"`.

- [x] 2.2 Wake the writer in the step that takes the event (R624). Verify with `sbt "loggingTckJVM/testFull; loggingTckJS/testFull; loggingTckNative/testFull"`.

## 3. Records

- [x] 3.1 Put the module into the CI tasks. Verify with `mise run lint:ci`.
- [x] 3.2 Put faults into the module and the session, and see a test fail for each.
- [x] 3.3 Write R620 to R624, the J1.26 section of `PORTING.md` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
