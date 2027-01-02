package moonrockz.lander.testkit

import kyo.*

/** Keeps the compile time of long `for` blocks in tests low. Import `LongFor.*` in a test file.
  *
  * The `flatMap` of Kyo is `inline`, so the compiler types the rest of a `for` block again at each
  * step. The cost grows with the square of the number of steps. This `flatMap` does the same work
  * through one call of `map`, and it is not `inline`. An imported extension wins over the one in
  * the companion of `<`, so the `for` blocks of the file need no change.
  *
  * Use it in tests only: production code keeps the faster inline version.
  */
object LongFor:
  extension [A, S](effect: A < S)
    def flatMap[B, S2](next: A => B < S2)(using Frame): B < (S & S2) = effect.map(next)
