# Spec Delta

## ADDED Requirements

### Requirement: R26 Parse opted-in selectors before loading

When the host registers discovery options, it SHALL parse one
`--environment`, repeated `--profiles` lists in order or a conflicting
`--no-profiles` alongside R5 arguments. Profile lists SHALL split at
commas, trim ASCII whitespace and reject empty or invalid names.
Usage errors and help SHALL perform no configuration I/O. With no
profile policy, valid registered profile options SHALL report that
they were ignored and leave profile processing off.

#### Scenario: @j1.select @R26 Repeated lists

- **WHEN** check receives --profiles metrics,common --profiles=tracing
- **THEN** discovery receives metrics, common and tracing in order as one explicit selection

#### Scenario: @j1.retry @R26 Invalid syntax or conflict

- **WHEN** check receives --profiles=, --profiles metrics,,common or both --profiles metrics and --no-profiles
- **THEN** the run returns usage status 2 without reading files or emitting lifetime events

#### Scenario: @j1.select @R26 Help

- **WHEN** check receives --profiles metrics --help beside malformed files
- **THEN** help returns status 0 without loading settings

#### Scenario: @j1.enable @R26 Disabled registration

- **WHEN** the host registers profile flags without enabling the policy and receives --profiles metrics
- **THEN** it reports the ignored selection and reads no profile file
