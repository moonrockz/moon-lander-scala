package moonrockz.lander.notebooks

import kyo.{<, Abort, Chunk, Result, Structure}
import scala.collection.immutable.ListMap
import scala.collection.mutable

/** Non-empty immutable sequence guaranteeing at least one element by construction. */
final case class NonEmptyChunk[+A](head: A, tail: Chunk[A]) derives CanEqual:
  def toChunk: Chunk[A] = Chunk.from(head +: tail.toVector)
  def toVector: Vector[A] = head +: tail.toVector
  def size: Int = 1 + tail.size

object NonEmptyChunk:
  def one[A](head: A): NonEmptyChunk[A] = NonEmptyChunk(head, Chunk.empty)

  def of[A](head: A, tail: A*): NonEmptyChunk[A] =
    NonEmptyChunk(head, Chunk.from(tail))

  def fromVector[A](values: Vector[A]): Option[NonEmptyChunk[A]] =
    if values.isEmpty then None
    else Some(NonEmptyChunk(values.head, Chunk.from(values.tail)))

/** Zero-based non-negative cell position in a notebook. */
opaque type CellIndex = Int
object CellIndex:
  val Zero: CellIndex = 0

  def parse(value: Int): Result[String, CellIndex] =
    if value >= 0 then Result.succeed(value)
    else Result.fail(s"cell index must be non-negative: $value")

  private[notebooks] def unsafe(value: Int): CellIndex = value

  given CanEqual[CellIndex, CellIndex] = CanEqual.derived

  extension (self: CellIndex)
    def value: Int = self
    def next: CellIndex = self + 1

/** One-based positive line number in normalized cell or document source. */
opaque type LineNumber = Int
object LineNumber:
  val First: LineNumber = 1

  def parse(value: Int): Result[String, LineNumber] =
    if value >= 1 then Result.succeed(value)
    else Result.fail(s"line number must be positive: $value")

  private[notebooks] def unsafe(value: Int): LineNumber = value

  given CanEqual[LineNumber, LineNumber] = CanEqual.derived

  extension (self: LineNumber) def value: Int = self

/** Logical JSON path (e.g., `$`, `$.cells[0].metadata.vfs`) used in structured diagnostics. */
opaque type JsonPath = String
object JsonPath:
  val Root: JsonPath = "$"

  def parse(raw: String): Result[String, JsonPath] =
    if raw.startsWith("$") then Result.succeed(raw)
    else Result.fail(s"JSON path must start with '$$': '$raw'")

  given CanEqual[JsonPath, JsonPath] = CanEqual.derived

  extension (self: JsonPath)
    def value: String = self
    def field(name: String): JsonPath = s"$self.$name"
    def index(i: Int): JsonPath = s"$self[$i]"

/** Exact, case-sensitive MIME key (e.g. `text/plain`, `application/json`). */
opaque type MimeType = String
object MimeType:
  val TextPlain: MimeType = "text/plain"
  val TextHtml: MimeType = "text/html"
  val TextMarkdown: MimeType = "text/markdown"
  val ApplicationJson: MimeType = "application/json"

  def of(raw: String): MimeType = raw

  given CanEqual[MimeType, MimeType] = CanEqual.derived

  extension (self: MimeType)
    def value: String = self
    def isJsonMime: Boolean = self == "application/json" || self.endsWith("+json")

/** Attachment filename key in a Jupyter Markdown or raw cell. */
opaque type AttachmentName = String
object AttachmentName:
  def of(raw: String): AttachmentName = raw

  given CanEqual[AttachmentName, AttachmentName] = CanEqual.derived
  given Ordering[AttachmentName] = Ordering.String

  extension (self: AttachmentName) def value: String = self

/** Command token after `#!` up to the first space or tab. */
opaque type DirectiveName = String
object DirectiveName:
  def parse(raw: String): Result[String, DirectiveName] =
    if raw.exists(c => c == ' ' || c == '\t' || c == '\n' || c == '\r') then
      Result.fail(s"directive name must not contain whitespace: '$raw'")
    else Result.succeed(raw)

  private[notebooks] def unsafe(raw: String): DirectiveName = raw

  given CanEqual[DirectiveName, DirectiveName] = CanEqual.derived

  extension (self: DirectiveName) def value: String = self

