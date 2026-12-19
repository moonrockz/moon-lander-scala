# configuration-conventions Specification

## Purpose

Select an optional deployment environment and adjacent TOML files from
one project directory without inspecting the process in the shared core.

This partial J1 specification tracks the upstream revision pinned in
`openspec/port.yaml`. Adjacent environment files for one project. Workspace search and hidden layouts remain open.

## Requirements

### Requirement: R20 Resolve a deployment environment

Before requesting any file, enabled environment selection SHALL use an explicit option, then
a nonempty `<PREFIX>_ENVIRONMENT` variable, then the application default.
It SHALL preserve case and reject empty names, dots, slashes, backslashes,
control characters, and user or local in any case with the source and
broken rule. Without a name or with the policy off, no environment file
SHALL be requested.

#### Scenario: @j1.select @R20 Option overrides a variable

- **WHEN** the explicit environment is Staging and CHECK_ENVIRONMENT is Production
- **THEN** only Staging is selected

#### Scenario: @j1.select @R20 An empty variable permits fallback

- **WHEN** CHECK_ENVIRONMENT is empty and the policy default is Development
- **THEN** the selected name is Development

#### Scenario: @j1.retry @R20 Reserved name

- **WHEN** CHECK_ENVIRONMENT is Local and check.toml contains invalid syntax
- **THEN** the error identifies CHECK_ENVIRONMENT and the reserved-name rule with zero file requests

### Requirement: R21 Select adjacent files only for an eligible primary

When the chosen primary is an existing `<app>.toml`, discovery SHALL
select exact adjacent `<app>.<environment>.toml` and
`<app>.profile.<name>.toml` candidates for enabled selections. It SHALL
honor R1 explicit replacement. An absent implicit primary or a differently
named explicit file SHALL cause no sibling requests.

#### Scenario: @j1.select @R21 Explicit standard path

- **WHEN** --config staging/check.toml selects an existing primary with Production and metrics active
- **THEN** the candidates are staging/check.Production.toml and staging/check.profile.metrics.toml in that order
- **AND** a differently cased environment filename does not match

#### Scenario: @j1.select @R21 No implicit discovery around custom files

- **WHEN** --config other.toml selects a custom primary
- **THEN** neither check.toml nor other.profile.metrics.toml is read

#### Scenario: @j1.select @R21 File without a primary

- **WHEN** the directory contains only check.Production.toml and check.profile.metrics.toml
- **THEN** neither file supplies settings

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
