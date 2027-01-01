# Tasks

## 1. The report

- [x] 1.1 Add the typed report and move the session, the file writer and the consoles onto it. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull; loggingNative/testFull"`.
- [x] 1.2 Add the report of a session to `DeliveryContract`. Verify with `sbt "loggingTckJVM/testFull; loggingTckJS/testFull; loggingTckNative/testFull"`.

## 2. The hosts

- [x] 2.1 Tell a warning apart from a failed delivery. Verify with `sbt "lander/testFull; acceptance/testFull"`.

## 3. Records

- [x] 3.1 Put faults into the session, the file writer and the hosts, and see a test fail for each.
- [x] 3.2 Write R609, the J1.24 section of `PORTING.md` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
