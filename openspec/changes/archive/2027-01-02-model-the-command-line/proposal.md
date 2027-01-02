# Model the command line of a program

## Why

A Scala host knew four options of its own, and a program could add options that each set one key to a text. So
`--port 8080` became a number because of how it looked, `-vvv` and `--dry-run` were not possible, and no program
could have a subcommand or answer `--version`. A wrong argument printed the usage and did not say what was wrong.
Twelve pinned scenarios of `host-lifecycle` waited for this.

## User Journey

```mermaid
journey
    title J1.31 — Give a program its command line
    section Describe it
      Say what each option is and which key it sets: 5: Developer
      Hear before the first run that two options have one name: 5: Developer
    section Use it
      Select a command and read its help: 5: Operator
      Read which argument is wrong and why: 5: Operator
      Trust that an unused default hides no file value: 5: Operator
```

Stable step key: `@j1.command-line`.

## What Changes

- **`moon-lander-hosting`**: `CommandLine` describes the options and subcommands of a program. `CliOption` has a case
  for a flag, a count, a single value and a list. `Parsed` has the selected command and the typed values.
  `StandardFlags` has the options that the host reads itself. A wrong argument is a `UsageProblem`.
- **`moon-lander-hosting-logging`**: `ConfiguredHost.run` takes an `Invocation` and a `CommandLine`, and its factory gets
  a `Startup` with the parse result.
- **`moon-lander-config`**: an `Override` has a typed value. The text of an option no longer becomes a number or a
  boolean because of how it looks.

## Out of Scope

- Positional arguments, groups of options, options that need another option, and the command `help`.
- `--isolated` and `--project`, which come with the inputs of a host.
- One set of variables and one working directory for each run.
- One entry point for the JVM, Node.js and Scala Native.
