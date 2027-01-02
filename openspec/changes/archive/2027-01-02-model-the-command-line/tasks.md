# Tasks

## 1. The command line

- [x] 1.1 Describe options, subcommands and standard flags, and check the description (R682, R686). Verify with `sbt "hostingJVM/testFull; hostingJS/testFull; hostingNative/testFull"`.
- [x] 1.2 Read arguments and variables into typed values (R626, R683, R684). Verify with the same suites and `sbt "configJVM/testFull"`.
- [x] 1.3 Show help, the version and typed problems (R642, R685). Verify with `sbt "hostingTckJVM/testFull; hostingLoggingJVM/testFull"` and the same suites on Scala.js and Scala Native.

## 2. Callers

- [x] 2.1 Move the JVM launcher, the log programs and the acceptance programs to the new model. Verify with `sbt "lander/testFull; acceptance/testFull; nodeLogPrograms/testFull; nativeLogPrograms/testFull"`.

## 3. Records

- [x] 3.1 Put faults into the changed code, and see a test fail for each.
- [x] 3.2 Write R682 to R686, the J1.31 section of `PORTING.md` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
- The inputs of a host and the entry point are the next two changes.
