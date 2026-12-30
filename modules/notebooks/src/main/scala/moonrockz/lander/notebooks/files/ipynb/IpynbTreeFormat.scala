package moonrockz.lander.notebooks.files.ipynb

import kyo.{<, Abort, Result}
import moonrockz.lander.notebooks.*
import moonrockz.lander.notebooks.dib.KernelName
import moonrockz.lander.notebooks.files.*
import moonrockz.lander.notebooks.nbformat as nb
import scala.collection.mutable

/** A malformed Jupyter VFS metadata declaration or marked cell without source. */
enum MappingError derives CanEqual:
  case InvalidMetadata(path: JsonPath, expected: String)
  case UnsupportedCell(index: CellIndex, cellType: UnknownCellType)

  def message: String = this match
    case InvalidMetadata(path, expected) => s"${path.value}: expected $expected"
    case UnsupportedCell(index, cellType) =>
      s"cell ${index.value} has unsupported cell type '${cellType.value}'"

/** Closed error ADT for Jupyter VFS v1 virtual-tree operations. */
enum IpynbTreeError derives CanEqual:
  case Nbformat(error: nb.FormatError)
  case Mapping(error: MappingError)
  case Tree(error: TreeError)
  case InvalidKernelName(raw: String)

  def message: String = this match
    case Nbformat(err) => err.message
    case Mapping(err) => err.message
    case Tree(err) => err.message
    case InvalidKernelName(raw) => s"invalid kernel name: '$raw'"

/** Version-1 `metadata.vfs` convention for virtual text trees in Jupyter `nbformat` v4 notebooks.
  */
