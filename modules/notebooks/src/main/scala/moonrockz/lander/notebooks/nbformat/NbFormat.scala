package moonrockz.lander.notebooks.nbformat

import kyo.{<, Abort, Result}
import moonrockz.lander.notebooks.*
import scala.collection.immutable.ListMap
import scala.collection.mutable

/** A JSON decoding or Jupyter `nbformat` v4 validation failure. */
enum FormatError derives CanEqual:
  case InvalidJson(detail: String)
  case InvalidField(path: JsonPath, expected: String)
  case UnsupportedVersion(major: NbMajorVersion, minor: RawMinorVersion)
  case DuplicateCellId(id: CellId)
  case DuplicateCellName(name: CellName)

  def message: String = this match
    case InvalidJson(detail) => s"invalid JSON: $detail"
    case InvalidField(path, expected) => s"${path.value}: expected $expected"
    case UnsupportedVersion(major, minor) =>
      s"unsupported nbformat version ${major.value}.${minor.value}"
    case DuplicateCellId(id) => s"duplicate cell ID: ${id.value}"
    case DuplicateCellName(name) => s"duplicate cell name: ${name.value}"

/** Validated Jupyter cell identifier containing 1 to 64 ASCII letters, digits, `-`, or `_`. */
opaque type CellId = String
object CellId:
  def parse(value: String): Result[FormatError, CellId] =
    ScalarString.parse(value) match
      case Result.Success(ss) =>
        NbInternals.cellIdAt(JsonValue.Str(ss), JsonPath.Root.field("id"))
      case Result.Failure(_) =>
        NbInternals.invalid(
          JsonPath.Root.field("id"),
          "cell ID of 1 to 64 ASCII letters, digits, '-' or '_'"
        )
      case Result.Panic(ex) => Result.Panic(ex)

  def parseKyo(value: String): CellId < Abort[FormatError] =
    Abort.get(parse(value))

  private[nbformat] def unsafe(value: String): CellId = value

  given CanEqual[CellId, CellId] = CanEqual.derived

  extension (self: CellId) def value: String = self
end CellId

/** Validated non-negative integral JSON number preserving its exact lexical token. */
final class ExecutionCount private[nbformat] (val number: JsonNumber):
  def toJson: JsonValue.Num = JsonValue.Num(number)

  def toExactInt: Option[Int] = number.toExactInt

  override def equals(that: Any): Boolean =
    that match
      case other: ExecutionCount => this.number == other.number
      case _ => false

  override def hashCode: Int = number.hashCode

  override def toString: String = s"ExecutionCount(${number.token})"

object ExecutionCount:
  given CanEqual[ExecutionCount, ExecutionCount] = CanEqual.derived

  def fromInt(value: Int): Result[FormatError, ExecutionCount] =
    fromJson(JsonValue.fromInt(value))

  def fromJson(value: JsonValue): Result[FormatError, ExecutionCount] =
    NbInternals.countAt(value, JsonPath.Root.field("execution_count"))

  def fromIntKyo(value: Int): ExecutionCount < Abort[FormatError] =
    Abort.get(fromInt(value))

/** Immutable JSON object wrapper preserving key order and exact numeric tokens. */
final class JsonObject private[nbformat] (
    private[nbformat] val fields: ListMap[ScalarString, JsonValue]
):
  def get(key: String): Option[JsonValue] =
    if JsonCodec.hasUnpairedSurrogate(key) then None
    else fields.get(ScalarString.unsafe(key))

  def contains(key: String): Boolean = get(key).isDefined

  def keys: Vector[String] = fields.keysIterator.map(_.value).toVector

  def isEmpty: Boolean = fields.isEmpty

  def nonEmpty: Boolean = fields.nonEmpty

  def toJson: JsonValue.Obj = JsonValue.Obj(fields)

  override def equals(that: Any): Boolean =
    that match
      case other: JsonObject => this.fields == other.fields
      case _ => false

  override def hashCode: Int = fields.hashCode

  override def toString: String = s"JsonObject(${toJson.render})"
end JsonObject

object JsonObject:
  given CanEqual[JsonObject, JsonObject] = CanEqual.derived

  val empty: JsonObject = new JsonObject(ListMap.empty)

  def fromJson(value: JsonValue): Result[FormatError, JsonObject] =
    NbInternals.objectAt(value, JsonPath.Root)

  def of(entries: (String, JsonValue)*): Result[FormatError, JsonObject] =
    val builder = ListMap.newBuilder[ScalarString, JsonValue]
    val seen = mutable.HashSet.empty[String]
    val it = entries.iterator
    while it.hasNext do
      val (k, v) = it.next()
      val scalarKey = ScalarString.parse(k) match
        case Result.Success(sk) => sk
        case Result.Failure(_) =>
          return Result.fail(
            FormatError.InvalidField(JsonPath.Root, "valid Unicode scalar object key")
          )
        case Result.Panic(ex) => return Result.Panic(ex)
      if !seen.add(k) then
        return Result.fail(FormatError.InvalidField(JsonPath.Root.field(k), "unique object key"))
      builder += (scalarKey -> v)
    Result.succeed(new JsonObject(builder.result()))
  end of
end JsonObject

/** Immutable mapping of MIME types to normalized textual strings or retained JSON values. */
final class MimeBundle private[nbformat] (
    private[nbformat] val underlying: JsonObject
):
  def get(mimeType: MimeType): Option[JsonValue] = underlying.get(mimeType.value)

  def contains(mimeType: MimeType): Boolean = underlying.contains(mimeType.value)

  def mimeTypes: Vector[MimeType] = underlying.keys.map(MimeType.of)

  def toJson: JsonValue.Obj = underlying.toJson

  override def equals(that: Any): Boolean =
    that match
      case other: MimeBundle => this.underlying == other.underlying
      case _ => false

  override def hashCode: Int = underlying.hashCode

  override def toString: String = s"MimeBundle(${toJson.render})"
