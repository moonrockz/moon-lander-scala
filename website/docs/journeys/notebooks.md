---
sidebar_position: 16
---

# Author, project, and convert notebooks (J4.3)

Tooling that works with Polyglot `.dib` source notebooks, Jupyter `nbformat` v4 documents, and
virtual source trees needs one portable, zero-I/O model across JVM, Scala.js, and Scala Native
without executing code, touching host filesystems, or pulling in `ujson` or `kyo-core`.

Run `mise run test:acceptance` to execute the end-to-end journey in `notebooks.feature` (wired in
`NotebooksSteps.scala`).

## Configure immutable DIB codecs with lossless or normalized source modes

`moonrockz.lander.notebooks.dib.Codec` pairs an immutable `KernelRegistry` with a `SourceMode`
(`SourceMode.Normalized` for compatible trimming or `SourceMode.Lossless` for exact preservation of
empty cells and leading/trailing blank lines). Custom kernel types implement the open
`KernelDescriptor` trait:

```scala
import moonrockz.lander.notebooks.dib.*

final case class ScalaKernel(name: KernelName) extends KernelDescriptor:
  def kernelInfo: KernelInfo =
    KernelInfo(name, Vector(KernelName.parse("sc").getOrThrow), Some(LanguageName.of("Scala")))

val base = Codec.lossless(ScalaKernel(KernelName.parse("scala").getOrThrow)).getOrThrow
val codec = base.withKernel(KernelInfo(KernelName.parse("rego").getOrThrow)).getOrThrow

val nb = codec.parse("#!sc\n\nval x = 1\n\n#!md\n\n").getOrThrow
val text = codec.write(nb).getOrThrow
```

When any cell contains a column-zero metadata header (`#!meta`, `#!meta json`, `#!meta yaml`,
`#!meta toml`, `#!meta ion`), the writer automatically emits a protective `#!meta\n\n{}\n` header so
subsequent reads keep the in-cell directive as literal source. Column-zero lines that resolve in the
effective `KernelRegistry` are rejected with `FormatError.UnrepresentableSource(CellIndex, LineNumber)`.

## Project and convert virtual file trees between DIB and Jupyter VFS v1

`moonrockz.lander.notebooks.files` models virtual source trees purely in memory using validated
`TreePath` values (rejecting empty, absolute, backslash, control-character, empty-segment, and dot
segments), `TextFile`, and `FileTree` (inferring parent directories while rejecting duplicate files
and file/directory collisions):

```scala
import moonrockz.lander.notebooks.dib.KernelName
import moonrockz.lander.notebooks.files.*
import moonrockz.lander.notebooks.files.dib as dibTree
import moonrockz.lander.notebooks.files.ipynb as ipynbTree

val dibFmt = dibTree.Format.standard
val ipynbFmt = ipynbTree.Format.default

val tree = FileTree.create(
  Vector(
    dibFmt.file(TreePath.parse("docs/guide.md").getOrThrow, "# Guide\n", Some(KernelName.Markdown)).getOrThrow,
    dibFmt.file(TreePath.parse("notes.txt").getOrThrow, "plain text", Some(KernelName.Text)).getOrThrow
  ),
  Vector(TreePath.parse("assets/empty dir").getOrThrow)
).getOrThrow

val dibDoc = dibFmt.write(tree).getOrThrow
val ipynbDoc = FileTrees.convertTree(dibDoc, dibFmt, ipynbFmt).getOrThrow
```

## Convert source notebooks with explicit loss policies and shared navigation

`moonrockz.lander.notebooks.conversion.Converter` converts lossless DIB notebooks to Jupyter
`nbformat` v4.5 (`toJupyter`) and Jupyter `nbformat` v4 notebooks to lossless DIB (`toDib`).

- **`LossPolicy.Reject`** (default): fails with `ConversionError.Lossy(NonEmptyChunk[Loss])` when
  source state such as cell IDs, outputs, execution counts, attachments, extensions, or extra
  metadata cannot be represented in the target format.
- **`LossPolicy.SourceOnly`**: returns `Conversion(notebook, text, losses)` containing the
  already-serialized target text and exact loss report.
- Unknown Jupyter cells always fail with `ConversionError.UnsupportedCell`, and embedded registered
  DIB selectors fail with `FormatError.UnrepresentableSource` before `LossPolicy.Reject`.

Both `dib.Notebook` and `nbformat.Notebook` implement the shared iterative `Node` / `Cursor` /
`NodePath` / `Control` navigation engine, object-safe `CellView`, and opt-in case-sensitive
`MimeTyped` lookup.

## Verify an implementation with the TCK

Extend the cross-platform `Test[Any]` contracts in `moon-lander-notebooks-tck`:

- `moonrockz.lander.notebooks.tck.DibCodecContract` for `Normalized` and `Lossless` round-trips,
  nested `kernelInfo` namespaces, metadata header protection, `UnrepresentableSource`, and open
  `KernelDescriptor` configuration.
- `moonrockz.lander.notebooks.tck.TreeFormatContract` for all six `TreePath` rules, `FileTree`
  parent inference and collision checks, DIB `#!file`/`#!tree` projection, Jupyter VFS v1, and
  `FileTrees.convertTree`.
- `moonrockz.lander.notebooks.tck.ConversionContract` for `Converter.toJupyter`, `Converter.toDib`,
  `LossPolicy.Reject` vs `LossPolicy.SourceOnly`, `UnsupportedCell`, and error precedence.
- `moonrockz.lander.notebooks.tck.NavigationContract` for shared `Cursor`, `NodePath`, `Control`,
  `CellView`, lexical `Attachments`, and case-sensitive `MimeTyped` queries.
