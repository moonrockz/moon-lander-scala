package moonrockz.tck

import java.nio.file.{Files, Path}
import kyo.{Json, Result, Sync, <}
import scala.util.Using
import scala.util.control.NonFatal

object Tck:
  private val kit = Path.of("modules/acceptance/src/test/resources/features/tck")
  private val reference = Path.of("conformance/reference.json")
  private val lock = Path.of("conformance/lock.json")
  private val output = Path.of("target/tck")

  private def checked[A](result: Result[Invalid, A]): A = result match
    case Result.Success(value) => value
    case Result.Failure(error) => throw new IllegalArgumentException(error.reason)
    case Result.Panic(error) => throw error

  private def verify(): Report =
    val pin = checked(Audit.pin(Files.readString(Path.of("openspec/port.yaml"))))
    val verified = checked(
      Audit.verify(
        checked(Audit.decode[Lock](Files.readString(lock))),
        Kit.read(kit),
        pin,
        Files.readAllBytes(reference)
      )
    )
    println(
      s"Verified ${verified.required.size} MoonSpec JS cases at $pin, kit ${verified.kitRevision}"
    )
    verified

  private def git(args: String*): String =
    val process =
      new ProcessBuilder(("git" +: args)*).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val result = Using.resource(process.getInputStream)(_.readAllBytes())
    require(process.waitFor() == 0, "Cannot determine Git revision")
    new String(result, java.nio.charset.StandardCharsets.UTF_8).trim

  private def revision(): String =
    require(
      git("status", "--porcelain", "--untracked-files=all").isEmpty,
      "Commit or set aside local changes before comparing revisions"
    )
    git("rev-parse", "HEAD")

  private def compare(): Unit =
    val _ = Files.createDirectories(output)
    val scalaReport = output.resolve("scala.json")
    val moonReport = output.resolve("reference.json")
    val _ = Files.deleteIfExists(scalaReport)
    val _ = Files.deleteIfExists(moonReport)
    val head = revision()
    val before = verify()
    // A unique output makes a skipped test or an old sbt result fail closed.
    val fresh = Files.createTempFile(output, "execution-", ".json")
    try
      // sbt's long-lived server may have inherited another invocation's environment.
      val command =
        s"""set acceptance / Test / javaOptions += "-Dlander.tck.output=" + file("target/tck/${fresh.getFileName}").getAbsolutePath; acceptance/testFull"""
      val process = new ProcessBuilder("sbt", command).inheritIO()
      require(process.start().waitFor() == 0, "Acceptance run failed")
      val run = checked(Audit.decode[Execution](Files.readString(fresh)))
      require(verify() == before && revision() == head, "Inputs changed during comparison")
      val report = checked(Audit.compare(before, head, run))
      val _ = Files.copy(reference, moonReport)
      val _ = Files.writeString(scalaReport, Json.encode(report) + "\n")
      println(s"Matched ${report.cases.size} Scala JVM cases at $head. Reports in $output")
    finally
      val _ = Files.deleteIfExists(fresh)
  end compare

  private def run(args: List[String]): Unit < Sync = Sync.defer {
    args match
      case List("verify") => val _ = verify()
      case List("compare") => compare()
      case _ => throw new IllegalArgumentException("Expected verify or compare")
  }

  def main(args: Array[String]): Unit =
    import kyo.AllowUnsafe.embrace.danger
    try Sync.Unsafe.evalOrThrow(run(args.toList))
    catch
      case NonFatal(error) =>
        System.err.println(error.getMessage)
        sys.exit(1)
end Tck
