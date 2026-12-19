## ADDED Requirements

### Requirement: R74 Discover and order mixed-format convention layers

Conventions SHALL validate lowercase-normalized extensions, format groups, and ordered layers before I/O, rejecting invalid characters, empty or duplicate entries, and unregistered formats. Unordered discovery SHALL reject multiple candidates across formats or layouts with deterministic `ConfigError.Ambiguous` ordering. Ordered layers SHALL allow at most one candidate per group across layouts and merge groups in declared order regardless of registration order.

#### Scenario: @j1.discover-mixed @R74 Ordered groups merge JSON, YAML, and TOML deterministically

- **WHEN** `FormatLayers` declares groups `[json, json5]`, `[yaml, yml]`, and `[toml]` in that order, and `app.json`, `app.yaml`, and `app.toml` all exist at one location
- **THEN** discovery loads all three in group order so `app.toml` wins shared keys, YAML-only and JSON-only keys survive with their respective file origins, and registration order has no effect

#### Scenario: @j1.discover-mixed @R74 Intra-group and unordered ambiguity fail with deterministic path order

- **WHEN** `.yaml` and `.yml` share one `FormatGroup` and both `app.yaml` and `app.yml` exist (or `app.toml` and `.app/app.toml` both exist, or `FormatLayers` is absent and `app.toml` and `app.yaml` both exist)
- **THEN** discovery fails with `ConfigError.Ambiguous` listing all competing candidate paths in deterministic layout-then-extension order without merging them

#### Scenario: @j1.discover-mixed @R74 Unregistered extension in FormatLayers fails before I/O

- **WHEN** `FormatLayers` names `yaml` while only the TOML format is registered
- **THEN** validation fails with `ConfigError.ConventionPolicy` before issuing any file or directory request