end MimeBundle

object MimeBundle:
  given CanEqual[MimeBundle, MimeBundle] = CanEqual.derived

  val empty: MimeBundle = new MimeBundle(JsonObject.empty)

  def fromJson(value: JsonValue): Result[FormatError, MimeBundle] =
    NbInternals.mimeAt(value, JsonPath.Root)

/** Immutable mapping from attachment filenames to validated MIME bundles in lexical filename order.
  */
final class Attachments private[nbformat] (
    private[nbformat] val entries: Vector[(AttachmentName, MimeBundle)]
):
  def names: Vector[AttachmentName] = entries.map(_._1)

  def get(name: AttachmentName): Option[MimeBundle] =
    entries.find(_._1 == name).map(_._2)

  def toJson: JsonValue.Obj =
    JsonValue.Obj(ListMap.from(entries.map((n, b) => ScalarString.unsafe(n.value) -> b.toJson)))

  override def equals(that: Any): Boolean =
    that match
      case other: Attachments => this.entries == other.entries
      case _ => false

  override def hashCode: Int = entries.hashCode

  override def toString: String = s"Attachments(${toJson.render})"
end Attachments

object Attachments:
  given CanEqual[Attachments, Attachments] = CanEqual.derived

  def fromJson(value: JsonValue): Result[FormatError, Attachments] =
    NbInternals.attachmentsAt(value, JsonPath.Root)

/** Typed payload of a Jupyter code output. */
enum OutputContent derives CanEqual:
  case Stream(name: StreamName, text: String)
  case DisplayData(data: MimeBundle, metadata: Metadata = Metadata.empty)
  case ExecuteResult(
      data: MimeBundle,
      metadata: Metadata = Metadata.empty,
      executionCount: Option[ExecutionCount] = None
  )
  case Error(ename: ErrorName, evalue: ErrorValue, traceback: Vector[String])
  case Unknown(outputType: UnknownOutputType, fields: JsonObject)

/** Immutable validated Jupyter output, preserving recognized extension fields. */
final class Output private[nbformat] (
    val content: OutputContent,
    val extensions: JsonObject
):
  def outputType: OutputType = content match
    case OutputContent.Stream(_, _) => OutputType.Stream
    case OutputContent.DisplayData(_, _) => OutputType.DisplayData
    case OutputContent.ExecuteResult(_, _, _) => OutputType.ExecuteResult
    case OutputContent.Error(_, _, _) => OutputType.Error
    case OutputContent.Unknown(ot, _) => OutputType.Unknown(ot)

  def toJson: JsonValue.Obj =
    val base = content match
      case OutputContent.Unknown(_, fs) => fs.fields
      case _ => extensions.fields
    val updated =
      base.updated(ScalarString.unsafe("output_type"), JsonValue.unsafeStr(outputType.wireName))
    val complete = content match
      case OutputContent.Stream(name, text) =>
        updated
          .updated(ScalarString.unsafe("name"), JsonValue.unsafeStr(name.value))
          .updated(ScalarString.unsafe("text"), JsonValue.unsafeStr(text))
      case OutputContent.DisplayData(data, metadata) =>
        updated
          .updated(ScalarString.unsafe("data"), data.toJson)
          .updated(ScalarString.unsafe("metadata"), metadata.toJson)
      case OutputContent.ExecuteResult(data, metadata, executionCount) =>
        updated
          .updated(ScalarString.unsafe("data"), data.toJson)
          .updated(ScalarString.unsafe("metadata"), metadata.toJson)
          .updated(
            ScalarString.unsafe("execution_count"),
            executionCount.fold[JsonValue](JsonValue.Null)(_.toJson)
          )
      case OutputContent.Error(ename, evalue, traceback) =>
        updated
          .updated(ScalarString.unsafe("ename"), JsonValue.unsafeStr(ename.value))
          .updated(ScalarString.unsafe("evalue"), JsonValue.unsafeStr(evalue.value))
          .updated(
            ScalarString.unsafe("traceback"),
            JsonValue.Arr(traceback.map(JsonValue.unsafeStr))
          )
      case OutputContent.Unknown(_, _) => updated
    JsonValue.Obj(complete)
  end toJson

  override def equals(that: Any): Boolean =
    that match
      case other: Output =>
        this.content == other.content && this.extensions == other.extensions
      case _ => false

  override def hashCode: Int = (content, extensions).hashCode

  override def toString: String = s"Output(${outputType.wireName})"
end Output

object Output:
  given CanEqual[Output, Output] = CanEqual.derived

  def create(content: OutputContent): Result[FormatError, Output] =
    content match
      case OutputContent.Stream(name, text) =>
        if JsonCodec.hasUnpairedSurrogate(name.value) then
          return NbInternals.invalid(JsonPath.Root.field("name"), "valid Unicode scalar string")
        if JsonCodec.hasUnpairedSurrogate(text) then
          return NbInternals.invalid(JsonPath.Root.field("text"), "valid Unicode scalar string")
      case OutputContent.Error(ename, evalue, traceback) =>
        if JsonCodec.hasUnpairedSurrogate(ename.value) then
          return NbInternals.invalid(JsonPath.Root.field("ename"), "valid Unicode scalar string")
        if JsonCodec.hasUnpairedSurrogate(evalue.value) then
          return NbInternals.invalid(JsonPath.Root.field("evalue"), "valid Unicode scalar string")
        var i = 0
        while i < traceback.size do
          if JsonCodec.hasUnpairedSurrogate(traceback(i)) then
            return NbInternals.invalid(
              JsonPath.Root.field("traceback").index(i),
              "valid Unicode scalar string"
            )
          i += 1
      case OutputContent.Unknown(ot, fields) =>
        if JsonCodec.hasUnpairedSurrogate(ot.value) then
          return NbInternals.invalid(
            JsonPath.Root.field("output_type"),
            "valid Unicode scalar string"
          )
        if fields.contains("output_type") then
          return Result.fail(
            FormatError.InvalidField(
              JsonPath.Root.field("output_type"),
              "output_type supplied separately"
            )
          )
      case OutputContent.DisplayData(_, _) | OutputContent.ExecuteResult(_, _, _) => ()
    end match
    val candidate = new Output(content, JsonObject.empty)
    NbInternals.outputAt(candidate.toJson, JsonPath.Root)
  end create

  def createKyo(content: OutputContent): Output < Abort[FormatError] =
    Abort.get(create(content))
