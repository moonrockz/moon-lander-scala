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

### Requirement: R79 Parse YAML, JSON/JSON5, and TOML into one value tree

The portable core SHALL parse TOML, YAML 1.2 (`Default` and `Strict`), and JSON/JSON5 into one immutable value tree across JVM, JS, and Native. Every format SHALL require a mapping root, reject duplicate keys, preserve exact 64-bit integers and floats by lexeme without lossy coercion, enforce depth and alias-expansion budgets, and report safe syntax errors with 1-based line and column when available.

#### Scenario: @j1.parse @R79 Equivalent value trees across formats

- **WHEN** equivalent TOML, YAML, JSON, and JSON5 documents each set `ir.layout = "single-file"`, `ir.strict_mode = true`, `server.port = 8080`, and `server.ratio = 1.5`
- **THEN** all four parsers produce equal immutable value trees with identical field values and types

#### Scenario: @j1.parse @R79 YAML core schema, anchors, bounds, and strict profile

- **WHEN** YAML parses `a: true`, `b: 42`, `c: 1.5`, `d: yes`, `e: "42"`, and `f: 2026-09-28`
- **THEN** `a` is boolean, `b` is integer 42, `c` is float 1.5, and `d`, `e`, and `f` are text
- **AND** default profile expands bounded `&x` / `*x` aliases while rejecting cyclic or over-budget alias graphs, merge keys (`<<`), duplicate keys, and multiple documents
- **AND** strict profile additionally rejects anchors, aliases, null values, and non-core tags with source line and column

#### Scenario: @j1.parse @R79 JSON5 comments, lexeme numbers, and syntax positions

- **WHEN** JSON5 parses an object containing line comments, block comments, trailing commas, single-quoted strings, and unquoted keys
- **THEN** it produces the expected value tree with integer lexemes as exact signed 64-bit integers and float/exponent lexemes as decimals, rejecting integer overflow and duplicate keys
- **AND** a non-object root `[1, 2]` fails with `InvalidRoot` and a syntax error at line 2, column 5 reports `Parse` with that position and no input value excerpts

### Requirement: R80 Merge mixed-format layers with exact precedence and provenance

When merging ordered TOML, YAML, and JSON/JSON5 layers, the resolver SHALL merge tables recursively, replace tables with scalars or lists (and vice versa), ignore null overlays at every depth without fabricating tables or overwriting scalar bases, and apply list policies (`Replace`, `Append`, `MergeByKey`). Every surviving leaf SHALL retain exact merge-ordered provenance, and replacing a table SHALL clear all stale descendant origins.

#### Scenario: @j1.precedence @R80 Scalar replaces object and clears stale origins

- **WHEN** a base YAML layer sets `server.host = "yaml"` and `server.port = 8080` and a higher JSON5 layer sets `server = "disabled"`
- **THEN** `server` is the scalar text `"disabled"` with sole origin the JSON5 file
- **AND** `server.host` and `server.port` are absent with no remaining provenance

#### Scenario: @j1.precedence @R80 Object replaces scalar across formats

- **WHEN** a lower JSON layer sets `server = "disabled"` and a higher TOML layer sets `server.port = 9090`
- **THEN** `server` is a table whose `server.port` is 9090 with sole origin the TOML file

#### Scenario: @j1.precedence @R80 List merge policies and multi-source provenance

- **WHEN** a YAML layer sets `plugins = ["a"]` and `targets = [{name: "eu", port: 1}]`, and a TOML layer overlays `plugins = ["b"]` under `Append` and `targets = [{name: "eu", port: 2}, {name: "us", port: 3}]` under `MergeByKey("name")`
- **THEN** `plugins` resolves to `["a", "b"]` attributing both layers in merge order
- **AND** `targets` resolves to `[{name: "eu", port: 2}, {name: "us", port: 3}]` attributing both layers in merge order

#### Scenario: @j1.precedence @R80 Null overlay leaves lower format and scalar bases intact

- **WHEN** a base TOML layer sets `server.port = 8080` and a higher YAML or JSON layer sets `server.port: null`
- **THEN** `server.port` remains 8080 with the TOML file as its origin
- **AND** overlaying `server: { port: null }` onto scalar `server = "disabled"` leaves `server = "disabled"` and its base origin unchanged

### Requirement: R81 Redact sensitive keys and isolate secret references

Pure display redaction SHALL replace any value under a sensitive key name (case-insensitive after mapping `-` to `_`, containing the checked policy fragments) with `<redacted>` across tables and sequences on `ConfigNode`, `Value`, and `ConfigValue` without mutating inputs. Under `SecretSyntax.Standard`, a non-root single-key `{env|file|command|keyring}` entry (excluding nested `{env|file|command: table}`) SHALL be an atomic `Value.Secret` leaf never merged with tables or resolved during load.

#### Scenario: @j1.redact @R81 Redact sensitive subtrees across tables and sequences

- **WHEN** a resolved `ConfigNode` holds `registry.password = "hunter2"`, `client-secret = "s"`, `targets = [{api_key = "k"}]`, and `registry.username = "alice"`
- **THEN** display redaction replaces all three sensitive values with `<redacted>` and preserves `registry.username` as `"alice"` without mutating the original tree

#### Scenario: @j1.redact @R81 Secret references replace atomically and validate payloads

- **WHEN** a base YAML layer sets `credentials.key: {env: "FIRST"}` and a higher TOML layer sets `credentials.key = {file = "secret.txt"}`
- **THEN** the merged `credentials.key` holds only `SecretRef.File("secret.txt")` from the TOML layer and does not retain `env`
- **AND** invalid payloads such as `{command = 5}` or `{env = null}` fail with `InvalidSecret` naming the path and source without exposing values
- **AND** ordinary single-key nested tables such as `[logging.file]\ndirectory = "/var/log"` remain regular tables
- **AND** under `SecretSyntax.None`, `{env = "prod"}` remains an ordinary table

### Requirement: R627 Configuration files on each target

On the JVM, on Node.js and on Scala Native a program SHALL be able to load the TOML file of an application and the files of its environment and profiles from a given directory. The default file MAY be absent. A file that is missing, unreadable, malformed or of another format SHALL fail with its path and that problem. A file next to the primary one SHALL count only with its exact spelling.

#### Scenario: @j1.configure @R627 The default file and the variables

- **WHEN** `acme.toml` sets a text with characters outside ASCII, and a variable sets it too or not
- **THEN** the value of the variable wins, and without it the text of the file is complete

#### Scenario: @j1.configure @R627 An explicit path

- **WHEN** the path is relative with the separator of the platform, or absolute
- **THEN** the relative one starts at the given directory, and the two load the same file

#### Scenario: @j1.recover @R627 A file that cannot be used

- **WHEN** an explicit file is missing, or the file is malformed, has bytes that are not UTF-8, is a directory or has the name `acme.yaml`
- **THEN** the load fails with the path and `Missing`, `InvalidToml`, `Unreadable` or `UnsupportedFormat`

#### Scenario: @j1.configure @R627 The files of an environment and of profiles

- **WHEN** the run selects an environment and two profiles, and one profile has no file
- **THEN** the files merge in that order after the primary one, and the absent file is recorded as not found

#### Scenario: @j1.configure @R627 The spelling of a name

- **WHEN** the run selects the environment `prod` and the directory has `acme.Prod.toml`
- **THEN** the file is not read, also on a file system that ignores the case
