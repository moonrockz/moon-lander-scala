# Tasks

## 1. OpenSpec Design & Review
- [x] Validate `add-notebooks` under `moonrockz-design` with `openspec validate add-notebooks --strict --no-interactive`.
- [x] Run fresh-context adversarial design review against `.agents/factory/local.md` (State Modelling Gate + Plain Type Gate) and fold all valid findings before coding.

## 2. Build Wiring & Module Skeleton
- [x] Add `notebooks` (`moon-lander-notebooks`) and `notebooksTck` (`moon-lander-notebooks-tck`) cross-projects (`JVMPlatform, JSPlatform, NativePlatform`, `CrossType.Pure`, `TestCountPlugin`) to `build.sbt`, `root.aggregate`, `checkTestCounts`, and `acceptance.dependsOn(notebooks.jvm)`.
- [x] Wire `notebooks*` and `notebooksTck*` into `.config/mise/config.toml` (`test:jvm`, `test:js`, `test:native:protocols`) and verify `mise run lint:ci`.

## 3. Core Navigation, Exact JSON, and Metadata (`moonrockz.lander.notebooks`)
- [x] Implement exact RFC 8259 `JsonValue` (immutable `ListMap`, exact numeric tokens, bounded iterative parser/writer, bounded fallible Kyo `Structure.Value` interop).
- [x] Implement `Metadata`, `MetadataError`, `CellKind`, `NodeKind`, `Node`, `NodePath`, `Cursor[N]`, `Control`, iterative `walk`/`walkCursor`/`fold`/`at`, `CellView`, `MimeTyped`, `MimeType`, and `cellsByMimeType`.

## 4. DIB Model, Codecs, and Configured Codec (`moonrockz.lander.notebooks.dib`)
- [x] Implement `KernelName`, `LanguageName`, `CellIndex`, `LineNumber`, `DirectiveName`, `KernelInfo`, `KernelDescriptor`, `KernelRegistry` (standard + custom + Markdown), `SourceMode`, `MetadataOutput`, `MetadataFormat`, `Directive`, `Cell`, `Notebook`, `DibNode`, and `FormatError`.
- [x] Implement `Dib.parse` and `Notebook.render` for `Normalized` and `Lossless` modes, BOM handling, first-metadata-header protection, nested `polyglot_notebook.kernelInfo` / `dotnet_interactive.kernelInfo` / top-level / flat namespaces, and column-zero registered selector collision refusal.
- [x] Implement immutable configured `Codec` (`standard`, `lossless`, `withDefault`, `withKernel`, `cell`, `notebook`, `parse`, `write`).

## 5. Jupyter `nbformat` v4 (`moonrockz.lander.notebooks.nbformat`)
- [x] Implement `CellId`, `ExecutionCount`, `NbMinorVersion`, `AttachmentName`, `JsonPath`, `JsonObject`, `MimeBundle`, `Attachments`, `OutputContent`, `Output`, `CellContent`, `Cell`, `Notebook`, `NbNode`, and `nbformat.FormatError`.
- [x] Implement strict v4 (`4.0`–`4.5+`) parsing, notebook/cell metadata validation, duplicate ID/name checks, extension preservation, and JSON serialization.

## 6. Virtual File Trees & Conversion (`moonrockz.lander.notebooks.files` & `.conversion`)
- [x] Implement `PathRule`, `TreeError`, `TreePath`, `TextFile`, `FileTree`, `TreeFormat`, and `FileTrees.convertTree`.
- [x] Implement `files.dib.Format` (`#!file`, `#!directory`, `tree`/`text` kernels, JSON-quoted paths, alias canonicalization, `DeclarationError`) and `files.ipynb.Format` (`metadata.vfs` v1, fresh v4.5 export, `MappingError`).
- [x] Implement `conversion.Converter`, `LossPolicy`, `Loss`, `Conversion[T]`, `ConversionError`, lazy unused-default resolution, and `toJupyter`/`toDib`.

## 7. Unit Tests, Property Laws, Black-Box TCK, BDD, and Docs
- [x] Add comprehensive unit tests and `kyo-test-prop` law suites (`NotebookLaws`) in `modules/notebooks`.
- [x] Implement `DibCodecContract`, `TreeFormatContract`, `ConversionContract`, `NavigationContract`, and `NotebooksTckTest` in `modules/notebooks-tck`.
- [x] Add `notebooks.feature` and `NotebooksSteps.scala` in `modules/acceptance` and wire into `CucumberAcceptanceTest.scala`.
- [x] Add `website/docs/journeys/notebooks.md`, update `website/sidebars.ts`, `website/docs/journeys/roadmap.md`, `PORTING.md`, and `openspec/port.yaml`.

## 8. Review, Convergence, Strict Gate & PR
- [x] Run fresh-context independent code review (explicitly checking State Modelling Gate & Plain Type Gate) and fix every valid finding.
- [x] Run `mise run format`, `mise run check` (Strict gate across JVM, JS, Native, browser, docs, OpenSpec, factory, standards), and `mission-control-tools port check --source ../moon-lander`.
- [x] Archive `add-notebooks`, push through normal `lefthook` hooks, open PR linking `#40`, and monitor CI/Codex review.
