package moonrockz.lander.notebooks.files

import kyo.{<, Abort, Result}
import moonrockz.lander.notebooks.{JsonCodec, Navigation}
import moonrockz.lander.notebooks.dib.KernelName
import scala.collection.mutable

/** A rule violated by a portable virtual-tree path. */
enum PathRule derives CanEqual:
  case Empty
  case Absolute
  case Backslash
  case ControlCharacter
  case EmptySegment
  case DotSegment

/** A path, duplicate entry, or file/directory conflict failure. */
enum TreeError derives CanEqual:
  case InvalidPath(input: String, rule: PathRule)
  case DuplicatePath(path: TreePath)
  case FileDirectoryConflict(path: TreePath)

  def message: String = this match
    case InvalidPath(input, rule) => s"invalid tree path '$input': $rule"
    case DuplicatePath(path) => s"duplicate file path: ${path.value}"
    case FileDirectoryConflict(path) => s"file/directory conflict at path: ${path.value}"

/** Validated non-empty portable relative path using `/` separators. */
opaque type TreePath = String
object TreePath:
  private def hasControlChar(input: String): Boolean =
    if JsonCodec.hasUnpairedSurrogate(input) then return true
    var i = 0
    while i < input.length do
      val c = input.charAt(i)
      if c == 0 || c == '\n' || c == '\r' then return true
      i += 1
    false

  def parse(input: String): Result[TreeError, TreePath] =
    if input.isEmpty then Result.fail(TreeError.InvalidPath(input, PathRule.Empty))
    else if input.startsWith("/") || (input.length >= 2 && input.charAt(1) == ':') then
      Result.fail(TreeError.InvalidPath(input, PathRule.Absolute))
    else if input.indexOf('\\') >= 0 then
      Result.fail(TreeError.InvalidPath(input, PathRule.Backslash))
    else if hasControlChar(input) then
      Result.fail(TreeError.InvalidPath(input, PathRule.ControlCharacter))
    else
      val segments = input.split("/", -1)
      var i = 0
      while i < segments.length do
        val seg = segments(i)
        if seg.isEmpty then return Result.fail(TreeError.InvalidPath(input, PathRule.EmptySegment))
        if seg == "." || seg == ".." then
          return Result.fail(TreeError.InvalidPath(input, PathRule.DotSegment))
        i += 1
      Result.succeed(input)

  def parseKyo(input: String): TreePath < Abort[TreeError] =
    Abort.get(parse(input))

  given CanEqual[TreePath, TreePath] = CanEqual.derived

  extension (self: TreePath)
    def value: String = self

    def parent: Option[TreePath] =
      val idx = self.lastIndexOf('/')
      if idx < 0 then None else Some(self.substring(0, idx))
end TreePath

/** One immutable virtual text file with LF-normalized source and validated kernel name. */
final class TextFile private[files] (
    val path: TreePath,
    val source: String,
    val kernel: KernelName
):
  override def equals(that: Any): Boolean =
    that match
      case other: TextFile =>
        this.path == other.path && this.source == other.source && this.kernel == other.kernel
      case _ => false

  override def hashCode: Int = (path, source, kernel).hashCode

  override def toString: String = s"TextFile(${path.value}, kernel=${kernel.value})"

object TextFile:
  given CanEqual[TextFile, TextFile] = CanEqual.derived

  def apply(path: TreePath, source: String, kernel: KernelName): TextFile =
    new TextFile(path, Navigation.normalizeLineEndings(source), kernel)

/** Immutable ordered collection of virtual files and explicit/inferred directories. */
final class FileTree private[files] (
    val files: Vector[TextFile],
    val explicitDirectories: Vector[TreePath],
    val directories: Vector[TreePath]
):
  def file(path: TreePath): Option[TextFile] =
    files.find(_.path == path)

  override def equals(that: Any): Boolean =
    that match
      case other: FileTree =>
        this.files == other.files &&
        this.explicitDirectories == other.explicitDirectories &&
        this.directories == other.directories
      case _ => false

  override def hashCode: Int = (files, explicitDirectories, directories).hashCode

  override def toString: String =
    s"FileTree(files=${files.size}, explicitDirs=${explicitDirectories.size}, dirs=${directories.size})"
end FileTree

object FileTree:
  given CanEqual[FileTree, FileTree] = CanEqual.derived

  val empty: FileTree = new FileTree(Vector.empty, Vector.empty, Vector.empty)

  def create(
      files: Vector[TextFile],
      directories: Vector[TreePath] = Vector.empty
  ): Result[TreeError, FileTree] =
    val fileNames = mutable.HashSet.empty[TreePath]
    val fit = files.iterator
    while fit.hasNext do
      val f = fit.next()
      if !fileNames.add(f.path) then return Result.fail(TreeError.DuplicatePath(f.path))

    val seenDirs = mutable.HashSet.empty[TreePath]
    val allDirs = mutable.ArrayBuffer.empty[TreePath]
    val explicit = mutable.ArrayBuffer.empty[TreePath]

    def addDir(path: TreePath): Option[TreeError] =
      if fileNames.contains(path) then Some(TreeError.FileDirectoryConflict(path))
      else
        if seenDirs.add(path) then allDirs += path
        None

    val dit = directories.iterator
    while dit.hasNext do
      val d = dit.next()
      if !seenDirs.contains(d) then explicit += d
      addDir(d) match
        case Some(err) => return Result.fail(err)
        case None => ()

    val allPaths = directories ++ files.map(_.path)
    val pit = allPaths.iterator
    while pit.hasNext do
      var parent = pit.next().parent
      while parent.isDefined do
        val p = parent.get
        addDir(p) match
          case Some(err) => return Result.fail(err)
          case None => ()
        parent = p.parent

    Result.succeed(new FileTree(files, explicit.toVector, allDirs.toVector))
  end create

  def createKyo(
      files: Vector[TextFile],
      directories: Vector[TreePath] = Vector.empty
  ): FileTree < Abort[TreeError] =
    Abort.get(create(files, directories))
end FileTree

/** Pure virtual-tree projection format with typed error reporting. */
trait TreeFormat[+E]:
  def read(text: String): Result[E, FileTree]
  def write(tree: FileTree): Result[E, String]

/** Typed failure returned by `FileTrees.convertTree`. */
enum TreeConversionError[+E1, +E2] derives CanEqual:
  case ReadFailed(error: E1)
  case WriteFailed(error: E2)

/** Tree conversion helpers across any two `TreeFormat` implementations. */
object FileTrees:
  def convertTree[E1, E2](
      text: String,
      source: TreeFormat[E1],
      target: TreeFormat[E2]
  ): Result[TreeConversionError[E1, E2], String] =
    source
      .read(text)
      .mapFailure(TreeConversionError.ReadFailed.apply)
      .flatMap(tree => target.write(tree).mapFailure(TreeConversionError.WriteFailed.apply))

  def convertTreeKyo[E1, E2](
      text: String,
      source: TreeFormat[E1],
      target: TreeFormat[E2]
  ): String < Abort[TreeConversionError[E1, E2]] =
    Abort.get(convertTree(text, source, target))
end FileTrees
