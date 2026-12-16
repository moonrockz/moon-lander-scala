# Observe a configured host

## Why

An operator can see a rejected setting but cannot group failures by code or route host activity to a structured destination. Give the same command machine-readable diagnostics and configurable logs.

## What Changes

```mermaid
journey
  title Check an application deployment
  section J1.4
    J1.diagnose Identify a rejected field and its origin: 3: Operator
    J1.correct Correct the field and retry: 5: Operator
  section J1.5
    J1.configure Choose destinations and levels: 4: Operator
    J1.record Attach ordered context to a library event: 5: Developer
    J1.drain Inspect complete output after exit: 5: Operator
```

- Add pure diagnostics and opt-in structured output. Preserve existing default command output.
- Add independent loggers, level and category controls, configuration, managed sinks and a host adapter.
- Keep editor and scanner integrations (LSP, MEP, SARIF), the source code excerpt layout engine, browser adapters, hosted services and signal handling outside this headless application journey.

## Capabilities

### New Capabilities

- `diagnostics-model` — checked codes, locations, severity and accumulation.
- `diagnostics-codecs` — canonical v1 JSON and JSONL for application diagnostics.
- `diagnostics-rendering` — deterministic compact and structured reports.
- `logging` — structured events, filters, switches and enrichment.
- `logging-configuration` — bind layered logging settings with provenance.
- `logging-sinks` — console, managed delivery, custom outputs and JVM rolling files.
- `object-json-properties` — versioned JSON Lines with duplicate preservation.

### Modified Capabilities

None. Existing command contracts continue to apply.

## Tracking

J1.4 and J1.5 in J1. Each capability above corresponds to the same path under moonrockz/moon-lander openspec/specs at 1b9e87dd62a36c3e6bf9245c921b497106ef0ee7 in PORTING.md.

## Impact

Cross-build diagnostics, logging and logging-tck alongside config and hosting for JVM, Scala.js and Scala Native. Keep the domain pure, use Kyo core for effects and Kyo Test for contracts. JVM lander owns process and filesystem integration. JVM acceptance owns Cucumber steps. No mandatory logging backend.
