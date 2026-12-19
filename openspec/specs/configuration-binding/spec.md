# configuration-binding Specification

## Purpose

Bind an immutable record, check its rules and identify inputs to correct
without exposing their values. Encode a record in memory using its field mapping.

This partial J1 specification tracks the upstream revision pinned in
`openspec/port.yaml`. Flat records, codecs, defaults and validation. Nested products and collections remain open.

## Requirements

### Requirement: R4 Exact text binding

When a command binds a required text field, the binder SHALL return the text
and its origin from the supplied configuration without reading external state.
A missing field or non-text winner SHALL produce a typed error naming the path,
expected type and origin if present. Diagnostics SHALL omit configured values.

#### Scenario: @j1.observe @R4 A typed binding

- **WHEN** greeting.name has the text Ada from HELLO_GREETING__NAME
- **THEN** binding it twice gives the same text and variable origin

#### Scenario: @j1.recover @R4 Wrong type

- **WHEN** hello.toml supplies the integer 82461 for greeting.name over a text default
- **THEN** the binding error identifies greeting.name, hello.toml and the expected text type
- **AND** the report omits 82461 and the default is not used

#### Scenario: @j1.recover @R4 Missing field

- **WHEN** a command requires a field absent from all sources
- **THEN** the error identifies the missing path without inventing an origin

### Requirement: R11 Bind a named section to a record

The binder SHALL read flat records from the snapshot alone, accept exact
text, booleans and signed 32-bit or 64-bit integers, reject wrong types
and overflow, and ignore extra keys. It SHALL retain field origins and
leave the snapshot intact. For a table supplied as a scalar, errors SHALL
name distinct surviving leaf origins in merge order, including undeclared
leaves.

#### Scenario: @j1.bind @R11 Record with an extra key

- **WHEN** ir contains layout text, a false strict_mode boolean and an extra key
- **THEN** two bindings produce the same record and origins for layout and strict_mode only

#### Scenario: @j1.bind @R11 An absent section

- **WHEN** no source sets server and there is no typed default
- **THEN** requesting an optional server yields no record and requesting a required server reports server as unset

#### Scenario: @j1.diagnose @R11 A required field is missing

- **WHEN** server.toml supplies only server.port and the record also requires shutdown_timeout without a default
- **THEN** the decode error names server, the missing field shutdown_timeout and the contributing file

#### Scenario: @j1.diagnose @R11 Reject coercion and overflow

- **WHEN** server.port must be a 32-bit integer and TOML supplies `"8080"`, `80.5` or `2147483648`
- **THEN** each input fails decoding at server.port with its file origin

#### Scenario: @j1.diagnose @R11 A table supplied for an integer

- **WHEN** a file sets server.port.a and `CHECK_SERVER__PORT__B` adds another leaf under the integer field server.port
- **THEN** the error at server.port names the file followed by CHECK_SERVER__PORT__B
- **AND** if CHECK_SERVER__PORT__A also overrides a, the error names only CHECK_SERVER__PORT__A and CHECK_SERVER__PORT__B in that order

### Requirement: R12 Bind over immutable typed defaults

When a caller supplies a typed record default, the binder SHALL overlay the
resolved section onto it before decoding. Absent fields SHALL retain their
default and be attributed to the binding default, distinct from a defaults
source. An incompatible supplied section or field SHALL fail decoding.
The binder SHALL leave the caller's default unchanged.

#### Scenario: @j1.declare @R12 Default and partial table

- **WHEN** a default specifies port 8080 and timeout 30s and the selected file supplies only port 9090
- **THEN** port 9090 comes from the file and timeout 30s comes from the binding default
- **AND** binding an absent section with the same default gives port 8080 and timeout 30s

#### Scenario: @j1.override @R12 Do not mask a wrong type

- **WHEN** an environment variable replaces server with a scalar over a valid default record
- **THEN** binding fails at server with the variable origin even for an optional record

### Requirement: R13 Bind time limits from text

When binding a time limit, the binder SHALL parse text under the time-limit
rules. It SHALL reject a non-text winner and report a failed parse by its
broken rule. Missing optional time limits SHALL yield no value.

