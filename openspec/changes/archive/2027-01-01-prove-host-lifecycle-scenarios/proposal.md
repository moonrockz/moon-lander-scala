# Prove the host lifecycle scenarios

## Why

The pinned `host-lifecycle` specification has 121 scenarios, and a reader could find few of them by name in
Scala. Nineteen had no test. Two rules were also different. `ServicePlan.run` kept the first exit code that an
application set, where the source keeps the last one. A command could say that it failed, but not why, so an
operator read `Command failed` and nothing more.

## User Journey

```mermaid
journey
    title J1.30 — Trust the life of a hosted program
    section Set it up
      Hear which service name is wrong and why: 5: Developer
      Give a name as text and keep the plan when it is refused: 5: Developer
    section Run it
      Know which source gave a value: 5: Operator
      Read why a command failed: 5: Operator
    section Stop it
      Get the code that the program set last: 5: Operator
      End a busy program with a second signal: 5: Operator
```

Stable step keys: `@j1.host-services`, `@j1.host-inputs`, `@j1.host-names`, `@j1.host-order`, `@j1.host-stop`,
`@j1.host-signals` and `@j1.host-codes`.

## What Changes

- **`moon-lander-hosting`**: the last exit code of the application wins in each entry. A command or hook can fail
  with a `PublicText`. A usage or configuration error of a hook gives 2. Name and code errors have the input.
- **`moon-lander-hosting-logging`**: a line of the default report ends with the text of the failure.
- **Tests**: `ServiceParityContract`, `HostParityTest` and `NamesParityTest` have the pinned scenarios, and the
  rows of the pinned tests about them.

## Out of Scope

- The command line model: flags, counts, lists, subcommands and `--version`.
- One set of variables and one working directory for each run, and more places for files.
- One entry point for the JVM, Node.js and Scala Native.
