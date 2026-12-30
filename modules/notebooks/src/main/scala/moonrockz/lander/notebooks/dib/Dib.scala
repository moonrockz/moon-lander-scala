package moonrockz.lander.notebooks.dib

import kyo.{<, Abort, Result}
import moonrockz.lander.notebooks.*
import scala.collection.mutable

/** Non-JSON DIB metadata header formats reserved by syntax but unsupported in J4.3. */
enum MetadataFormat derives CanEqual:
  case Yaml
  case Toml
  case Ion

  def headerName: String = this match
    case Yaml => "yaml"
    case Toml => "toml"
    case Ion => "ion"

/** A DIB metadata, kernel registration, or serialization failure. */
enum FormatError derives CanEqual:
  /** Invalid metadata syntax, representation, or structure. Line numbers are one-based. */
  case InvalidMetadata(line: LineNumber, detail: String)

  /** A non-JSON metadata header (`#!meta yaml|toml|ion`) not supported by this codec. */
  case UnsupportedMetadataFormat(format: MetadataFormat, line: LineNumber)

  /** A blank, reserved, multiline, or otherwise invalid kernel name. */
  case InvalidKernelName(raw: String)

  /** A canonical name or alias occurs more than once in a registry. */
  case DuplicateKernelName(name: KernelName)

  /** A default or cell kernel name cannot be resolved by the registry. */
  case UnknownKernel(name: String)

  /** A zero-based cell and one-based source line contain a selector that would split the cell. */
  case UnrepresentableSource(cell: CellIndex, line: LineNumber)

  def message: String = this match
    case InvalidMetadata(line, detail) => s"invalid metadata at line ${line.value}: $detail"
    case UnsupportedMetadataFormat(format, line) =>
      s"unsupported metadata format '${format.headerName}' at line ${line.value}"
    case InvalidKernelName(raw) => s"invalid kernel name: '$raw'"
    case DuplicateKernelName(name) => s"duplicate kernel name: '${name.value}'"
    case UnknownKernel(name) => s"unknown kernel: '$name'"
    case UnrepresentableSource(cell, line) =>
      s"unrepresentable selector in cell ${cell.value} at line ${line.value}"
end FormatError

/** A validated case-sensitive kernel name or alias. */
opaque type KernelName = String
object KernelName:
  val CSharp: KernelName = "csharp"
  val FSharp: KernelName = "fsharp"
  val Pwsh: KernelName = "pwsh"
  val JavaScript: KernelName = "javascript"
  val Html: KernelName = "html"
  val Sql: KernelName = "sql"
  val Kql: KernelName = "kql"
  val Http: KernelName = "http"
  val Value: KernelName = "value"
  val Mermaid: KernelName = "mermaid"
  val Markdown: KernelName = "markdown"
  val Md: KernelName = "md"
  val Text: KernelName = "text"
  val Tree: KernelName = "tree"

  def parse(value: String): Result[FormatError, KernelName] =
    if value.forall(Navigation.isUnicodeWhitespace) ||
      value.startsWith("#") ||
      DibInternals.headerFormat("#!" + value).isDefined ||
      value.indexOf('\n') >= 0 ||
      value.indexOf('\r') >= 0 ||
      JsonCodec.hasUnpairedSurrogate(value)
    then Result.fail(FormatError.InvalidKernelName(value))
    else Result.succeed(value)

  def parseKyo(value: String): KernelName < Abort[FormatError] =
    Abort.get(parse(value))

  private[notebooks] def unsafe(value: String): KernelName = value

  given CanEqual[KernelName, KernelName] = CanEqual.derived

  extension (self: KernelName) def value: String = self
end KernelName

/** Role-distinct non-canonical kernel alias reported in tree export diagnostics. */
opaque type AliasKernelName = String
object AliasKernelName:
  def fromKernelName(name: KernelName): AliasKernelName = name.value

  given CanEqual[AliasKernelName, AliasKernelName] = CanEqual.derived

  extension (self: AliasKernelName)
    def value: String = self
    def toKernelName: KernelName = KernelName.unsafe(self)

