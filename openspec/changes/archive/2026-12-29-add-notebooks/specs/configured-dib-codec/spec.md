# configured-dib-codec Specification

## Purpose

Reuse typed kernel descriptors and one immutable source policy across DIB cell construction,
notebook construction, parsing, and writing without repeating options or wrapper types.

## ADDED Requirements

### Requirement: R174 Open KernelDescriptor trait and typed KernelInfo

The library SHALL provide an open `KernelDescriptor` trait returning an immutable `KernelInfo`, and
`KernelInfo` SHALL implement `KernelDescriptor` directly. `KernelName` SHALL reject blank strings,
leading `#`, line breaks, and reserved metadata headers with `FormatError.InvalidKernelName`.
`KernelRegistry` SHALL reject duplicate names or aliases with `FormatError.DuplicateKernelName` and
unknown defaults with `FormatError.UnknownKernel`.

#### Scenario: J4.3.codec R174 Custom consumer KernelDescriptor implementations register cleanly and reject collisions

- **WHEN** a consumer defines custom `KernelDescriptor` values (such as MoonBit and Python with aliases) and registers them on a configured `Codec`
- **THEN** selectors and aliases resolve to canonical `KernelName` values and conflicting names or aliases fail with `DuplicateKernelName`

### Requirement: R175 Immutable configured DIB Codec with consistent SourceMode

`dib.Codec` SHALL apply one immutable `KernelRegistry` and `SourceMode` across `cell`, `notebook`,
`parse`, and `write`. Omitting a custom default SHALL use the standard registry; supplying a
custom default SHALL start a custom registry with that default; Markdown SHALL always be available.
`Codec.lossless` SHALL select `Lossless` mode directly, and `withKernel` SHALL return a new `Codec`.

#### Scenario: J4.3.codec R175 Lossless configured codec round-trips empty custom-kernel cells without repeated flags

- **WHEN** empty and boundary-line-only cells for registered custom kernels are created, packed into a notebook, written, and parsed through one lossless `Codec`
- **THEN** all cell boundaries, canonical kernels, and sources round-trip intact and the original `Codec` remains immutable across `withKernel` calls