/** Unrecognized notebook cell type (distinct from `markdown`, `raw`, and `code`). */
opaque type UnknownCellType = String
object UnknownCellType:
  private val Reserved: Set[String] = Set("markdown", "raw", "code")

  def parse(raw: String): Result[String, UnknownCellType] =
    if Reserved.contains(raw) then Result.fail(s"unrecognized cell type required, got '$raw'")
    else Result.succeed(raw)

  private[notebooks] def unsafe(raw: String): UnknownCellType = raw

  given CanEqual[UnknownCellType, UnknownCellType] = CanEqual.derived

  extension (self: UnknownCellType) def value: String = self

/** Unrecognized Jupyter output type (distinct from `stream`, `display_data`, `execute_result`,
  * `error`).
  */
opaque type UnknownOutputType = String
object UnknownOutputType:
  private val Reserved: Set[String] = Set("stream", "display_data", "execute_result", "error")

  def parse(raw: String): Result[String, UnknownOutputType] =
    if Reserved.contains(raw) then Result.fail(s"unrecognized output type required, got '$raw'")
    else Result.succeed(raw)

  private[notebooks] def unsafe(raw: String): UnknownOutputType = raw

  given CanEqual[UnknownOutputType, UnknownOutputType] = CanEqual.derived

  extension (self: UnknownOutputType) def value: String = self

/** Wire-format discriminator of a Jupyter output node. */
enum OutputType derives CanEqual:
  case Stream
  case DisplayData
  case ExecuteResult
  case Error
  case Unknown(raw: UnknownOutputType)

  def wireName: String = this match
    case Stream => "stream"
    case DisplayData => "display_data"
    case ExecuteResult => "execute_result"
    case Error => "error"
    case Unknown(raw) => raw.value

/** Named stream identifier for Jupyter `stream` outputs (`stdout`, `stderr`, or custom). */
opaque type StreamName = String
object StreamName:
  val Stdout: StreamName = "stdout"
  val Stderr: StreamName = "stderr"

  def of(raw: String): StreamName = raw

  given CanEqual[StreamName, StreamName] = CanEqual.derived

  extension (self: StreamName) def value: String = self

/** Exception class/type name in a Jupyter `error` output. */
opaque type ErrorName = String
object ErrorName:
  def of(raw: String): ErrorName = raw

  given CanEqual[ErrorName, ErrorName] = CanEqual.derived

  extension (self: ErrorName) def value: String = self

/** Exception message value in a Jupyter `error` output. */
opaque type ErrorValue = String
object ErrorValue:
  def of(raw: String): ErrorValue = raw

  given CanEqual[ErrorValue, ErrorValue] = CanEqual.derived

  extension (self: ErrorValue) def value: String = self

/** Validated non-empty Jupyter cell `metadata.name`. */
opaque type CellName = String
object CellName:
  def parse(raw: String): Result[String, CellName] =
    if raw.isEmpty then Result.fail("nonempty cell name")
    else Result.succeed(raw)

  private[notebooks] def unsafe(raw: String): CellName = raw

  given CanEqual[CellName, CellName] = CanEqual.derived

  extension (self: CellName) def value: String = self

/** Major version number reported by an `nbformat` document. */
opaque type NbMajorVersion = Int
object NbMajorVersion:
  val V4: NbMajorVersion = 4
  def of(raw: Int): NbMajorVersion = raw

  given CanEqual[NbMajorVersion, NbMajorVersion] = CanEqual.derived

  extension (self: NbMajorVersion) def value: Int = self

/** Validated non-negative `nbformat_minor` version number (default `5` for v4.5). */
opaque type NbMinorVersion = Int
object NbMinorVersion:
  val V0: NbMinorVersion = 0
  val V4: NbMinorVersion = 4
  val V5: NbMinorVersion = 5

  def parse(raw: Int): Result[String, NbMinorVersion] =
    if raw >= 0 then Result.succeed(raw)
    else Result.fail(s"minor version must be non-negative: $raw")

  private[notebooks] def unsafe(raw: Int): NbMinorVersion = raw

  given CanEqual[NbMinorVersion, NbMinorVersion] = CanEqual.derived

  extension (self: NbMinorVersion)
    def value: Int = self
    def requiresCellIds: Boolean = self >= 5
