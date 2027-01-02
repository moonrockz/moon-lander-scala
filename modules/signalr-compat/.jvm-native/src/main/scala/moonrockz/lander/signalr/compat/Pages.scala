package moonrockz.lander.signalr.compat

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import kyo.{Chunk, Sync, <}
import moonrockz.lander.signalr.{HttpRequest, HttpResponse}

/** The page of the browser pair and the linked client that it loads. The hub program serves both
  * beside the hub, so page and hub have one origin and the page needs no CORS header.
  */
final class Pages private (script: Chunk[Byte]):
  /** Answer a request for a path that is not of the hub: the page, the script, or `404`. */
  def respond(request: HttpRequest): HttpResponse < Sync =
    request.path match
      case Pages.PagePath => Pages.ok("text/html; charset=utf-8", Pages.PageBytes)
      case Pages.ScriptPath => Pages.ok("text/javascript; charset=utf-8", script)
      case _ => HttpResponse.bare(404)

object Pages:
  val PagePath = "/client.html"
  val ScriptPath = "/main.js"

  /** One page with one script. The fragment of its URL holds the arguments of the client. */
  val Page: String =
    """<!doctype html><html><head><meta charset="utf-8"><title>SignalR client</title></head>""" +
      s"""<body><script src="$ScriptPath"></script></body></html>"""

  private val PageBytes: Chunk[Byte] = Chunk.from(Page.getBytes(StandardCharsets.UTF_8))

  private def ok(contentType: String, body: Chunk[Byte]): HttpResponse =
    HttpResponse
      .make(200, Vector("Content-Type" -> contentType, "Cache-Control" -> "no-store"), body)
      .getOrElse(HttpResponse.bare(500))

  /** The pages for this script, which the test gives as bytes. */
  def of(script: Chunk[Byte]): Pages = new Pages(script)

  /** The pages for the linked script at `path`, or the reason why it cannot be read. */
  def read(path: Path): Either[String, Pages] =
    try Right(of(Chunk.from(Files.readAllBytes(path))))
    catch case _: java.io.IOException => Left(s"The linked script $path cannot be read.")
end Pages
