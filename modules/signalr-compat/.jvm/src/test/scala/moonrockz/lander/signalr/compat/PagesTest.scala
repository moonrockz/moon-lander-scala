package moonrockz.lander.signalr.compat

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.{HttpMethod, HttpRequest}

/** The hub program serves the page of the browser pair and the linked client beside the hub, so
  * both have one origin (`R151`).
  */
class PagesTest extends Test[Any]:
  private val script = "console.log('client')"
  private val pages = Pages.of(Chunk.from(script.getBytes(StandardCharsets.UTF_8)))

  private def get(target: String): HttpRequest =
    HttpRequest
      .parse(HttpMethod.Get, target)
      .getOrElse(sys.error(s"'$target' is no request target"))

  private def text(body: Chunk[Byte]): String = new String(body.toArray, StandardCharsets.UTF_8)

  "R151 the page is one document with one script, and the script is the linked client" in {
    for
      page <- pages.respond(get("/client.html"))
      linked <- pages.respond(get("/main.js?fresh=1"))
    yield
      assert(page.status == 200 && page.header("content-type").exists(_.startsWith("text/html")))
      assert(text(page.body) == Pages.Page)
      assert(Pages.Page.split("<script").length == 2 && Pages.Page.contains("""src="/main.js""""))
      assert(linked.status == 200)
      assert(linked.header("content-type").exists(_.startsWith("text/javascript")))
      assert(text(linked.body) == script)
  }

  "R151 each other path of the program that is not of the hub gives the status 404" in {
    for
      root <- pages.respond(get("/"))
      near <- pages.respond(get("/main.js.map"))
    yield assert(root.status == 404 && near.status == 404)
  }

  "R151 the hub program serves no page by default, reads the linked script of --page, and names a script that it cannot read" in {
    val directory = Files.createTempDirectory("signalr-compat-pages")
    val file = directory.resolve("main.js")
    val _ = Files.writeString(file, script)
    val missing = directory.resolve("none.js")
    assert(HubProgram.pagesOf(Vector.empty) == Right(None))
    assert(HubProgram.pagesOf(Vector("--page", file.toString)).exists(_.nonEmpty))
    assert(
      HubProgram.pagesOf(Vector("--page", missing.toString)).left.exists(_.contains("none.js"))
    )
    assert(HubProgram.pagesOf(Vector("--page")).isLeft)
    assert(HubProgram.pagesOf(Vector("--port", "1")).isLeft)
    assert(Pages.read(Path.of(file.toString)).isRight)
  }
end PagesTest
