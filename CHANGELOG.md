# Changelog

All notable changes to `moonrockz/moon-lander-scala` are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- `LoggingSettings.withFiles` puts file destinations into the log settings of a program that has no
  configuration file. It refuses two destinations that use one file set.

- `moon-lander-logging-sinks` has `JvmConsole` and `JvmFiles`, so a JVM program can log to a console and to
  files without `moon-lander`.

- A hosted command, hook, worker or event handler can say why it failed:
  `HostedCommandError.Failed(Some(PublicText("disk full")))`. The report then ends with that text. An
  exception still shows only what failed.

- `ServicePlan.add("inbox", hooks)` parses the name and adds the service.

- `CodePoint` in `moon-lander-core` is one code point of Unicode.

### Changed

- `ServicePlan.run` ends with the last exit code that the application set. Before, it kept the first one.
  The first stop request can also give a code after the command has ended or failed.
- A usage or configuration error of a hook, a worker or an event handler ends the run with 2. It was 1.
- `HostedCommandError.Failed()` and `Usage()` take an optional text, so add the parentheses. `Fault.Command()`
  and `Fault.Usage()` are the same. `Fault.Hook`, `Worker` and `Observer` have one more field for the text, and
  `Fault.Timeout` has the time limit that ended.
- `ServiceName.parse` fails with a `ServiceNameError`, which has the input and its `ServiceNameRule`.
  `RegistrationError.InvalidName` has that error, and `ExitCode.OutOfRange` has the number.
- `moon-lander-logging` is now three modules. It keeps the events, the logger, the formats and the rolling
  plan. Add `moon-lander-logging-sinks` for a session, a console or log files, and
  `moon-lander-logging-config` to read the log settings from a configuration. The package and the imports
  stay the same.
- `LoggingSettings.bind`, `bindRules` and `defaultPath` are now members of `LoggingConfig`.
- Two log files whose directories are one `Path`, such as `logs` and `Logs` on Windows, fail when the
  settings are read. Before, the second file failed at its first event.
- Each case of `LimitError` has the refused value, and `RecordAboveQueue` is a new case. Match
  `LimitError.Events(count)` where you matched `LimitError.Events`.
- `SinkName.parse` fails with a `SinkNameError`, which has the input and its `SinkNameRule`, in place of
  `SinkName.Invalid`.

### Fixed

- `ActorScope.startWith` cancels the startup when its caller is interrupted right after the actor
  launches. Before, the startup continued and kept its name until the scope closed.

## [0.1.0] - 2026-12-30

First public release of Moon-Lander for Scala, built with Scala 3.9.0 and Kyo 1.0.0-RC7.

### Added

- Typed configuration, application hosting, diagnostics and structured logging for JVM,
  Scala.js and Scala Native applications.
- Optional terminal views with scoped styles, custom table themes, editable grids and tree
  reports. The interactive JLine driver runs on the JVM.
- Actors, mediator and eventing modules, SignalR clients and servers, and modules for
  authentication, OpenRPC and notebooks.
- Browser storage and navigation for Scala.js, plus test kits for checking implementations
  against the framework contracts.

### Getting started

Add `"io.github.moonrockz" %% "moon-lander-core" % "0.1.0"` to your JVM dependencies.
For an interactive application add `"io.github.moonrockz" %% "moon-lander-tui-terminal" % "0.1.0"`.
See the [terminal demo](https://github.com/moonrockz/moon-lander-scala/blob/v0.1.0/website/docs/journeys/terminal-progress.md)
for a simulated toolchain and task board.
