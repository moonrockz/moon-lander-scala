## ADDED Requirements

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
