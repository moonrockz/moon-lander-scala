# Design

## Context

`moonrockz/moon-lander` ships `pkgs/notebooks` across four OpenSpec capabilities
(`dib-source-roundtrip`, `configured-dib-codec`, `notebook-file-trees`,
`notebook-source-conversion`) covering:

1. Shared immutable navigation (`CellKind`, `NodeKind`, `Node`, `NodePath`, `Cursor`, `Control`,
   iterative `walk`/`walkCursor`/`fold`/`at`), object-safe `CellView`, and opt-in `MimeTyped`.
2. Polyglot `.dib` source notebooks with `Normalized` (compatible default) and `Lossless` source
   modes, nested `kernelInfo` metadata namespaces, column-zero selector collision checks, and
   immutable configured `Codec` + open `KernelDescriptor`.
3. Jupyter `nbformat` v4 (`4.0`–`4.5+`) JSON documents preserving unknown cells, unknown outputs,
   extension fields, exact `ExecutionCount` numbers, `MimeBundle` normalization, lexical
   `Attachments`, and full notebook/cell/output metadata validation.
4. Virtual immutable `FileTree` projections (`TreePath`, `TextFile`, `FileTree`, `TreeFormat`,
   `convertTree`) with DIB (`#!file` / `#!directory` / `tree` / `text`) and Jupyter VFS v1
   (`metadata.vfs`) adapters, plus source notebook conversion (`Converter`, `LossPolicy`, `Loss`,
   `Conversion[T]`).

This design ports all four capabilities idiomatically to Scala 3.9 + Kyo (`1.0.0-RC7`) across
JVM, Scala.js, and Scala Native while enforcing both `.agents/factory/local.md` gates:
**State modelling gate** (zero mutable state, invalid states unrepresentable) and
**Plain type gate** ("Parse, Don't Validate": distinct opaque/value types for every constrained
or role-distinct string or integer).

## Goals / Non-Goals

### Goals
- Pure, zero-I/O, immutable Scala 3 domain model and codecs with `Result[E, A]` smart constructors
  and Kyo `Abort[E]` convenience entrypoints.
- Minimal dependency surface: `moon-lander-notebooks` depends only on `moon-lander-core` and
  `kyo("kyo-schema-json")` (zero `ujson`, zero `kyo-core`, zero reflection, zero host I/O).
- Exact functional and contractual equivalence across `dib-source-roundtrip`,
  `configured-dib-codec`, `notebook-file-trees`, and `notebook-source-conversion`.
- Reusable cross-platform `Test[Any]` black-box TCK (`moon-lander-notebooks-tck`), `kyo-test-prop`
  property law suites, and JVM `cucumber-scala` BDD scenarios.

### Non-Goals
- Executing notebook code, spawning kernels, or reading/writing host filesystems.
- Implementing Amazon Ion, YAML, or TOML parsers for `#!meta ion|yaml|toml` DIB document headers
  (those header markers are reserved in `KernelName` validation and cell-source directive
  protection, and return `FormatError.UnsupportedMetadataFormat` when parsed as document headers).
- Modifying the locked cross-language J1/J2 `conformance/lock.json` kit.

## Decisions

### NB-1. Owner — minimal zero-I/O dependency surface with exact RFC 8259 JSON & Kyo `Structure.Value` interop
- `moon-lander-notebooks` depends ONLY on `moon-lander-core` and `kyo("kyo-schema-json")`.
- Strict RFC 8259 immutable JSON layer:
  - `JsonNumber`: private-constructor validated exact JSON number enforcing
    `-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?` with bounded token length, exact lexical token
    preservation, mathematical/integral checks computed algebraically (never calling unbounded
    `BigDecimal.toBigIntExact` on extreme exponents like `1e9999999999`), and exact equality.
  - `JsonValue`: closed ADT (`Null`, `Bool(Boolean)`, `Num(JsonNumber)`, `Str(String)`,
    `Arr(Vector[JsonValue])`, `Obj(ListMap[String, JsonValue])`).
  - Strict iterative parser with bounded depth/size that rejects malformed JSON, unpaired
    surrogates, and duplicate decoded object keys (including Unicode-escaped collisions such as
    `"\u0069d"` vs `"id"`).
  - Bounded fallible `toStructureValue` / `fromStructureValue` interop with Kyo `Structure.Value`
    (rejecting `NaN`, `Infinity`, and extreme exponents).
