package moonrockz.tck

import java.nio.channels.FileChannel
import java.nio.file.{Files, Path, StandardOpenOption}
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
    // The consumer owns these baselines separately from the replaceable upstream export.
    val j1 = Files.readString(Path.of("conformance/j1.txt")).linesIterator.toList
    val j2 = Files.readString(Path.of("conformance/j2.txt")).linesIterator.toList
    require(j1.size == 33 && j1.forall(!_.startsWith("@case.j2.")), "Invalid J1 inventory")
    require(j2.nonEmpty && j2.forall(_.startsWith("@case.j2.")), "Invalid J2 inventory")
    val files = Kit.read(kit)
    val suite = checked(
      Audit.suiteRevision(Files.readString(Path.of("conformance/suite.lock")), files)
    )
    val verified = checked(
      Audit.verify(
        checked(Audit.decode[Lock](Files.readString(lock))),
        files,
        pin,
        Files.readAllBytes(reference),
        (j1 ++ j2).sorted
      )
    )
    println(
      s"Verified ${verified.required.size} MoonSpec JS cases at $pin, runner ${verified.kitRevision}, suite $suite"
    )
    verified
  end verify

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
    // Serialize comparisons in one checkout. Closing the channel releases the lock on failure.
    Using.resource(
      FileChannel
        .open(output.resolve("compare.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
    ) { channel =>
      require(channel.tryLock() != null, "Another comparison is running")
      compareLocked()
    }

  private def compareLocked(): Unit =
    val scalaReport = output.resolve("scala.json")
    val moonReport = output.resolve("reference.json")
    val _ = Files.deleteIfExists(scalaReport)
    val _ = Files.deleteIfExists(moonReport)
    val head = revision()
    val before = verify()
    val run = freshExecution(output) { file =>
      // A persistent sbt server can inherit an earlier caller's environment.
      val process =
        new ProcessBuilder("sbt", "--server", "--batch", "acceptance/testFull").inheritIO()
      val _ = process.environment().put("LANDER_TCK_OUTPUT", file.toAbsolutePath.toString)
      process.start().waitFor()
    }
    require(verify() == before && revision() == head, "Inputs changed during comparison")
    val report = checked(Audit.compare(before, head, run))
    val _ = Files.copy(reference, moonReport)
    val _ = Files.writeString(scalaReport, Json.encode(report) + "\n")
    println(s"Matched ${report.cases.size} Scala JVM cases at $head. Reports in $output")
  end compareLocked

  private[tck] def freshExecution(directory: Path)(run: Path => Int): Execution =
    val fresh = Files.createTempFile(directory, "execution-", ".json")
    try
      require(run(fresh) == 0, "Acceptance run failed")
      require(Files.size(fresh) > 0, "No fresh Cucumber observations")
      checked(Audit.decode[Execution](Files.readString(fresh)))
    finally
      val _ = Files.deleteIfExists(fresh)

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
