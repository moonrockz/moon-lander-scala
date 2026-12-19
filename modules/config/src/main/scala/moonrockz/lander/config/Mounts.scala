package moonrockz.lander.config

import kyo.Result

enum MountError:
  case InvalidPath, Overlap, Outside, Collision, InvalidManifest, InvalidBudget, Protocol, Budget

opaque type RelativePath = String
object RelativePath:
  def parse(value: String): Result[MountError, RelativePath] =
    if value.split("/", -1).forall(segment) then Result.succeed(value)
    else Result.fail(MountError.InvalidPath)
  def segment(s: String): Boolean =
    s.nonEmpty && s != "." && s != ".." && !s.exists(c =>
      c == '/' || c == '\\' || c == ':' || c == 0
    )
  extension (path: RelativePath) def value: String = path

opaque type VirtualPath = String
object VirtualPath:
  def parse(path: String): Result[MountError, VirtualPath] =
    if path == "/" then Result.succeed(path)
    else if path.startsWith("/") then RelativePath.parse(path.drop(1)).map(_ => path)
    else Result.fail(MountError.InvalidPath)
  extension (path: VirtualPath)
    def value: String = path
    def containsPath(child: VirtualPath): Boolean =
      path == "/" || path == child || child.startsWith(path + "/")
    def child(name: RelativePath): VirtualPath = path.stripSuffix("/") + "/" + name.value
    def parent: VirtualPath =
      if path.lastIndexOf('/') <= 0 then "/" else path.take(path.lastIndexOf('/'))

final class MountRoots private (val roots: Vector[VirtualPath], val cwd: VirtualPath):
  def route(path: VirtualPath): Result[MountError, VirtualPath] =
    roots
      .find(_.containsPath(path))
      .fold(Result.fail[MountError, VirtualPath](MountError.Outside))(p => Result.succeed(p))
object MountRoots:
  def create(roots: Vector[VirtualPath], cwd: Option[VirtualPath]): Result[MountError, MountRoots] =
    if roots.isEmpty then Result.fail(MountError.InvalidPath)
    else if roots.indices.exists(i =>
        roots.indices.exists(j => i != j && roots(i).containsPath(roots(j)))
      )
    then Result.fail(MountError.Overlap)
    else
      val result = new MountRoots(roots, cwd.getOrElse(roots.head))
      result.route(result.cwd).map(_ => result)

final class Budgets private (val entries: Int, val bytes: Int, val requests: Int)
object Budgets:
  val standard = new Budgets(4096, 8388608, 8192)
  def create(entries: Int, bytes: Int, requests: Int): Result[MountError, Budgets] =
    if entries <= 0 || bytes <= 0 || requests <= 0 then Result.fail(MountError.InvalidBudget)
    else Result.succeed(new Budgets(entries, bytes, requests))

/** Names are never URL-decoded. Empty string identifies the root listing. */
final class Manifest private (
    val files: Set[String],
    val directories: Set[String],
    index: Map[String, Vector[String]]
):
  def list(directory: String): Option[Vector[String]] =
    Option.when(directory == "" || directories(directory))(index.getOrElse(directory, Vector.empty))
  def size: Int = files.size + directories.size
object Manifest:
  def create(
      files: Vector[String],
      directories: Vector[String] = Vector.empty,
      version: Int = 1
  ): Result[MountError, Manifest] =
    val entries = files ++ directories
    if version != 1 then Result.fail(MountError.InvalidManifest)
    else if entries.exists(RelativePath.parse(_).isFailure) then Result.fail(MountError.InvalidPath)
    else if entries.distinct.size != entries.size then Result.fail(MountError.Collision)
    else
      val parents = entries.iterator
        .flatMap(path => path.indices.iterator.filter(path(_) == '/').map(path.take))
        .toSet
      val dirs = parents ++ directories
      if files.exists(dirs) then Result.fail(MountError.Collision)
      else
        val index = (files.toSet ++ dirs).toVector.groupMap(p => p.take(p.lastIndexOf('/')))(p =>
          p.drop(p.lastIndexOf('/') + 1)
        )
        Result.succeed(new Manifest(files.toSet, dirs, index.view.mapValues(_.sorted).toMap))
  end create
end Manifest

enum Request:
  case ReadFile(path: VirtualPath)
  case ListDir(path: VirtualPath)
  def target: VirtualPath = this match
    case ReadFile(path) => path
    case ListDir(path) => path

enum Answer:
  case Document(content: FileContent)
  case Children(names: Vector[String])
  case Missing

/** A single immutable request chain. A provider must consume an answer before asking again. */
final class Snapshot private (val answers: Map[Request, Answer], limit: Int):
  def lookup(request: Request): Option[Answer] =
    answers.get(request).orElse {
      @scala.annotation.tailrec
      def absent(path: VirtualPath): Boolean =
        if path.value == "/" then false
        else
          val parent = path.parent
          answers.get(Request.ListDir(parent)) match
            case Some(Answer.Missing) => true
            case Some(Answer.Children(names)) =>
              !names.contains(path.value.drop(path.value.lastIndexOf('/') + 1))
            case _ => absent(parent)
      Option.when(absent(request.target))(Answer.Missing)
    }
  def reserve(request: Request): Result[MountError, Unit] =
    if lookup(request).isDefined then Result.fail(MountError.Protocol)
    else if answers.size >= limit then Result.fail(MountError.Budget)
    else Result.succeed(())
  def reply(request: Request, answer: Answer): Result[MountError, Snapshot] =
    reserve(request).flatMap { _ =>
      (request, answer) match
        case (Request.ReadFile(_), Answer.Children(_)) | (Request.ListDir(_), Answer.Document(_)) =>
          Result.fail(MountError.Protocol)
        case _ => Result.succeed(new Snapshot(answers.updated(request, answer), limit))
    }
end Snapshot
object Snapshot:
  def empty(limits: Budgets): Snapshot = new Snapshot(Map.empty, limits.requests)