end NbMinorVersion

/** Unvalidated minor version reported in `UnsupportedVersion` diagnostics. */
opaque type RawMinorVersion = Int
object RawMinorVersion:
  def of(raw: Int): RawMinorVersion = raw

  given CanEqual[RawMinorVersion, RawMinorVersion] = CanEqual.derived

  extension (self: RawMinorVersion) def value: Int = self

/** A metadata shape or format-conversion failure. */
enum MetadataError derives CanEqual:
  case ExpectedObject
  case InvalidKey(detail: String)
  case NotJson(path: JsonPath, reason: String)

  def message: String = this match
    case ExpectedObject => "metadata must be a JSON object"
    case InvalidKey(detail) => detail
    case NotJson(path, reason) => s"${path.value}: $reason"

/** Immutable JSON-object metadata with unique top-level field names. */
final class Metadata private[notebooks] (
    private[notebooks] val fields: ListMap[String, JsonValue]
):
  def get(key: String): Option[JsonValue] = fields.get(key)

  def keys: Vector[String] = fields.keysIterator.toVector

  def isEmpty: Boolean = fields.isEmpty

  def nonEmpty: Boolean = fields.nonEmpty

  def toJson: JsonValue.Obj = JsonValue.Obj(fields)

  def toStructureValue(
      limits: JsonLimits = JsonLimits.Default
  ): Result[MetadataError, Structure.Value] =
    toJson
      .toStructureValue(limits)
      .mapFailure(err => MetadataError.NotJson(JsonPath.Root, err.message))

  override def equals(that: Any): Boolean =
    that match
      case other: Metadata => this.fields == other.fields
      case _ => false

  override def hashCode: Int = fields.hashCode

  override def toString: String = s"Metadata(${toJson.render})"
end Metadata