#### Scenario: @j1.bind @R13 Compound duration

- **WHEN** http.timeout is the text `1m 30s`
- **THEN** binding the time limit gives 90000 milliseconds

#### Scenario: @j1.diagnose @R13 Bad duration

- **WHEN** /w/app.toml supplies `30d` for http.timeout
- **THEN** the error names http.timeout, /w/app.toml and the unknown-unit rule

#### Scenario: @j1.diagnose @R13 An integer is not a duration

- **WHEN** http.timeout is the integer 5000
- **THEN** decoding fails at http.timeout and requires time-limit text with a unit

#### Scenario: @j1.bind @R13 Missing optional duration

- **WHEN** no source supplies http.timeout and the caller requests an optional time limit
- **THEN** binding succeeds with no duration

### Requirement: R14 Report all validation failures together

When decoding succeeds, the binder SHALL run all declared validation rules
and collect all violations into one configuration error. Each violation
SHALL identify the affected paths, the origin of each and a safe reason.
When decoding fails, validation SHALL NOT run. A failed binding SHALL
return no validated record.

#### Scenario: @j1.diagnose @R14 Two rule violations with different sources

- **WHEN** a file sets port 0 and min_workers 8 and CHECK_SERVER__MAX_WORKERS supplies 4
- **THEN** one validation error reports the invalid port and the inconsistent worker range
- **AND** it identifies server.port and server.min_workers from the file and server.max_workers from the variable

#### Scenario: @j1.recover @R14 Correct and retry

- **WHEN** the operator changes the port to 8080 and the maximum to 12 and reloads
- **THEN** the check succeeds with the corrected record and no prior failures

### Requirement: R15 Keep binding reports free of input values

When decoding or validation fails, generated diagnostics SHALL include
the affected paths and available source metadata, plus the expected type,
rule or safe validation detail. They SHALL omit configured values, default
values, parser excerpts and raw exceptions.

#### Scenario: @j1.diagnose @R15 A parser rejects a sensitive value

- **WHEN** CHECK_SERVER__SHUTDOWN_TIMEOUT contains a number followed by an unrecognized sentinel unit
- **THEN** the report identifies server.shutdown_timeout, CHECK_SERVER__SHUTDOWN_TIMEOUT and the unknown-unit rule
- **AND** neither the original text nor the sentinel unit appears in the report

### Requirement: R16 Decode independently of encoding

When a developer supplies a `ConfigDecoder[A]`, the library SHALL decode
a configuration node without requiring a `ConfigEncoder[A]`. Derived record
decoders SHALL use the declared field decoders. Binding SHALL preserve the
path and available origins on a custom decoder failure.

#### Scenario: @j1.bind @R16 Read a record with a decode-only field

- **WHEN** a record has a field whose type has only a decoder and a caller binds a matching section
- **THEN** the derived decoder reads the record without an encoder, including when an absent field uses a typed default

#### Scenario: @j1.diagnose @R16 Reject an invalid opaque value

- **WHEN** a decoder for an opaque Port rejects zero from CHECK_SERVER__PORT
- **THEN** the error identifies server.port, the variable and the port rule without exposing the value

### Requirement: R17 Encode typed values independently of decoding

When given a `ConfigEncoder[A]`, the library SHALL encode a value into
immutable, format-independent configuration data without requiring a
decoder or performing I/O. Derived encoders SHALL use declared field
encoders and emit only declared keys under their configured names.
Encoded data SHALL exclude source metadata.

#### Scenario: @j1.encode @R17 Write an in-memory record with an encode-only field

- **WHEN** a derived encoder writes a record with an encode-only opaque port and a false strictMode aliased to strict_mode
- **THEN** the result contains only the integer port and boolean strict_mode with their exact values

#### Scenario: @j1.encode @R17 Encode a bound record

- **WHEN** a caller encodes a record read from a file containing an extra key
- **THEN** the result contains neither the extra key nor the file location

### Requirement: R18 Round-trip supported values through a shared codec

When a developer derives a `ConfigCodec[A]`, the library SHALL use one
checked field mapping for both directions and reject duplicate aliases
before use. For each supported value with lawful field codecs, decoding
its encoding SHALL recover an equal value. The codec SHALL preserve typed
meaning across equivalent input spellings.

