package moonrockz.lander.tui.app

import moonrockz.lander.tui.Rows

/** A filterable single selection. Ambiguous keys are excluded before filtering. */
final class Picker[A, K] private (
    source: Vector[A],
    key: A => K,
    label: A => String,
    val query: String,
    val items: Vector[A],
    private[app] val cursor: Rows
):
  def current: Option[A] = items.lift(cursor.count)

  def select(id: K): Picker[A, K] =
    items.indexWhere(a => key(a) == id) match
      case i if i >= 0 => move(Rows(i))
      case _ => this

  private[app] def move(to: Rows): Picker[A, K] =
    new Picker(source, key, label, query, items, Rows(to.count.min(items.size - 1)))

  def filter(text: String): Picker[A, K] =
    val needle = text.toLowerCase(java.util.Locale.ROOT)
    val matches = source.filter(a => label(a).toLowerCase(java.util.Locale.ROOT).contains(needle))
    val next = new Picker(source, key, label, text, matches, Rows(0))
    current.fold(next)(a => next.select(key(a)))

  def replace(rows: Vector[A]): Picker[A, K] =
    val next = Picker(rows)(key, label).filter(query)
    current.fold(next)(a => next.select(key(a)))
end Picker

object Picker:
  def apply[A, K](rows: Vector[A])(key: A => K, label: A => String): Picker[A, K] =
    val counts = rows.groupMapReduce(key)(_ => 1)(_ + _)
    val unique = rows.filter(a => counts(key(a)) == 1)
    new Picker(unique, key, label, "", unique, Rows(0))
