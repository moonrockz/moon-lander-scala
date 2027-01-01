# Tasks

## 1. The programs

- [x] 1.1 Add the programs and the process tests. Verify with `sbt "logProgramsJVM/testFull; logProgramsJS/testFull; logProgramsNative/testFull"`.
- [x] 1.2 Run the process tests on the linked programs. Verify with `sbt "nodeLogPrograms/testFull; nativeLogPrograms/testFull"`.

## 2. The lock

- [x] 2.1 Take a record lock on Linux too. Verify on Linux with `sbt "nativeLogPrograms/testFull; loggingNative/testFull; loggingTckNative/testFull"`.

## 3. Records

- [x] 3.1 Put the projects into the CI tasks. Verify with `mise run lint:ci`.
- [x] 3.2 Put faults into the session, the writer and the locks, and see a test fail for each.
- [x] 3.3 Write R613, the J1.25 section of `PORTING.md` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
