package moonrockz.lander.notebooks.conversion

import kyo.{<, Abort, Result}
import moonrockz.lander.notebooks.*
import moonrockz.lander.notebooks.dib as sourceDib
import moonrockz.lander.notebooks.nbformat as nb
import scala.collection.immutable.ListMap
import scala.collection.mutable

/** How conversion handles source-format state without an equivalent in the target format. */
enum LossPolicy derives CanEqual:
  case Reject
  case SourceOnly

/** A discarded source-format value reported by source notebook conversion. */
enum Loss derives CanEqual:
  case CellIdentity(cell: CellIndex)
  case CellMetadata(cell: CellIndex)
  case Outputs(cell: CellIndex)
  case ExecutionCount(cell: CellIndex)
  case Attachments(cell: CellIndex)
  case CellExtensions(cell: CellIndex)
  case NotebookExtensions
  case NotebookKernelMetadata

/** Closed error ADT for source notebook conversion between DIB and Jupyter `nbformat`. */
enum ConversionError derives CanEqual:
  case Lossy(losses: NonEmptyChunk[Loss])
  case UnsupportedCell(cell: CellIndex, cellType: UnknownCellType)
  case InvalidKernelMetadata(path: JsonPath)
  case Dib(error: sourceDib.FormatError)
  case Nbformat(error: nb.FormatError)

  def message: String = this match
    case Lossy(losses) => s"lossy conversion rejected (${losses.size} loss entries)"
    case UnsupportedCell(cell, cellType) =>
      s"unsupported cell type '${cellType.value}' at cell ${cell.value}"
    case InvalidKernelMetadata(path) => s"invalid kernel metadata at ${path.value}"
    case Dib(err) => err.message
    case Nbformat(err) => err.message

/** Converted immutable notebook, already-serialized target text, and loss report. */
final class Conversion[+T] private[conversion] (
    val notebook: T,
    val text: String,
    val losses: Vector[Loss]
):
  override def equals(that: Any): Boolean =
    that match
      case other: Conversion[?] =>
        this.notebook == other.notebook &&
        this.text == other.text &&
        this.losses == other.losses
      case _ => false

  override def hashCode: Int = (notebook, text, losses).hashCode

  override def toString: String =
    s"Conversion(losses=${losses.size}, textLength=${text.length})"
end Conversion

object Conversion:
  given [T](using CanEqual[T, T]): CanEqual[Conversion[T], Conversion[T]] = CanEqual.derived