/** Role-distinct optional language label associated with a kernel registration. */
opaque type LanguageName = String
object LanguageName:
  def of(raw: String): LanguageName = raw

  given CanEqual[LanguageName, LanguageName] = CanEqual.derived

  extension (self: LanguageName) def value: String = self

/** Open descriptor contract for configuring DIB codecs without executing kernels. */
trait KernelDescriptor:
  def kernelInfo: KernelInfo

/** Immutable kernel registration describing a canonical name, aliases, and optional language. */
final case class KernelInfo(
    name: KernelName,
    aliases: Vector[KernelName] = Vector.empty,
    language: Option[LanguageName] = None
) extends KernelDescriptor derives CanEqual:
  def kernelInfo: KernelInfo = this

/** Immutable execution-kernel registry distinguishing cell selectors from source directives. */
final class KernelRegistry private[dib] (
    val kernels: Vector[KernelInfo],
    val defaultKernel: KernelName,
    private val aliasMap: Map[String, KernelName]
):
  /** Resolve an exact, case-sensitive name or alias to its canonical name. */
  def resolve(name: String): Option[KernelName] = aliasMap.get(name)

  /** Resolve a validated kernel name or alias to its canonical name. */
  def resolveKernel(name: KernelName): Option[KernelName] = aliasMap.get(name.value)

  override def equals(that: Any): Boolean =
    that match
      case other: KernelRegistry =>
        this.kernels == other.kernels &&
        this.defaultKernel == other.defaultKernel &&
        this.aliasMap == other.aliasMap
      case _ => false

  override def hashCode: Int =
    (kernels, defaultKernel, aliasMap).hashCode

  override def toString: String =
    s"KernelRegistry(default=${defaultKernel.value}, kernels=${kernels.map(_.name.value).mkString("[", ", ", "]")})"
end KernelRegistry

object KernelRegistry:
  given CanEqual[KernelRegistry, KernelRegistry] = CanEqual.derived

  def create(
      kernels: Vector[KernelInfo],
      defaultKernel: KernelName
  ): Result[FormatError, KernelRegistry] =
    val aliases = mutable.HashMap.empty[String, KernelName]
    val kit = kernels.iterator
    while kit.hasNext do
      val kernel = kit.next()
      val allNames = kernel.aliases :+ kernel.name
      val nit = allNames.iterator
      while nit.hasNext do
        val alt = nit.next()
        if aliases.contains(alt.value) then return Result.fail(FormatError.DuplicateKernelName(alt))
        aliases.update(alt.value, kernel.name)
    aliases.get(defaultKernel.value) match
      case Some(canonical) =>
        Result.succeed(new KernelRegistry(kernels, canonical, aliases.toMap))
      case None =>
        Result.fail(FormatError.UnknownKernel(defaultKernel.value))
  end create

  def createKyo(
      kernels: Vector[KernelInfo],
      defaultKernel: KernelName
  ): KernelRegistry < Abort[FormatError] =
    Abort.get(create(kernels, defaultKernel))

  /** Standard execution-kernel registrations with C# as default (without Markdown until
    * parse/notebook).
    */
  val standard: KernelRegistry =
    val specs: Vector[(KernelName, Vector[KernelName])] = Vector(
      KernelName.CSharp -> Vector("cs", "C#", "c#").map(KernelName.unsafe),
      KernelName.FSharp -> Vector("fs", "F#", "f#").map(KernelName.unsafe),
      KernelName.Pwsh -> Vector(KernelName.unsafe("powershell")),
      KernelName.JavaScript -> Vector(KernelName.unsafe("js")),
      KernelName.Html -> Vector.empty,
      KernelName.Sql -> Vector.empty,
      KernelName.Kql -> Vector.empty,
      KernelName.Http -> Vector.empty,
      KernelName.Value -> Vector.empty,
      KernelName.Mermaid -> Vector.empty
    )
    val infos = specs.map((name, alts) => KernelInfo(name, alts))
    val aliasMap = specs.flatMap { case (name, alts) =>
      (name +: alts).map(k => k.value -> name)
    }.toMap
    new KernelRegistry(infos, KernelName.CSharp, aliasMap)
  end standard
