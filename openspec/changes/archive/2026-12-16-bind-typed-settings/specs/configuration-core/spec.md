# Spec Delta

## ADDED Requirements

### Requirement: R10 Retain typed settings and their origins

The resolver SHALL distinguish absent, table and scalar sections and retain
winning text, boolean and signed 64-bit integer values with their origins.
It SHALL follow R2 and R8 precedence and R9 environment typing. It SHALL
never round unsupported or out-of-range numbers to integers. It SHALL ignore
null JSON object members at every depth, preserving any prior value and origin.

#### Scenario: @j1.bind @R10 Exact file and environment integers

- **WHEN** a TOML integer or direct environment variable sets a declared integer to `9007199254740993`
- **THEN** the resolved integer is exactly `9007199254740993` with that source

#### Scenario: @j1.override @R10 Preserve a false override

- **WHEN** the file sets `ir.strict_mode = true` and `CHECK_IR__STRICT_MODE=false` overrides it
- **THEN** the boolean is false with the variable origin

#### Scenario: @j1.override @R10 Preserve the type of a parent

- **WHEN** `CHECK_SERVER=plain` replaces a file table containing `server.port`
- **THEN** the section is a scalar from CHECK_SERVER and the old port is absent

#### Scenario: @j1.bind @R10 An empty table is present

- **WHEN** the file contains only the header `[server]`
- **THEN** the server section is a present table with no configured fields

#### Scenario: @j1.bind @R10 Parent JSON with a small integer

- **WHEN** `CHECK_SERVER={"port":8081}` supplies a declared port
- **THEN** the result is the integer 8081 from CHECK_SERVER

#### Scenario: @j1.override @R10 Null leaves a file value intact

- **WHEN** the file sets server.port to 8081 and server.min_workers to 2 and `CHECK_SERVER={"port":null}` overlays it
- **THEN** both fields keep their values and file origins

#### Scenario: @j1.override @R10 Nested null adds no field

- **WHEN** `CHECK_SERVER={"limits":{"port":null,"workers":3}}` has no base values
- **THEN** server.limits.port is absent and server.limits.workers is 3 from CHECK_SERVER
