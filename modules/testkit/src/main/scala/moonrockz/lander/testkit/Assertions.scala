package moonrockz.lander.testkit

import kyo.*
import kyo.test.*
import kyo.test.internal.TestBase

/** Checks that take a result apart. The value or the error comes back, so a test goes on with it.
  * Each one fails the test with the result that it found.
  */
trait Assertions:
  // `Test` and `PropertyTest` have no other type in common.
  self: TestBase[?] =>

  /** The value of a result that has to be a success. In a `map`, name the types:
    * `.map(succeeded[ClientError, Int])`.
    */
  protected def succeeded[E, A](result: Result[E, A])(using Frame, AssertScope): A =
    result match
      case Result.Success(value) => value
      case other => fail(s"The result is no success: $other")

  /** The error of a result that has to be a typed failure. A panic is not one. */
  protected def failed[E, A](result: Result[E, A])(using Frame, AssertScope): E =
    result match
      case Result.Failure(error) => error
      case other => fail(s"The result is no typed failure: $other")
end Assertions