final class Format private () extends TreeFormat[IpynbTreeError]:
  /** Extract explicitly marked VFS source cells and optional root directory declarations. */
  def fromNotebook(notebook: nb.Notebook): Result[IpynbTreeError, FileTree] =
    val directories = mutable.ArrayBuffer.empty[TreePath]
    val vfsRootPath = JsonPath.Root.field("metadata").field("vfs")
    notebook.metadata.get("vfs") match
      case None => ()
      case Some(obj: JsonValue.Obj) =>
        obj.get("version") match
          case Some(JsonValue.Num(n)) if n.toExactInt.contains(1) => ()
          case _ =>
            return Result.fail(
              IpynbTreeError.Mapping(
                MappingError.InvalidMetadata(vfsRootPath.field("version"), "VFS version 1")
              )
            )
        obj.get("directories") match
          case None => ()
          case Some(JsonValue.Arr(items)) =>
            var i = 0
            while i < items.size do
              items(i) match
                case JsonValue.Str(pathStr) =>
                  TreePath.parse(pathStr.value) match
                    case Result.Success(tp) => directories += tp
                    case Result.Failure(err) => return Result.fail(IpynbTreeError.Tree(err))
                    case Result.Panic(ex) => return Result.Panic(ex)
                case _ =>
                  return Result.fail(
                    IpynbTreeError.Mapping(
                      MappingError.InvalidMetadata(
                        vfsRootPath.field("directories").index(i),
                        "relative path string"
                      )
                    )
                  )
              end match
              i += 1
            end while
          case Some(_) =>
            return Result.fail(
              IpynbTreeError.Mapping(
                MappingError.InvalidMetadata(
                  vfsRootPath.field("directories"),
                  "array of relative path strings"
                )
              )
            )
        end match
      case Some(_) =>
        return Result.fail(
          IpynbTreeError.Mapping(MappingError.InvalidMetadata(vfsRootPath, "object"))
        )
    end match

    val files = mutable.ArrayBuffer.empty[TextFile]
    var index = 0
    while index < notebook.cells.size do
      val cell = notebook.cells(index)
      val location = JsonPath.Root.field("cells").index(index).field("metadata").field("vfs")
      cell.metadata.get("vfs") match
        case None => ()
        case Some(obj: JsonValue.Obj) =>
          val rawPath = Format.requiredString(obj, "path", location) match
            case Result.Success(s) => s
            case Result.Failure(err) => return Result.fail(err)
            case Result.Panic(ex) => return Result.Panic(ex)
          val path = TreePath.parse(rawPath) match
            case Result.Success(tp) => tp
            case Result.Failure(err) => return Result.fail(IpynbTreeError.Tree(err))
            case Result.Panic(ex) => return Result.Panic(ex)
          val rawKernel = Format.requiredString(obj, "kernel", location) match
            case Result.Success(s) => s
            case Result.Failure(err) => return Result.fail(err)
            case Result.Panic(ex) => return Result.Panic(ex)
          val kernel = KernelName.parse(rawKernel) match
            case Result.Success(kn) => kn
            case Result.Failure(_) =>
              return Result.fail(IpynbTreeError.InvalidKernelName(rawKernel))
            case Result.Panic(ex) => return Result.Panic(ex)
          cell.content match
            case nb.CellContent.Unknown(ct, _) =>
              return Result.fail(
                IpynbTreeError.Mapping(
                  MappingError.UnsupportedCell(CellIndex.unsafe(index), ct)
                )
              )
            case _ =>
              val src = cell.source.getOrElse("")
              files += TextFile(path, src, kernel)
        case Some(_) =>
          return Result.fail(
            IpynbTreeError.Mapping(
              MappingError.InvalidMetadata(location, "object with path and kernel strings")
            )
          )
      end match
      index += 1
    end while

    FileTree.create(files.toVector, directories.toVector).mapFailure(IpynbTreeError.Tree.apply)
  end fromNotebook

  def fromNotebookKyo(notebook: nb.Notebook): FileTree < Abort[IpynbTreeError] =
    Abort.get(fromNotebook(notebook))

  /** Read valid notebook JSON and extract its explicit VFS tree projection. */
  def read(source: String): Result[IpynbTreeError, FileTree] =
    nb.NbFormat.parse(source).mapFailure(IpynbTreeError.Nbformat.apply).flatMap(fromNotebook)

  def readKyo(source: String): FileTree < Abort[IpynbTreeError] =
    Abort.get(read(source))

  /** Create a fresh v4.5 notebook with stable `file-<index>` IDs and `metadata.vfs` version 1. */
  def toNotebook(tree: FileTree): Result[IpynbTreeError, nb.Notebook] =
    val dirsJson = JsonValue.Arr(tree.explicitDirectories.map(p => JsonValue.unsafeStr(p.value)))
    val rootMeta = Metadata.fromObject(
      JsonValue.unsafeObj(
        "vfs" -> JsonValue.unsafeObj(
          "version" -> JsonValue.fromInt(1),
          "directories" -> dirsJson
        )
      )
    )
    val cells = Vector.newBuilder[nb.Cell]
    var index = 0
    while index < tree.files.size do
      val f = tree.files(index)
      val cellMeta = Metadata.fromObject(
        JsonValue.unsafeObj(
          "vfs" -> JsonValue.unsafeObj(
            "path" -> JsonValue.unsafeStr(f.path.value),
            "kernel" -> JsonValue.unsafeStr(f.kernel.value)
          )
        )
      )
      val content =
        if f.kernel == KernelName.Markdown then nb.CellContent.Markdown(f.source, None)
        else if f.kernel == KernelName.Text then nb.CellContent.Raw(f.source, None)
        else nb.CellContent.Code(f.source, None, Vector.empty)
      val cellResult = for
        cid <- nb.CellId.parse(s"file-$index")
        c <- nb.Cell.create(content, Some(cid), cellMeta)
      yield c
      cellResult match
        case Result.Success(c) => cells += c
        case Result.Failure(err) => return Result.fail(IpynbTreeError.Nbformat(err))
        case Result.Panic(ex) => return Result.Panic(ex)
      index += 1
    end while

    nb.Notebook
      .create(cells.result(), NbMinorVersion.V5, rootMeta)
      .mapFailure(IpynbTreeError.Nbformat.apply)
  end toNotebook

  def toNotebookKyo(tree: FileTree): nb.Notebook < Abort[IpynbTreeError] =
    Abort.get(toNotebook(tree))

  /** Write a fresh Jupyter VFS v1 JSON document representing the supplied file tree. */
  def write(tree: FileTree): Result[IpynbTreeError, String] =
    toNotebook(tree).map(_.render)

  def writeKyo(tree: FileTree): String < Abort[IpynbTreeError] =
    Abort.get(write(tree))

  override def equals(that: Any): Boolean =
    that.isInstanceOf[Format]

  override def hashCode: Int = "IpynbTreeFormat".hashCode

  override def toString: String = "IpynbTreeFormat"
end Format

object Format:
  given CanEqual[Format, Format] = CanEqual.derived

  val default: Format = new Format()

  def apply(): Format = default

  private[ipynb] def requiredString(
      obj: JsonValue.Obj,
      name: String,
      path: JsonPath
  ): Result[IpynbTreeError, String] =
    obj.get(name) match
      case Some(JsonValue.Str(value)) => Result.succeed(value.value)
      case _ =>
        Result.fail(
          IpynbTreeError.Mapping(MappingError.InvalidMetadata(path.field(name), "required string"))
        )
end Format
