# Tasks

## 1. Absolute paths

- [x] 1.1 Add `modules/core/src/main/scala/moonrockz/lander/core/AbsolutePath.scala` and `AbsolutePathTest.scala` with the three pinned tests and one law (R331). Verify with `sbt "coreJVM/testFull; coreJS/testFull"`.

## 2. Tracer: one layered section from TOML to settings and to a failure with a path

- [x] 2.1 Add `ConfigNode.section(path: DecodePath)` in `modules/config/src/main/scala/moonrockz/lander/config/ConfigNode.scala` and `FilterError.reason` in `modules/logging/src/main/scala/moonrockz/lander/logging/Event.scala`. Add `LogDirectory`, `LogDirectoryRule` and `UnknownKeys` to `Settings.scala` and change `LoggingSettings.bind` for KEY-1, ERR-2, DIR-1, DUP-1, ORD-1 and SEC-1. Change `JvmLogging.bind` in `modules/lander/src/main/scala/moonrockz/lander/JvmLogging.scala`, `FileDeliveryTest.scala` and `SettingsTest.scala` to the new signature in the same step. Add `SettingsParityTest.scala` with the groups R327 to R330. Verify with `sbt "loggingJVM/testFull; configJVM/testFull; lander/testFull"`.
- [x] 2.2 Add `modules/acceptance/src/test/resources/features/logging_settings.feature` tagged `@j1 @logging-configuration`, `LoggingSettingsSteps.scala` on the portable binder with the base `/srv/acme`, and the coverage check in `CucumberAcceptanceTest.scala`. Verify with `sbt "acceptance/testFull"`.

## 3. Defaults, unknown keys, option text and queries

- [x] 3.1 Add `LoggingSettings.standard`, `withRules`, `withLimits`, `withConsole`, `bindRules`, `allows`, `consoleAllows` and `minimum` (DEF-1, QRY-1, SWT-1) with their leaves in R327 and R328. Verify with `sbt "loggingJVM/testFull"`.
- [x] 3.2 Add the unknown key policy (UNK-1) and the option text rule (TOK-1) with their leaves in R328, R330 and R332. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"`.
- [x] 3.3 Add `modules/lander/src/test/scala/moonrockz/lander/JvmLoggingBindTest.scala` for the platform rule and the adapter arguments of R332. Verify with `sbt "lander/testFull; acceptance/testFull"`.

## 4. Laws and seeded faults

- [x] 4.1 Add `SettingsParityLaws.scala` with the laws of EVD-3. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull"` and check that the `kyo-test` line counts the new leaves.
- [x] 4.2 Seed faults in `Settings.scala`, `AbsolutePath.scala` and `JvmLogging.scala` one at a time (trim set, case rule, defaults merge, exception prefix, file order, duplicate key, queue blame, `..` removal, check order and others) and run `sbt "loggingJVM/testFull; coreJVM/testFull; lander/testFull"` for each. Verify that each fault fails at least one test and that the sources are restored.

## 5. Records without the status change

- [x] 5.1 Update the Purpose of `openspec/specs/logging-configuration/spec.md`. Add the J1.15 evidence table, the Scala rules, the differences in API shape and the items not verified against the pinned toolchain to `PORTING.md`. Add the guide `website/docs/journeys/log-settings.md` and update `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md`, `website/docs/architecture/testing-and-tcks.md` and `website/sidebars.ts`. Keep `logging-configuration` at `partial` in `openspec/port.yaml`. Verify with `mise run validate` and `mise run check:docs`.

## 6. Strict verification, review and the status change

- [x] 6.1 Run an independent code review of the diff and fix each confirmed finding. Run `mise run format` and the local gate (`mise run lint`, `mise run validate`, `mise run build`, `mise run test:jvm`, `mise run test:js`, `mise run check:docs`). Verify that each command exits 0 and that `loggingJVM` and `loggingJS` report the same leaf count.
- [ ] 6.2 Push the branch, open the pull request with the `ci:js`, `ci:native` and `ci:windows` labels, and wait for the slices. Verify that `loggingNative` and `coreNative` report the same leaf counts as the JVM with 0 failed in the CI log, and that the Windows slice passes `lander`.
- [ ] 6.3 After 6.2 is green, set `logging-configuration` to `ported` in `openspec/port.yaml` and name the CI run in `PORTING.md`. Verify with `mise run validate` and a second green run of the slices.

## Workflow follow-up

- Sync the delta into `openspec/specs/logging-configuration/spec.md` and archive `port-logging-configuration` when groups 1 to 6 pass.
- Do not merge without approval.