- All collections exposed in public APIs are immutable (`Vector`, `Chunk`, `ListMap`).

### NB-2. Call — Plain Type Gate & State Modelling Gate (Parse, Don't Validate)
Every constrained or role-distinct domain value uses a Scala 3 `opaque type` or
private-constructor `final class` so invalid states cannot be constructed and distinct arguments
cannot be swapped:

| Type | Invariant / Role | Cannot be confused with |
| --- | --- | --- |
| `KernelName` | Non-blank, no leading `#`, no `\n`/`\r`, not a `#!meta*` header | `LanguageName`, `TreePath`, raw `String` |
| `AliasKernelName` | Non-canonical alias role in `DeclarationError.NonCanonicalKernel` | canonical `KernelName` |
| `LanguageName` | Distinct role type for `KernelInfo.language` (wire-compatible: allows any string) | `KernelName`, raw `String` |
| `CellIndex` | Zero-based non-negative `Int` (`>= 0`) | `LineNumber`, raw `Int` |
| `LineNumber` | One-based positive `Int` (`>= 1`) | `CellIndex`, raw `Int` |
| `CellId` | 1–64 ASCII `[A-Za-z0-9_-]` | `CellName`, `MimeType`, `AttachmentName` |
| `CellName` | Non-empty `metadata.name` value | `CellId`, `MimeType`, raw `String` |
| `ExecutionCount` | Non-negative exact integer `JsonNumber` (`>= 0`, integral, finite; `-0` normalized or rejected per finite non-negative integer check, preserving original JSON number token; equality compares exact `JsonNumber` token) | `NbMinorVersion`, `CellIndex`, raw `Int` |
| `NbMajorVersion` / `NbMinorVersion` / `RawMinorVersion` | Distinct version roles (`NbMinorVersion >= 0`, default `5`) | `CellIndex`, `LineNumber`, each other |
| `StreamName` | Distinct role type for `OutputContent.Stream` (`Stdout`, `Stderr`, `StreamName.of`) | stream `text: String` |
| `ErrorName` / `ErrorValue` | Distinct role types for `OutputContent.Error` | each other, `traceback` |
| `UnknownCellType` | Rejects `"markdown"`, `"raw"`, `"code"` | `UnknownOutputType`, raw `String` |
| `UnknownOutputType` | Rejects `"stream"`, `"display_data"`, `"execute_result"`, `"error"` | `UnknownCellType`, raw `String` |
| `OutputType` | Wire discriminator (`stream`, `display_data`, `execute_result`, `error`, or `UnknownOutputType`) | `AttachmentName`, `DirectiveName` |
| `MimeType` | Exact case-sensitive MIME key (wire-compatible: allows any string) | `AttachmentName`, `CellId` |
| `AttachmentName` | Attachment filename key (wire-compatible: allows any string) | `MimeType`, `CellId` |
| `DirectiveName` | Command token after `#!` up to first space/tab | `KernelName`, raw `String` |
| `TreePath` | Relative `/`-separated path checked against all 6 `PathRule`s | `KernelName`, raw `String` |
| `JsonPath` | Logical JSON path (`$`, `$.cells[0].id`, etc.) | diagnostic `expected: String` |

State modelling guarantees:
- Zero mutable state and zero boolean flags across all domain types (passes `mise run lint:standards`).
- `dib.Cell.apply(source, kernel, sourceMode)` is total once given a validated `KernelName`;
  `dib.Notebook.create` is `private[dib]`-backed and validates metadata + resolves every cell's
  kernel against the effective `KernelRegistry` (returning `Result[dib.FormatError, Notebook]`).
- `dib.Directive` has a `private[dib]` constructor so directives only arise from `Cell.directives`.
- `nbformat.Cell` and `nbformat.Output` have `private[nbformat]` constructors; `Unknown` cells and
  outputs always hold `extensions = JsonObject.empty` and validate that `fields` exclude reserved
  keys (`cell_type`/`id`/`metadata` and `output_type`).
