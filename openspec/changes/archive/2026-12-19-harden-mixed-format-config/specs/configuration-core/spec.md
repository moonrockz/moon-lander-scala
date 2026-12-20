## ADDED Requirements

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
