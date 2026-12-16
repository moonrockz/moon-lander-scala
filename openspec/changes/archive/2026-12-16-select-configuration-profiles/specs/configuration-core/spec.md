# Spec Delta

## ADDED Requirements

### Requirement: R19 Merge an ordered file snapshot

When supplied with ordered file layers, the resolver SHALL merge defaults,
the primary, the environment file, profile files in resolved order and
ordinary variables in increasing priority. It SHALL preserve R2, R8 and
R10 per-key merge and origin rules across every layer. A selected file
failure SHALL stop loading even when a higher source supplies its keys.

#### Scenario: @j1.inspect @R19 Independent winners

- **WHEN** check.toml sets port and timeout, Production changes port, metrics changes timeout and CHECK_SERVER__PORT sets port
- **THEN** the bound port names the variable and the timeout names check.profile.metrics.toml

#### Scenario: @j1.retry @R19 A higher override cannot repair invalid syntax

- **WHEN** a selected profile file is malformed and a variable would replace its only setting
- **THEN** loading fails with the file path before binding or starting the command
