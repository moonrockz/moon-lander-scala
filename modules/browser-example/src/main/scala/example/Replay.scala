package example

import moonrockz.lander.cases.BrowserCases
import moonrockz.lander.browser.BrowserToml
import moonrockz.lander.config.FileProblem
import scala.scalajs.js.annotation.JSExportTopLevel
import scala.scalajs.js.JSConverters.*

object Replay:
  @JSExportTopLevel("replay")
  def replay() = BrowserCases
    .verify(
      Some(text =>
        BrowserToml.document("/workspace/acme.toml", text).mapFailure(_ => FileProblem.InvalidToml)
      )
    )
    .toJSArray
