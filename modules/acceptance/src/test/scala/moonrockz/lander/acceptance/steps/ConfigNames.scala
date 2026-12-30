package moonrockz.lander.acceptance.steps

import kyo.Frame
import moonrockz.lander.config.{FormatExtension, KeyPath, VirtualPath}
import moonrockz.lander.testkit.must

/** Names that the configuration journeys use, from the text that a test chooses. A text that breaks
  * the rule of its type throws, with the place of the test.
  */
private[steps] object ConfigNames:
  def fileExtension(text: String)(using Frame): FormatExtension = must(FormatExtension.parse(text))
  def key(text: String)(using Frame): KeyPath = must(KeyPath.parse(text))
  def virtualPath(text: String)(using Frame): VirtualPath = must(VirtualPath.parse(text))
