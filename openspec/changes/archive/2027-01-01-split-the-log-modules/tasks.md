# Tasks

## 1. The modules

- [x] 1.1 Move the sources and split the reader, the color mode and the JVM adapters (R640, R349). Verify with `sbt "loggingJVM/testFull; loggingSinksJVM/testFull; loggingConfigJVM/testFull"`, and with `JS` and `Native`.
- [x] 1.2 Bind files through `withFiles` (R330). Verify with the suites of `loggingConfig`.
- [x] 1.3 Move the JVM adapter tests. Verify with `sbt "loggingTckJVM/testFull; lander/testFull"`.

## 2. The users of the modules

- [x] 2.1 Give each module of the repository the smallest log module that it needs. Verify with `sbt "Test/compile"` and the suites of the hosting, mediator, eventing and browser modules.
- [x] 2.2 Add the modules to the CI lists. Verify with `mise run lint:ci`.

## 3. Records

- [x] 3.1 Put faults into the changed code, and see a test fail for each.
- [x] 3.2 Write the J1.29 section of `PORTING.md`, the guides and the changelog, and mark `logging-sinks` as `ported`. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
