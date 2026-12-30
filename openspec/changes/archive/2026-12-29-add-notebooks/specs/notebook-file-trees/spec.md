# notebook-file-trees Specification

## Purpose

Represent immutable virtual text trees with checked relative paths and project them cleanly through
lossless DIB directives or Jupyter `nbformat` v4.5 VFS metadata without host I/O or code execution.

## ADDED Requirements

### Requirement: R176 Checked relative TreePath and immutable FileTree

`TreePath.parse` SHALL reject empty, absolute/drive-qualified, backslash, control-character,
empty-segment, and `.`/`..`-segment paths with typed `TreeError.InvalidPath(input, rule)`.
`TextFile` SHALL retain LF-normalized source and `KernelName`. `FileTree` SHALL infer ancestor
directories, keep declaration order, treat duplicate explicit directories idempotently, reject
duplicate files and file/directory conflicts, and perform zero host I/O.

#### Scenario: J4.3.tree R176 Invalid paths, duplicates, and file-directory collisions fail with typed TreeError

- **WHEN** callers parse malformed paths or construct a tree with duplicate files or both a file `src` and `src/main.scala`
- **THEN** construction fails with the exact `PathRule`, `DuplicatePath`, or `FileDirectoryConflict` without touching any filesystem

### Requirement: R177 Lossless DIB file-tree adapter and export refusals

`files.dib.Format` SHALL use a lossless DIB `Codec` with reserved `tree` and `text` kernels,
canonicalize aliases in `Format.file`, project `#!tree` `#!directory` lines and first-line `#!file`
cells (retaining later `#!file` lines as content), accept raw or JSON-quoted paths, and write
JSON-quoted paths. Export SHALL reject `tree` file kernels, non-canonical aliases, unregistered
kernels, and embedded registered selectors with typed errors.

#### Scenario: J4.3.tree R177 DIB tree adapter round-trips quoted paths, empty files, embedded directives, and explicit directories

- **WHEN** a `FileTree` containing paths with spaces and quotes, empty files, embedded `#!file` lines, custom kernels, and explicit empty directories is written and read via `files.dib.Format`
- **THEN** the resulting `FileTree` equals the original and invalid export kernels or embedded registered selectors fail with typed errors

### Requirement: R178 Jupyter nbformat v4 model and strict validation

`nbformat` SHALL parse, validate, and serialize Jupyter v4 (`4.0`–`4.5+`) notebooks with checked
`CellId`, exact `ExecutionCount`, immutable `JsonObject` extensions, `MimeBundle`, lexically
ordered `Attachments`, typed `OutputContent` and `CellContent` preserving `Unknown` variants, and
strict metadata validation rejecting unsupported versions, missing v4.5+ IDs, and duplicate cell
IDs or names.

#### Scenario: J4.3.tree R178 Jupyter nbformat v4 parser preserves extensions, MIME bundles, and rejects invalid structures

- **WHEN** valid v4.0–v4.5 notebooks with rich outputs, attachments, unknown cells/outputs, and extension fields are parsed and serialized, and malformed notebooks are parsed
- **THEN** valid documents round-trip structurally and invalid versions, fields, IDs, or names fail with typed `nbformat.FormatError`

### Requirement: R179 Jupyter VFS v1 file-tree adapter and fresh v4.5 export

`files.ipynb.Format` SHALL project optional root `metadata.vfs` (`version == 1`, `directories`) and
per-cell `metadata.vfs` (`path`, `kernel`), ignoring unmarked cells, outputs, and attachments while
failing with `MappingError` on malformed headers, entries, or source-less marked cells. Writing
SHALL emit a v4.5 notebook with VFS version 1, stable `file-{index}` IDs, `text` as raw, `markdown`
as Markdown, and other kernels as code with empty outputs and null execution count.

#### Scenario: J4.3.tree R179 Jupyter VFS adapter round-trips FileTree cleanly and rejects malformed VFS metadata

- **WHEN** a `FileTree` is exported via `files.ipynb.Format` and reread, and notebooks with unsupported VFS version or malformed cell VFS metadata are read
- **THEN** valid trees round-trip identically and malformed VFS metadata raises `MappingError`
