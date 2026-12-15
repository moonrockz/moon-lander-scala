# configuration-profiles Specification

## Purpose

Compose named settings independently of deployment environments and
expose the selected order and reasons with the resolved configuration.

This partial J1 specification tracks the upstream revision pinned in
`openspec/port.yaml`. Selectors, groups and adjacent TOML profiles. Workspace and browser providers remain open.

## Requirements

### Requirement: R22 Opt in and choose a selector

With profiles off, ordinary keys SHALL remain unchanged. When enabled,
choose the first specified selector in order of explicit input,
`<PREFIX>_PROFILES`, base active, base default and fallback. Parse only
a winning variable. Blank ASCII input disables profiles. Otherwise split
on commas, trim ASCII whitespace and reject empty elements. Disable
SHALL strip controls and suppress includes and profile reads while
preserving environment selection.

#### Scenario: @j1.enable @R22 Existing application

- **WHEN** profiles are off and an application has a key named profiles
- **THEN** the key survives and the profile state is Off

#### Scenario: @j1.select @R22 Empty active list differs from disable

- **WHEN** the base includes common, specifies an empty active list and defaults to development
- **THEN** only common is active
- **AND** when the selector variable contains only ASCII whitespace no profiles are active and the variable is recorded as the disabling source

#### Scenario: @j1.select @R22 Parse only the winning selector variable

- **WHEN** CHECK_PROFILES contains ` common , metrics ` without an explicit selection
- **THEN** the roots are common and metrics
- **AND** `common,,metrics` fails with the variable origin unless an explicit selection masks it

#### Scenario: @j1.select @R22 Disable leaves the environment enabled

- **WHEN** --no-profiles wins over a variable and the base has syntactically valid TOML with profiles.active set to 42
- **THEN** the Production layer still applies, no profile is read and no profiles key reaches binding

### Requirement: R23 Validate names and control authority

When processing is active, the loader SHALL accept only names matching
`[a-z][a-z0-9_-]{0,63}`. Only the standard primary may supply the reserved
profiles table. The loader SHALL validate literal string lists for active,
default and include and a map of such lists for groups. It SHALL reject
other controls, types or locations with a rule, path and source, and
exclude controls from ordinary binding and origins.

#### Scenario: @j1.retry @R23 An invalid control cannot hide behind a selector

- **WHEN** the CLI selects metrics and the base has profiles.active set to 42
- **THEN** loading fails at profiles.active with the base file origin

#### Scenario: @j1.retry @R23 An overlay tries to change activation

- **WHEN** a selected profile file sets profiles.include or a generic variable sets CHECK_PROFILES__ACTIVE
- **THEN** the load rejects the supplying source and requests no newly named profile

### Requirement: R24 Resolve bounded groups deterministically

When processing is active, the resolver SHALL expand policy includes,
base includes and selected roots in that order, emitting each group before
its listed children. Base definitions SHALL replace whole policy groups.
Unknown names SHALL remain leaves. Duplicates SHALL keep their last
occurrence. The resolver SHALL reject any cycle, over 64 groups, over
64 members per group, over 32 group levels or over 128 distinct active names.

#### Scenario: @j1.select @R24 Includes and a duplicate root

- **WHEN** common is included, production expands to common and metrics, and the roots are production and common
- **THEN** the order is production, metrics, common

#### Scenario: @j1.retry @R24 An inactive cycle

- **WHEN** metrics alone is selected and the registry also contains a to b to a
- **THEN** resolution fails with the closed cycle and its definition origin before reading profiles

### Requirement: R25 Observe an immutable resolution

When loading succeeds with profiles enabled, the snapshot SHALL expose
selector source, roots, ordered active names, membership, include and
group reasons with origins, and candidate outcomes without further I/O.
A missing candidate SHALL retain membership and report not-found.
Inactive files SHALL remain unread. An inaccessible selected candidate
SHALL fail the load.

#### Scenario: @j1.inspect @R25 Active marker and inactive file

- **WHEN** metrics is selected, its file is missing and an inactive file is malformed
- **THEN** metrics is active, its report says not-found and the inactive file is never requested
- **AND** inspecting the snapshot again returns the same resolution without reading the directory
