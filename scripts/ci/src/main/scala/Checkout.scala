package moonrockz.ci

import java.io.{ByteArrayOutputStream, IOException, InputStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import scala.util.Using
import scala.util.control.NonFatal

/** Called inside the command's Sync boundary. A partial Git result is never proof of a skip. */
final class Checkout(directory: Path, environment: Map[String, String]):
  private def git[A](args: String*)(read: InputStream => A): A =
    val builder = new ProcessBuilder(("git" +: args)*).directory(directory.toFile)
    builder.environment().clear()
    environment.foreach { case (key, value) => val _ = builder.environment().put(key, value) }
    val process = builder.redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try
      val result = Using.resource(process.getInputStream)(read)
      if process.waitFor() != 0 then throw IOException("Git command failed")
      result
    finally
      if process.isAlive then
        val _ = process.destroyForcibly()

  private def parent(index: Int): String =
    git("rev-parse", s"HEAD^$index")(in => new String(in.readNBytes(128), UTF_8).trim)

  private def requirement(path: String): Boolean =
    path.startsWith("openspec/changes/") || path.startsWith(
      "openspec/specs/"
    ) || path == "openspec/ears.yaml"

  private def codeHash(): String =
    val digest = MessageDigest.getInstance("SHA-256")
    git("ls-tree", "-rz", "--full-tree", "HEAD") { input =>
      Checkout.entries(input) { entry =>
        val tab = entry.indexOf(9.toByte)
        if tab < 0 then throw IOException("Invalid Git tree entry")
        if !requirement(new String(entry, tab + 1, entry.length - tab - 1, UTF_8)) then
          digest.update(entry)
          digest.update(0.toByte)
      }
    }
    HexFormat.of().formatHex(digest.digest())

  def compare(selection: Selection, base: String, pr: Option[Wire.Event], repo: String): Selection =
    val withBrowser =
      if pr.isDefined then selection.copy(slices = selection.slices + Slice.Browser) else selection
    // A diff that cannot be proven may change any input, so each slice that a path can select runs.
    val unknown =
      if pr.isDefined then withBrowser.copy(slices = withBrowser.slices + Slice.Signalr)
      else selection
    if !base.matches("[0-9a-f]{40}") || base.forall(_ == '0') then unknown
    else
      try
        if pr.exists(e =>
            parent(1) != base || !e.pull_request.head.flatMap(_.sha).contains(parent(2))
          )
        then unknown
        else
          var changed = false
          var code = false
          var browser = false
          var signalr = false
          git("diff", "--no-renames", "--name-only", "-z", base, "HEAD", "--") { input =>
            Checkout.entries(input) { entry =>
              changed = true
              val path = new String(entry, UTF_8)
              if !requirement(path) then code = true
              if Policy.browserInput(path) then browser = true
              if Policy.signalrInput(path) then signalr = true
            }
          }
          if !changed then unknown
          else if !code then Selection(Set.empty)
          else
            val sameRepo = pr.filter(e =>
              repo.nonEmpty && e.pull_request.head
                .flatMap(_.repo)
                .flatMap(_.full_name)
                .contains(repo)
            )
            val chosen = if browser then withBrowser else selection
            // A pull request that changes a SignalR input also runs the real peers.
            val peers =
              if signalr && pr.isDefined then chosen.copy(slices = chosen.slices + Slice.Signalr)
              else chosen
            peers.copy(suffix = sameRepo.map(e => e.number.toLong.toString + "-" + codeHash()))
          end if
      catch
        case NonFatal(_) =>
          System.err.println(
            "Cannot prove the diff or code hash. Running all selected slices without reuse."
          )
          unknown
    end if
  end compare
end Checkout

object Checkout:
  // Preserve raw bytes through the digest, including tabs and non-UTF-8 paths.
  private[ci] def entries(input: InputStream)(consume: Array[Byte] => Unit): Unit =
    val buffer = new Array[Byte](32768)
    val entry = new ByteArrayOutputStream()
    var total = 0
    var n = input.read(buffer)
    while n != -1 do
      total += n
      if total > 64 * 1024 * 1024 then throw IOException("Git output exceeded 64 MiB")
      var start = 0
      var i = 0
      while i < n do
        if buffer(i) == 0 then
          entry.write(buffer, start, i - start)
          if entry.size() > 0 then consume(entry.toByteArray)
          entry.reset()
          start = i + 1
        i += 1
      entry.write(buffer, start, n - start)
      n = input.read(buffer)
    if entry.size() != 0 then throw IOException("Incomplete Git output")
  end entries
end Checkout
