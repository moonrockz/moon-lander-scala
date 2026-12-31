# Write log files on Scala Native for Windows

## Why

A team that runs a Scala Native service on Windows wants the log files that the other targets
write: rolled files, one writer for a file set, and a full error text when a write fails.

J1.19 left this open. `NativeFiles` called POSIX only, and refused each step on Windows. The pinned
native adapter works there, because its async library has a Windows part. The owner chose to close
the gaps of Scala Native on Windows and not to accept them.

## User Journey

```mermaid
journey
    title J1.22 — Write log files on Scala Native for Windows
    section Write
      Give a drive or a network share as the log directory: 5: Developer
      Find the rolled files after a restart: 5: Operator
    section Share a directory
      Start a second writer and read why it is refused: 5: Operator
      Run a JVM writer on the same directory: 5: Operator
    section Rely on parity
      Run every Scala Native project on Windows: 5: Contributor
```

Stable step key: `@j1.files-native`.

## What Changes

- **`moon-lander-logging`** (Scala Native): `NativeFiles.fileIo()` works on Windows. The rules of
  the adapter have one source, and `NativeCalls` has the calls of each platform.
- **Removed**: `NativeFiles.unsupported`. No platform needs that text now.
- **Tests**: `loggingNative` and `loggingTckNative` link and run on Windows, and CI runs them there.
- **Records**: R351, the J1.22 section of `PORTING.md` and the guides.

## Out of Scope

- The other open parts of `logging-sinks`: the console sinks of Scala.js and Scala Native, the text
  formats and the failure type of a session. The capability stays `partial`.
- Scala Native programs for Windows on ARM64. They run there as x64 programs, as since J1.21.
