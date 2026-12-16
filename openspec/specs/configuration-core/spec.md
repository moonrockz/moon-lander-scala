# configuration-core Specification

## Purpose

Let an application declare typed settings, override them per deployment and
inspect the source that supplied each winning value.

This partial J1 specification tracks the upstream revision pinned in
`openspec/port.yaml`. Ordered TOML layers and ordinary variables retain field origins. Other formats remain open.

## Requirements

### Requirement: R1 Primary file selection

When loading a command, the loader SHALL use the working directory's optional
`<app>.toml` unless the caller selected an explicit TOML file. An explicit file
SHALL replace the implicit selection and resolve relative to the working directory.

#### Scenario: @j1.start @R1 No project file

- **WHEN** hello starts with only the default greeting name world
- **THEN** the name is world with a defaults origin

#### Scenario: @j1.file @R1 Explicit file replaces the implicit file

- **WHEN** hello.toml sets the name to Grace and the selected other.toml omits it
- **THEN** the default name world remains in effect

#### Scenario: @j1.recover @R1 Invalid primary

- **WHEN** an explicit file is missing or either selected file is unreadable, malformed or has an unsupported extension
- **THEN** loading fails with the file origin even if an environment value could supply the name

### Requirement: R2 Per-field priority and origin

When sources set the same field, the loader SHALL apply defaults, primary file,
then environment in increasing priority. It SHALL preserve untouched fields
and return the winning kind, source name and file path or variable name where applicable.

#### Scenario: @j1.file @R2 A partial file

- **WHEN** hello.toml sets only greeting.name to Grace
- **THEN** greeting.name comes from hello.toml and any other default keeps its origin

#### Scenario: @j1.override @R2 Environment wins over a selected file

- **WHEN** other.toml sets greeting.name to Grace and HELLO_GREETING__NAME is Ada
- **THEN** the name is Ada with HELLO_GREETING__NAME as its sole origin

### Requirement: R3 Environment paths

When matching environment variables, the loader SHALL use the application prefix
with hyphens normalized to underscores, match the prefix and separator without
regard to case, skip additional leading underscores, lowercase the remaining
segments, split on double underscores and preserve single underscores.
An empty segment SHALL cause a configuration error naming the variable.

#### Scenario: @j1.override @R3 Nested path

- **WHEN** my-tool receives my_tool___GREETING__FIRST_NAME=Ada and OTHER_GREETING__FIRST_NAME=Eve
- **THEN** greeting.first_name is Ada and the unrelated variable has no effect

#### Scenario: @j1.recover @R3 Empty segment

- **WHEN** hello receives HELLO_GREETING____NAME=Ada
- **THEN** loading fails without reporting the value

### Requirement: R8 Overlapping environment paths

When environment paths overlap, the loader SHALL apply deeper paths first,
then sort ties by normalized dotted path and original variable name in ascending
order. Objects SHALL merge recursively, retaining untouched siblings and their
origins. A scalar or array SHALL replace the subtree at its path.

#### Scenario: @j1.override @R8 Parent object merges last

- **WHEN** hello receives `HELLO_GREETING__NAME=Ada`, `HELLO_GREETING__TITLE=Dr` and `HELLO_GREETING={"name":"Grace"}` in any order
- **THEN** greeting.name is Grace from HELLO_GREETING
- **AND** greeting.title remains Dr from HELLO_GREETING__TITLE

#### Scenario: @j1.override @R8 Parent scalar replaces a subtree

- **WHEN** hello receives HELLO_GREETING__NAME=Ada and HELLO_GREETING=plain in either order
- **THEN** greeting.name is absent even if defaults supplied a name

### Requirement: R9 Environment value types

When decoding an environment value, the loader SHALL recognize case-insensitive
booleans, optionally signed decimal integers within the signed 64-bit range,
and valid JSON arrays or objects beginning with `[` or `{` at character zero.
All other values SHALL remain unmodified text.

#### Scenario: @j1.override @R9 Text is preserved

- **WHEN** HELLO_GREETING__NAME contains ` []`, `[not json` or `9223372036854775808`
- **THEN** the corresponding text including any leading space is preserved exactly

#### Scenario: @j1.override @R9 Non-text values

- **WHEN** HELLO_GREETING__NAME contains `TRUE`, `+003` or `[]`
- **THEN** the value is respectively a boolean, integer or array and fails exact text binding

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
