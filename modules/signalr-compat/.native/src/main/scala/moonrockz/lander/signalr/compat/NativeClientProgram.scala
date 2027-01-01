package moonrockz.lander.signalr.compat

/** The program that Scala Native links for the suite. With `backend-check` it checks the network
  * backend of the client in its own process (`R613`), and with other arguments it is the client of a
  * run.
  */
object NativeClientProgram:
  /** The first argument of the self-check. */
  val CheckWord = "backend-check"

  def main(arguments: Array[String]): Unit =
    if arguments.headOption.contains(CheckWord) then BackendCheck.main(arguments.drop(1))
    else ClientProgram.main(arguments)
