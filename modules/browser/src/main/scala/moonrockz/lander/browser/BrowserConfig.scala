package moonrockz.lander.browser

import kyo.{Abort, Sync}
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.scalajs.js

object BrowserConfig:
  private def core(error: ConfigError) = LoadFailure.Core(CoreFailure(error))
  private def drive(plan: ProjectPlan, run: ReadRun): Read[ProjectSettings] =
    Abort.get(ProjectPlan.resolve(plan, run.current).mapFailure(core)).map {
      case ProjectStep.Done(config) => config
      case ProjectStep.Need(req) =>
        run.request(req).map(_ => drive(plan, run))
    }

  /** Load an ordered set of explicitly selected files. */
  def load(
      plan: ProjectPlan,
      mounts: Vector[Mount],
      limits: Budgets = Budgets.standard,
      signal: Option[js.Dynamic] = None
  ): Read[ProjectSettings] = Sync.defer {
    Abort
      .get(
        MountRoots.create(mounts.map(_.root), plan.cwd).mapFailure(_ => LoadFailure.InvalidMount)
      )
      .map { roots =>
        val paths = plan.before ++ Vector(plan.primary) ++ plan.after
        paths.find(path => roots.route(path).isFailure) match
          case Some(path) => Abort.fail(LoadFailure.Refused(path.value, MountError.Outside))
          case None => drive(plan.copy(cwd = Some(roots.cwd)), new ReadRun(mounts, limits, signal))
      }
  }

  /** Discover Acme or its hidden sibling, walking no higher than the mount grant. */
  def discover(
      app: AppName,
      mounts: Vector[Mount],
      cwd: Option[VirtualPath] = None,
      boundary: Option[VirtualPath] = None,
      options: DiscoveryOptions = DiscoveryOptions(),
      variables: Map[String, String] = Map.empty,
      before: Vector[VirtualPath] = Vector.empty,
      overrides: Map[String, Value] = Map.empty,
      platform: Option[ProjectPlatform] = None,
      limits: Budgets = Budgets.standard,
      signal: Option[js.Dynamic] = None
  ): Read[ProjectSettings] = Sync.defer {
    val run = new ReadRun(mounts, limits, signal)
    def names(path: VirtualPath): Read[Vector[String]] = run.request(Request.ListDir(path)).map {
      case Answer.Children(items) => items
      case _ => Vector.empty
    }
    def child(dir: VirtualPath, name: String) =
      dir.child(RelativePath.parse(name).getOrElse(sys.error("checked name")))
    def search(dir: VirtualPath, stop: VirtualPath): Read[ProjectSettings] =
      val hidden = "." + app.value
      names(dir).map { visible =>
        val listing: Read[Vector[String]] =
          if visible.contains(hidden) then names(child(dir, hidden)) else Vector.empty
        listing.map { nested =>
          Abort.get(ProjectPlan.candidates(app, dir, visible, nested).mapFailure(core)).map {
            case Some(primary) =>
              val adjacent = Vector("local", "user")
                .map(role => child(primary.parent, s"${app.value}.$role.toml"))
              drive(
                ProjectPlan(
                  app,
                  primary,
                  options,
                  before = before,
                  after = adjacent,
                  overrides = overrides,
                  platform = platform,
                  cwd = cwd.orElse(mounts.headOption.map(_.root)),
                  variables = variables,
                  optionalAfter = adjacent.toSet
                ),
                run
              )
            case None if dir == stop =>
              Abort.fail(
                core(ConfigError.File(child(dir, app.value + ".toml").value, FileProblem.Missing))
              )
            case None => search(dir.parent, stop)
          }
        }
      }
    end search
    for
      roots <- Abort.get(
        MountRoots.create(mounts.map(_.root), cwd).mapFailure(_ => LoadFailure.InvalidMount)
      )
      root <- Abort.get(roots.route(roots.cwd).mapFailure(_ => LoadFailure.InvalidMount))
      _ <- Abort.when(before.exists(p => roots.route(p).isFailure))(LoadFailure.InvalidMount)
      stop = boundary.getOrElse(root)
      _ <- Abort
        .when(!root.containsPath(stop) || !stop.containsPath(roots.cwd))(LoadFailure.InvalidMount)
      loaded <- search(roots.cwd, stop)
    yield loaded
  }
end BrowserConfig
