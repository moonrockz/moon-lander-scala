---
sidebar_position: 2
---

# Testing a contract across languages

A developer moving a configuration file from MoonBit to Scala should get
the same timeout or the same reason for rejection. The time limit pilot
uses one Gherkin feature and two sets of bindings to check that promise.

## From rule to example

The [upstream specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/time-limits/spec.md)
defines the accepted units. In the Scala port, R5 in
`openspec/specs/time-limits/spec.md` requires case-sensitive spelling and
preservation of the unrecognized unit and input. Three scenarios exercise
that rule. A near miss can expose a bug that a successful parse cannot.

| Input | Observable result |
| --- | --- |
| `10 seconds` | 10000 milliseconds |
| `10 secs` | Unknown unit `secs` with the original input |
| `10 Seconds` | Unknown unit `Seconds` with the original input |

The shared file lives under
`modules/acceptance/src/test/resources/features/tck/time_limits.feature`.
Each scenario has a journey step, a requirement tag and a stable case ID.
Both runners check the executed IDs against `required.txt` in the same
directory. A missing, duplicated, unexpected or skipped case fails the run.

## Run the shared cases

From the Scala repository, run the JVM acceptance suite with Kyo and
Cucumber-Scala. For the second command, install the upstream MoonBit toolchain
(`1.0.0-rc2+ca74ebe6d`) on your path and supply a local Moon-Lander clone
containing the commit in `openspec/port.yaml`. MoonSpec runs on Node.js.

```bash
mise run test:acceptance
bash scripts/tck/check-moonbit.sh ../moon-lander
```

The script exports the pinned core and configuration modules into a temporary
workspace and copies both features there. The clone can stay on its current branch. The
MoonBit comparison is a separate check from `mise run check`.

## What the result covers

The five time limit examples cover composition, unit order and spelling. They
leave other requirements open, including overflow and error precedence.
The Kyo Duration bridge is local to Scala. Unit tests and generated
round-trip laws run with `kyo-test` and `kyo-test-prop` on the JVM, Scala.js
and Scala Native. Only the JVM runs Cucumber-Scala.

The nine scenarios in `configuration.feature` exercise defaults, a partial
file, an environment override, a missing file, and nested variables. Both
bindings compare values and origins. For example, `HELLO_GREETING={"name":"Grace"}`
overrides `HELLO_GREETING__NAME=Ada` in either insertion order and preserves
a sibling title.

To test another provider, extend `ConfigContract` in `config-tck` and supply
a `ConfigProvider`. For a single-command host, extend `HostContract` in
`hosting-tck` and supply a `Host`. Each suite runs on all three Scala targets.
The JVM process tests separately check the launcher, streams and exit codes.

When adding a case, state the observable rule first. Give each example
an ID, update the required list in sorted order, and bind it through each
implementation's public API. Check that the new example fails against an
implementation that violates the rule before relying on it for parity.
