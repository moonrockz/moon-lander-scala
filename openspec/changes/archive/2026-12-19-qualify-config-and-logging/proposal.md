# Proposal

## Why

A developer choosing Moon Lander for a Scala.js page can run Acme in this checkout.
They still need to know which upstream behaviors have evidence, whether a separate
build can use the packaged library and what that minimal application costs.

## What Changes

- Keep J1.9 manual. A maintainer explicitly runs the desired `qualify:*`
  command. CI, hooks, normal checks and release preparation stay independent
  of qualification tooling, evidence and results.
- Give maintainers a reproducible qualification report for configuration and
  logging. Account for every pinned requirement in scope, show the target and
  evidence behind each claim, and name unverified behaviors.
- Exercise a separately built Acme consumer using locally staged artifacts.
  Check setup, error recovery, winning origins and direct and queued logging.
- Measure its production bundle, mounted discovery and logging costs. Keep
  functional checks deterministic and publish measured baselines with context.
- Add a Docusaurus walkthrough, evidence summary and prioritized follow-ups.
  Leave the 33 shared cases and their reference pin intact.

## Capabilities

### New Capabilities

- `port-qualification` gives a maintainer a repeatable way to check the evidence
  for a port and evaluate the cost of using it from a separate application.

### Modified Capabilities

None. Existing application behavior remains the oracle for local regression tests.

## Tracking

J1.9 in [the roadmap](../../../../website/docs/journeys/roadmap.md) follows J1.8
in PR #8. The user journey is **Decide whether to adopt the Scala port**.

```mermaid
journey
  title Decide whether to adopt the Scala port
  section Try Acme
    j1.install Build a separate consumer: 3: Developer
    j1.repair Correct bad settings and inspect the log: 4: Developer
  section Evaluate the port
    j1.compare Check contract evidence by target: 4: Maintainer
    j1.measure Measure the application and hot paths: 3: Maintainer
    j1.decide Review limits and follow-ups: 5: Developer, Maintainer
```

## Impact

Compare `moonrockz/moon-lander` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`
from PORTING.md. Under upstream `openspec/specs/` the scope is
`configuration-core`, `configuration-binding`, `configuration-conventions`,
`configuration-profiles`, `browser-configuration`, `logging`,
`logging-configuration`, `logging-sinks`, `browser-console-logging` and
`object-json-properties`.

For manual qualification, use `core`, `diagnostics`, `config`, `logging`,
`configTck` and `loggingTck` on JVM, Scala.js and Native. Exercise `browser` on Scala.js
and `lander` and `acceptance` on JVM. Keep I/O in adapters, Scala CLI automation
and test drivers. Pure modules stay pure. Reuse minimal Kyo dependencies via
`kyo(...)`. Keep qualification fixtures and tests outside the default build
and test discovery paths. Reuse existing tests without adding J1.9 work
to their normal execution.

Out of scope are publishing a release, implementing every missing upstream
feature, moving the pin, treating Native replay as parsing, setting universal
speed limits or starting J2.
