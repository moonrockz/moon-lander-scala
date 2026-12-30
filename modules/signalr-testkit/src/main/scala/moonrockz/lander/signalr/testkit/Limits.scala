package moonrockz.lander.signalr.testkit

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.*
import moonrockz.lander.testkit.must

/** Limits from a number that a test chooses. A number that is no valid limit throws, with the place
  * of the test.
  */
object Limits:
  def seconds(count: Long)(using Frame): TimeLimit = must(TimeLimit.ofSeconds(count))
  def millis(count: Long)(using Frame): TimeLimit = must(TimeLimit.ofMillis(count))
  def count(value: Int)(using Frame): CountLimit = must(CountLimit.of(value))
  def bytes(count: Int)(using Frame): SizeLimit = must(SizeLimit.bytes(count))
