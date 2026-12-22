# signalr-payload-codecs Specification

## Purpose

Convert typed Scala 3 domain values to and from a format-neutral `HubValue` payload tree for SignalR method arguments, stream items, and results using System.Text.Json Web defaults, smart-constructor decoding with path-bearing errors, safe JavaScript integer bounds, and strict non-rounding number rules across JVM, Scala.js, and Scala Native.

## ADDED Requirements

### Requirement: R115 Format-neutral payload tree, smart constructors, and positional arguments

Payloads SHALL pass through an immutable `HubValue` ADT covering null, boolean, 64-bit signed integer, 64-bit unsigned integer, finite double, string, bytes, .NET-compatible UTC timestamp, array, and insertion-ordered unique-key `HubMap`. Every library `Codec[A]` SHALL round-trip values, build domain types only through smart constructors with path-bearing `CodecError`, and decode positional `Arguments[A]` with exact arity checks reporting expected and found counts.

#### Scenario: @j31.codec @R115 Record round-trip and smart constructor error path
- **WHEN** a record codec encodes a typed chat message and then decodes argument 0 containing an invalid empty user name
- **THEN** valid messages round-trip identically and the invalid argument fails with `CodecError.Rejected` at path `arguments[0]`

#### Scenario: @j31.codec @R115 Duplicate map key and argument arity mismatch
- **WHEN** a caller adds duplicate key `a` to a `HubMap` or passes 1 argument to a 2-parameter method
- **THEN** `HubMap` fails with `DuplicateKey("a")` and `Arguments` fails with `LengthMismatch(expected = 2, found = 1)`

### Requirement: R116 Default .NET Web payload mapping, safe integers, and strict numbers

Default codecs SHALL match System.Text.Json Web defaults: camelCase properties with case-insensitive reads, numeric enums with string opt-in, Base64 bytes, and UTC ISO-8601 timestamps at 100-ns tick resolution (<= 7 fractional digits, years `0001..9999`). Default 64-bit integer codecs SHALL enforce `±(2^53 - 1)` with explicit decimal-text opt-in. Integer decoding SHALL reject fractions while accepting exact integer exponents (`1e2`).

#### Scenario: @j31.codec @R116 CamelCase, Base64, enum, and 100-ns timestamp mapping
- **WHEN** default codecs encode a record with `user_name`, an enum case, bytes `0x01 0x02`, and a 7-digit UTC timestamp, and parse an 8-digit timestamp
- **THEN** JSON writes `userName`, ordinal `1`, `"AQI="`, and canonical UTC ISO-8601 text, explicit string enums write case names, and 8-digit precision fails with `TimestampError`

#### Scenario: @j31.codec @R116 Safe integer bounds and strict non-rounding decoding
- **WHEN** default `int64` encodes `9007199254740991` and `9007199254740992`, and `int` decodes `1.5` and `1e2`
- **THEN** `9007199254740991` and `1e2` (`100`) succeed, `9007199254740992` fails outside safe range (unless using `int64AsText`), and `1.5` fails with `NotAnInteger`
