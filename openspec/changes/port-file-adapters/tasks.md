# Tasks

## 1. Tracer: one record through the Node.js adapter

- [x] 1.1 Add `RealFiles.scala` in `modules/logging-tck/src/main/scala/moonrockz/lander/logging/tck/` with `OwnershipRule` and `RealFiles[P]`, and give `FileIoContract` the two rules of TCK-1. Move the second way of `JvmFileIoTest` to `JvmRealFiles.scala` in `modules/lander/src/test/scala/moonrockz/lander/`. Verify with `sbt "lander/testFull"` and check that `JvmFileIoTest` reports its original 17 leaves and the release retry regression.
- [x] 1.2 Add `NodeRealFiles.scala` and `NodeFileIoTest.scala` in `modules/logging-tck/.js/src/test/scala/moonrockz/lander/logging/tck/` and `NodeFilesTest.scala` in `modules/logging/.js/src/test/scala/moonrockz/lander/logging/`. Add `NodeFiles.scala` in `modules/logging/.js/src/main/scala/moonrockz/lander/logging/` (NOD-1, NOD-2, HRD-1) and `Utf8` in `TextEncoding.scala`. Verify with `sbt "loggingJS/testFull; loggingTckJS/testFull"`.

## 2. The delivery suite and the Scala Native adapter

- [x] 2.1 Add `FileDeliveryContract.scala` in `modules/logging-tck/src/main/scala/moonrockz/lander/logging/tck/` (TCK-2), the `ujson` dependency of `loggingTck` in `build.sbt`, `JvmFileDeliveryContractTest.scala` in `lander` and `NodeFileDeliveryTest.scala` in the `.js` test directory of the TCK. Verify with `sbt "loggingTckJVM/testFull; loggingTckJS/testFull; lander/testFull"` and check that the two classes report 18 leaves each.
- [x] 2.2 Add `NativeRealFiles.scala`, `NativeFileIoTest.scala` and `NativeFileDeliveryTest.scala` in `modules/logging-tck/.native/src/test/scala/moonrockz/lander/logging/tck/` and `NativeFilesTest.scala` in `modules/logging/.native/src/test/scala/moonrockz/lander/logging/`. Add `NativeFiles.scala` in `modules/logging/.native/src/main/scala/moonrockz/lander/logging/` and `moonrockz_lander_files.c` in `modules/logging/.native/src/main/resources/scala-native/` (NAT-1, NAT-2, HRD-1). Verify with `sbt "loggingNative/testFull; loggingTckNative/testFull"` on Linux.

## 3. Each target and seeded faults

- [x] 3.1 Run `sbt "loggingJVM/testFull; loggingJS/testFull; loggingTckJVM/testFull; loggingTckJS/testFull; lander/testFull; acceptance/testFull; browser/testFull"`. Verify that the contract reports 9 leaves and the delivery suite 18 leaves for each adapter, and that the linked output of `browser` holds no `node:fs` and no `getBuiltinModule`.
- [x] 3.2 Run `loggingJS` and `loggingTckJS` under Node.js on Linux, so the leaves for a link to a file and for `O_NOFOLLOW` run on a POSIX platform.
- [x] 3.3 Seed the faults of EVD-2 one at a time, at least 12 in each new adapter, plus the review corrections and safe omitted faults. Verify that each fault fails at least one test and that the sources are restored.

## 4. Records

- [x] 4.1 Add the J1.19 evidence section to `PORTING.md` with the pinned functions of the two pinned adapters, the checks of HRD-1, the Scala additions, what no test covers, where each target ran and the seeded faults. Update the campaign section. Update the notes of `logging-sinks` and `object-json-properties` in `openspec/port.yaml`, with the status decision of the design. Update `website/docs/journeys/file-writer.md`, `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md` and `website/docs/architecture/testing-and-tcks.md`. Verify with `mise run validate` and `mise run check:docs`.

## 5. Strict verification and review

- [x] 5.1 Run `mise run format` and the local gate (`mise run lint`, `mise run validate`, `mise run build`, `mise run test:jvm`, `mise run test:js`, `mise run test:native`, `mise run test:browser:full`, `mise run check:docs`). Verify that each command exits 0.
- [x] 5.2 Run an independent code review of the diff and fix each confirmed finding.
- [ ] 5.3 Push the branch, open the pull request with the `ci:js`, `ci:native`, `ci:windows` and `ci:tck` labels, and wait for the slices. Verify that `loggingNative` and `loggingTckNative` report the leaf counts of the local macOS run with 0 failed in the CI log.

## Workflow follow-up

- Sync the delta into `openspec/specs/logging-sinks/spec.md` and `openspec/specs/object-json-properties/spec.md`, and archive `port-file-adapters` when groups 1 to 5 pass.
- Decide whether a host on Node.js and Scala Native binds file destinations from the configuration.
- Decide whether the Scala Native adapter opens and deletes through a descriptor of the directory.
- Port the typed failure of the session report, the console sink and the text formats. `logging-sinks` stays `partial` until then.
- Do not merge without approval.
