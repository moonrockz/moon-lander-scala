package moonrockz.lander.notebooks.files.dib

import kyo.{<, Abort, Result}
import moonrockz.lander.notebooks.*
import moonrockz.lander.notebooks.dib as sourceDib
import moonrockz.lander.notebooks.files.*
import scala.collection.mutable

/** A malformed DIB tree declaration or unsupported export kernel. */
enum DeclarationError derives CanEqual:
  case InvalidDeclaration(cell: CellIndex, line: LineNumber, text: String)
  case ReservedKernel(kernel: sourceDib.KernelName)
  case NonCanonicalKernel(name: sourceDib.AliasKernelName, canonical: sourceDib.KernelName)

  def message: String = this match
    case InvalidDeclaration(cell, line, text) =>
      s"invalid declaration in cell ${cell.value} line ${line.value}: $text"
    case ReservedKernel(kernel) =>
      s"reserved tree kernel cannot be exported as a file: ${kernel.value}"
    case NonCanonicalKernel(name, canonical) =>
      s"non-canonical kernel '${name.value}'; expected canonical '${canonical.value}'"

/** Closed error ADT for DIB virtual-tree operations. */
enum DibTreeError derives CanEqual:
  case Dib(error: sourceDib.FormatError)
  case Declaration(error: DeclarationError)
  case Tree(error: TreeError)

  def message: String = this match
    case Dib(err) => err.message
    case Declaration(err) => err.message
    case Tree(err) => err.message

/** Lossless DIB virtual-tree format reserving `tree` for manifests and `text` for plain text. */
final class Format private[dib] (private val codec: sourceDib.Codec)
    extends TreeFormat[DibTreeError]:
  def withKernel(descriptor: sourceDib.KernelDescriptor): Result[sourceDib.FormatError, Format] =
    codec.withKernel(descriptor).map(new Format(_))

  def withKernelKyo(
      descriptor: sourceDib.KernelDescriptor
  ): Format < Abort[sourceDib.FormatError] =
    Abort.get(withKernel(descriptor))

  def registry: sourceDib.KernelRegistry = codec.registry

  /** Construct a file with the configured default or resolved canonical kernel name. */
  def file(
      path: TreePath,
      source: String,
      kernel: Option[sourceDib.KernelName] = None
  ): Result[sourceDib.FormatError, TextFile] =
    codec.cell(source, kernel).map(c => TextFile(path, c.source, c.kernel))

  def fileKyo(
      path: TreePath,
      source: String,
      kernel: Option[sourceDib.KernelName] = None
  ): TextFile < Abort[sourceDib.FormatError] =
    Abort.get(file(path, source, kernel))

  /** Project marked `#!file` cells and `#!tree` manifests from an immutable DIB notebook. */
  def fromNotebook(notebook: sourceDib.Notebook): Result[DibTreeError, FileTree] =
    val files = mutable.ArrayBuffer.empty[TextFile]
    val directories = mutable.ArrayBuffer.empty[TreePath]
    var cellIndex = 0
    while cellIndex < notebook.cells.size do
      val cell = notebook.cells(cellIndex)
      val lines = cell.source.split("\n", -1)
      if cell.kernel == sourceDib.KernelName.Tree then
        var lineIndex = 0
        while lineIndex < lines.length do
          val line = lines(lineIndex)
          if line.nonEmpty then
            Format.declarationPath(
              line,
              Format.DeclarationCommand.Directory,
              CellIndex.unsafe(cellIndex),
              LineNumber.unsafe(lineIndex + 1)
            ) match
              case Result.Success(dirPath) => directories += dirPath
              case Result.Failure(err) => return Result.fail(err)
              case Result.Panic(ex) => return Result.Panic(ex)
          lineIndex += 1
      else
        val first = lines(0)
        if first == "#!file" || first.startsWith("#!file ") || first.startsWith("#!file\t") then
          Format.declarationPath(
            first,
            Format.DeclarationCommand.File,
            CellIndex.unsafe(cellIndex),
            LineNumber.First
          ) match
            case Result.Success(filePath) =>
              val body = lines.drop(1).mkString("\n")
              files += TextFile(filePath, body, cell.kernel)
            case Result.Failure(err) => return Result.fail(err)
            case Result.Panic(ex) => return Result.Panic(ex)
      end if
      cellIndex += 1
    end while
    FileTree.create(files.toVector, directories.toVector).mapFailure(DibTreeError.Tree.apply)
  end fromNotebook

  def fromNotebookKyo(notebook: sourceDib.Notebook): FileTree < Abort[DibTreeError] =
    Abort.get(fromNotebook(notebook))

  /** Read lossless DIB text into the explicit virtual-tree projection. */
  def read(text: String): Result[DibTreeError, FileTree] =
    codec.parse(text).mapFailure(DibTreeError.Dib.apply).flatMap(fromNotebook)

  def readKyo(text: String): FileTree < Abort[DibTreeError] =
    Abort.get(read(text))

  /** Create a fresh lossless DIB notebook representing the supplied file tree. */
  def toNotebook(tree: FileTree): Result[DibTreeError, sourceDib.Notebook] =
    val cells = mutable.ArrayBuffer.empty[sourceDib.Cell]
    if tree.explicitDirectories.nonEmpty then
      val manifest = tree.explicitDirectories
        .map(path => "#!directory " + JsonCodec.quoteString(path.value))
        .mkString("\n")
      codec.cell(manifest, Some(sourceDib.KernelName.Tree)) match
        case Result.Success(c) => cells += c
        case Result.Failure(err) => return Result.fail(DibTreeError.Dib(err))
        case Result.Panic(ex) => return Result.Panic(ex)

    val fit = tree.files.iterator
    while fit.hasNext do
      val f = fit.next()
      if f.kernel == sourceDib.KernelName.Tree then
        return Result.fail(DibTreeError.Declaration(DeclarationError.ReservedKernel(f.kernel)))
      codec.registry.resolveKernel(f.kernel) match
        case Some(canonical) if canonical != f.kernel =>
          return Result.fail(
            DibTreeError.Declaration(
              DeclarationError.NonCanonicalKernel(
                sourceDib.AliasKernelName.fromKernelName(f.kernel),
                canonical
              )
            )
          )
        case _ => ()
      val cellSource = "#!file " + JsonCodec.quoteString(f.path.value) + "\n" + f.source
      codec.cell(cellSource, Some(f.kernel)) match
        case Result.Success(c) => cells += c
        case Result.Failure(err) => return Result.fail(DibTreeError.Dib(err))
        case Result.Panic(ex) => return Result.Panic(ex)
    end while

    codec.notebook(cells.toVector).mapFailure(DibTreeError.Dib.apply)
  end toNotebook

  def toNotebookKyo(tree: FileTree): sourceDib.Notebook < Abort[DibTreeError] =
    Abort.get(toNotebook(tree))

  /** Write a fresh lossless DIB tree document. */
  def write(tree: FileTree): Result[DibTreeError, String] =
    toNotebook(tree).flatMap(nb => codec.write(nb).mapFailure(DibTreeError.Dib.apply))

  def writeKyo(tree: FileTree): String < Abort[DibTreeError] =
    Abort.get(write(tree))

  override def equals(that: Any): Boolean =
    that match
      case other: Format => this.codec == other.codec
      case _ => false

  override def hashCode: Int = codec.hashCode

  override def toString: String = s"DibTreeFormat(default=${codec.registry.defaultKernel.value})"
