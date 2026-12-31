# Tasks

## 1. The text

- [x] 1.1 Port `format_console_with` and `format_text_with` with their pinned tests. Verify with `sbt "loggingJVM/testFull; loggingJS/testFull; loggingNative/testFull"`.

## 2. The console

- [x] 2.1 Add `ConsoleIo`, the destination and the color policy.
- [x] 2.2 Add the adapters of Node.js and Scala Native, and move the JVM console onto the port.
- [x] 2.3 Run `ConsoleIoContract` on the real streams of each target. Verify with `sbt "lander/testFull; loggingTckJS/testFull; loggingTckNative/testFull"` on Windows and on Linux.
- [x] 2.4 Put faults into the adapters and the formatter, and see a test fail for each.

## 3. Records

- [x] 3.1 Write R604 to R608, the J1.23 section of `PORTING.md` and the guides. Verify with `mise run validate` and `mise run check:docs`.

## Workflow follow-up

- Do not merge without approval.