end Output

/** Typed payload of a Jupyter v4 cell. */
enum CellContent derives CanEqual:
  case Markdown(source: String, attachments: Option[Attachments] = None)
  case Raw(source: String, attachments: Option[Attachments] = None)
  case Code(
      source: String,
      executionCount: Option[ExecutionCount] = None,
      outputs: Vector[Output] = Vector.empty
  )
  case Unknown(cellType: UnknownCellType, fields: JsonObject)

/** Immutable validated Jupyter v4 cell with MIME lookup capability. */
final class Cell private[nbformat] (
    val id: Option[CellId],
    val metadata: Metadata,
    val content: CellContent,
    val extensions: JsonObject
) extends MimeTyped:
  def cellType: String = content match
    case CellContent.Markdown(_, _) => "markdown"
    case CellContent.Raw(_, _) => "raw"
    case CellContent.Code(_, _, _) => "code"
    case CellContent.Unknown(ct, _) => ct.value

  def kind: CellKind = content match
    case CellContent.Code(_, _, _) => CellKind.Code
    case CellContent.Markdown(_, _) => CellKind.Markdown
    case CellContent.Raw(_, _) => CellKind.Raw
    case CellContent.Unknown(ct, _) => CellKind.Unknown(ct)

  def source: Option[String] = content match
    case CellContent.Markdown(s, _) => Some(s)
    case CellContent.Raw(s, _) => Some(s)
    case CellContent.Code(s, _, _) => Some(s)
    case CellContent.Unknown(_, _) => None

  def outputs: Vector[Output] = content match
    case CellContent.Code(_, _, outs) => outs
    case _ => Vector.empty

  /** Exact case-sensitive lookup across rich outputs (`display_data`/`execute_result`) and
    * attachments.
    */
  def hasMimeType(mimeType: MimeType): Boolean = content match
    case CellContent.Code(_, _, outs) =>
      outs.exists { out =>
        out.content match
          case OutputContent.DisplayData(data, _) => data.contains(mimeType)
          case OutputContent.ExecuteResult(data, _, _) => data.contains(mimeType)
          case _ => false
      }
    case CellContent.Markdown(_, Some(att)) =>
      att.entries.exists((_, data) => data.contains(mimeType))
    case CellContent.Raw(_, Some(att)) => att.entries.exists((_, data) => data.contains(mimeType))
    case _ => false

  /** View this cell through the format-independent `CellView` trait with `MimeTyped` capability. */
  def toCellView: CellView =
    val self = this
    new CellView:
      def kind: CellKind = self.kind
      def source: Option[String] = self.source
      override def metadata: Option[Metadata] = Some(self.metadata)
      override def mimeCapability: Option[MimeTyped] = Some(self)

  def toJson: JsonValue.Obj =
    val base = content match
      case CellContent.Unknown(_, fs) => fs.fields
      case _ => extensions.fields
    val withCommon = base
      .updated(ScalarString.unsafe("cell_type"), JsonValue.unsafeStr(cellType))
      .updated(ScalarString.unsafe("metadata"), metadata.toJson)
    val withId = id match
      case Some(cid) =>
        withCommon.updated(ScalarString.unsafe("id"), JsonValue.unsafeStr(cid.value))
      case None => withCommon
    val complete = content match
      case CellContent.Markdown(src, att) =>
        val s = withId.updated(ScalarString.unsafe("source"), JsonValue.unsafeStr(src))
        att.fold(s)(a => s.updated(ScalarString.unsafe("attachments"), a.toJson))
      case CellContent.Raw(src, att) =>
        val s = withId.updated(ScalarString.unsafe("source"), JsonValue.unsafeStr(src))
        att.fold(s)(a => s.updated(ScalarString.unsafe("attachments"), a.toJson))
      case CellContent.Code(src, ec, outs) =>
        withId
          .updated(ScalarString.unsafe("source"), JsonValue.unsafeStr(src))
          .updated(
            ScalarString.unsafe("execution_count"),
            ec.fold[JsonValue](JsonValue.Null)(_.toJson)
          )
          .updated(ScalarString.unsafe("outputs"), JsonValue.Arr(outs.map(_.toJson)))
      case CellContent.Unknown(_, _) => withId
    JsonValue.Obj(complete)
  end toJson

  override def equals(that: Any): Boolean =
    that match
      case other: Cell =>
        this.id == other.id &&
        this.metadata == other.metadata &&
        this.content == other.content &&
        this.extensions == other.extensions
      case _ => false

  override def hashCode: Int = (id, metadata, content, extensions).hashCode

  override def toString: String = s"Cell(type=$cellType, id=${id.map(_.value).getOrElse("none")})"
end Cell