/** Configured converter between lossless DIB notebooks and Jupyter `nbformat` v4 notebooks. */
final class Converter private[conversion] (
    private val codec: sourceDib.Codec,
    val policy: LossPolicy
):
  def registry: sourceDib.KernelRegistry = codec.registry

  /** Register an additional kernel descriptor in a new immutable converter. */
  def withKernel(descriptor: sourceDib.KernelDescriptor): Result[sourceDib.FormatError, Converter] =
    codec.withKernel(descriptor).map(new Converter(_, policy))

  def withKernelKyo(
      descriptor: sourceDib.KernelDescriptor
  ): Converter < Abort[sourceDib.FormatError] =
    Abort.get(withKernel(descriptor))

  /** Convert every DIB source cell to a v4.5 Jupyter notebook preserving kernel metadata. */
  def toJupyter(notebook: sourceDib.Notebook): Result[ConversionError, Conversion[nb.Notebook]] =
    val losses = mutable.ArrayBuffer.empty[Loss]
    val rootObj = notebook.metadata.toJson
    val polyglotObj: JsonValue.Obj =
      rootObj.get("polyglot_notebook") match
        case None => JsonValue.emptyObject
        case Some(obj: JsonValue.Obj) => obj
        case Some(_) =>
          return Result.fail(
            ConversionError.InvalidKernelMetadata(
              JsonPath.Root.field("metadata").field("polyglot_notebook")
            )
          )

    val registration = Converter.registryJson(notebook.registry) match
      case Result.Success(reg) => reg
      case Result.Failure(err) => return Result.fail(err)
      case Result.Panic(ex) => return Result.Panic(ex)
    val prevTopLevel = rootObj.get("kernelInfo")
    val prevPolyglot = polyglotObj.get("kernelInfo")
    val topLevelChanged = prevTopLevel.exists(_ != registration)
    val polyglotChanged = prevPolyglot.exists(_ != registration)
    if topLevelChanged || polyglotChanged then losses += Loss.NotebookKernelMetadata

    val updatedPolyglot = polyglotObj.updatedLiteral("kernelInfo", registration)
    val withPolyglot = rootObj.updatedLiteral("polyglot_notebook", updatedPolyglot)
    val updatedRootObj =
      if prevTopLevel.isDefined then withPolyglot.updatedLiteral("kernelInfo", registration)
      else withPolyglot
    val updatedRootMeta = Metadata.fromObject(updatedRootObj)

    val cells = Vector.newBuilder[nb.Cell]
    var index = 0
    while index < notebook.cells.size do
      val c = notebook.cells(index)
      val src = c.source
      val kernelStr = c.kernel.value
      val content =
        if c.kernel == sourceDib.KernelName.Markdown then nb.CellContent.Markdown(src, None)
        else if c.kernel == sourceDib.KernelName.Text then nb.CellContent.Raw(src, None)
        else nb.CellContent.Code(src, None, Vector.empty)
      val cellMeta = Metadata.fromObject(
        JsonValue.unsafeObj(
          "polyglot_notebook" -> JsonValue.unsafeObj("kernelName" -> JsonValue.unsafeStr(kernelStr))
        )
      )
      val cellResult = for
        cid <- nb.CellId.parse(s"cell-$index")
        cell <- nb.Cell.create(content, Some(cid), cellMeta)
      yield cell
      cellResult match
        case Result.Success(cell) => cells += cell
        case Result.Failure(err) => return Result.fail(ConversionError.Nbformat(err))
        case Result.Panic(ex) => return Result.Panic(ex)
      index += 1
    end while

    nb.Notebook
      .create(cells.result(), NbMinorVersion.V5, updatedRootMeta)
      .mapFailure(ConversionError.Nbformat.apply)
      .flatMap(converted => finish(converted, converted.render, losses.toVector))
  end toJupyter

  def toJupyterKyo(
      notebook: sourceDib.Notebook
  ): Conversion[nb.Notebook] < Abort[ConversionError] =
    Abort.get(toJupyter(notebook))

  /** Convert recognized Jupyter source cells to lossless DIB. */
  def toDib(notebook: nb.Notebook): Result[ConversionError, Conversion[sourceDib.Notebook]] =
    codec
      .notebook(Vector.empty, notebook.metadata)
      .mapFailure(ConversionError.Dib.apply)
      .flatMap { metaHolder =>
        val effectiveRegistry = metaHolder.registry
        val needsDefault = notebook.cells.exists { c =>
          c.kind == CellKind.Code && c.metadata.get("polyglot_notebook").isEmpty
        }
        val defaultKernelResult: Result[ConversionError, sourceDib.KernelName] =
          if needsDefault then Converter.notebookDefault(notebook, effectiveRegistry)
          else Result.succeed(effectiveRegistry.defaultKernel)

        defaultKernelResult.flatMap { defaultKernel =>
          val losses = mutable.ArrayBuffer.empty[Loss]
          if notebook.extensions.nonEmpty then losses += Loss.NotebookExtensions

          val cells = Vector.newBuilder[sourceDib.Cell]
          var index = 0
          while index < notebook.cells.size do
            val c = notebook.cells(index)
            val cellIdx = CellIndex.unsafe(index)
            c.content match
              case nb.CellContent.Unknown(ct, _) =>
                return Result.fail(ConversionError.UnsupportedCell(cellIdx, ct))
              case _ =>
                val src = c.source.getOrElse("")
                if c.id.isDefined then losses += Loss.CellIdentity(cellIdx)
                if Converter.hasExtraCellMetadata(c) then losses += Loss.CellMetadata(cellIdx)
                if c.extensions.nonEmpty then losses += Loss.CellExtensions(cellIdx)
                c.content match
                  case nb.CellContent.Code(_, ec, outs) =>
                    if ec.isDefined then losses += Loss.ExecutionCount(cellIdx)
                    if outs.nonEmpty then losses += Loss.Outputs(cellIdx)
                  case nb.CellContent.Markdown(_, att) =>
                    if att.isDefined then losses += Loss.Attachments(cellIdx)
                  case nb.CellContent.Raw(_, att) =>
                    if att.isDefined then losses += Loss.Attachments(cellIdx)
                  case nb.CellContent.Unknown(_, _) => ()

                Converter.cellKernel(c, cellIdx, defaultKernel, effectiveRegistry) match
                  case Result.Success(kernel) =>
                    cells += sourceDib.Cell(src, kernel, sourceDib.SourceMode.Lossless)
                  case Result.Failure(err) => return Result.fail(err)
                  case Result.Panic(ex) => return Result.Panic(ex)
            end match
            index += 1
          end while

          sourceDib.Notebook
            .create(cells.result(), notebook.metadata, effectiveRegistry)
            .mapFailure(ConversionError.Dib.apply)
            .flatMap { converted =>
              converted
                .render(sourceDib.SourceMode.Lossless)
                .mapFailure(ConversionError.Dib.apply)
                .flatMap(text => finish(converted, text, losses.toVector))
            }
        }
      }

  def toDibKyo(
      notebook: nb.Notebook
  ): Conversion[sourceDib.Notebook] < Abort[ConversionError] =
    Abort.get(toDib(notebook))

  private def finish[T](
      notebook: T,
      text: String,
      losses: Vector[Loss]
  ): Result[ConversionError, Conversion[T]] =
    NonEmptyChunk.fromVector(losses) match
      case Some(nonEmpty) if policy == LossPolicy.Reject =>
        Result.fail(ConversionError.Lossy(nonEmpty))
      case _ =>
        Result.succeed(new Conversion(notebook, text, losses))

  override def equals(that: Any): Boolean =
    that match
      case other: Converter => this.codec == other.codec && this.policy == other.policy
      case _ => false

  override def hashCode: Int = (codec, policy).hashCode

  override def toString: String =
    s"Converter(policy=$policy, defaultKernel=${codec.registry.defaultKernel.value})"
