package moonrockz.lander.browser

import kyo.{Abort, Result, Sync}
import moonrockz.lander.config.*
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

private[browser] object Files:
  def classify(path: String, operation: Operation, error: Throwable): LoadFailure = error match
    case js.JavaScriptException(reason) if reason != null =>
      reason.asInstanceOf[js.Dynamic].name.asInstanceOf[js.UndefOr[String]].toOption match
        case Some("NotAllowedError" | "SecurityError") => LoadFailure.Denied(path, operation)
        case Some("QuotaExceededError") => LoadFailure.Quota(path, false, operation)
        case Some("NotFoundError" | "TypeMismatchError") =>
          LoadFailure.Core(CoreFailure(ConfigError.File(path, FileProblem.Missing)))
        case _ => LoadFailure.Transport(path, operation)
    case _ => LoadFailure.Transport(path, operation)

  def call(path: String, run: ReadRun, kind: Operation = Operation.ReadFile)(
      operation: => js.Dynamic
  ): Read[js.Dynamic] = Sync.defer {
    val result = scala.concurrent.Promise[js.Dynamic]()
    val abort: js.Function0[Unit] = () =>
      result.tryFailure(new RuntimeException("aborted"))
      ()
    if run.aborted then Abort.fail(LoadFailure.Aborted(path, kind))
    else
      run.listen(abort)
      Sync.ensure(Sync.defer(run.remove(abort))) {
        Abort
          .run[Throwable](BrowserRuntime.attempt {
            result.completeWith(operation.asInstanceOf[js.Promise[js.Dynamic]].toFuture)
            result.future.toJSPromise
          })
          .map(r =>
            Abort.get(
              r.mapFailure(e =>
                if run.aborted then LoadFailure.Aborted(path, kind) else classify(path, kind, e)
              )
            )
          )
      }
    end if
  }
  def read(file: js.Dynamic, path: String, run: ReadRun): Read[Answer] =
    for
      _ <- Abort.when(file.size.asInstanceOf[Double] > run.available)(
        LoadFailure.Refused(path, MountError.Budget)
      )
      data <- call(path, run)(file.text())
      text = data.asInstanceOf[String]
      _ <- run.charge(
        path,
        js.Dynamic
          .newInstance(js.Dynamic.global.TextEncoder)()
          .encode(text)
          .byteLength
          .asInstanceOf[Int]
      )
      document <- Abort.get(BrowserToml.document(path, text).mapFailure(LoadFailure.Core(_)))
    yield Answer.Document(Result.succeed(document))
end Files

final class Selected private (
    val root: VirtualPath,
    index: Manifest,
    files: Map[String, js.Dynamic]
) extends Mount:
  private[browser] def entries = index.size
  private[browser] def list(path: VirtualPath, relative: String, run: ReadRun): Read[Answer] =
    index.list(relative).fold[Answer](Answer.Missing)(Answer.Children(_))
  private[browser] def fetch(path: VirtualPath, relative: String, run: ReadRun): Read[Answer] =
    files.get(relative) match
      case Some(file) => Files.read(file, path.value, run)
      case None => Answer.Missing

object Selected:
  def create(root: String, files: Vector[(String, js.Dynamic)]): Result[LoadFailure, Selected] =
    for
      path <- VirtualPath.parse(root).mapFailure(_ => LoadFailure.InvalidMount)
      manifest <- Manifest.create(files.map(_._1)).mapFailure(_ => LoadFailure.InvalidMount)
    yield new Selected(path, manifest, files.toMap)

final class Directory private (val root: VirtualPath, handle: js.Dynamic) extends Mount:
  private[browser] def entries = 0
  private def child(path: VirtualPath, run: ReadRun): Read[Option[js.Dynamic]] =
    if path == root then Some(handle)
    else run.handles.get(path)

  private[browser] def list(path: VirtualPath, relative: String, run: ReadRun): Read[Answer] =
    child(path, run).map {
      case Some(dir) if dir.kind.asInstanceOf[String] == "directory" =>
        if js.typeOf(dir.values) != "function" then
          Abort.fail(LoadFailure.Unsupported(path.value, Operation.ListDir))
        else
          lazy val iterator = dir.values()
          def loop(names: Vector[String]): Read[Answer] =
            Files.call(path.value, run, Operation.ListDir)(iterator.next()).map { item =>
              if item.done.asInstanceOf[Boolean] then Answer.Children(names.sorted)
              else
                val name = item.value.name.asInstanceOf[String]
                for
                  _ <- run.observe(path.value, 1)
                  _ <- Abort.when(!RelativePath.segment(name))(LoadFailure.InvalidMount)
                  part <- Abort.get(
                    RelativePath.parse(name).mapFailure(_ => LoadFailure.InvalidMount)
                  )
                  _ = run.handles = run.handles.updated(path.child(part), item.value)
                  next <- loop(names :+ name)
                yield next
            }
          loop(Vector.empty)
      case _ => Answer.Missing
    }

  private[browser] def fetch(path: VirtualPath, relative: String, run: ReadRun): Read[Answer] =
    child(path, run).map {
      case Some(file) if file.kind.asInstanceOf[String] == "file" =>
        Files.call(path.value, run)(file.getFile()).map(Files.read(_, path.value, run))
      case _ => Answer.Missing
    }
end Directory
object Directory:
  def create(root: String, handle: js.Dynamic): Result[LoadFailure, Directory] =
    VirtualPath.parse(root).mapFailure(_ => LoadFailure.InvalidMount).map(new Directory(_, handle))