object Cell:
  given CanEqual[Cell, Cell] = CanEqual.derived

  private val CommonCellKeys: Vector[String] = Vector("cell_type", "id", "metadata")

  def create(
      content: CellContent,
      id: Option[CellId] = None,
      metadata: Metadata = Metadata.empty
  ): Result[FormatError, Cell] =
    content match
      case CellContent.Markdown(src, _) =>
        if JsonCodec.hasUnpairedSurrogate(src) then
          return NbInternals.invalid(JsonPath.Root.field("source"), "valid Unicode scalar string")
      case CellContent.Raw(src, _) =>
        if JsonCodec.hasUnpairedSurrogate(src) then
          return NbInternals.invalid(JsonPath.Root.field("source"), "valid Unicode scalar string")
      case CellContent.Code(src, _, _) =>
        if JsonCodec.hasUnpairedSurrogate(src) then
          return NbInternals.invalid(JsonPath.Root.field("source"), "valid Unicode scalar string")
      case CellContent.Unknown(ct, fields) =>
        if JsonCodec.hasUnpairedSurrogate(ct.value) then
          return NbInternals.invalid(
            JsonPath.Root.field("cell_type"),
            "valid Unicode scalar string"
          )
        val kit = CommonCellKeys.iterator
        while kit.hasNext do
          val key = kit.next()
          if fields.contains(key) then
            return Result.fail(
              FormatError.InvalidField(
                JsonPath.Root.field(key),
                "common cell field supplied separately"
              )
            )
    end match
    val candidate = new Cell(id, metadata, content, JsonObject.empty)
    NbInternals.cellAt(candidate.toJson, JsonPath.Root, NbMinorVersion.V0)
  end create

  def createKyo(
      content: CellContent,
      id: Option[CellId] = None,
      metadata: Metadata = Metadata.empty
  ): Cell < Abort[FormatError] =
    Abort.get(create(content, id, metadata))
end Cell

/** Concrete Jupyter traversal node. */
enum NbNode extends Node[NbNode] derives CanEqual:
  case Notebook(notebook: moonrockz.lander.notebooks.nbformat.Notebook)
  case Cell(cell: moonrockz.lander.notebooks.nbformat.Cell)
  case Output(output: moonrockz.lander.notebooks.nbformat.Output)
  case Attachment(name: AttachmentName, data: MimeBundle)

  def children: Vector[NbNode] = this match
    case NbNode.Notebook(book) => book.cells.map(NbNode.Cell.apply)
    case NbNode.Cell(c) =>
      c.content match
        case CellContent.Code(_, _, outs) => outs.map(NbNode.Output.apply)
        case CellContent.Markdown(_, Some(att)) =>
          att.entries.map((n, d) => NbNode.Attachment(n, d))
        case CellContent.Raw(_, Some(att)) =>
          att.entries.map((n, d) => NbNode.Attachment(n, d))
        case _ => Vector.empty
    case NbNode.Output(_) | NbNode.Attachment(_, _) => Vector.empty

  def kind: NodeKind = this match
    case NbNode.Notebook(_) => NodeKind.Notebook
    case NbNode.Cell(c) => NodeKind.Cell(c.kind)
    case NbNode.Output(o) => NodeKind.Output(o.outputType)
    case NbNode.Attachment(name, _) => NodeKind.Attachment(name)

  override def source: Option[String] = this match
    case NbNode.Cell(c) => c.source
    case _ => None

  override def metadata: Option[Metadata] = this match
    case NbNode.Notebook(book) => Some(book.metadata)
    case NbNode.Cell(c) => Some(c.metadata)
    case NbNode.Output(o) =>
      o.content match
        case OutputContent.DisplayData(_, m) => Some(m)
        case OutputContent.ExecuteResult(_, m, _) => Some(m)
        case _ => None
    case NbNode.Attachment(_, _) => None

  def cursor: Cursor[NbNode] = Cursor.root(this)

  def at(path: NodePath): Option[NbNode] = Navigation.at(this, path)
end NbNode

/** Immutable Jupyter `nbformat` v4 document. */
final class Notebook private[nbformat] (
    val minor: NbMinorVersion,
    val metadata: Metadata,
    val cells: Vector[Cell],
    val extensions: JsonObject
):
  def nbformat: NbMajorVersion = NbMajorVersion.V4

  def nbformatMinor: NbMinorVersion = minor

  def cell(index: CellIndex): Option[Cell] = cellAt(index.value)

  def cellAt(index: Int): Option[Cell] =
    if index >= 0 && index < cells.size then Some(cells(index)) else None

  def cellById(id: CellId): Option[Cell] =
    cells.find(_.id.contains(id))

  def cellsByMimeType(mimeType: MimeType): Vector[Cell] =
    Navigation.cellsByMimeType(cells, mimeType)

  def root: NbNode = NbNode.Notebook(this)

  def cursor: Cursor[NbNode] = Cursor.root(root)

  def fold[A](init: A)(f: (A, Cursor[NbNode]) => A): A =
    Navigation.fold(root, init)(f)

  def toJson: JsonValue.Obj =
    val fields = extensions.fields
      .updated(ScalarString.unsafe("nbformat"), JsonValue.fromInt(4))
      .updated(ScalarString.unsafe("nbformat_minor"), JsonValue.fromInt(minor.value))
      .updated(ScalarString.unsafe("metadata"), metadata.toJson)
      .updated(ScalarString.unsafe("cells"), JsonValue.Arr(cells.map(_.toJson)))
    JsonValue.Obj(fields)

  def render: String = toJson.render

  override def equals(that: Any): Boolean =
    that match
      case other: Notebook =>
        this.minor == other.minor &&
        this.metadata == other.metadata &&
        this.cells == other.cells &&
        this.extensions == other.extensions
      case _ => false

  override def hashCode: Int = (minor, metadata, cells, extensions).hashCode

  override def toString: String =
    s"Notebook(v4.${minor.value}, cells=${cells.size})"
end Notebook

object Notebook:
  given CanEqual[Notebook, Notebook] = CanEqual.derived

  def create(
      cells: Vector[Cell],
      minor: NbMinorVersion = NbMinorVersion.V5,
      metadata: Metadata = Metadata.empty
  ): Result[FormatError, Notebook] =
    for
      _ <- NbInternals.validateNotebookMetadata(metadata, JsonPath.Root.field("metadata"))
      _ <- NbInternals.validateCells(cells, minor)
    yield new Notebook(minor, metadata, cells, JsonObject.empty)

  def createKyo(
      cells: Vector[Cell],
      minor: NbMinorVersion = NbMinorVersion.V5,
      metadata: Metadata = Metadata.empty
  ): Notebook < Abort[FormatError] =
    Abort.get(create(cells, minor, metadata))