end KernelRegistry

/** Select compatible normalized DIB handling or exact lossless source preservation. */
enum SourceMode derives CanEqual:
  case Normalized
  case Lossless

/** Role-distinct full column-zero `#!` line text of a retained directive. */
opaque type DirectiveLine = String
object DirectiveLine:
  private[dib] def unsafe(raw: String): DirectiveLine = raw
  given CanEqual[DirectiveLine, DirectiveLine] = CanEqual.derived
  extension (self: DirectiveLine) def value: String = self

/** Immutable column-zero `#!` line retained in cell source. */
final class Directive private[dib] (
    private val lineText: DirectiveLine,
    val name: DirectiveName,
    val arguments: String,
    val line: LineNumber
):
  def text: String = lineText.value

  override def equals(that: Any): Boolean =
    that match
      case other: Directive =>
        this.lineText == other.lineText &&
        this.name == other.name &&
        this.arguments == other.arguments &&
        this.line == other.line
      case _ => false

  override def hashCode: Int = (lineText, name, arguments, line).hashCode

  override def toString: String =
    s"Directive(name=${name.value}, line=${line.value}, text=${lineText.value})"
end Directive

object Directive:
  given CanEqual[Directive, Directive] = CanEqual.derived

/** Immutable DIB source cell with normalized text and kernel name. */
final class Cell private[dib] (
    val source: String,
    val kernel: KernelName
):
  def kind: CellKind =
    if kernel == KernelName.Markdown || kernel == KernelName.Md then CellKind.Markdown
    else CellKind.Code

  /** Column-zero `#!` lines in source order with 1-based line numbers relative to normalized
    * source.
    */
  def directives: Vector[Directive] =
    val lines = source.split("\n", -1)
    val out = Vector.newBuilder[Directive]
    var i = 0
    while i < lines.length do
      val text = lines(i)
      if text.startsWith("#!") then
        val rest = text.substring(2)
        var end = 0
        while end < rest.length && rest.charAt(end) != ' ' && rest.charAt(end) != '\t' do end += 1
        val name = DirectiveName.unsafe(rest.substring(0, end))
        val args = rest.substring(end).dropWhile(Navigation.isUnicodeWhitespace)
        out += new Directive(DirectiveLine.unsafe(text), name, args, LineNumber.unsafe(i + 1))
      i += 1
    out.result()
  end directives

  /** View this cell through the format-independent `CellView` trait. */
  def toCellView: CellView =
    val self = this
    new CellView:
      def kind: CellKind = self.kind
      def source: Option[String] = Some(self.source)

  override def equals(that: Any): Boolean =
    that match
      case other: Cell => this.source == other.source && this.kernel == other.kernel
      case _ => false

  override def hashCode: Int = (source, kernel).hashCode

  override def toString: String = s"Cell(kernel=${kernel.value}, source=$source)"
end Cell

object Cell:
  given CanEqual[Cell, Cell] = CanEqual.derived

  def apply(
      source: String,
      kernel: KernelName,
      sourceMode: SourceMode = SourceMode.Normalized
  ): Cell =
    new Cell(DibInternals.sourceInMode(source, sourceMode), kernel)

