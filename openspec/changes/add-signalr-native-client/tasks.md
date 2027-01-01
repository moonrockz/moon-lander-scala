# Tasks

## 1. One pair on Linux, and a trial on macOS

- [x] 1.1 Add `signalrClientNet` as `crossProject(NativePlatform)` with the OpenSSL link setting, and move the shared sources of `KyoNetTransport` to `.jvm-native`. Verify with `sbt "signalrClientJVM/testFull"` (same counts as before) and with `sbt "signalrClientNetNative/Test/nativeLink"` on Linux.
- [x] 1.2 Write `NetHost` for Scala Native: `getentropy`, the steps of NATIVE-5 and the pure `judge`. Test `judge` as a table first. Verify with `sbt "signalrClientNetNative/testFull"` on Linux.
- [x] 1.3 Add the Scala Native target and the client program to `signalrCompat`, and the pair `ours-native`. Verify with `mise run check:signalr --pair ours-native` on Linux.
- [x] 1.4 Run the same pair on macOS in CI. If it fails for a reason outside this repository, stop and ask the owner (NATIVE-1). It failed because of Kyo issue 2283, and the owner chose Linux for now.
- [ ] 1.5 Refuse macOS in the client and report its native runs as not run with the Kyo issue. Verify with `sbt "signalrCompatJVM/testFull; acceptance/testFull"`, and on macOS in CI with the tests of both Scala Native projects and with `mise run check:signalr`.

## 2. The transport over a real socket

- [x] 2.1 Move `OwnThread` to sources that the JVM and Scala Native share. Verify with `sbt "testkitJVM/testFull; testkitNative/testFull"`.
- [x] 2.2 Write the cases of `KyoNetTransportContract` that both targets run, with the plain `ServerSocket` of NATIVE-9. Verify on the JVM and on Scala Native.
- [x] 2.3 Test R154 on Scala Native: a trusted certificate through `SSL_CERT_FILE`, an unknown one and one for another host.
- [x] 2.4 Add the mode `backend-check` to the native program for the scenarios of R613, with the expected outcomes written down. Show that it fails when `judge` accepts `io_uring`. Verify on Linux with `--ring ready` and with `--ring missing`.

## 3. The suite

- [x] 3.1 Add `OurClient.Native` with its pairs and `silent-native`. Change the law first: nineteen pairs and four silent runs.
- [x] 3.2 Add `ClientPlan`, `NativeRun`, `NativeNotRun` and the new case of `SuiteResult`, and rename the types and the option of NATIVE-8. Test Windows, another system, and a wrong reading of the system (R614), each with its report lines, its summary and its exit code.
- [x] 3.3 Change the Gherkin journey `signalr_compatibility.feature` and its steps. Verify with `sbt "acceptance/testFull"`.
- [x] 3.4 Run every pair of the native client and `silent-native` with `mise run check:signalr` on Linux, and the whole task on Windows.

## 4. Build and CI

- [x] 4.1 Put both projects into the lists of NATIVE-10. Change the CI contract first, so that it reads `run` and `run_windows` by themselves, and show that it fails for another difference. Verify with `mise run lint:ci`.
- [x] 4.2 Link the native client in `mise-tasks/check/signalr`, and install `liburing-dev` in the Linux job of the SignalR peers only. Run `backend-check` in that job and in the job of the Scala Native tests.
- [ ] 4.3 Check that `mise run build` and `mise run test:native:protocols` pass on Windows.

## 5. Records

- [ ] 5.1 Write the module guide, the changes of the network and compatibility guides, and the release list. Verify with `mise run check:docs`.
- [ ] 5.2 Write the J3.6 section of `PORTING.md` and update `openspec/port.yaml`. Verify with `mise run validate`.

## Workflow follow-up

- Ask for an independent code review, then run the full `Strict` gate with `mise run check`.
- Sync the specs and archive this change before the pull request opens.
- Do not merge without approval.
