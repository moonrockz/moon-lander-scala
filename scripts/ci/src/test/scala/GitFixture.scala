package moonrockz.ci

import java.nio.file.{AccessDeniedException, Files, LinkOption, Path}
import java.nio.file.attribute.DosFileAttributeView
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Using
import scala.jdk.CollectionConverters.*
import kyo.{Json, Result}

/** Disposable PR merge checkout. Git hooks may export the caller's real index. */
final class GitFixture private (val dir: Path):
  val repo = "org/repo"
  val env = sys.env.filterNot(_._1.startsWith("GIT_")) ++ Map(
    "GIT_CONFIG_GLOBAL" -> (if java.io.File.separator == "\\" then "NUL" else "/dev/null"),
    "GIT_CONFIG_NOSYSTEM" -> "1"
  )
  val checkout = new Checkout(dir, env)
  def git(args: String*): String =
    val builder = new ProcessBuilder(("git" +: args)*).directory(dir.toFile)
    builder.environment().clear()
    env.foreach { case (key, value) => val _ = builder.environment().put(key, value) }
    val process = builder.redirectErrorStream(true).start()
    val text =
      Using.resource(process.getInputStream)(in => new String(in.readAllBytes(), UTF_8)).trim
    require(process.waitFor() == 0, text)
    text

  def write(path: String, content: String): Unit =
    val file = dir.resolve(path)
    Files.createDirectories(file.getParent)
    val _ = Files.writeString(file, content)
  private def commit(parents: String*) =
    git(
      (List("commit-tree", git("write-tree"), "-m", "fixture") ++ parents.flatMap(p =>
        List("-p", p)
      ))*
    )
  git("init", "-q", "-b", "main")
  git("config", "user.email", "fixture@example.invalid")
  git("config", "user.name", "Fixture")
  write("core.scala", "base")
  git("add", "-A")
  val base = commit()

  def merge(): Wire.Event =
    git("add", "-A")
    val head = commit(base)
    git("update-ref", "HEAD", commit(base, head))
    Wire.Event(
      7,
      Wire.Pull(
        Some(Wire.Revision(Some(base), None)),
        Some(Wire.Revision(Some(head), Some(Wire.Repo(Some(repo)))))
      )
    )

  def pr(event: Wire.Event, labels: List[String]): Selection =
    val body = Json.encode(event)
    Ci.select(
      "pull_request",
      body,
      repo,
      "",
      checkout,
      (owner, number) =>
        require(owner == repo && number == 7)
        Result.succeed(labels)
    ).getOrElse(sys.error("Unexpected PR failure"))
end GitFixture

object GitFixture:
  def use[A](f: GitFixture => A): A =
    val dir = Files.createTempDirectory("ci-merge-")
    try f(new GitFixture(dir))
    finally
      Using.resource(Files.walk(dir)) { paths =>
        paths.iterator().asScala.toList.reverse.foreach { path =>
          try Files.delete(path)
          catch
            // Git can mark loose objects read-only on Windows. Never follow links during cleanup.
            case _: AccessDeniedException
                if java.io.File.separator == "\\" &&
                  Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) =>
              Files
                .getFileAttributeView(
                  path,
                  classOf[DosFileAttributeView],
                  LinkOption.NOFOLLOW_LINKS
                )
                .setReadOnly(false)
              Files.delete(path)
        }
      }
    end try
  end use
end GitFixture
