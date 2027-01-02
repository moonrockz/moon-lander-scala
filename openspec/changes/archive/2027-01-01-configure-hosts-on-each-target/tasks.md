# Tasks

## 1. The command line and the files

- [x] 1.1 Add the override layer and its options (R626). Verify with `sbt "configJVM/testFull; hostingJVM/testFull; hostingTckJVM/testFull"` and the same projects for JS and Native.
- [x] 1.2 Add `ConfigFiles` (R627). Verify with the `hosting` suites on each target.

## 2. The configured host

- [x] 2.1 Move the run to `hostingLogging` and use it on the JVM (R628). Verify with `sbt "hostingLoggingJVM/testFull; lander/testFull; acceptance/testFull"`.
- [x] 2.2 Port the programs with a signal (R625) and with a file (R628). Verify with `sbt "logProgramsJVM/testFull; nodeLogPrograms/testFull; nativeLogPrograms/testFull"`.

## 3. Records

- [x] 3.1 Put faults into the new code, and see a test fail for each.
- [x] 3.2 Write R625 to R628, the J1.27 section of `PORTING.md` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