- `files.FileTree` has a `private[files]` constructor enforcing unique file paths and zero
  file/directory collisions.
- `conversion.Conversion[T]` has a `private[conversion]` constructor so `(notebook, text, losses)`
  are always consistent; `ConversionError.Lossy(losses: NonEmptyChunk[Loss])` makes an empty
  `Lossy` error unrepresentable.
- Dead `MetadataOutput.Ion` is omitted (only JSON metadata emission exists in J4.3); `MetadataFormat`
  (`Yaml`, `Toml`, `Ion`) is used strictly to report `FormatError.UnsupportedMetadataFormat`.
- `NodePath(indices: Vector[Int])` retains arbitrary indices so `Navigation.at` can reject negative
  and out-of-range indices cleanly; `Notebook.cell(index: CellIndex)` and `Notebook.cellAt(index: Int)`
  both return `Option[Cell]`.

### NB-3. Call — DIB `SourceMode`, BOM, metadata protection, and nested `kernelInfo` namespaces
- Always split lines with `split("\n", -1)` (never Scala's default `split("\n")`, which drops
  trailing empty segments).
- `SourceMode`:
  - `Normalized`: CRLF/CR→LF, trim empty leading/trailing lines (retaining whitespace-only and
    internal blank lines), omit empty sections, emit one empty default-kernel cell for an empty
    document, write `#!<kernel>\n\n<source>\n` joined by `\n`.
  - `Lossless`: CRLF/CR→LF only, strip at most one trailing `""` framing sentinel on parse (`""` and
    `"\uFEFF"` → 0 cells; `"\n"` → 1 empty default cell; `"#!md\n"` and `"#!md\n\n"` → `Cell("", md)`;
    `"#!md\n\n\n"` → `Cell("\n", md)`), retain empty and consecutive empty cells, write
    `#!<kernel>\n<source>\n` concatenated with `""` (zero cells → `""`).
- Leading UTF-8 BOM (`\uFEFF`) is stripped before parsing.
- Only the **first** column-zero metadata header (`#!meta`, `#!meta json`, `#!meta yaml`,
  `#!meta toml`, `#!meta ion`) is consumed as document metadata, stopping at the next column-zero
  `#!` line. Invalid JSON reports 1-based `LineNumber(start + 1)`; unsupported header formats
  (`yaml`/`toml`/`ion`) fail with `FormatError.UnsupportedMetadataFormat(format, LineNumber)`.
  The active kernel updates to the new registry's default only if `cells.isEmpty && pending.forall(_.isEmpty)`.
- On write, emit `#!meta\n\n<json>\n` first whenever `!metadata.isEmpty` OR any cell source contains
  a column-zero recognized metadata header line (`#!meta`, `#!meta json`, `#!meta yaml`,
  `#!meta toml`, `#!meta ion`) so subsequent reads preserve the in-cell directive as source.
- Kernel metadata merge order:
  1. Look up `kernelInfo`; if absent, look up `polyglot_notebook`; if absent, look up
     `dotnet_interactive`. For the two namespace objects, unwrap nested `kernelInfo` if present.
  2. Parse `items` (taking precedence over environment kernels by canonical name while retaining
     environment-only kernels) and optional `defaultKernelName`.
  3. Construct `KernelRegistry(kernels, defaultKernel)` first, then apply `withMarkdown` (no-op if
     `"markdown"` is already resolved).
- Writing checks every cell line and fails with `FormatError.UnrepresentableSource(CellIndex, LineNumber)`
  if any column-zero `#!<rest>` resolves in the notebook's effective registry.

### NB-4. Call — Configured DIB `Codec` and open `KernelDescriptor`
- Open trait `KernelDescriptor` defines `def kernelInfo: KernelInfo`; `KernelInfo` extends
  `KernelDescriptor`.
- Immutable `Codec` exposes:
  - `Codec.standard(sourceMode = SourceMode.Normalized)`
  - `Codec.withDefault(default: KernelDescriptor, sourceMode = SourceMode.Normalized)`
  - `Codec.lossless` and `Codec.lossless(default: KernelDescriptor)`
  - `withKernel(descriptor: KernelDescriptor): Result[FormatError, Codec]`
  - `cell`, `notebook`, `parse`, `write` — all applying the codec's single `SourceMode` and
    `KernelRegistry`.