/** Concrete DIB traversal node. */
enum DibNode extends Node[DibNode] derives CanEqual:
  case Notebook(notebook: moonrockz.lander.notebooks.dib.Notebook)
  case Cell(cell: moonrockz.lander.notebooks.dib.Cell)
  case Directive(directive: moonrockz.lander.notebooks.dib.Directive)

  def children: Vector[DibNode] = this match
    case DibNode.Notebook(book) => book.cells.map(DibNode.Cell.apply)
    case DibNode.Cell(c) => c.directives.map(DibNode.Directive.apply)
    case DibNode.Directive(_) => Vector.empty

  def kind: NodeKind = this match
    case DibNode.Notebook(_) => NodeKind.Notebook
    case DibNode.Cell(c) => NodeKind.Cell(c.kind)
    case DibNode.Directive(d) => NodeKind.Directive(d.name)

  override def source: Option[String] = this match
    case DibNode.Notebook(_) => None
    case DibNode.Cell(c) => Some(c.source)
    case DibNode.Directive(d) => Some(d.text)

  override def metadata: Option[Metadata] = this match
    case DibNode.Notebook(book) => Some(book.metadata)
    case DibNode.Cell(_) | DibNode.Directive(_) => None

  def cursor: Cursor[DibNode] = Cursor.root(this)

  def at(path: NodePath): Option[DibNode] = Navigation.at(this, path)
end DibNode

/** Immutable DIB source notebook with ordered cells, document metadata, and effective registry. */
final class Notebook private[dib] (
    val cells: Vector[Cell],
    val metadata: Metadata,
    val registry: KernelRegistry
):
  def cell(index: CellIndex): Option[Cell] = cellAt(index.value)

  def cellAt(index: Int): Option[Cell] =
    if index >= 0 && index < cells.size then Some(cells(index)) else None

  def cellsForKernel(name: String): Vector[Cell] =
    registry.resolve(name) match
      case Some(canonical) => cells.filter(_.kernel == canonical)
      case None => Vector.empty

  def cellsFor(kernel: KernelName): Vector[Cell] =
    cellsForKernel(kernel.value)

  def root: DibNode = DibNode.Notebook(this)

  def cursor: Cursor[DibNode] = Cursor.root(root)

  def fold[A](init: A)(f: (A, Cursor[DibNode]) => A): A =
    Navigation.fold(root, init)(f)

  /** Serialize DIB source using canonical kernel selectors in the chosen `SourceMode`. */
  def render(sourceMode: SourceMode = SourceMode.Normalized): Result[FormatError, String] =
    val output = mutable.ArrayBuffer.empty[String]
    val containsMetadataDirective = cells.exists { c =>
      Navigation.splitLines(c.source).exists(DibInternals.headerFormat(_).isDefined)
    }
    if metadata.nonEmpty || containsMetadataDirective then
      output += s"#!meta\n\n${metadata.toJson.render}\n"
    var i = 0
    while i < cells.size do
      val c = cells(i)
      if !(c.source.isEmpty && sourceMode == SourceMode.Normalized) then
        val cellLines = Navigation.splitLines(c.source)
        var j = 0
        while j < cellLines.size do
          val line = cellLines(j)
          if line.startsWith("#!") && registry.resolve(line.substring(2)).isDefined then
            return Result.fail(
              FormatError.UnrepresentableSource(CellIndex.unsafe(i), LineNumber.unsafe(j + 1))
            )
          j += 1
        val padding = if sourceMode == SourceMode.Normalized then "\n" else ""
        output += s"#!${c.kernel.value}\n$padding${c.source}\n"
      i += 1
    end while
    val separator = if sourceMode == SourceMode.Normalized then "\n" else ""
    Result.succeed(output.mkString(separator))
  end render

  def renderKyo(sourceMode: SourceMode = SourceMode.Normalized): String < Abort[FormatError] =
    Abort.get(render(sourceMode))

  override def equals(that: Any): Boolean =
    that match
      case other: Notebook =>
        this.cells == other.cells &&
        this.metadata == other.metadata &&
        this.registry == other.registry
      case _ => false

  override def hashCode: Int = (cells, metadata, registry).hashCode

  override def toString: String =
    s"Notebook(cells=${cells.size}, defaultKernel=${registry.defaultKernel.value})"
