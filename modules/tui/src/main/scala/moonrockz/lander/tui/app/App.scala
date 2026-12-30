package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Logical input independent of host escape sequences. */
enum Key:
  case Up, Down, Left, Right, Tab, BackTab, Enter, Escape, Backspace, Interrupt, Eof
  case Text(value: Char)

/** Events from the driver or a deterministic test. */
enum Event[+M]:
  case Press(key: Key)
  case Resize(size: Viewport)
  case Message(value: M)

/** Exit carries the final state and stops further dispatch. */
enum Action[+S]:
  case Continue(state: S)
  case Exit(state: S)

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

private enum Phase[S, M]:
  case Running(value: S, layout: Layout[M], active: Option[Binding[M]])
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
    case Phase.Running(_, _, active) => active.map(_.id)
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
    case Phase.Running(value, layout, active) =>
      def stop(end: S) = new TestApp(app, Phase.Stopped(end), snapshot)
      def dispatch(message: M): TestApp[S, M] = app.update(value, message) match
        case Action.Continue(next) => TestApp.mount(app, next, snapshot.size, focus)
        case Action.Exit(end) => stop(end)
      event match
        case Event.Message(message) => dispatch(message)
        case Event.Resize(size) =>
          if size == snapshot.size then this else TestApp.mount(app, value, size, focus)
        case Event.Press(Key.Interrupt | Key.Eof) => stop(value)
        case Event.Press(key @ (Key.Tab | Key.BackTab)) =>
          val targets = layout.targets
          active match
            case None => this
            case Some(current) =>
              val delta = if key == Key.Tab then 1 else -1
              val next = targets(Math.floorMod(targets.indexOf(current) + delta, targets.size))
              TestApp.paint(app, value, snapshot.size, layout, Some(next))
        case Event.Press(key) =>
          active
            .flatMap(_.handle(key))
            .orElse {
              layout.routing match
                case Routing.Modal => None
                case Routing.Normal => app.shortcut(value, key)
            }
            .fold(this)(dispatch)
      end match
end TestApp

object TestApp:
  def apply[S, M](app: App[S, M], size: Viewport): TestApp[S, M] =
    mount(app, app.initial, size, None)

  private def mount[S, M](
      app: App[S, M],
      state: S,
      size: Viewport,
      prior: Option[Id]
  ): TestApp[S, M] =
    val layout = app.view(state).layout(size, app.theme)
    val active = layout.targets.find(b => prior.contains(b.id)).orElse(layout.targets.headOption)
    paint(app, state, size, layout, active)

  private def paint[S, M](
      app: App[S, M],
      state: S,
      size: Viewport,
      layout: Layout[M],
      active: Option[Binding[M]]
  ): TestApp[S, M] =
    val frame = layout.draw(active.map(_.id)).fit(size).resolve(app.theme)
    new TestApp(app, Phase.Running(state, layout, active), Snapshot(size, frame))
end TestApp