### NB-5. Call — Jupyter `nbformat` v4, Virtual `FileTree`, and Closed Tree Error ADTs
- `nbformat` v4 validation rules (matching upstream `validation.mbt`):
  - Major version must be `4`, minor `>= 0`; v4.5+ requires `CellId` on every cell; v4.0–4.4 makes
    `id` optional but validates format and uniqueness when present.
  - Root metadata: `kernelspec` (`name`, `display_name`), `language_info` (`name`, optional strings
    `file_extension`/`mimetype`/`pygments_lexer`/`version`, `codemirror_mode: string|object`),
    `kernel_info` (`name`), `title` (string), `orig_nbformat` (`1..Int.MaxValue`), `authors` (array
    of objects with `name`).
  - Cell metadata: `deletable`/`editable` (bool), `name` (non-empty `CellName`, unique across
    notebook → `DuplicateCellName`), `tags` (unique non-empty comma-free strings),
    `jupyter.{source_hidden, outputs_hidden}` (bool), raw `format` (string), code `collapsed`
    (bool), code `scrolled` (bool or `"auto"`), code `execution` (object of string values).
  - Output metadata (`DisplayData`/`ExecuteResult`): optional boolean `isolated`.
  - Code cells and `ExecuteResult` require `"execution_count"` (value or `null`).
  - Multiline `source` string arrays join with `""` without rewriting `\r\n` (LF normalization happens
    at `dib.Cell`, `files.TextFile`, `files.ipynb.Format.fromNotebook`, and `Converter.toDib`).
- `TreePath.parse` enforces rules in exact order: `Empty`, `Absolute`, `Backslash`,
  `ControlCharacter`, `EmptySegment`, `DotSegment`.
- `TreeFormat[+E]` defines `read(text: String): Result[E, FileTree]` and
  `write(tree: FileTree): Result[E, String]`.
- `FileTrees.convertTree[E1, E2](text, source, target)` returns
  `Result[TreeConversionError[E1, E2], String]` (`ReadFailed(E1)` / `WriteFailed(E2)`).
- `files.dib.Format extends TreeFormat[DibTreeError]`:
  - `DibTreeError`: `Dib(dib.FormatError) | Declaration(DeclarationError) | Tree(TreeError)`.
  - Uses `Codec.lossless`, registers `tree` and adds `text` only if `registry.resolve("text") != Some("text")`.
  - `fromNotebook`: `#!tree` cells skip only `""` (not whitespace-only lines) and parse
    `#!directory <raw-or-json>`; other cells with line 0 matching `"#!file"` or starting with
    `"#!file "` / `"#!file\t"` parse `#!file <raw-or-json>` (bare `"#!file"` → `InvalidDeclaration`,
    `"#!file   "` → `TreeError.InvalidPath("", Empty)`) and join `lines.drop(1)` with `"\n"` using
    `split("\n", -1)`.
  - `toNotebook`: emits `#!tree` manifest cell with JSON-quoted `#!directory "..."` when
    `explicitDirectories` is non-empty, then `#!file "..."\n<source>` cells; refuses `tree` kernel
    (`ReservedKernel`), non-canonical aliases (`NonCanonicalKernel`), unregistered kernels
    (`UnknownKernel`), and embedded registered selectors (`UnrepresentableSource`).
- `files.ipynb.Format extends TreeFormat[IpynbTreeError]`:
  - `IpynbTreeError`: `Nbformat(nbformat.FormatError) | Mapping(MappingError) | Tree(TreeError) | InvalidKernelName(String)`.
  - `fromNotebook`: validates optional root `metadata.vfs` (`version == 1`, optional string array
    `directories`) and per-cell `metadata.vfs` (`path`, `kernel`), rejecting marked source-less
    cells (`MappingError.UnsupportedCell`).
  - `toNotebook`: emits v4.5 notebook with `metadata.vfs = {version: 1, directories: [...]}` and
    stable cell IDs `file-0`, `file-1`, ... (`markdown` → `Markdown`, `text` → `Raw`, other → `Code`).

