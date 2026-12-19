package moonrockz.lander.browser

import kyo.{Abort, Async, Result, Sync, <}
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.scalajs.js
import scala.util.Try

enum Operation:
  case ReadFile, ListDir, OpenStore, WriteFile, RemoveFile, VerifyEntry

enum LoadFailure:
  case InvalidMount
  case Denied(path: String, operation: Operation = Operation.ReadFile)
  case Unsupported(path: String, operation: Operation = Operation.ReadFile)
  case Quota(path: String, leftover: Boolean, operation: Operation = Operation.ReadFile)
  case Http(path: String, status: Int, operation: Operation = Operation.ReadFile)
  case Transport(path: String, operation: Operation = Operation.ReadFile)
  case Aborted(path: String, operation: Operation = Operation.ReadFile)
  case Refused(path: String, reason: MountError, operation: Operation = Operation.ReadFile)
  case Core(failure: CoreFailure)

private[browser] type Read[A] = A < (Async & Abort[LoadFailure])

trait Mount:
  def root: VirtualPath
  private[browser] def entries: Int
  private[browser] def fetch(path: VirtualPath, relative: String, run: ReadRun): Read[Answer]
  private[browser] def list(path: VirtualPath, relative: String, run: ReadRun): Read[Answer]

/** A single sequential load owns its cache, counters and abort listeners. */
final private[browser] class ReadRun(
    mounts: Vector[Mount],
    limits: Budgets,
    signal: Option[js.Dynamic]
):
  private var snapshot = Snapshot.empty(limits)
  var handles = Map.empty[VirtualPath, js.Dynamic]
  def current: Snapshot = snapshot
  private var remaining = limits.bytes
  private var entries = limits.entries.toLong - mounts.map(_.entries.toLong).sum
  def available: Int = remaining
  def charge(path: String, bytes: Int): Read[Unit] =
    if bytes > remaining then Abort.fail(LoadFailure.Refused(path, MountError.Budget))
    else Sync.defer(remaining -= bytes)
  def observe(path: String, count: Int): Read[Unit] =
    if count > entries then
      Abort.fail(LoadFailure.Refused(path, MountError.Budget, Operation.ListDir))
    else Sync.defer(entries -= count)
  def aborted: Boolean = signal.exists(_.aborted.asInstanceOf[Boolean])
  def listen(callback: js.Function0[Unit]): Unit =
    signal.foreach { s =>
      val _ = s.addEventListener("abort", callback)
    }
  def remove(callback: js.Function0[Unit]): Unit =
    signal.foreach { s =>
      val _ = s.removeEventListener("abort", callback)
    }
  def request(req: Request): Read[Answer] = Sync.defer {
    val path = req.target
    val operation = req match
      case Request.ListDir(_) => Operation.ListDir
      case Request.ReadFile(_) => Operation.ReadFile
    def refused(e: MountError) = LoadFailure.Refused(path.value, e, operation)
    if aborted then Abort.fail(LoadFailure.Aborted(path.value, operation))
    else if entries < 0 then Abort.fail(refused(MountError.Budget))
    else
      snapshot.lookup(req) match
        case Some(answer) => answer
        case None =>
          mounts.find(_.root.containsPath(path)) match
            case None => Abort.fail(refused(MountError.Outside))
            case Some(mount: Directory)
                if path != mount.root && snapshot.lookup(Request.ListDir(path.parent)).isEmpty =>
              request(Request.ListDir(path.parent)).map(_ => request(req))
            case Some(mount) =>
              val relative = path.value.drop(mount.root.value.length).stripPrefix("/")
              for
                _ <- Abort.get(snapshot.reserve(req).mapFailure(refused))
                response <- Abort.run[LoadFailure] {
                  req match
                    case Request.ReadFile(_) => mount.fetch(path, relative, this)
                    case Request.ListDir(_) => mount.list(path, relative, this)
                }
                // An entry can disappear between enumerating a directory and opening it.
                // Let the planner decide whether this request is required or optional.
                answer <- Abort.get(response match
                  case Result.Failure(
                        LoadFailure.Core(CoreFailure(ConfigError.File(_, FileProblem.Missing), _))
                      ) =>
                    Result.succeed(Answer.Missing)
                  case other => other)
                _ <- Abort.when(aborted)(LoadFailure.Aborted(path.value, operation))
                next <- Abort.get(snapshot.reply(req, answer).mapFailure(refused))
              yield
                snapshot = next
                answer
              end for
    end if
  }
end ReadRun

