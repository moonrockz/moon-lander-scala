## ADDED Requirements

### Requirement: R85 Attribute linked browser bundle bytes by dependency

When a maintainer runs manual browser cost measurement, it SHALL report exact single-file production raw and gzip bytes alongside a reproducible per-package byte breakdown from an isolated split-module attribution build, without altering the production bundle or violating manual-only qualification isolation.

#### Scenario: @j1.bundle @R85 Attribute Acme bundle contributions cleanly

- **WHEN** `mise run qualify:measure` builds the production Acme bundle and runs the isolated `SmallestModules` attribution pass
- **THEN** the report records production raw and gzip bytes from the unsplit bundle, records per-package minified bytes and shares sorted deterministically, and flags missing, empty, or negative attribution entries as invalid

#### Scenario: @j1.adopt @R85 Keep leaked Scala.js locale and timezone databases out of published POMs

- **WHEN** `moon-lander-core`, `moon-lander-config`, `moon-lander-diagnostics`, `moon-lander-logging`, or `moon-lander-browser` are built and checked with `checkKyoDependencies`
- **THEN** published Scala.js POMs exclude `locales-full-currencies-db_sjs1_3` and `scala-java-time-tzdb_sjs1_3`, and the Acme browser consumer passes Chromium, Firefox, and WebKit repair checks without them

### Requirement: R86 Measure cold browser startup separately from steady-state loops

When a maintainer runs manual browser cost measurement, it SHALL measure cold page startup (module fetch/parse/eval and first `runAcme` execution) in fresh Chromium browser contexts against the production bundle separately from steady-state operation workloads, and SHALL reject invalid or mismatched runs.

#### Scenario: @j1.startup @R86 Record reproducible cold startup metrics

- **WHEN** `mise run qualify:measure` runs cold startup trials in fresh Chromium contexts using the production Acme bundle
- **THEN** each trial confirms port `8080`, origin `/defaults/acme.toml`, zero page errors, and positive finite `loadMs`, `firstRunMs`, and `totalMs`, and the report summarizes median and p95 durations separately from steady-state workloads

#### Scenario: @j1.startup @R86 Reject invalid startup samples or incompatible report formats

- **WHEN** a startup trial returns the wrong port or origin, records a non-positive duration, or compares against an older incompatible report format
- **THEN** validation fails without overwriting an existing baseline and reports the incompatible condition explicitly
