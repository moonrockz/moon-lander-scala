# Proposal

## Why

A contributor adding `ci:macos` after Linux passes should be able to rerun the
PR without repeating Linux. J0.1 brings the policy and its regression checks
into Scala while preserving that workflow when a runner is unavailable.

## What Changes

- Pin Scala CLI in mise and move the two Node CI scripts together. Keep
  `mise run lint:ci` and the Actions outputs stable.
- Use Kyo JSON for the CI scripts. Check the GitHub input and output
  formats, test selection and gate rules with generated cases, and exercise
  the maintainer journeys in Cucumber-Scala.
- Compare both implementations on the same events, Git trees and job results
  before switching the scope action and `ci-ok` together.
- Document how contributors exercise the policy locally.

```mermaid
journey
    title J0.1 Run repository CI with Scala CLI
    section Check a change
      J01-C1 Exercise the workflow locally: 5: Contributor
      J01-C2 Select slices with current labels: 5: Maintainer
    section Retry a partial run
      J01-C3 Reuse passes for unchanged code: 5: Maintainer
      J01-C4 Inspect the aggregate verdict: 5: Maintainer
```

## Capabilities

### New Capabilities

None. This is a behavior-preserving tooling migration (`skip_specs: true`).

### Modified Capabilities

None. The current [CI policy](../../../../README.md#ci-slices) remains the contract.

## Tracking

[J0.1, step 1](../../../../PORTING.md#j01--run-repository-automation-with-scala-cli)
in the [shared Scala plan](https://github.com/moonrockz/moonbase/blob/main/kb/plans/scala-ports.md).

## Impact

The change covers the JVM scripts, mise tasks, CI wiring, contributor
documentation and test sources in the JVM-only `acceptance` project. Use
`kyo("kyo-schema-json")` in test scope there. Published dependencies, domain
modules, configuration parsing and target coverage stay unchanged. Node
remains available for OpenSpec, Docusaurus and Scala.js.

Moving reference execution upstream, retiring the MoonBit harness, changing
shared cases, porting Mission Control and changing branch protection are
outside this step. Keep the existing six slices and the single aggregate gate.