end Notebook

/** Top-level `nbformat` v4 parsing and traversal entrypoints. */
object NbFormat:
  private val NotebookReservedKeys: Set[String] =
    Set("nbformat", "nbformat_minor", "metadata", "cells")

  def parse(
      source: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[FormatError, Notebook] =
    JsonValue
      .parse(source, limits)
      .mapFailure(err => FormatError.InvalidJson(err.message))
      .flatMap(fromJson)

  def parseKyo(
      source: String,
      limits: JsonLimits = JsonLimits.Default
  ): Notebook < Abort[FormatError] =
    Abort.get(parse(source, limits))

  def fromJson(value: JsonValue): Result[FormatError, Notebook] =
    for
      obj <- NbInternals.objectAt(value, JsonPath.Root)
      majorVal <- NbInternals.field(obj, "nbformat", JsonPath.Root)
      major <- NbInternals.integerAt(majorVal, JsonPath.Root.field("nbformat"))
      minorVal <- NbInternals.field(obj, "nbformat_minor", JsonPath.Root)
      minorRaw <- NbInternals.integerAt(minorVal, JsonPath.Root.field("nbformat_minor"))
      minor <-
        if major != 4 then
          Result.fail(
            FormatError.UnsupportedVersion(NbMajorVersion.of(major), RawMinorVersion.of(minorRaw))
          )
        else Result.succeed(NbMinorVersion.unsafe(minorRaw))
      metaVal <- NbInternals.field(obj, "metadata", JsonPath.Root)
      metadata <- NbInternals.metadataAt(metaVal, JsonPath.Root.field("metadata"))
      _ <- NbInternals.validateNotebookMetadata(metadata, JsonPath.Root.field("metadata"))
      cellsVal <- NbInternals.field(obj, "cells", JsonPath.Root)
      rawCells <- NbInternals.arrayAt(cellsVal, JsonPath.Root.field("cells"))
      cells <- NbInternals.parseCells(rawCells, minor)
      _ <- NbInternals.validateCells(cells, minor)
    yield new Notebook(
      minor,
      metadata,
      cells,
      NbInternals.remaining(obj, NotebookReservedKeys)
    )

  def fromJsonKyo(value: JsonValue): Notebook < Abort[FormatError] =
    Abort.get(fromJson(value))

  def walkCursor(
      root: NbNode
  )(enter: Cursor[NbNode] => Control, leave: Cursor[NbNode] => Unit = _ => ()): Unit =
    Navigation.walkCursor(root)(enter, leave)

  def walk(
      root: NbNode
  )(enter: NbNode => Control, leave: NbNode => Unit = _ => ()): Unit =
    Navigation.walk(root)(enter, leave)
end NbFormat

private[nbformat] object NbInternals:
  def invalid[A](path: JsonPath, expected: String): Result[FormatError, A] =
    Result.fail(FormatError.InvalidField(path, expected))

  def objectAt(value: JsonValue, path: JsonPath): Result[FormatError, JsonObject] =
    value match
      case JsonValue.Obj(fields) => Result.succeed(new JsonObject(fields))
      case _ => invalid(path, "object")

  def metadataAt(value: JsonValue, path: JsonPath): Result[FormatError, Metadata] =
    Metadata.fromJson(value) match
      case Result.Success(m) => Result.succeed(m)
      case Result.Failure(MetadataError.ExpectedObject) => invalid(path, "object")
      case Result.Failure(err) => invalid(path, err.message)
      case Result.Panic(ex) => Result.Panic(ex)

  def field(obj: JsonObject, key: String, path: JsonPath): Result[FormatError, JsonValue] =
    obj.get(key) match
      case Some(v) => Result.succeed(v)
      case None => invalid(path.field(key), "required field")

  def stringAt(value: JsonValue, path: JsonPath): Result[FormatError, String] =
    value match
      case JsonValue.Str(s) => Result.succeed(s.value)
      case _ => invalid(path, "string")

  def arrayAt(value: JsonValue, path: JsonPath): Result[FormatError, Vector[JsonValue]] =
    value match
      case JsonValue.Arr(items) => Result.succeed(items)
      case _ => invalid(path, "array")

  def stringsAt(value: JsonValue, path: JsonPath): Result[FormatError, Vector[String]] =
    arrayAt(value, path).flatMap { items =>
      val out = Vector.newBuilder[String]
      var i = 0
      while i < items.size do
        stringAt(items(i), path.index(i)) match
          case Result.Success(s) => out += s
          case Result.Failure(err) => return Result.fail(err)
          case Result.Panic(ex) => return Result.Panic(ex)
        i += 1
      Result.succeed(out.result())
    }

  def multiline(value: JsonValue, path: JsonPath): Result[FormatError, String] =
    value match
      case JsonValue.Str(_) => stringAt(value, path)
      case JsonValue.Arr(_) => stringsAt(value, path).map(_.mkString)
      case _ => invalid(path, "string or array of strings")

  def integerAt(value: JsonValue, path: JsonPath): Result[FormatError, Int] =
    value match
      case JsonValue.Num(n) =>
        n.toExactNonNegativeInt match
          case Some(i) => Result.succeed(i)
          case None => invalid(path, "nonnegative 32-bit integer")
      case _ => invalid(path, "nonnegative 32-bit integer")

  def countAt(value: JsonValue, path: JsonPath): Result[FormatError, ExecutionCount] =
    value match
      case JsonValue.Num(n) if n.isNonNegativeInteger && n.toFiniteDouble.isDefined =>
        Result.succeed(new ExecutionCount(n))
      case _ => invalid(path, "nonnegative integer")

  def optionalCount(obj: JsonObject, path: JsonPath): Result[FormatError, Option[ExecutionCount]] =
    field(obj, "execution_count", path).flatMap {
      case JsonValue.Null => Result.succeed(None)
      case other => countAt(other, path.field("execution_count")).map(Some.apply)
    }

  def cellIdAt(value: JsonValue, path: JsonPath): Result[FormatError, CellId] =
    stringAt(value, path).flatMap { raw =>
      val expected = "cell ID of 1 to 64 ASCII letters, digits, '-' or '_'"
      if raw.length < 1 || raw.length > 64 then invalid(path, expected)
      else
        var i = 0
        while i < raw.length do
          val c = raw.charAt(i)
          val ok =
            (c >= 'A' && c <= 'Z') ||
              (c >= 'a' && c <= 'z') ||
              (c >= '0' && c <= '9') ||
              c == '-' ||
              c == '_'
          if !ok then return invalid(path, expected)
          i += 1
        Result.succeed(CellId.unsafe(raw))
    }

  def mimeAt(value: JsonValue, path: JsonPath): Result[FormatError, MimeBundle] =
    objectAt(value, path).flatMap { obj =>
      val builder = ListMap.newBuilder[ScalarString, JsonValue]
      val it = obj.fields.iterator
      while it.hasNext do
        val (k, item) = it.next()
        if MimeType.of(k.value).isJsonMime then builder += (k -> item)
        else
          multiline(item, path.field(k.value)) match
            case Result.Success(s) => builder += (k -> JsonValue.unsafeStr(s))
            case Result.Failure(err) => return Result.fail(err)
            case Result.Panic(ex) => return Result.Panic(ex)
      Result.succeed(new MimeBundle(new JsonObject(builder.result())))
    }

  def attachmentsAt(value: JsonValue, path: JsonPath): Result[FormatError, Attachments] =
    objectAt(value, path).flatMap { obj =>
      val buf = mutable.ArrayBuffer.empty[(AttachmentName, MimeBundle)]
      val it = obj.fields.iterator
      while it.hasNext do
        val (name, bundleVal) = it.next()
        mimeAt(bundleVal, path.field(name.value)) match
          case Result.Success(bundle) => buf += (AttachmentName.of(name.value) -> bundle)
          case Result.Failure(err) => return Result.fail(err)
          case Result.Panic(ex) => return Result.Panic(ex)
      val sorted = buf.sortBy(_._1)(using summon[Ordering[AttachmentName]]).toVector
      Result.succeed(new Attachments(sorted))
    }

  def remaining(obj: JsonObject, keys: Set[String]): JsonObject =
    new JsonObject(obj.fields.filterNot((k, _) => keys.contains(k.value)))

  private[nbformat] enum ExpectedJsonType(val label: String):
    case Str extends ExpectedJsonType("string")
    case Bool extends ExpectedJsonType("boolean")
    case Obj extends ExpectedJsonType("object")
    case Arr extends ExpectedJsonType("array")

  def optionalType(
      obj: JsonObject,
      key: String,
      expected: ExpectedJsonType,
      path: JsonPath
  ): Result[FormatError, Unit] =
    obj.get(key) match
      case None => Result.succeed(())
      case Some(v) =>
        val valid = (expected, v) match
          case (ExpectedJsonType.Str, JsonValue.Str(_)) => true
          case (ExpectedJsonType.Bool, JsonValue.Bool(_)) => true
          case (ExpectedJsonType.Obj, JsonValue.Obj(_)) => true
          case (ExpectedJsonType.Arr, JsonValue.Arr(_)) => true
          case _ => false
        if valid then Result.succeed(())
        else invalid(path.field(key), expected.label)

  def validateNotebookMetadata(metadata: Metadata, path: JsonPath): Result[FormatError, Unit] =
    val obj = new JsonObject(metadata.fields)
    val kernelMetaKeys = Vector("kernelspec", "language_info", "kernel_info")
    var ki = 0
    while ki < kernelMetaKeys.size do
      val key = kernelMetaKeys(ki)
      obj.get(key) match
        case None => ()
        case Some(value) =>
          val nestedPath = path.field(key)
          val nestedObj = objectAt(value, nestedPath) match
            case Result.Success(o) => o
            case Result.Failure(err) => return Result.fail(err)
            case Result.Panic(ex) => return Result.Panic(ex)
          field(nestedObj, "name", nestedPath).flatMap(stringAt(_, nestedPath.field("name"))) match
            case Result.Failure(err) => return Result.fail(err)
            case Result.Panic(ex) => return Result.Panic(ex)
            case _ => ()
          if key == "kernelspec" then
            field(nestedObj, "display_name", nestedPath)
              .flatMap(stringAt(_, nestedPath.field("display_name"))) match
              case Result.Failure(err) => return Result.fail(err)
              case Result.Panic(ex) => return Result.Panic(ex)
              case _ => ()
          if key == "language_info" then
            val optStrings = Vector("file_extension", "mimetype", "pygments_lexer", "version")
            var si = 0
            while si < optStrings.size do
              optionalType(nestedObj, optStrings(si), ExpectedJsonType.Str, nestedPath) match
                case Result.Success(_) => ()
                case Result.Failure(err) => return Result.fail(err)
                case Result.Panic(ex) => return Result.Panic(ex)
              si += 1
            nestedObj.get("codemirror_mode") match
              case None | Some(JsonValue.Str(_)) | Some(JsonValue.Obj(_)) => ()
              case Some(_) =>
                return invalid(nestedPath.field("codemirror_mode"), "string or object")
      end match
      ki += 1
    end while

    optionalType(obj, "title", ExpectedJsonType.Str, path) match
      case Result.Success(_) => ()
      case Result.Failure(err) => return Result.fail(err)
      case Result.Panic(ex) => return Result.Panic(ex)

    obj.get("orig_nbformat") match
      case None => ()
      case Some(v) =>
        integerAt(v, path.field("orig_nbformat")) match
          case Result.Success(n) if n >= 1 => ()
          case Result.Success(_) =>
            return invalid(path.field("orig_nbformat"), "positive integer")
          case Result.Failure(err) => return Result.fail(err)
          case Result.Panic(ex) => return Result.Panic(ex)

    obj.get("authors") match
      case None => ()
      case Some(v) =>
        val authors = arrayAt(v, path.field("authors")) match
          case Result.Success(a) => a
          case Result.Failure(err) => return Result.fail(err)
          case Result.Panic(ex) => return Result.Panic(ex)
        var ai = 0
        while ai < authors.size do
          val authorPath = path.field("authors").index(ai)
          val authorObj = objectAt(authors(ai), authorPath) match
            case Result.Success(o) => o
            case Result.Failure(err) => return Result.fail(err)
            case Result.Panic(ex) => return Result.Panic(ex)
          field(authorObj, "name", authorPath).flatMap(stringAt(_, authorPath.field("name"))) match
            case Result.Failure(err) => return Result.fail(err)
            case Result.Panic(ex) => return Result.Panic(ex)
            case _ => ()
          ai += 1
    end match

    Result.succeed(())
  end validateNotebookMetadata

  def validateCellMetadata(
      metadata: Metadata,
      kind: CellKind,
      path: JsonPath
  ): Result[FormatError, Unit] =
    val obj = new JsonObject(metadata.fields)
    val boolKeys = Vector("deletable", "editable")
    var bi = 0
    while bi < boolKeys.size do
      optionalType(obj, boolKeys(bi), ExpectedJsonType.Bool, path) match
        case Result.Success(_) => ()
        case Result.Failure(err) => return Result.fail(err)
        case Result.Panic(ex) => return Result.Panic(ex)
      bi += 1

    obj.get("name") match
      case None => ()
      case Some(v) =>
        stringAt(v, path.field("name")) match
          case Result.Success(s) if s.nonEmpty => ()
          case Result.Success(_) => return invalid(path.field("name"), "nonempty cell name")
          case Result.Failure(err) => return Result.fail(err)
          case Result.Panic(ex) => return Result.Panic(ex)

    obj.get("tags") match
      case None => ()
      case Some(v) =>
        val tags = stringsAt(v, path.field("tags")) match
          case Result.Success(ts) => ts
          case Result.Failure(err) => return Result.fail(err)
          case Result.Panic(ex) => return Result.Panic(ex)
        val seen = mutable.HashSet.empty[String]
        var ti = 0
        while ti < tags.size do
          val tag = tags(ti)
          if tag.isEmpty || tag.contains(",") || !seen.add(tag) then
            return invalid(path.field("tags").index(ti), "unique nonempty tag without commas")
          ti += 1

    obj.get("jupyter") match
      case None => ()
      case Some(v) =>
        val jPath = path.field("jupyter")
        val jObj = objectAt(v, jPath) match
          case Result.Success(o) => o
          case Result.Failure(err) => return Result.fail(err)
          case Result.Panic(ex) => return Result.Panic(ex)
        optionalType(jObj, "source_hidden", ExpectedJsonType.Bool, jPath) match
          case Result.Success(_) => ()
          case Result.Failure(err) => return Result.fail(err)
          case Result.Panic(ex) => return Result.Panic(ex)
        optionalType(jObj, "outputs_hidden", ExpectedJsonType.Bool, jPath) match
          case Result.Success(_) => ()
          case Result.Failure(err) => return Result.fail(err)
          case Result.Panic(ex) => return Result.Panic(ex)
    end match

    if kind == CellKind.Raw then
      optionalType(obj, "format", ExpectedJsonType.Str, path) match
        case Result.Success(_) => ()
        case Result.Failure(err) => return Result.fail(err)
        case Result.Panic(ex) => return Result.Panic(ex)

    if kind == CellKind.Code then
      optionalType(obj, "collapsed", ExpectedJsonType.Bool, path) match
        case Result.Success(_) => ()
        case Result.Failure(err) => return Result.fail(err)
        case Result.Panic(ex) => return Result.Panic(ex)
      obj.get("scrolled") match
        case None | Some(JsonValue.Bool(_)) => ()
        case Some(JsonValue.Str(s)) if s.value == "auto" => ()
        case Some(_) => return invalid(path.field("scrolled"), "boolean or 'auto'")
      obj.get("execution") match
        case None => ()
        case Some(v) =>
          val execPath = path.field("execution")
          val execObj = objectAt(v, execPath) match
            case Result.Success(o) => o
            case Result.Failure(err) => return Result.fail(err)
            case Result.Panic(ex) => return Result.Panic(ex)
          val eit = execObj.fields.iterator
          while eit.hasNext do
            val (ek, ev) = eit.next()
            stringAt(ev, execPath.field(ek.value)) match
              case Result.Success(_) => ()
              case Result.Failure(err) => return Result.fail(err)
              case Result.Panic(ex) => return Result.Panic(ex)
      end match
    end if

    Result.succeed(())
  end validateCellMetadata

  def validateCells(cells: Vector[Cell], minor: NbMinorVersion): Result[FormatError, Unit] =
    val ids = mutable.HashSet.empty[CellId]
    val names = mutable.HashSet.empty[String]
    var i = 0
    while i < cells.size do
      val c = cells(i)
      c.id match
        case Some(id) =>
          if !ids.add(id) then return Result.fail(FormatError.DuplicateCellId(id))
        case None if minor.requiresCellIds =>
          return invalid(
            JsonPath.Root.field("cells").index(i).field("id"),
            "required cell ID in nbformat 4.5 and later"
          )
        case None => ()
      c.metadata.get("name") match
        case Some(JsonValue.Str(name)) =>
          if !names.add(name.value) then
            return Result.fail(FormatError.DuplicateCellName(CellName.unsafe(name.value)))
        case _ => ()
      i += 1
    end while
    Result.succeed(())
  end validateCells

  def parseCells(
      rawCells: Vector[JsonValue],
      minor: NbMinorVersion
  ): Result[FormatError, Vector[Cell]] =
    val out = Vector.newBuilder[Cell]
    var i = 0
    while i < rawCells.size do
      cellAt(rawCells(i), JsonPath.Root.field("cells").index(i), minor) match
        case Result.Success(c) => out += c
        case Result.Failure(err) => return Result.fail(err)
        case Result.Panic(ex) => return Result.Panic(ex)
      i += 1
    Result.succeed(out.result())

  def cellAt(value: JsonValue, path: JsonPath, minor: NbMinorVersion): Result[FormatError, Cell] =
    for
      obj <- objectAt(value, path)
      kindVal <- field(obj, "cell_type", path)
      kindStr <- stringAt(kindVal, path.field("cell_type"))
      cellKind = kindStr match
        case "markdown" => CellKind.Markdown
        case "raw" => CellKind.Raw
        case "code" => CellKind.Code
        case other => CellKind.Unknown(UnknownCellType.unsafe(other))
      id <- obj.get("id") match
        case Some(idVal) => cellIdAt(idVal, path.field("id")).map(Some.apply)
        case None if minor.requiresCellIds =>
          invalid(path.field("id"), "required cell ID in nbformat 4.5 and later")
        case None => Result.succeed(None)
      metaVal <- field(obj, "metadata", path)
      metadata <- metadataAt(metaVal, path.field("metadata"))
      _ <- validateCellMetadata(metadata, cellKind, path.field("metadata"))
      pair <- cellKind match
        case CellKind.Markdown | CellKind.Raw =>
          for
            srcVal <- field(obj, "source", path)
            src <- multiline(srcVal, path.field("source"))
            att <- obj.get("attachments") match
              case Some(av) => attachmentsAt(av, path.field("attachments")).map(Some.apply)
              case None => Result.succeed(None)
          yield
            val content =
              if cellKind == CellKind.Markdown then CellContent.Markdown(src, att)
              else CellContent.Raw(src, att)
            val ext = remaining(obj, Set("cell_type", "id", "metadata", "source", "attachments"))
            (content, ext)
        case CellKind.Code =>
          for
            srcVal <- field(obj, "source", path)
            src <- multiline(srcVal, path.field("source"))
            ec <- optionalCount(obj, path)
            outsVal <- field(obj, "outputs", path)
            rawOuts <- arrayAt(outsVal, path.field("outputs"))
            outs <- parseOutputs(rawOuts, path.field("outputs"))
          yield
            val content = CellContent.Code(src, ec, outs)
            val ext = remaining(
              obj,
              Set("cell_type", "id", "metadata", "source", "execution_count", "outputs")
            )
            (content, ext)
        case CellKind.Unknown(ct) =>
          val content =
            CellContent.Unknown(ct, remaining(obj, Set("cell_type", "id", "metadata")))
          Result.succeed((content, JsonObject.empty))
    yield new Cell(id, metadata, pair._1, pair._2)

  def parseOutputs(
      rawOutputs: Vector[JsonValue],
      path: JsonPath
  ): Result[FormatError, Vector[Output]] =
    val out = Vector.newBuilder[Output]
    var i = 0
    while i < rawOutputs.size do
      outputAt(rawOutputs(i), path.index(i)) match
        case Result.Success(o) => out += o
        case Result.Failure(err) => return Result.fail(err)
        case Result.Panic(ex) => return Result.Panic(ex)
      i += 1
    Result.succeed(out.result())

  def outputAt(value: JsonValue, path: JsonPath): Result[FormatError, Output] =
    for
      obj <- objectAt(value, path)
      kindVal <- field(obj, "output_type", path)
      kind <- stringAt(kindVal, path.field("output_type"))
      pair <- kind match
        case "stream" =>
          for
            nameVal <- field(obj, "name", path)
            name <- stringAt(nameVal, path.field("name"))
            textVal <- field(obj, "text", path)
            text <- multiline(textVal, path.field("text"))
          yield
            val content = OutputContent.Stream(StreamName.of(name), text)
            val ext = remaining(obj, Set("output_type", "name", "text"))
            (content, ext)
        case "display_data" | "execute_result" =>
          for
            dataVal <- field(obj, "data", path)
            data <- mimeAt(dataVal, path.field("data"))
            metaVal <- field(obj, "metadata", path)
            metadata <- metadataAt(metaVal, path.field("metadata"))
            _ <- optionalType(
              new JsonObject(metadata.fields),
              "isolated",
              ExpectedJsonType.Bool,
              path.field("metadata")
            )
            res <-
              if kind == "display_data" then
                val content = OutputContent.DisplayData(data, metadata)
                val ext = remaining(obj, Set("output_type", "data", "metadata"))
                Result.succeed((content, ext))
              else
                optionalCount(obj, path).map { ec =>
                  val content = OutputContent.ExecuteResult(data, metadata, ec)
                  val ext =
                    remaining(obj, Set("output_type", "data", "metadata", "execution_count"))
                  (content, ext)
                }
          yield res
        case "error" =>
          for
            enameVal <- field(obj, "ename", path)
            ename <- stringAt(enameVal, path.field("ename"))
            evalueVal <- field(obj, "evalue", path)
            evalue <- stringAt(evalueVal, path.field("evalue"))
            tbVal <- field(obj, "traceback", path)
            tb <- stringsAt(tbVal, path.field("traceback"))
          yield
            val content = OutputContent.Error(ErrorName.of(ename), ErrorValue.of(evalue), tb)
            val ext = remaining(obj, Set("output_type", "ename", "evalue", "traceback"))
            (content, ext)
        case other =>
          val content = OutputContent.Unknown(
            UnknownOutputType.unsafe(other),
            remaining(obj, Set("output_type"))
          )
          Result.succeed((content, JsonObject.empty))
    yield new Output(pair._1, pair._2)
end NbInternals