final class Hosted private (val root: VirtualPath, base: String, manifest: Manifest) extends Mount:
  private[browser] def entries = manifest.size
  private[browser] def list(path: VirtualPath, relative: String, run: ReadRun): Read[Answer] =
    manifest.list(relative).fold[Answer](Answer.Missing)(Answer.Children(_))

  private[browser] def fetch(path: VirtualPath, relative: String, run: ReadRun): Read[Answer] =
    if !manifest.files(relative) then Answer.Missing
    else
      Sync.defer {
        val url = base + relative.split("/").map(js.URIUtils.encodeURIComponent).mkString("/")
        val controller = js.Dynamic.newInstance(js.Dynamic.global.AbortController)()
        val stop: js.Function0[Unit] = () =>
          controller.abort(); ()
        val at = path.value
        def call[A](op: => js.Promise[A]): Read[A] =
          Abort
            .run[Throwable](BrowserRuntime.attempt(op))
            .map(r =>
              Abort.get(
                r.mapFailure(_ =>
                  if run.aborted then LoadFailure.Aborted(at) else LoadFailure.Transport(at)
                )
              )
            )
        def body(reader: js.Dynamic): Read[String] =
          val decoder = js.Dynamic
            .newInstance(js.Dynamic.global.TextDecoder)("utf-8", js.Dynamic.literal(fatal = true))
          val buffer = new StringBuilder
          var finished = false
          def loop(): Read[String] =
            call(reader.read().asInstanceOf[js.Promise[js.Dynamic]]).map { chunk =>
              if chunk.done.asInstanceOf[Boolean] then
                finished = true
                Abort
                  .get(
                    Result
                      .catching[Throwable](decoder.decode().asInstanceOf[String])
                      .mapFailure(_ => LoadFailure.Transport(at))
                  )
                  .map(end => buffer.append(end).toString)
              else
                for
                  _ <- run.charge(at, chunk.value.byteLength.asInstanceOf[Int])
                  text <- Abort.get(
                    Result
                      .catching[Throwable](
                        decoder
                          .decode(chunk.value, js.Dynamic.literal(stream = true))
                          .asInstanceOf[String]
                      )
                      .mapFailure(_ => LoadFailure.Transport(at))
                  )
                  _ = buffer.append(text)
                  result <- loop()
                yield result
            }
          Sync.ensure(Sync.defer {
            if !finished then
              val _ = Try(stop())
            val _ = Try(reader.releaseLock())
          })(loop())
        end body
        run.listen(stop)
        Sync.ensure(Sync.defer {
          run.remove(stop)
          val _ = Try(stop())
        }) {
          for
            response <- call(
              js.Dynamic.global
                .fetch(
                  url,
                  js.Dynamic
                    .literal(credentials = "omit", redirect = "error", signal = controller.signal)
                )
                .asInstanceOf[js.Promise[js.Dynamic]]
            )
            status = response.status.asInstanceOf[Int]
            answer <- (if status == 404 then Answer.Missing
                       else if !response.ok.asInstanceOf[Boolean] then
                         Abort.fail(LoadFailure.Http(at, status))
                       else
                         for
                           text <- (if response.body == null then ""
                                    else body(response.body.getReader())): Read[String]
                           data <- Abort.get(
                             BrowserToml.document(at, text).mapFailure(LoadFailure.Core(_))
                           )
                         yield Answer.Document(Result.succeed(data))
            ) : Read[Answer]
          yield answer
        }
      }

  def bind[A](
      app: AppName,
      binding: Binding[A],
      variables: Map[String, String] = Map.empty,
      limits: Budgets = Budgets.standard,
      signal: Option[js.Dynamic] = None
  ): Read[Bound[A]] =
    val path = root.child(RelativePath.parse(app.value + ".toml").getOrElse(sys.error("app name")))
    def core(error: ConfigError) = LoadFailure.Core(CoreFailure(error))
    Sync.defer {
      val run = new ReadRun(Vector(this), limits, signal)
      run.request(Request.ReadFile(path)).map {
        case Answer.Document(file) =>
          val inputs = Inputs(app, Map.empty, Selection.ExplicitFile(path.value), file, variables)
          Abort.get(
            Config
              .section(inputs, binding.path)
              .flatMap(node => binding.bind(node))
              .mapFailure(core)
          )
        case _ => Abort.fail(core(ConfigError.File(path.value, FileProblem.Missing)))
      }
    }
  end bind
end Hosted

object Hosted:
  def create(
      root: String,
      base: String,
      files: Vector[String],
      directories: Vector[String] = Vector.empty,
      version: Int = 1
  ): Result[LoadFailure, Hosted] =
    val checked = Try {
      val url = js.Dynamic.newInstance(js.Dynamic.global.URL)(base)
      val href = url.href.asInstanceOf[String]
      Option.when(
        Set("http:", "https:")(url.protocol.asInstanceOf[String]) &&
          url.username.asInstanceOf[String].isEmpty && url.password.asInstanceOf[String].isEmpty &&
          base.endsWith("/") && !base.exists(c =>
            c == '?' || c == '#' || c == '\\' || c.isControl
          ) && href.endsWith("/")
      )(href)
    }.toOption.flatten
    for
      url <- checked.fold(Result.fail[LoadFailure, String](LoadFailure.InvalidMount))(s =>
        Result.succeed(s)
      )
      path <- VirtualPath.parse(root).mapFailure(_ => LoadFailure.InvalidMount)
      index <- Manifest
        .create(files, directories, version)
        .mapFailure(_ => LoadFailure.InvalidMount)
    yield new Hosted(path, url, index)
  end create
end Hosted
