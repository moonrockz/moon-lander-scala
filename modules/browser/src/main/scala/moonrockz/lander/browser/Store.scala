package moonrockz.lander.browser

import kyo.{Abort, Async, Sync, Result}
import moonrockz.lander.config.RelativePath
import scala.scalajs.js
import scala.concurrent.{Future, Promise}

final class Store private (val mount: Directory, namespace: String, handle: js.Dynamic):
  import Store.*
  private def location(path: RelativePath) = mount.root.child(path).value
  private def parent(path: RelativePath, create: Boolean): Read[Option[js.Dynamic]] =
    val segments = path.value.split("/").toList.dropRight(1)
    def go(directory: js.Dynamic, rest: List[String]): Read[Option[js.Dynamic]] = rest match
      case Nil => Some(directory)
      case part :: tail =>
        lookup(directory, part, location(path)).map {
          case None if !create => None
          case _ => directoryChild(directory, part, location(path), create).map(go(_, tail))
        }
    go(handle, segments)

  def remove(path: RelativePath): Read[Boolean] = serialize(namespace) {
    val name = path.value.split("/").last
    parent(path, false).map {
      case None => false
      case Some(dir) =>
        lookup(dir, name, location(path)).map {
          case Some(existing) if existing.kind.asInstanceOf[String] == "file" =>
            call(location(path), Operation.RemoveFile)(dir.removeEntry(name)).map(_ => true)
          case _ => false
        }
    }
  }

  def writeText(path: RelativePath, text: String): Read[Unit] = serialize(namespace) {
    val name = path.value.split("/").last
    val at = location(path)
    for
      target <- parent(path, true)
      dir <- Abort.get(
        target.fold(
          Result.fail[LoadFailure, js.Dynamic](LoadFailure.Transport(at, Operation.WriteFile))
        )(d => Result.succeed(d))
      )
      previous <- lookup(dir, name, at)
      file <- call(at, Operation.WriteFile)(
        dir.getFileHandle(name, js.Dynamic.literal(create = true))
      )
      _ <- confirm(dir, file, name, at)
      result <- Abort.run[LoadFailure] {
        call(at, Operation.WriteFile)(file.createWritable()).map { writer =>
          Abort
            .run[LoadFailure] {
              call(at, Operation.WriteFile)(writer.write(text))
                .map(_ => call(at, Operation.WriteFile)(writer.close()))
                .unit
            }
            .map {
              case Result.Failure(error) =>
                Abort
                  .run[LoadFailure](call(at, Operation.WriteFile)(writer.abort()))
                  .map(_ => Abort.fail(error))
              case other => Abort.get(other)
            }
        }
      }
      _ <- result match
        case Result.Failure(error) if previous.isEmpty =>
          Abort
            .run[LoadFailure] {
              for
                _ <- confirm(dir, file, name, at)
                contents <- call(at, Operation.WriteFile)(file.getFile())
                _ <- Abort.when(contents.size.asInstanceOf[Double] != 0)(
                  LoadFailure.Transport(at, Operation.WriteFile)
                )
                _ <- call(at, Operation.WriteFile)(dir.removeEntry(name))
              yield ()
            }
            .map { cleanup =>
              val original = error match
                case LoadFailure.Quota(p, _, op) => LoadFailure.Quota(p, !cleanup.isSuccess, op)
                case other => other
              Abort.fail(original)
            }
        case other => Abort.get(other)
    yield ()
    end for
  }
end Store

object Store:
  // One JS realm has a single origin. A virtual mount name never participates in the key.
  private var tails = Map.empty[String, Future[Unit]]
  private def serialize[A](namespace: String)(body: => Read[A]): Read[A] =
    Async.uninterruptible {
      Sync.defer {
        val previous = tails.getOrElse(namespace, Future.successful(()))
        val next = Promise[Unit]()
        tails = tails.updated(namespace, next.future)
        Sync.ensure[A, LoadFailure, Async](_ =>
          Sync.defer {
            if tails.get(namespace).contains(next.future) then tails -= namespace
            val _ = next.success(())
          }
        )(Async.fromFuture(previous).map(_ => body))
      }
    }

  private def call(path: String, operation: Operation)(effect: => js.Dynamic): Read[js.Dynamic] =
    Abort
      .run[Throwable](BrowserRuntime.attempt(effect.asInstanceOf[js.Promise[js.Dynamic]]))
      .map(r => Abort.get(r.mapFailure(Files.classify(path, operation, _))))

  private def lookup(dir: js.Dynamic, name: String, path: String): Read[Option[js.Dynamic]] =
    lazy val iter = dir.values()
    def next(): Read[Option[js.Dynamic]] =
      call(path, Operation.ListDir)(iter.next()).map { item =>
        if item.done.asInstanceOf[Boolean] then None
        else
          val actual = item.value.name.asInstanceOf[String]
          if actual == name then Some(item.value)
          else if actual.equalsIgnoreCase(name) then Abort.fail(LoadFailure.InvalidMount)
          else next()
      }
    next()

  private def confirm(dir: js.Dynamic, file: js.Dynamic, name: String, path: String): Read[Unit] =
    lookup(dir, name, path).map {
      case Some(current) =>
        call(path, Operation.VerifyEntry)(current.isSameEntry(file)).map(same =>
          Abort.when(!same.asInstanceOf[Boolean])(
            LoadFailure.Transport(path, Operation.VerifyEntry)
          )
        )
      case None => Abort.fail(LoadFailure.Transport(path, Operation.VerifyEntry))
    }

  private def directoryChild(
      dir: js.Dynamic,
      name: String,
      path: String,
      create: Boolean
  ): Read[js.Dynamic] =
    for
      _ <- lookup(dir, name, path)
      child <- call(path, Operation.OpenStore)(
        dir.getDirectoryHandle(name, js.Dynamic.literal(create = create))
      )
      _ <- confirm(dir, child, name, path)
    yield child

  def open(namespace: String, root: String): Read[Store] =
    if !RelativePath.segment(namespace) || moonrockz.lander.config.VirtualPath.parse(root).isFailure
    then Abort.fail(LoadFailure.InvalidMount)
    else
      serialize(namespace) {
        val storage = js.Dynamic.global.navigator.storage
        if js.isUndefined(storage) || js.typeOf(storage.getDirectory) != "function" then
          Abort.fail(LoadFailure.Unsupported(root, Operation.OpenStore))
        else
          for
            origin <- call(root, Operation.OpenStore)(storage.getDirectory())
            library <- directoryChild(origin, "moon-lander", root, true)
            handle <- directoryChild(library, namespace, root, true)
            mount <- Abort.get(Directory.create(root, handle))
          yield new Store(mount, namespace, handle)
      }
end Store