#### Scenario: @j1.encode @R18 Round-trip an aliased record

- **WHEN** a record decoder reads shutdown_timeout as `1m 30s` and a signed 64-bit counter of `9007199254740993`
- **THEN** encoding uses shutdown_timeout and retains the exact counter
- **AND** decoding that output yields the same record with a 90000 millisecond timeout

#### Scenario: @j1.declare @R18 Ambiguous field mapping

- **WHEN** a field alias collides with another field's configured name
- **THEN** deriving the record mapping fails before either direction can use it

### Requirement: R72 Bind nested products, collections, maps, and root configurations

The binder and codec derivation SHALL support nested products, sequences (`Vector[A]`, `List[A]`, `Chunk[A]`), string-keyed maps (`Map[String, A]`), finite floats (`Double`), and root binding (`Binding.root[A]`) across JVM, JS, and Native. Binding SHALL overlay deep nested defaults across `ConfigDecoder`, `ConfigCodec`, and `Option[Child]`, track deep leaf origins, and round-trip nested values through `ConfigCodec` without source metadata or extra keys.

#### Scenario: @j1.bind-nested @R72 Nested products, sequences, and maps decode with exact origins

- **WHEN** a YAML layer sets `service.tls.enabled = true`, `service.tags = ["a", "b"]`, and `backends.ts.port = 3000`, and a TOML layer overrides `service.tls.port = 8443` and adds `backends.scala.port = 8080`
- **THEN** root binding decodes the complete nested product, sequence, and map values
- **AND** `Bound.origins` attributes `service.tls.enabled` to the YAML layer, `service.tls.port` to the TOML layer, and `backends.ts.port` / `backends.scala.port` to their respective files

#### Scenario: @j1.bind-nested @R72 Round-trip nested records and collections through ConfigCodec

- **WHEN** a nested product containing a child record, `Vector[Child]`, `Chunk[Int]`, `Map[String, Child]`, and finite `Double` is encoded via `ConfigCodec` and decoded back
- **THEN** decoding recovers an equal value without retaining extra keys or source metadata

#### Scenario: @j1.bind-nested @R72 Nested defaults preserve unset sibling leaves

- **WHEN** a nested default (including `derives ConfigCodec` or `Option[Child]`) sets `tls.enabled = false` and `tls.port = 443`, and the merged configuration sets only `tls.enabled = true`
- **THEN** binding produces `tls.enabled = true` with the configuration origin and `tls.port = 443` with `Origin.BindingDefault`
- **AND** an explicit list in configuration replaces a default list rather than appending

### Requirement: R73 Report deep indexed decode paths and safe secret-reference errors

When decoding fails inside a nested record, map, sequence, or root binding, the error SHALL report the full `DecodePath` using dotted names and `[n]` list indices with merge-ordered origins, omitting configured values and rendering safely in diagnostics. Binding SHALL never resolve a secret reference: decoding into `SecretRef` SHALL return the unresolved reference, while any other target (including custom decoders) SHALL fail with `DecodeError.SecretReference`.

#### Scenario: @j1.diagnose-deep @R73 Deep list element and nested field errors include exact paths and origins

- **WHEN** `app.yaml` and `app.toml` append to `targets` and element `1` has a non-integer `level`, or a 3-level nested field `service.tls.port` has the wrong type
- **THEN** binding fails with decode path `targets[1].level` blaming both files in merge order (or `service.tls.port` blaming its supplying file) and omits the rejected value
- **AND** `Binding.root` failures and quoted map-key failures render safely without raising exceptions

#### Scenario: @j1.diagnose-deep @R73 Secret reference binds only to SecretRef

- **WHEN** `app.toml` sets `service.token = { env = "SERVICE_TOKEN" }`
- **THEN** binding `service.token` as `SecretRef` or `Option[SecretRef]` returns `SecretRef.Env("SERVICE_TOKEN")` without reading process environment
- **AND** binding `service.token` as `String` or through a custom opaque decoder fails at `service.token` with `DecodeError.SecretReference` and origin `app.toml`
