package moonrockz.lander.hosting.tck

/** A thread that is not a thread of Kyo. */
object ForeignTurn:
  def start(turn: () => Unit): Unit =
    val thread = new Thread(() => turn())
    thread.setDaemon(true)
    thread.start()
