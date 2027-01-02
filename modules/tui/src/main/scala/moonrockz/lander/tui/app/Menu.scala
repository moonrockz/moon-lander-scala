package moonrockz.lander.tui.app

import moonrockz.lander.tui.{Columns, Mark, Rows}

/** Labels are free text. Only actionable entries carry an application value. */
final case class Menu[+A](title: String, items: Vector[Menu.Item[A]]):
  private[app] lazy val enabled: Vector[Rows] =
    items.indices.collect {
      case i if items(i).selectable => Rows(i)
    }.toVector

object Menu:
  enum Item[+A]:
    case Command(label: String, value: A)
    case Check(label: String, mark: Mark, value: A)
    case Branch(menu: Menu[A])
    case Disabled(label: String)
    case Separator

    private[app] def selectable: Boolean = this match
      case Disabled(_) | Separator => false
      case _ => true

    private[app] def caption: String = this match
      case Command(label, _) => label
      case Check(label, mark, _) => (if mark == Mark.Marked then "[x] " else "[ ] ") + label
      case Branch(menu) => menu.title + " >"
      case Disabled(label) => "- " + label
      case Separator => ""
  end Item
end Menu

/** A passive strip until the application opens a snapshot for the current context. */
final class MenuBar[+A] private (val groups: Vector[Menu[A]]):
  def open: MenuBar.Open[A] = MenuBar.start(this, Columns(0))
  def open(title: String): Option[MenuBar.Open[A]] =
    val idx = groups.indexWhere(_.title == title)
    Option.when(idx >= 0)(MenuBar.start(this, Columns(idx)))
  private[app] def openAt(index: MenuBar.GroupIndex): MenuBar.Open[A] =
    MenuBar.start(this, Columns(index.value.max(0).min(groups.size - 1)))

object MenuBar:
  final private[app] case class GroupIndex private[app] (value: Int)

  def apply[A](first: Menu[A], more: Menu[A]*): MenuBar[A] =
    new MenuBar(first +: more.toVector)

  final private case class Level[+A](menu: Menu[A], index: Rows):
    def selected: Option[Rows] = menu.enabled.lift(index.count)

  private def start[A](bar: MenuBar[A], group: Columns): Open[A] =
    new Open(bar, group, Level(bar.groups(group.count), Rows(0)), Nil)

  /** The application owns this immutable session until invocation or dismissal. */
  final class Open[+A] private[MenuBar] (
      val bar: MenuBar[A],
      private[app] val group: Columns,
      private val level: Level[A],
      private val parents: List[Level[A]]
  ):
    def menu: Menu[A] = level.menu
    def selected: Option[Rows] = level.selected
    def current: Option[Menu.Item[A]] = selected.map(row => menu.items(row.count))

    private[app] def switchGroup(index: MenuBar.GroupIndex): Open[A] =
      start(bar, Columns(index.value.max(0).min(bar.groups.size - 1)))

    private[app] def invokeRow[M](
        row: Rows,
        move: Open[A] => M,
        invoke: A => M
    ): Option[M] =
      import Menu.Item.*
      menu.items.lift(row.count).flatMap {
        case Command(_, value) => Some(invoke(value))
        case Check(_, _, value) => Some(invoke(value))
        case Branch(child) =>
          Some(move(new Open(bar, group, Level(child, Rows(0)), level :: parents)))
        case Disabled(_) | Separator => None
      }

    private[app] def handle[M](
        key: Key,
        move: Open[A] => M,
        invoke: A => M,
        dismiss: => M
    ): Option[M] =
      import Menu.Item.*
      def step(next: Columns) = Some(move(start(bar, next)))
      def previous = step(Columns(Math.floorMod(group.count - 1, bar.groups.size)))
      def next = step(Columns((group.count + 1) % bar.groups.size))
      def back = parents match
        case head :: tail => Some(move(new Open(bar, group, head, tail)))
        case Nil => Some(dismiss)
      def descend(child: Menu[A]) =
        Some(move(new Open(bar, group, Level(child, Rows(0)), level :: parents)))
      val count = menu.enabled.size
      def select(index: => Rows) =
        Option.when(count > 0)(move(new Open(bar, group, level.copy(index = index), parents)))
      key match
        case Key.Escape => back
        case Key.F9 => Some(dismiss)
        case Key.Text('[') => previous
        case Key.Text(']') => next
        case Key.Left => if parents.isEmpty then previous else back
        case Key.Right =>
          current match
            case Some(Branch(child)) => descend(child)
            case _ if parents.isEmpty => next
            case _ => None
        case Key.Up => select(Rows(Math.floorMod(level.index.count - 1, count)))
        case Key.Down => select(Rows((level.index.count + 1) % count))
        case Key.Home => select(Rows(0))
        case Key.End => select(Rows(count - 1))
        case Key.Enter =>
          current match
            case Some(Command(_, value)) => Some(invoke(value))
            case Some(Check(_, _, value)) => Some(invoke(value))
            case Some(Branch(child)) => descend(child)
            case _ => None
        case _ => None
      end match
    end handle
  end Open
end MenuBar
