package moonrockz.lander.hosting.tck

import scala.scalajs.js.timers.setTimeout

/** A later turn of the event loop, as the pinned `foreign_probe`. */
object ForeignTurn:
  def start(turn: () => Unit): Unit =
    val _ = setTimeout(0)(turn())
