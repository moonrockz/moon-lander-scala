# Proposal

## Why

Teams authoring Polyglot `.dib` notebooks, Jupyter `.ipynb` (`nbformat` v4) notebooks, and virtual
text file trees need one pure, immutable, cross-platform Scala 3 library that preserves cell
boundaries, boundary lines, kernel registrations, metadata, and tree projections without performing
host I/O, executing cell source, or silently discarding execution state during format conversion.

For example, a tool should be able to register custom Scala/MoonBit/Python kernel descriptors on a
lossless DIB codec, round-trip empty Markdown cells and leading/trailing blank lines without
corruption, project a virtual source tree through either DIB (`#!file` / `#!directory`) or Jupyter
VFS (`metadata.vfs` v1) adapters, and convert notebooks between DIB and Jupyter with explicit typed
loss reporting under `Reject` or `SourceOnly` policies across JVM, Scala.js, and Scala Native.

## What Changes

```mermaid
journey
    title J4.3 Author, project, convert, and traverse DIB and Jupyter notebooks
    section Author
      J4.3.dib Construct, parse, and write Normalized and Lossless DIB notebooks: 5: Developer
      J4.3.codec Configure reusable KernelDescriptor registries on immutable DIB codecs: 5: Developer
    section Project
      J4.3.tree Project immutable FileTree values through DIB and Jupyter VFS formats: 5: Developer
    section Convert
      J4.3.convert Convert notebooks and trees between DIB and Jupyter with explicit loss policy: 5: Developer
    section Inspect
      J4.3.navigate Traverse notebooks via shared Node, Cursor, CellView, and MimeTyped contracts: 5: Developer
```

## Capabilities

### New Capabilities

The four pinned upstream notebook capabilities from `moonrockz/moon-lander` at commit
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` (recorded in `PORTING.md` and `openspec/port.yaml`):

- `dib-source-roundtrip` (`R170`–`R173`): immutable DIB source model, shared `Node`/`Cursor`/`CellView`/`MimeTyped` navigation, `Normalized` and `Lossless` source modes, exact boundary-line preservation, zero-cell and consecutive-empty-cell round-trips, nested `polyglot_notebook.kernelInfo` / `dotnet_interactive.kernelInfo` and top-level/flat kernel metadata namespaces, first-metadata-header source protection, and column-zero registered selector collision refusal.
- `configured-dib-codec` (`R174`–`R175`): open `KernelDescriptor` trait (implemented by `KernelInfo`), immutable configured `Codec` sharing one `SourceMode` and `KernelRegistry` across construction, parsing, and writing, standard vs. custom-default registry semantics with Markdown always available, and typed `DuplicateKernelName` collision refusal.
- `notebook-file-trees` (`R176`–`R179`): checked relative `TreePath` (`PathRule`), immutable `TextFile` and `FileTree` with inferred parents and explicit empty directories, lossless DIB tree adapter (`#!file`, `#!directory`, reserved `tree`/`text` kernels, JSON-quoted path arguments, alias canonicalization, export refusals), and Jupyter VFS v1 adapter (`nbformat` v4.5 fresh export, `metadata.vfs`, typed `MappingError`).
- `notebook-source-conversion` (`R180`–`R183`): open `TreeFormat` trait and pure `convertTree`, `Converter` with `LossPolicy` (`Reject` / `SourceOnly`), typed 8-case `Loss` reporting, per-cell `polyglot_notebook.kernelName` preservation, unused-default kernel resolution rule, unknown-cell refusal, and reusable cross-platform black-box TCK (`moon-lander-notebooks-tck`).

### Modified Capabilities

None. Existing modules (`core`, `config`, `diagnostics`, `logging`, `hosting`, `mediator`,
`actors`, `eventing`, `signalr`, `hubs`, `auth`, `openrpc`) remain unchanged.

## Tracking

Wave `J4-notebooks` (Journey `J4.3`), GitHub issue [#40](https://github.com/moonrockz/moon-lander-scala/issues/40),
factory change `add-notebooks`, requirements `R170`–`R183`.

## Impact

- **New sbt cross-projects (`JVM`, `Scala.js`, `Scala Native`, `CrossType.Pure`):**
  - `notebooks` (`modules/notebooks`, artifact `moon-lander-notebooks`): depends ONLY on `core` and
    `kyo("kyo-schema-json")` (zero `ujson`, zero `kyo-core`, zero host I/O, zero execution).
  - `notebooksTck` (`modules/notebooks-tck`, artifact `moon-lander-notebooks-tck`): depends on
    `notebooks` and `kyo("kyo-test-api")`, providing reusable `Test[Any]` black-box contracts
    (`DibCodecContract`, `TreeFormatContract`, `ConversionContract`, `NavigationContract`).
- **Updated JVM-only acceptance module (`modules/acceptance`):** depends on `notebooks.jvm` and
  adds `notebooks.feature` (`cucumber-scala`) plus `NotebooksSteps.scala` registered in
  `CucumberAcceptanceTest.scala`.
- **Build, parity, and docs:** wire `notebooks` and `notebooksTck` into `build.sbt`
  (`root.aggregate`, `TestCountPlugin`, `checkTestCounts`), `.config/mise/config.toml`
  (`test:jvm`, `test:js`, `test:native:protocols`), `openspec/port.yaml`, `PORTING.md`,
  `website/docs/journeys/notebooks.md`, `website/docs/journeys/roadmap.md`, and
  `website/sidebars.ts`.
- **Explicit non-goals / boundaries:** non-JSON DIB metadata header codecs (`#!meta ion`,
  `#!meta yaml`, `#!meta toml`) are recognized as reserved metadata directives (preventing kernel
  collisions and preserving them inside cell source via the first-metadata-header rule) and fail
  with a typed `UnsupportedMetadataFormat` error if used as a document header; full Amazon Ion,
  YAML, and TOML DIB metadata extensions remain outside J4.3.
