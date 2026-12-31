package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Logical input independent of host escape sequences. */
enum Key:
  case Up, Down, Left, Right, Tab, BackTab, Enter, Escape, Backspace, Interrupt, Eof
  case Text(value: Char)
  case Home, End, PageUp, PageDown, Delete
  case Ctrl(letter: Control)
  case F9

/** Ctrl-C/D, Backspace, Tab and Enter have dedicated logical keys. */
enum Control:
  case A, B, E, F, G, K, L, N, O, P, Q, R, S, T, U, V, W, X, Y, Z

/** Events from the driver or a deterministic test. */
enum Event[+M]:
  case Press(key: Key)
  case Resize(size: Viewport)
  case Message(value: M)

/** Exit carries the final state and stops further dispatch. */
enum Action[+S]:
  case Continue(state: S)
  case Exit(state: S)
  case Focus(state: S, target: Id)

/** Pure program. Completion stops background polling but leaves interactive inspection available.
  */
final case class App[S, M](
    initial: S,
    update: (S, M) => Action[S],
    view: S => View[M],
    finished: S => Boolean,
    summary: S => Block,
    shortcut: (S, Key) => Option[M] = (_: S, _: Key) => None,
    theme: Theme = Theme.dark
)

/** An application-chosen name, stable across frames. Duplicate names are disabled. */
final case class Id(name: String)

/** Visible rows and the viewport for which they were laid out. */
final case class Snapshot(size: Viewport, frame: Block):
  def diff(previous: Option[Snapshot]): Damage = previous match
    case Some(old) if old.size == size =>
      val edits = Vector.range(0, math.max(old.frame.lines.size, frame.lines.size)).collect {
        case i if old.frame.lines.lift(i) != frame.lines.lift(i) =>
          Edit(Rows(i), frame.lines.lift(i))
      }
      Damage.Changed(edits)
    case _ => Damage.Repaint(frame)

/** Replace the entire row at a zero-based offset. None clears a removed row. */
final case class Edit(offset: Rows, line: Option[Line])
enum Damage:
  case Repaint(frame: Block)
  case Changed(edits: Vector[Edit])

/** The last entry is the desired target of the top layer. Keep it even when resize hides every
  * control.
  */
final private case class FocusPath(layers: Vector[Option[Id]]):
  def active[M](layout: Layout[M]): Option[Binding[M]] =
    layers.lastOption.flatten.flatMap(id => layout.targets.find(_.id == id))

  def resolve[M](layout: Layout[M], request: Option[Id]): FocusPath =
    val below = layers.take(layout.routing.depth).padTo(layout.routing.depth, None)
    val desired = request.orElse(layers.lift(layout.routing.depth).flatten)
    val chosen = layout.targets.find(b => desired.contains(b.id)).orElse(layout.targets.headOption)
    FocusPath(below :+ chosen.map(_.id).orElse(desired))

private enum Phase[S, M]:
  case Running(value: S, layout: Layout[M], path: FocusPath)
  case Stopped(value: S)

/** Immutable headless driver. The JVM host uses this same interpreter for each input turn. */
final class TestApp[S, M] private (
    app: App[S, M],
    phase: Phase[S, M],
    val snapshot: Snapshot
):
  def state: S = phase match
    case Phase.Running(value, _, _) => value
    case Phase.Stopped(value) => value

  def stopped: Boolean = phase match
    case Phase.Stopped(_) => true
    case _ => false

  def focus: Option[Id] = phase match
    case Phase.Running(_, layout, path) => path.active(layout).map(_.id)
    case _ => None

  def conflicts: Set[Id] = phase match
    case Phase.Running(_, layout, _) => layout.conflicts
    case _ => Set.empty

  def text: String = snapshot.frame.text
  def press(key: Key): TestApp[S, M] = step(Event.Press(key))
  def send(message: M): TestApp[S, M] = step(Event.Message(message))
  def resize(size: Viewport): TestApp[S, M] = step(Event.Resize(size))

  def step(event: Event[M]): TestApp[S, M] = phase match
    case Phase.Stopped(_) => this
    case Phase.Running(value, layout, path) =>
      val active = path.active(layout)
      def stop(end: S) = new TestApp(app, Phase.Stopped(end), snapshot)
      def dispatch(message: M): TestApp[S, M] = app.update(value, message) match
        case Action.Continue(next) => TestApp.mount(app, next, snapshot.size, path)
        case Action.Focus(next, id) => TestApp.mount(app, next, snapshot.size, path, Some(id))
        case Action.Exit(end) => stop(end)
      event match
        case Event.Message(message) => dispatch(message)
        case Event.Resize(size) =>
          if size == snapshot.size then this else TestApp.mount(app, value, size, path)
        case Event.Press(Key.Interrupt | Key.Eof) => stop(value)
        case Event.Press(key @ (Key.Tab | Key.BackTab)) =>
          val targets = layout.targets
          active match
            case None => this
            case Some(current) =>
              val delta = if key == Key.Tab then 1 else -1
              val next = targets(Math.floorMod(targets.indexOf(current) + delta, targets.size))
              TestApp.paint(app, value, snapshot.size, layout, path.resolve(layout, Some(next.id)))
        case Event.Press(key) =>
          active
            .flatMap(_.handle(key))
            .orElse {
              layout.routing match
                case Routing.Modal(_) => None
                case Routing.Normal => app.shortcut(value, key)
            }
            .fold(this)(dispatch)
      end match
end TestApp

object TestApp:
  def apply[S, M](app: App[S, M], size: Viewport): TestApp[S, M] =
    mount(app, app.initial, size, FocusPath(Vector.empty))

  private def mount[S, M](
      app: App[S, M],
      state: S,
      size: Viewport,
      prior: FocusPath,
      request: Option[Id] = None
  ): TestApp[S, M] =
    val layout = app.view(state).layout(size, app.theme)
    paint(app, state, size, layout, prior.resolve(layout, request))

  private def paint[S, M](
      app: App[S, M],
      state: S,
      size: Viewport,
      layout: Layout[M],
      path: FocusPath
  ): TestApp[S, M] =
    val drawing = Drawing(path.layers.dropRight(1) :+ path.active(layout).map(_.id), Focus.Active)
    val frame = layout.draw(drawing).fit(size).resolve(app.theme)
    new TestApp(app, Phase.Running(state, layout, path), Snapshot(size, frame))
end TestApp