end Notebook

object Notebook:
  given CanEqual[Notebook, Notebook] = CanEqual.derived

  def create(
      cells: Vector[Cell],
      metadata: Metadata = Metadata.empty,
      registry: KernelRegistry = KernelRegistry.standard
  ): Result[FormatError, Notebook] =
    DibInternals.registryFromMetadata(metadata, registry).flatMap { effectiveRegistry =>
      val resolved = Vector.newBuilder[Cell]
      val it = cells.iterator
      while it.hasNext do
        val c = it.next()
        effectiveRegistry.resolveKernel(c.kernel) match
          case Some(canonical) => resolved += new Cell(c.source, canonical)
          case None => return Result.fail(FormatError.UnknownKernel(c.kernel.value))
      Result.succeed(new Notebook(resolved.result(), metadata, effectiveRegistry))
    }

  def createKyo(
      cells: Vector[Cell],
      metadata: Metadata = Metadata.empty,
      registry: KernelRegistry = KernelRegistry.standard
  ): Notebook < Abort[FormatError] =
    Abort.get(create(cells, metadata, registry))
end Notebook

/** Immutable configured DIB codec pairing a `KernelRegistry` with a `SourceMode`. */
final class Codec private[dib] (
    val registry: KernelRegistry,
    val sourceMode: SourceMode
):
  /** Register an additional kernel descriptor in a new immutable codec. */
  def withKernel(descriptor: KernelDescriptor): Result[FormatError, Codec] =
    val info = descriptor.kernelInfo
    KernelRegistry.create(registry.kernels :+ info, registry.defaultKernel).map { updated =>
      new Codec(updated, sourceMode)
    }

  def withKernelKyo(descriptor: KernelDescriptor): Codec < Abort[FormatError] =
    Abort.get(withKernel(descriptor))

  /** Construct a cell using this codec's `SourceMode` and canonical kernel resolution. */
  def cell(source: String, kernel: Option[KernelName] = None): Result[FormatError, Cell] =
    val target = kernel.getOrElse(registry.defaultKernel)
    registry.resolveKernel(target) match
      case Some(canonical) => Result.succeed(Cell(source, canonical, sourceMode))
      case None => Result.fail(FormatError.UnknownKernel(target.value))

  def cellKyo(source: String, kernel: Option[KernelName] = None): Cell < Abort[FormatError] =
    Abort.get(cell(source, kernel))

  /** Construct a notebook using this codec's registrations. */
  def notebook(
      cells: Vector[Cell],
      metadata: Metadata = Metadata.empty
  ): Result[FormatError, Notebook] =
    Notebook.create(cells, metadata, registry)

  def notebookKyo(
      cells: Vector[Cell],
      metadata: Metadata = Metadata.empty
  ): Notebook < Abort[FormatError] =
    Abort.get(notebook(cells, metadata))

  /** Parse DIB source with this codec's registry and `SourceMode`. */
  def parse(source: String): Result[FormatError, Notebook] =
    Dib.parse(source, registry, sourceMode)

  def parseKyo(source: String): Notebook < Abort[FormatError] =
    Abort.get(parse(source))

  /** Serialize a notebook with this codec's `SourceMode`. */
  def write(notebook: Notebook): Result[FormatError, String] =
    notebook.render(sourceMode)

  def writeKyo(notebook: Notebook): String < Abort[FormatError] =
    Abort.get(write(notebook))

  override def equals(that: Any): Boolean =
    that match
      case other: Codec =>
        this.registry == other.registry && this.sourceMode == other.sourceMode
      case _ => false

  override def hashCode: Int = (registry, sourceMode).hashCode

  override def toString: String =
    s"Codec(sourceMode=$sourceMode, defaultKernel=${registry.defaultKernel.value})"
end Codec

