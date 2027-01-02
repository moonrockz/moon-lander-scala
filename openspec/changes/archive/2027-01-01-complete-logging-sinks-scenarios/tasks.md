# Tasks

## 1. The log module

- [x] 1.1 Give each limit error and name error its value, and add `withFiles` (R629, R630). Verify with `sbt "loggingJVM/testFull; loggingJS/testFull; loggingNative/testFull"`.
- [x] 1.2 Add the scenarios of the session, the records and the modules (R631 to R640). Verify with the same suites.
- [x] 1.3 Add the missing names of the console and of files (R347, R353, R604 to R606). Verify with `sbt "loggingTckJVM/testFull; loggingTckJS/testFull; loggingTckNative/testFull; lander/testFull"`.

## 2. The browser

- [x] 2.1 Format events in a page with no process (R640). Verify with `mise run test:browser`.

## 3. Records

- [x] 3.1 Put faults into the changed code, and see a test fail for each.
- [x] 3.2 Write R629 to R640, the J1.28 section of `PORTING.md` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
- Ask the owner about the modules of the log.