object Metadata:
  given CanEqual[Metadata, Metadata] = CanEqual.derived

  val empty: Metadata = new Metadata(ListMap.empty)

  def fromJson(value: JsonValue): Result[MetadataError, Metadata] =
    value match
      case JsonValue.Obj(fields) =>
        validateNoUnpairedSurrogates(value, JsonPath.Root).map(_ => new Metadata(fields))
      case _ => Result.fail(MetadataError.ExpectedObject)

  def fromObject(obj: JsonValue.Obj): Metadata =
    new Metadata(obj.fields)

  def of(entries: (String, JsonValue)*): Result[MetadataError, Metadata] =
    val builder = ListMap.newBuilder[String, JsonValue]
    val seen = mutable.HashSet.empty[String]
    val it = entries.iterator
    while it.hasNext do
      val (k, v) = it.next()
      if JsonCodec.hasUnpairedSurrogate(k) then
        return Result.fail(MetadataError.InvalidKey(s"unpaired surrogate in metadata key"))
      if !seen.add(k) then
        return Result.fail(MetadataError.InvalidKey(s"duplicate metadata field: $k"))
      validateNoUnpairedSurrogates(v, JsonPath.Root.field(k)) match
        case Result.Failure(err) => return Result.fail(err)
        case Result.Panic(ex) => return Result.Panic(ex)
        case _ => ()
      builder += (k -> v)
    Result.succeed(new Metadata(builder.result()))
  end of

  private[notebooks] def validateNoUnpairedSurrogates(
      root: JsonValue,
      rootPath: JsonPath
  ): Result[MetadataError, Unit] =
    val stack = mutable.ArrayBuffer[(JsonValue, JsonPath)](root -> rootPath)
    while stack.nonEmpty do
      val (v, path) = stack.remove(stack.size - 1)
      v match
        case JsonValue.Str(s) if JsonCodec.hasUnpairedSurrogate(s) =>
          return Result.fail(MetadataError.NotJson(path, "unpaired UTF-16 surrogate in string"))
        case JsonValue.Arr(items) =>
          var idx = items.size - 1
          while idx >= 0 do
            stack += (items(idx) -> path.index(idx))
            idx -= 1
        case JsonValue.Obj(fields) =>
          val it = fields.iterator
          while it.hasNext do
            val (k, fv) = it.next()
            if JsonCodec.hasUnpairedSurrogate(k) then
              return Result.fail(MetadataError.NotJson(path, "unpaired UTF-16 surrogate in key"))
            stack += (fv -> path.field(k))
        case _ => ()
      end match
    end while
    Result.succeed(())
  end validateNoUnpairedSurrogates

  def parse(
      source: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[MetadataError, Metadata] =
    JsonValue.parse(source, limits) match
      case Result.Success(v) => fromJson(v)
      case Result.Failure(JsonError.DuplicateKey(key, _)) =>
        Result.fail(MetadataError.InvalidKey(s"duplicate metadata field: $key"))
      case Result.Failure(err) =>
        Result.fail(MetadataError.NotJson(JsonPath.Root, err.message))
      case Result.Panic(ex) => Result.Panic(ex)

  def fromJsonKyo(value: JsonValue): Metadata < Abort[MetadataError] =
    Abort.get(fromJson(value))
end Metadata

/** Common source role of a notebook cell, independent of its file format. */
enum CellKind derives CanEqual:
  case Code
  case Markdown
  case Raw
  case Unknown(cellType: UnknownCellType)

  def wireName: String = this match
    case Code => "code"
    case Markdown => "markdown"
    case Raw => "raw"
    case Unknown(ct) => ct.value

/** Role of a node during shared traversal. */
enum NodeKind derives CanEqual:
  case Notebook
  case Cell(cellKind: CellKind)
  case Output(outputType: OutputType)
  case Attachment(name: AttachmentName)
  case Directive(name: DirectiveName)

/** Optional capability for querying MIME representations on a cell. */
trait MimeTyped:
  /** Exact, case-sensitive MIME lookup without wildcards or parameter normalization. */
  def hasMimeType(mimeType: MimeType): Boolean

/** Immutable, format-independent cell view suitable for heterogeneous collections. */
trait CellView:
  def kind: CellKind
  def source: Option[String]
  def metadata: Option[Metadata] = None
  def mimeCapability: Option[MimeTyped] = None

/** Contract for a finite, immutable notebook tree with stable child order. */
trait Node[Self <: Node[Self]]:
  def children: Vector[Self]
  def kind: NodeKind
  def source: Option[String] = None
  def metadata: Option[Metadata] = None

/** Immutable sequence of zero-based child indices relative to a tree root. */
final case class NodePath(indices: Vector[Int]) derives CanEqual:
  def render: String =
    val sb = new StringBuilder("$")
    indices.foreach(i => sb.append('[').append(i).append(']'))
    sb.toString

  override def toString: String = render

object NodePath:
  val Root: NodePath = NodePath(Vector.empty)

  def of(indices: Int*): NodePath = NodePath(indices.toVector)

/** Decision returned by an `enter` callback during depth-first traversal. */
enum Control derives CanEqual:
  case Continue
  case SkipChildren
  case Stop

/** Immutable position in a tree of concrete nodes `N`. */
final class Cursor[N <: Node[N]] private (
    val node: N,
    private val context: Cursor.Context[N],
    val depth: Int
):
  def path: NodePath =
    val rev = mutable.ArrayBuffer.empty[Int]
    var cur = this
    while cur.context match
        case Cursor.Context.Root() => false
        case Cursor.Context.Child(parent, _, idx) =>
          rev += idx
          cur = parent
          true
    do ()
    NodePath(rev.reverseIterator.toVector)

  def parent: Option[Cursor[N]] = context match
    case Cursor.Context.Root() => None
    case Cursor.Context.Child(p, _, _) => Some(p)

  private def childAt(siblings: Vector[N], index: Int): Cursor[N] =
    new Cursor(siblings(index), Cursor.Context.Child(this, siblings, index), depth + 1)

  def firstChild: Option[Cursor[N]] =
    val cs = node.children
    if cs.isEmpty then None else Some(childAt(cs, 0))

  def lastChild: Option[Cursor[N]] =
    val cs = node.children
    if cs.isEmpty then None else Some(childAt(cs, cs.size - 1))

  def nextSibling: Option[Cursor[N]] = context match
    case Cursor.Context.Child(p, siblings, idx) if idx + 1 < siblings.size =>
      Some(p.childAt(siblings, idx + 1))
    case _ => None

  def previousSibling: Option[Cursor[N]] = context match
    case Cursor.Context.Child(p, siblings, idx) if idx > 0 =>
      Some(p.childAt(siblings, idx - 1))
    case _ => None

  def children: Vector[Cursor[N]] =
    val cs = node.children
    cs.indices.iterator.map(i => childAt(cs, i)).toVector

  /** Iterative depth-first pre-order walk using an explicit stack. */
  def walk(enter: Cursor[N] => Control, leave: Cursor[N] => Unit = _ => ()): Unit =
    enum Frame:
      case Enter(cursor: Cursor[N])
      case Leave(cursor: Cursor[N])

    val pending = mutable.ArrayBuffer[Frame](Frame.Enter(this))
    while pending.nonEmpty do
      pending.remove(pending.size - 1) match
        case Frame.Leave(c) => leave(c)
        case Frame.Enter(c) =>
          enter(c) match
            case Control.Stop => return
            case Control.SkipChildren => leave(c)
            case Control.Continue =>
              pending += Frame.Leave(c)
              val cs = c.children
              var i = cs.size - 1
              while i >= 0 do
                pending += Frame.Enter(cs(i))
                i -= 1
  end walk

  def fold[A](init: A)(f: (A, Cursor[N]) => A): A =
    var acc = init
    walk { c =>
      acc = f(acc, c)
      Control.Continue
    }
    acc
end Cursor

object Cursor:
  private[notebooks] enum Context[N <: Node[N]]:
    case Root[M <: Node[M]]() extends Context[M]
    case Child(parent: Cursor[N], siblings: Vector[N], index: Int)

  def root[N <: Node[N]](node: N): Cursor[N] =
    new Cursor(node, Context.Root[N](), 0)

/** Shared tree navigation and MIME query helpers across notebook formats. */
object Navigation:
  def at[N <: Node[N]](root: N, path: NodePath): Option[N] =
    var cur = root
    val it = path.indices.iterator
    while it.hasNext do
      val idx = it.next()
      val cs = cur.children
      if idx < 0 || idx >= cs.size then return None
      cur = cs(idx)
    Some(cur)

  def walkCursor[N <: Node[N]](
      root: N
  )(enter: Cursor[N] => Control, leave: Cursor[N] => Unit = (_: Cursor[N]) => ()): Unit =
    Cursor.root(root).walk(enter, leave)

  def walk[N <: Node[N]](
      root: N
  )(enter: N => Control, leave: N => Unit = (_: N) => ()): Unit =
    walkCursor(root)(c => enter(c.node), c => leave(c.node))

  def fold[N <: Node[N], A](root: N, init: A)(f: (A, Cursor[N]) => A): A =
    Cursor.root(root).fold(init)(f)

  def cellsByMimeType[C <: MimeTyped](cells: Vector[C], mimeType: MimeType): Vector[C] =
    cells.filter(_.hasMimeType(mimeType))

  private[notebooks] def normalizeLineEndings(source: String): String =
    source.replace("\r\n", "\n").replace("\r", "\n")

  private[notebooks] def splitLines(source: String): Vector[String] =
    normalizeLineEndings(source).split("\n", -1).toVector

  /** Unicode `White_Space` property matching MoonBit's `Char::is_whitespace` across targets. */
  private[notebooks] def isUnicodeWhitespace(c: Char): Boolean =
    (c >= '\u0009' && c <= '\u000D') ||
      c == '\u0020' ||
      c == '\u0085' ||
      c == '\u00A0' ||
      c == '\u1680' ||
      (c >= '\u2000' && c <= '\u200A') ||
      c == '\u2028' ||
      c == '\u2029' ||
      c == '\u202F' ||
      c == '\u205F' ||
      c == '\u3000'
end Navigation
