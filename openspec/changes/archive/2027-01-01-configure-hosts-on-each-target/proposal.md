# Configure hosts on each target

## Why

An operator sets the log level of a service in a file and raises it for one run on the command line. On
the JVM a configured host could do the first and had no option for the second. On Node.js and Scala Native
a program could bind logging settings and had nothing to read the file with. So three pinned acceptance
tests of a configured host stayed open, and with them three tests that send a real signal to a program.

## User Journey

```mermaid
journey
    title J1.27 — Configure the log of a program
    section Look at the options
      See the options of the program without its files: 5: Operator
    section Change the log
      Set the level and the outputs in a file: 5: Operator
      Raise the level for one run on the command line: 5: Operator
      See the key or the file that is wrong, and find no new log file: 5: Operator
    section Stop the program
      Send a signal and read the events of each stop hook: 5: Operator
```

Stable step keys: `@j1.configured-logs` and `@j1.hosted-logs`.

## What Changes

- **`moon-lander-config`**: `OverrideOption` and `Override`, a last layer for values of the command line,
  and the source `Origin.Argument`.
- **`moon-lander-hosting`**: `Host.select` reads the options that an application declares, and
  `ConfigFiles` loads the files of a configuration on the JVM, Node.js and Scala Native.
- **`moon-lander-hosting-logging`**: `ConfiguredHost` runs a host from its configuration on each target,
  and `Preflight` has the texts of a run that ends before its command.
- **`moon-lander`**: `ConfiguredHost` on the JVM uses the shared one and takes declared options.
- **`modules/log-programs`**: seven more programs, with tests that send real signals and write
  configuration files.

## Out of Scope

- Subcommands, flags without a value, counts and lists on the command line, `--version`, `--isolated` and
  `--project`. They belong to `host-lifecycle`.
- YAML and JSON5 files for a configured host.
- A local scenario for each other pinned scenario name of `logging-sinks`.
