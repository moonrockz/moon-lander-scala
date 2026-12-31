# Write the console log on each target

## Why

A team that runs a program on Node.js or on Scala Native wants its log on standard error, as on the
JVM. Only the JVM had a console destination. Its text also differed from the text of Moon-Lander for
MoonBit: another time, another indent, another escape, no style for a value type and no braces around
the context. A person or a tool that reads both logs needs one layout.

## User Journey

```mermaid
journey
    title J1.23 — Read the log on the console of each target
    section Run a program
      Read the log on standard error and pipe the output: 5: Operator
      See levels and values in color on a terminal: 5: Operator
    section Trust the text
      Find no terminal command in a logged value: 5: Operator
      Read the same line from each target: 5: Operator
    section Lose the console
      Keep the log file after the reader of a pipe ends: 5: Operator
```

Stable step key: `@j1.console`.

## What Changes

- **`moon-lander-logging`**: `Format.console` and `Format.text` give the text of the pinned
  formatter. `ConsoleIo` is the port of a console, `ConsoleOutput.destination` is its session
  destination, and `LoggingOutputs.of` gives the destinations of settings on each target.
- **Scala.js**: `NodeConsole` and `NodeLogging.outputs`.
- **Scala Native**: `NativeConsole` and `NativeLogging.outputs`, on Linux, macOS and Windows.
- **JVM**: `JvmLogging.consoleIo` is the adapter. `JvmLogging.outputs` uses the shared destination.
- **Breaking**: the text of a console line and of a text log file changes, and `Format.text` has no
  parameter `colored`. `Format.console` with a `Theme` replaces it.
- **Tests**: `ConsoleIoContract` runs on the real streams of each target.

## Out of Scope

- The typed failure of a session. The report names the console and `Write`, without the error text.
- An entry point for a hosted program on Node.js and Scala Native, which is `host-lifecycle`.
- The browser console, which is `browser-console-logging`.