object Codec:
  given CanEqual[Codec, Codec] = CanEqual.derived

  private val StandardWithMarkdown: KernelRegistry =
    DibInternals.withMarkdown(KernelRegistry.standard) match
      case Result.Success(reg) => reg
      case other => throw new AssertionError(s"Invalid standard DIB kernel registry: $other")

  /** Create a codec using the standard Polyglot kernel registry (with Markdown). */
  def standard(sourceMode: SourceMode = SourceMode.Normalized): Codec =
    new Codec(StandardWithMarkdown, sourceMode)

  /** Create a codec starting from a custom default kernel descriptor (with Markdown added). */
  def withDefault(
      default: KernelDescriptor,
      sourceMode: SourceMode = SourceMode.Normalized
  ): Result[FormatError, Codec] =
    val info = default.kernelInfo
    KernelRegistry
      .create(Vector(info), info.name)
      .flatMap(DibInternals.withMarkdown)
      .map(reg => new Codec(reg, sourceMode))

  def withDefaultKyo(
      default: KernelDescriptor,
      sourceMode: SourceMode = SourceMode.Normalized
  ): Codec < Abort[FormatError] =
    Abort.get(withDefault(default, sourceMode))

  /** Lossless codec using the standard registry. */
  val lossless: Codec = standard(SourceMode.Lossless)

  /** Lossless codec starting from a custom default kernel descriptor. */
  def lossless(default: KernelDescriptor): Result[FormatError, Codec] =
    withDefault(default, SourceMode.Lossless)
end Codec

/** Top-level DIB parsing and traversal entrypoints. */
object Dib:
  private enum MetadataState:
    case Unseen
    case Consumed

  private enum CellBoundary:
    case Implicit
    case Explicit

  /** Parse a DIB source notebook without executing it. */
  def parse(
      source: String,
      registry: KernelRegistry = KernelRegistry.standard,
      sourceMode: SourceMode = SourceMode.Normalized
  ): Result[FormatError, Notebook] =
    val stripped = if source.startsWith("\uFEFF") then source.substring(1) else source
    val allLines = Navigation.splitLines(stripped)
    val lineCount =
      if sourceMode == SourceMode.Lossless && allLines.lastOption.contains("") then
        allLines.size - 1
      else allLines.size

    DibInternals.withMarkdown(registry).flatMap { initialRegistry =>
      var currentRegistry = initialRegistry
      var kernel = currentRegistry.defaultKernel
      val cells = mutable.ArrayBuffer.empty[Cell]
      val pending = mutable.ArrayBuffer.empty[String]
      var metadata = Metadata.empty
      var metaState = MetadataState.Unseen
      var boundary = CellBoundary.Implicit
      var i = 0

      while i < lineCount do
        val line = allLines(i)
        val maybeMeta =
          if metaState == MetadataState.Unseen then DibInternals.headerFormat(line) else None
        maybeMeta match
          case Some(fmt) =>
            metaState = MetadataState.Consumed
            val start = i + 1
            i += 1
            while i < lineCount && !allLines(i).startsWith("#!") do i += 1
            val body = allLines.slice(start, i).mkString("\n")
            val lineNum = LineNumber.unsafe(start + 1)
            DibInternals.parseMetadataBody(body, fmt, lineNum) match
              case Result.Failure(err) => return Result.fail(err)
              case Result.Panic(ex) => return Result.Panic(ex)
              case Result.Success(parsedMeta) =>
                metadata = parsedMeta
                DibInternals.registryFromMetadata(metadata, currentRegistry) match
                  case Result.Failure(err) => return Result.fail(err)
                  case Result.Panic(ex) => return Result.Panic(ex)
                  case Result.Success(updatedRegistry) =>
                    currentRegistry = updatedRegistry
                    if cells.isEmpty && pending.forall(_.isEmpty) then
                      kernel = currentRegistry.defaultKernel
          case None =>
            val selector =
              if line.startsWith("#!") then currentRegistry.resolve(line.substring(2)) else None
            selector match
              case Some(nextKernel) =>
                val cellSrc = DibInternals.sourceInMode(pending.mkString("\n"), sourceMode)
                if cellSrc.nonEmpty ||
                  (sourceMode == SourceMode.Lossless && (boundary == CellBoundary.Explicit || pending.nonEmpty))
                then cells += new Cell(cellSrc, kernel)
                pending.clear()
                kernel = nextKernel
                boundary = CellBoundary.Explicit
              case None =>
                pending += line
            i += 1
        end match
      end while

      val trailing = DibInternals.sourceInMode(pending.mkString("\n"), sourceMode)
      if trailing.nonEmpty ||
        (sourceMode == SourceMode.Lossless && (boundary == CellBoundary.Explicit || pending.nonEmpty))
      then cells += new Cell(trailing, kernel)
      if cells.isEmpty && sourceMode == SourceMode.Normalized then cells += new Cell("", kernel)

      Result.succeed(new Notebook(cells.toVector, metadata, currentRegistry))
    }
  end parse

  def parseKyo(
      source: String,
      registry: KernelRegistry = KernelRegistry.standard,
      sourceMode: SourceMode = SourceMode.Normalized
  ): Notebook < Abort[FormatError] =
    Abort.get(parse(source, registry, sourceMode))

  def walkCursor(
      root: DibNode
  )(enter: Cursor[DibNode] => Control, leave: Cursor[DibNode] => Unit = _ => ()): Unit =
    Navigation.walkCursor(root)(enter, leave)

  def walk(
      root: DibNode
  )(enter: DibNode => Control, leave: DibNode => Unit = _ => ()): Unit =
    Navigation.walk(root)(enter, leave)
