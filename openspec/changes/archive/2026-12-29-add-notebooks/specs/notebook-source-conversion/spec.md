# notebook-source-conversion Specification

## Purpose

Convert virtual file trees and source notebooks between DIB and Jupyter representations with zero
I/O, explicit typed loss reporting, and unused-default kernel tolerance.

## ADDED Requirements

### Requirement: R180 Open TreeFormat trait and pure convertTree operation

The library SHALL provide an open `TreeFormat[E]` trait (`read` and `write`) implemented by both
`files.dib.Format` and `files.ipynb.Format`, and a pure `FileTrees.convertTree` operation that
converts tree text between any two `TreeFormat` implementations through `FileTree` without host
I/O.

#### Scenario: J4.3.convert R180 File tree converts from DIB to Jupyter VFS and back without losing files or empty directories

- **WHEN** a DIB file tree with custom kernels, Markdown, plain text, quoted paths, and explicit empty directories is converted to Jupyter VFS and back via `convertTree`
- **THEN** file order, paths, LF-normalized sources, canonical kernels, and explicit directories remain equal

### Requirement: R181 Lossless source notebook conversion between DIB and Jupyter

`conversion.Converter` SHALL convert source notebooks between DIB and Jupyter in lossless mode,
preserving cell order, LF-normalized source, empty cells, and kernel identity via
`polyglot_notebook.kernelName` and `polyglot_notebook.kernelInfo`. `markdown` SHALL map to Markdown
cells, `text` to raw cells, and other kernels to code cells, returning a `Conversion[T]` with the
target notebook, checked serialized text, and typed `Loss` list.

#### Scenario: J4.3.convert R181 Custom-kernel and empty cells round-trip between DIB and Jupyter under SourceOnly policy

- **WHEN** a DIB notebook containing empty and nonempty custom-kernel, Markdown, and plain-text cells is converted to Jupyter and back to DIB using `LossPolicy.SourceOnly`
- **THEN** cell count, order, sources, and canonical kernels are retained alongside the reported cell-ID loss list

### Requirement: R182 Resolve unused default kernels lazily during Jupyter-to-DIB conversion

Converting a Jupyter notebook to DIB SHALL resolve the notebook's execution-kernel default
(`kernelInfo`, `polyglot_notebook.kernelInfo`, or `kernelspec.name` with `language_info.name`
fallback) only when at least one `code` cell lacks explicit `metadata.polyglot_notebook` kernel
metadata. An unregistered notebook `kernelspec` SHALL NOT block conversion of Markdown, raw, or
explicitly annotated code cells.

#### Scenario: J4.3.convert R182 Unregistered notebook kernelspec does not fail when all code cells declare explicit kernels

- **WHEN** a Jupyter notebook declares an unregistered `kernelspec` alongside Markdown cells and code cells with explicit `polyglot_notebook.kernelName` metadata
- **THEN** `Converter.toDib` succeeds without requiring registration of the unused default kernel

### Requirement: R183 Explicit typed conversion loss and policy enforcement

`Converter` SHALL report every discarded value in `Conversion.losses` (`CellIdentity`,
`CellMetadata`, `Outputs`, `ExecutionCount`, `Attachments`, `CellExtensions`, `NotebookExtensions`,
`NotebookKernelMetadata`). `LossPolicy.Reject` SHALL fail with `ConversionError.Lossy`
(`NonEmptyChunk[Loss]`) on any loss; `LossPolicy.SourceOnly` SHALL return the converted notebook
and losses. Unknown cells, bad kernel metadata, and selector collisions SHALL fail before return.

#### Scenario: J4.3.convert R183 Execution state and attachments are refused under Reject and reported under SourceOnly

- **WHEN** a Jupyter notebook containing outputs, execution counts, cell IDs, extra cell metadata, extensions, or attachments is converted under `LossPolicy.Reject` and under `LossPolicy.SourceOnly`
- **THEN** `Reject` fails with `ConversionError.Lossy` listing every loss, `SourceOnly` returns the lossless DIB notebook with the exact same loss report, and unknown cell types fail with `UnsupportedCell`
