# Tasks

## 1. The host

- [x] 1.1 Make the progress of a run one value, and let the last code win (R649, R653). Verify with `sbt "hostingJVM/testFull; hostingTckJVM/testFull"` and the same suites on Scala.js and Scala Native.
- [x] 1.2 Give names, codes and timeouts errors with their input (R644, R645, R651). Verify with the same suites.
- [x] 1.3 Let a command fail with a text for people (R654). Verify with `sbt "hostingLoggingJVM/testFull; hostingLoggingJS/testFull; hostingLoggingNative/testFull"`.

## 2. Evidence

- [x] 2.1 Add the missing scenarios and the rows of the pinned tests (R641 to R651, R653 and R654). Verify with the same suites.
- [x] 2.2 End a busy process with a second signal (R652). Verify with `sbt "logProgramsJVM/testFull; nativeLogPrograms/testFull; acceptance/testFull"`.

## 3. Records

- [x] 3.1 Put faults into the changed code, and see a test fail for each.
- [x] 3.2 Write R641 to R654, the J1.30 section of `PORTING.md` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
- The command line model, the inputs of a host and the entry point are the next three changes.
