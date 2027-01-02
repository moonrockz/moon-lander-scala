# Split the log modules

## Why

A library that only writes events took the console, the file writer and the configuration reader with it, because
`moon-lander-logging` had all of them. A program on the JVM that wanted a log file also had to take the host, because
the JVM adapters were in `moon-lander`. Upstream has three modules. Two pinned scenarios of `logging-sinks` ask for
that separation, and Scala did not meet them. The owner decided for the split while the first release is new.

## User Journey

```mermaid
journey
    title J1.29 — Take only the part of the log that you use
    section Library
      Log events and bring no output: 5: Developer
    section Program
      Write to a console and to files with no host: 5: Developer
      Read the settings from a configuration: 5: Operator
    section Upgrade
      Add one dependency and keep the imports: 4: Developer
```

Stable step key: `@j1.log-targets`.

## What Changes

- **`moon-lander-logging`**: the events, the logger, the formats and the rolling plan. **Breaking:** the rest moves out.
- **`moon-lander-logging-sinks`**: the session, its settings and report, the console and the file writer, and the
  adapters of Node.js, of Scala Native and now of the JVM (`JvmConsole`, `JvmFiles`).
- **`moon-lander-logging-config`**: `LoggingConfig.bind`, `bindRules` and `defaultPath`, which were members of
  `LoggingSettings`, and `UnknownKeys`.
- **`moon-lander`**: `JvmLogging` keeps its members and uses the new modules.

## Out of Scope

- A module for the synchronous part of Kyo. `kyo-core` is one artifact.
- The cases of the shared kit.