### NB-6. Call — Source Notebook `Converter` with exact upstream fallback & error precedence
- `Converter` holds a lossless `dib.Codec` (adding `text` only if `registry.resolve("text") != Some("text")`)
  and `LossPolicy` (`Reject` default, or `SourceOnly`).
- Unified error ADT `ConversionError`:
  `Lossy(NonEmptyChunk[Loss]) | UnsupportedCell(CellIndex, UnknownCellType) | InvalidKernelMetadata(JsonPath) | Dib(dib.FormatError) | Nbformat(nbformat.FormatError)`.
- `toJupyter`: copies document metadata, writes effective `polyglot_notebook.kernelInfo` (recording
  `Loss.NotebookKernelMetadata` only when a different `kernelInfo` existed), creates v4.5 cells
  (`cell-0`, ...) with `metadata.polyglot_notebook.kernelName`, serializes JSON, then checks
  `LossPolicy`.
- `toDib`:
  - Resolves `notebookDefault` **only** when at least one `code` cell has no `polyglot_notebook`
    metadata. Fallback order matches upstream exactly:
    1. If `kernelInfo` or `polyglot_notebook.kernelInfo` is present → `registry.defaultKernel`.
    2. Else if `kernelspec.name` is present → resolve `kernelspec.name`; if unresolved, try
       `language_info.name`; if still unresolved, fail with `UnknownKernel(kernelspecName)`.
    3. Else → `registry.defaultKernel`.
  - `hasExtraCellMetadata`: `{"polyglot_notebook": {"kernelName": "markdown"}}` on `markdown` and
    `{"polyglot_notebook": {"kernelName": "text"}}` on `raw` are **not** losses; any other
    `kernelName` or extra key is `Loss.CellMetadata`.
  - Lossless DIB serialization runs **before** `LossPolicy.Reject`, so `UnrepresentableSource`
    fails before `Lossy(losses)`.

### NB-7. Call — Build wiring, Black-box TCK, Property Laws, and BDD
- In `build.sbt`:
  - Keep both `lazy val notebooks = crossProject(JVMPlatform, JSPlatform, NativePlatform)` and
    `lazy val notebooksTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)` single-line so
    `WorkflowTest` discovers them.
  - Declare `.settings(libraryDependencies += kyo("kyo-schema-json"))` on `notebooks` and
    `.settings(libraryDependencies += kyo("kyo-test-api"))` on `notebooksTck` **before**
    `.jsSettings(kyoTestJsSettings)` so JS Kyo database exclusions apply cleanly.
  - Wire both into `root.aggregate`, `checkTestCounts`, `.config/mise/config.toml` (`test:jvm`,
    `test:js`, and `test:native:protocols` only), and `acceptance.dependsOn(notebooks.jvm)`.
- `moon-lander-notebooks-tck` ships four reusable `Test[Any]` contracts (`DibCodecContract`,
  `TreeFormatContract`, `ConversionContract`, `NavigationContract`), verified on JVM, Scala.js,
  and Scala Native.
- `modules/notebooks` adds unit tests and `kyo-test-prop` law suites (`NotebookLaws`).
- `modules/acceptance` adds `notebooks.feature` and `NotebooksSteps.scala` tagged `@J4.3.*` /
  `@R170`–`@R183`.

## Risks / Trade-offs

- **Parity status (`partial`):** All four capabilities (`dib-source-roundtrip`,
  `configured-dib-codec`, `notebook-file-trees`, `notebook-source-conversion`) are marked `partial`
  in `openspec/port.yaml` (with `modules: [moon-lander-notebooks, moon-lander-notebooks-tck]`)
  because non-JSON DIB metadata codecs (`#!meta ion|yaml|toml`) remain outside J4.3 and local specs
  use J4.3 scenario names rather than duplicating every upstream MoonBit scenario verbatim
  (matching `authorization` and `openrpc-documents` per `PORTING.md` Rules 1–3).
- **Scala Native build balance:** Placing `notebooksNative` and `notebooksTckNative` in
  `test:native:protocols` keeps CI halves balanced and satisfies `WorkflowTest`.
