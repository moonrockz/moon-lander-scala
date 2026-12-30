package moonrockz.lander.testkit

import kyo.*

/** Take the value of a result that the test itself needs, such as a name or a limit that is valid.
  *
  * A failure is a fault of the test and not of the code under test, so it throws, with the place of
  * the call. Use [[Assertions]] for a result that the test checks.
  */
def must[E, A](result: Result[E, A])(using frame: Frame): A =
  result match
    case Result.Success(value) => value
    case other =>
      throw new IllegalStateException(
        s"A value that the test needs is not valid at ${frame.position.show}: $other"
      )

/** Take the value of an option that the test itself needs. `None` throws, with the place of the
  * call.
  */
def mustHave[A](option: Option[A])(using frame: Frame): A =
  option.getOrElse(
    throw new IllegalStateException(
      s"A value that the test needs is missing at ${frame.position.show}."
    )
  )