end Format

object Format:
  given CanEqual[Format, Format] = CanEqual.derived

  private def addReservedKernels(
      base: sourceDib.Codec
  ): Result[sourceDib.FormatError, Format] =
    base.withKernel(sourceDib.KernelInfo(sourceDib.KernelName.Tree)).flatMap { withTree =>
      if withTree.registry.resolve("text").contains(sourceDib.KernelName.Text) then
        Result.succeed(new Format(withTree))
      else
        withTree
          .withKernel(sourceDib.KernelInfo(sourceDib.KernelName.Text))
          .map(new Format(_))
    }

  /** Standard DIB tree format (C# default + standard kernels + markdown + tree + text). */
  val standard: Format =
    addReservedKernels(sourceDib.Codec.lossless) match
      case Result.Success(fmt) => fmt
      case other => throw new AssertionError(s"Invalid standard DIB tree format: $other")

  /** Configure a DIB tree format with a custom default kernel descriptor. */
  def withDefault(
      default: sourceDib.KernelDescriptor
  ): Result[sourceDib.FormatError, Format] =
    sourceDib.Codec.lossless(default).flatMap(addReservedKernels)

  def withDefaultKyo(
      default: sourceDib.KernelDescriptor
  ): Format < Abort[sourceDib.FormatError] =
    Abort.get(withDefault(default))

  private[dib] enum DeclarationCommand(val prefix: String):
    case File extends DeclarationCommand("#!file")
    case Directory extends DeclarationCommand("#!directory")

  private[dib] def declarationPath(
      text: String,
      command: DeclarationCommand,
      cell: CellIndex,
      line: LineNumber
  ): Result[DibTreeError, TreePath] =
    val prefix = command.prefix
    if !text.startsWith(prefix + " ") && !text.startsWith(prefix + "\t") then
      Result.fail(DibTreeError.Declaration(DeclarationError.InvalidDeclaration(cell, line, text)))
    else
      val argument = text.substring(prefix.length).dropWhile(Navigation.isUnicodeWhitespace)
      val rawResult: Result[DibTreeError, String] =
        if argument.startsWith("\"") then
          JsonValue.parse(argument) match
            case Result.Success(JsonValue.Str(value)) => Result.succeed(value.value)
            case _ =>
              Result.fail(
                DibTreeError.Declaration(DeclarationError.InvalidDeclaration(cell, line, text))
              )
        else Result.succeed(argument)
      rawResult.flatMap(raw => TreePath.parse(raw).mapFailure(DibTreeError.Tree.apply))
  end declarationPath
end Format
