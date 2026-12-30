# dib-source-roundtrip Specification

## Purpose

Preserve DIB cell boundaries, LF-normalized source lines, metadata headers, nested kernel
registrations, and shared tree navigation through a pure, immutable Scala 3 API while keeping the
default normalized DIB behavior intact.

## ADDED Requirements

### Requirement: R170 Shared immutable notebook navigation, CellView, and MimeTyped queries

The library SHALL provide immutable shared navigation (`CellKind`, `NodeKind`, `Node`, `NodePath`,
`Cursor[N]`, `Control`) with iterative `walk`, `walkCursor`, `fold`, and `at`, plus object-safe
`CellView` and opt-in `MimeTyped` (`cellsByMimeType`). Both DIB and Jupyter notebooks SHALL
implement these contracts without mutable leaks or ancestor metadata inheritance.

#### Scenario: J4.3.navigate R170 Cursor traversal, pruning, stopping, and mixed CellView queries work uniformly

- **WHEN** a caller navigates DIB and Jupyter notebooks with `Cursor`, prunes with `SkipChildren`, stops with `Stop`, and queries `cellsByMimeType` on Jupyter cells
- **THEN** paths, ancestors, pre/post callbacks, `CellView` projections, and exact case-sensitive MIME matches work identically across JVM, Scala.js, and Scala Native

### Requirement: R171 Compatible Normalized and Lossless DIB source modes

DIB cell construction, parsing, and writing SHALL offer a typed `SourceMode` (`Normalized` default
and `Lossless`). `Normalized` mode SHALL trim empty boundary lines, omit empty sections, and pad
selectors. `Lossless` mode SHALL preserve CRLF/CR→LF boundary lines, whitespace-only lines, empty
and consecutive empty cells, and zero-cell notebooks without writer payload padding.

#### Scenario: J4.3.dib R171 Lossless round-trip preserves empty cells, zero-cell notebooks, and boundary lines

- **WHEN** an empty Markdown cell before a custom code cell, consecutive empty cells, a zero-cell notebook, and boundary/whitespace lines are round-tripped in `Lossless` mode
- **THEN** cell count, order, canonical kernels, and LF-normalized sources equal the inputs exactly while `Normalized` defaults remain unchanged

### Requirement: R172 DIB metadata headers, source-directive protection, and nested kernelInfo namespaces

DIB parsing SHALL strip a leading BOM, parse only the first column-zero JSON metadata header
(`#!meta` / `#!meta json`), and reject unsupported formats (`yaml`, `toml`, `ion`) with a typed
error while reserving all four headers. Writing SHALL emit a metadata header whenever document
metadata is non-empty or a cell contains a metadata directive. Registries SHALL accept top-level,
nested `polyglot_notebook.kernelInfo` / `dotnet_interactive.kernelInfo`, and flat namespaces.

#### Scenario: J4.3.dib R172 Nested kernelInfo aliases and in-cell metadata directives survive round-trip

- **WHEN** a DIB document declares custom kernels and aliases under `polyglot_notebook.kernelInfo` or `dotnet_interactive.kernelInfo`, or a lossless cell contains `#!meta` as source
- **THEN** aliases resolve to canonical names and writing followed by rereading preserves metadata, cells, and in-cell metadata directives as ordinary source

### Requirement: R173 Refuse unrepresentable column-zero selectors in DIB writing

Writing a DIB notebook in either `Normalized` or `Lossless` mode SHALL fail with
`FormatError.UnrepresentableSource(CellIndex, LineNumber)` whenever any cell contains a column-zero
`#!` line resolving to a registered kernel name or alias in the notebook's effective registry.
Unknown, indented, or argument-bearing `#!` lines SHALL remain ordinary cell source.

#### Scenario: J4.3.dib R173 Registered column-zero selector inside cell source is rejected with cell and line

- **WHEN** a lossless or normalized cell contains a registered kernel selector at column zero on line 2
- **THEN** writing fails with `UnrepresentableSource` naming that zero-based `CellIndex` and one-based `LineNumber`
