# Proposal

## Why

Operators now have to copy a complete settings file or supply many
individual variables to run the same application with a different
deployment environment and a set of optional features. J1.3 lets them
combine a Production file with a metrics profile and trace each result.

## What Changes

- Let an application enable deployment environments and named profiles
  independently. Opt the JVM settings check into both. Keep hello unchanged.
- Select a primary TOML file, apply its environment file, then ordered
  profile files and ordinary variable overrides. Retain each winning source.
- Accept typed selections, repeated profile options, explicit disable,
  base defaults, includes and groups. Report which profiles are active,
  including markers with no file. Stop before the command on invalid input.
- Exercise the same file and selector fixtures in Scala and pinned MoonBit.

```mermaid
journey
    title J1.3 Run with layered settings
    section Developer
      Enable the two policies: 5: Developer
    section Operator
      Select Production and metrics: 5: Operator
      Inspect the winning sources: 5: Operator
      Fix the selection and retry: 4: Operator
```

Stable steps are `j1.enable`, `j1.select`, `j1.inspect` and `j1.retry`.

## Capabilities

### New Capabilities

- `configuration-conventions` selects an environment and adjacent files
  for a single project primary.
- `configuration-profiles` resolves profile controls, expansion and
  immutable membership for that project.

### Modified Capabilities

- `configuration-core` merges multiple ordered snapshot layers with origins.
- `host-lifecycle` parses opted-in selectors before loading.

## Tracking

The tasks here track the J1.3 slice of the [pinned requirements](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs)
for the four matching capabilities in [PORTING.md](../../../../PORTING.md).
All four remain partial.

## Impact

Keep `config`, `config-tck`, `hosting` and `hosting-tck` portable across
JVM, Scala.js and Scala Native. Discovery and binding stay pure. The JVM
`lander` adapter reads selected files through Kyo. JVM `acceptance` runs
Cucumber-Scala. Extend the MoonSpec runner and Docusaurus walkthrough.
No new Kyo module is planned.

Limit discovery to the selected directory and the root-style TOML name.
Defer walk-up, workspace members, hidden layouts, user and local files,
multi-format precedence, generic CLI value overrides and browser mounts.
No changes to file persistence or service hosting.