end Dib

private[dib] object DibInternals:
  enum HeaderFormat:
    case Json
    case Unsupported(format: MetadataFormat)

  def headerFormat(line: String): Option[HeaderFormat] =
    line match
      case "#!meta" | "#!meta json" => Some(HeaderFormat.Json)
      case "#!meta yaml" => Some(HeaderFormat.Unsupported(MetadataFormat.Yaml))
      case "#!meta toml" => Some(HeaderFormat.Unsupported(MetadataFormat.Toml))
      case "#!meta ion" => Some(HeaderFormat.Unsupported(MetadataFormat.Ion))
      case _ => None

  def normalizeSource(source: String): String =
    val ls = Navigation.splitLines(source)
    var first = 0
    var last = ls.size
    while first < last && ls(first).isEmpty do first += 1
    while last > first && ls(last - 1).isEmpty do last -= 1
    ls.slice(first, last).mkString("\n")

  def sourceInMode(source: String, mode: SourceMode): String =
    mode match
      case SourceMode.Normalized => normalizeSource(source)
      case SourceMode.Lossless => Navigation.normalizeLineEndings(source)

  def withMarkdown(registry: KernelRegistry): Result[FormatError, KernelRegistry] =
    if registry.resolve("markdown").isDefined then Result.succeed(registry)
    else
      val mdInfo = KernelInfo(KernelName.Markdown, Vector(KernelName.Md))
      KernelRegistry.create(registry.kernels :+ mdInfo, registry.defaultKernel)

  def parseMetadataBody(
      source: String,
      format: HeaderFormat,
      line: LineNumber
  ): Result[FormatError, Metadata] =
    format match
      case HeaderFormat.Unsupported(mf) =>
        Result.fail(FormatError.UnsupportedMetadataFormat(mf, line))
      case HeaderFormat.Json =>
        Metadata.parse(source).mapFailure(err => FormatError.InvalidMetadata(line, err.message))

  def registryFromMetadata(
      metadata: Metadata,
      registry: KernelRegistry
  ): Result[FormatError, KernelRegistry] =
    var kernels = registry.kernels
    var defaultKernel = registry.defaultKernel

    val rawInfo: Option[JsonValue] =
      metadata.get("kernelInfo") match
        case some @ Some(_) => some
        case None =>
          val ns = metadata.get("polyglot_notebook").orElse(metadata.get("dotnet_interactive"))
          ns match
            case Some(obj: JsonValue.Obj) =>
              obj.get("kernelInfo").orElse(ns)
            case other => other

    rawInfo match
      case None => ()
      case Some(obj: JsonValue.Obj) =>
        obj.get("items") match
          case None => ()
          case Some(JsonValue.Arr(items)) =>
            val declared = mutable.ArrayBuffer.empty[KernelInfo]
            val it = items.iterator
            while it.hasNext do
              it.next() match
                case itemObj: JsonValue.Obj =>
                  val nameStr = itemObj.get("name") match
                    case Some(JsonValue.Str(n)) => n.value
                    case _ =>
                      return Result.fail(
                        FormatError.InvalidMetadata(LineNumber.First, "each kernel needs a name")
                      )
                  val parsedName = KernelName.parse(nameStr) match
                    case Result.Success(kn) => kn
                    case Result.Failure(err) => return Result.fail(err)
                    case Result.Panic(ex) => return Result.Panic(ex)
                  val aliases = itemObj.get("aliases") match
                    case None | Some(JsonValue.Null) => Vector.empty[KernelName]
                    case Some(JsonValue.Arr(altItems)) =>
                      val buf = Vector.newBuilder[KernelName]
                      val ait = altItems.iterator
                      while ait.hasNext do
                        ait.next() match
                          case JsonValue.Str(altStr) =>
                            KernelName.parse(altStr.value) match
                              case Result.Success(ak) => buf += ak
                              case Result.Failure(err) => return Result.fail(err)
                              case Result.Panic(ex) => return Result.Panic(ex)
                          case _ =>
                            return Result.fail(
                              FormatError.InvalidMetadata(
                                LineNumber.First,
                                "kernel aliases must be strings"
                              )
                            )
                      buf.result()
                    case _ =>
                      return Result.fail(
                        FormatError.InvalidMetadata(
                          LineNumber.First,
                          "kernel aliases must be an array"
                        )
                      )
                  val language = itemObj.get("languageName") match
                    case None | Some(JsonValue.Null) => None
                    case Some(JsonValue.Str(lang)) => Some(LanguageName.of(lang.value))
                    case _ =>
                      return Result.fail(
                        FormatError.InvalidMetadata(
                          LineNumber.First,
                          "languageName must be a string"
                        )
                      )
                  declared += KernelInfo(parsedName, aliases, language)
                case _ =>
                  return Result.fail(
                    FormatError.InvalidMetadata(LineNumber.First, "each kernel needs a name")
                  )
            end while
            val declaredNames = declared.map(_.name).toSet
            val envIt = kernels.iterator
            while envIt.hasNext do
              val envKernel = envIt.next()
              if !declaredNames.contains(envKernel.name) then declared += envKernel
            kernels = declared.toVector
          case Some(_) =>
            return Result.fail(
              FormatError.InvalidMetadata(LineNumber.First, "kernelInfo.items must be an array")
            )
        end match
        obj.get("defaultKernelName") match
          case Some(JsonValue.Str(name)) =>
            KernelName.parse(name.value) match
              case Result.Success(kn) => defaultKernel = kn
              case Result.Failure(err) => return Result.fail(err)
              case Result.Panic(ex) => return Result.Panic(ex)
          case None | Some(JsonValue.Null) => ()
          case Some(_) =>
            return Result.fail(
              FormatError.InvalidMetadata(LineNumber.First, "defaultKernelName must be a string")
            )
      case Some(_) =>
        return Result.fail(
          FormatError.InvalidMetadata(LineNumber.First, "kernel info must be an object")
        )
    end match

    KernelRegistry.create(kernels, defaultKernel).flatMap(withMarkdown)
  end registryFromMetadata
end DibInternals