end Converter

object Converter:
  given CanEqual[Converter, Converter] = CanEqual.derived

  private def addTextKernel(
      base: sourceDib.Codec,
      policy: LossPolicy
  ): Result[sourceDib.FormatError, Converter] =
    if base.registry.resolve("text").contains(sourceDib.KernelName.Text) then
      Result.succeed(new Converter(base, policy))
    else
      base
        .withKernel(sourceDib.KernelInfo(sourceDib.KernelName.Text))
        .map(new Converter(_, policy))

  /** Standard converter with C# default, standard kernels, markdown, and plain `text`. */
  def standard(policy: LossPolicy = LossPolicy.Reject): Converter =
    addTextKernel(sourceDib.Codec.lossless, policy) match
      case Result.Success(conv) => conv
      case other => throw new AssertionError(s"Invalid standard notebook converter: $other")

  /** Converter configured with a custom default kernel descriptor. */
  def withDefault(
      default: sourceDib.KernelDescriptor,
      policy: LossPolicy = LossPolicy.Reject
  ): Result[sourceDib.FormatError, Converter] =
    sourceDib.Codec.lossless(default).flatMap(addTextKernel(_, policy))

  def withDefaultKyo(
      default: sourceDib.KernelDescriptor,
      policy: LossPolicy = LossPolicy.Reject
  ): Converter < Abort[sourceDib.FormatError] =
    Abort.get(withDefault(default, policy))

  private[conversion] def registryJson(
      registry: sourceDib.KernelRegistry
  ): Result[ConversionError, JsonValue.Obj] =
    val itemsBuilder = Vector.newBuilder[JsonValue]
    val kernels = registry.kernels
    var i = 0
    while i < kernels.size do
      val info = kernels(i)
      val base = ListMap[ScalarString, JsonValue](
        ScalarString.unsafe("name") -> JsonValue.unsafeStr(info.name.value),
        ScalarString.unsafe("aliases") -> JsonValue.Arr(
          info.aliases.map(a => JsonValue.unsafeStr(a.value))
        )
      )
      val withLang = info.language match
        case None => base
        case Some(l) =>
          ScalarString.parse(l.value) match
            case Result.Success(ss) =>
              base.updated(ScalarString.unsafe("languageName"), JsonValue.Str(ss))
            case Result.Failure(_) =>
              return Result.fail(
                ConversionError.InvalidKernelMetadata(
                  JsonPath.Root
                    .field("metadata")
                    .field("polyglot_notebook")
                    .field("kernelInfo")
                    .field("items")
                    .index(i)
                    .field("languageName")
                )
              )
            case Result.Panic(ex) => return Result.Panic(ex)
      itemsBuilder += JsonValue.Obj(withLang)
      i += 1
    end while
    Result.succeed(
      JsonValue.unsafeObj(
        "defaultKernelName" -> JsonValue.unsafeStr(registry.defaultKernel.value),
        "items" -> JsonValue.Arr(itemsBuilder.result())
      )
    )
  end registryJson

  private[conversion] def hasExtraCellMetadata(cell: nb.Cell): Boolean =
    val keys = cell.metadata.keys
    if keys.isEmpty then false
    else if keys.size != 1 || keys.head != "polyglot_notebook" then true
    else
      cell.metadata.get("polyglot_notebook") match
        case Some(obj: JsonValue.Obj) =>
          if obj.fields.size != 1 then true
          else
            obj.get("kernelName") match
              case Some(JsonValue.Str(name)) =>
                cell.kind match
                  case CellKind.Markdown => name.value != "markdown"
                  case CellKind.Raw => name.value != "text"
                  case CellKind.Code | CellKind.Unknown(_) => false
              case _ => true
        case _ => true
    end if
  end hasExtraCellMetadata

  private[conversion] def cellKernel(
      cell: nb.Cell,
      index: CellIndex,
      defaultKernel: sourceDib.KernelName,
      registry: sourceDib.KernelRegistry
  ): Result[ConversionError, sourceDib.KernelName] =
    cell.kind match
      case CellKind.Markdown => Result.succeed(sourceDib.KernelName.Markdown)
      case CellKind.Raw => Result.succeed(sourceDib.KernelName.Text)
      case CellKind.Code | CellKind.Unknown(_) =>
        val cellPolyglotPath =
          JsonPath.Root
            .field("cells")
            .index(index.value)
            .field("metadata")
            .field("polyglot_notebook")
        cell.metadata.get("polyglot_notebook") match
          case None => Result.succeed(defaultKernel)
          case Some(obj: JsonValue.Obj) =>
            obj.get("kernelName") match
              case Some(JsonValue.Str(name)) =>
                registry.resolve(name.value) match
                  case Some(canonical) => Result.succeed(canonical)
                  case None =>
                    Result.fail(
                      ConversionError.Dib(sourceDib.FormatError.UnknownKernel(name.value))
                    )
              case _ =>
                Result.fail(
                  ConversionError.InvalidKernelMetadata(cellPolyglotPath.field("kernelName"))
                )
          case Some(_) =>
            Result.fail(ConversionError.InvalidKernelMetadata(cellPolyglotPath))
        end match

  private[conversion] def notebookDefault(
      notebook: nb.Notebook,
      registry: sourceDib.KernelRegistry
  ): Result[ConversionError, sourceDib.KernelName] =
    if notebook.metadata.get("kernelInfo").isDefined then Result.succeed(registry.defaultKernel)
    else
      val hasNestedKernelInfo = notebook.metadata.get("polyglot_notebook") match
        case Some(info: JsonValue.Obj) => info.contains("kernelInfo")
        case _ => false
      if hasNestedKernelInfo then Result.succeed(registry.defaultKernel)
      else
        notebook.metadata.get("kernelspec") match
          case Some(obj: JsonValue.Obj) =>
            obj.get("name") match
              case Some(JsonValue.Str(name)) =>
                registry.resolve(name.value) match
                  case Some(kernel) => Result.succeed(kernel)
                  case None =>
                    val langMatch = notebook.metadata.get("language_info") match
                      case Some(langObj: JsonValue.Obj) =>
                        langObj.get("name") match
                          case Some(JsonValue.Str(langName)) => registry.resolve(langName.value)
                          case _ => None
                      case _ => None
                    langMatch match
                      case Some(kernel) => Result.succeed(kernel)
                      case None =>
                        Result.fail(
                          ConversionError.Dib(sourceDib.FormatError.UnknownKernel(name.value))
                        )
              case _ => Result.succeed(registry.defaultKernel)
          case _ => Result.succeed(registry.defaultKernel)
      end if
end Converter
