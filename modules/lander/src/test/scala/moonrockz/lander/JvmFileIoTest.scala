package moonrockz.lander

import java.nio.file.{Files, Path}
import kyo.{Async, Kyo, Result, Scope, Sync, <}
import kyo.test.*
import moonrockz.lander.logging.*
import moonrockz.lander.logging.tck.FileIoContract
import moonrockz.lander.testkit.must

/** The JVM file system adapter under the contract of the TCK, on a temporary directory of the
  * process, and the rules that only this adapter has.
  */
class JvmFileIoTest extends FileIoContract[Path] with JvmRealFiles:
  import JvmFileIoTest.*

  private def textSettings(directory: Path): FileSettings[Path] =
    FileSettings(
      SinkName.file(must(SinkName.parse("acme.log"))),
      directory,
      FileSet(
        must(Stem.parse("acme")),
        FileFormat.Text,
        RollingPolicy.Size(must(FileByteLimit.bytes(1024L)))
      ),
      Retention.KeepAll,
      JsonProperties.OrderedArray,
      false
    )

  "R344 the JVM adapter" - {
    "a directory with the name of a log file is not opened and not removed" in Scope.run {
      for
        root <- emptyDirectory
        _ <- putDirectory(root, "acme_001.log")
        io = fileIo
        set = textSettings(root).files
        entry = set.parseName("acme_001.log").getOrElse(sys.error("an owned name"))
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, set.markerName)
        opened <- io.openAppend(root, entry)
        removed <- io.removeFile(root, entry)
        released <- release(owned)
        entries <- names(root)
      yield
        val reason = "not a regular log file"
        assert(opened.failure.contains(reason), opened.toString)
        assert(removed == Result.fail(reason))
        assert(released.isSuccess)
        assert(entries == Some(Vector("acme.log.lock", "acme_001.log")))
    }
  }

  "R348 the JVM adapter" - {
    "takes and directory steps that run at the same time leave no marker locked" in {
      val markers = Vector("a.lock", "b.lock", "c.lock", "d.lock")
      val round = Scope.run {
        for
          root <- emptyDirectory
          io = fileIo
          _ <- io.makeDirectory(root)
          taken <- Async.foreach(markers)(marker =>
            io.makeDirectory(root).andThen(io.takeOwnership(root, marker))
          )
          _ <- Kyo.foreachDiscard(taken)(_.foldError(_.release.unit, _ => ()))
          // Another adapter gets each marker, one after the other, when none is locked any more.
          next <- Kyo.foreach(markers) { marker =>
            val other = fileIo
            other.makeDirectory(root).andThen(other.takeOwnership(root, marker)).map { owned =>
              owned.foldError(_.release.andThen(owned.isSuccess), _ => false)
            }
          }
        yield (taken.count(_.isSuccess), next.forall(identity))
      }
      Kyo.fill(200)(round).map(rounds => assert(rounds.forall(_ == (1, true)), rounds.toString))
    }

    "a close retry leaves the next writer's local and operating system locks intact" in Scope.run {
      val closes = new java.util.concurrent.atomic.AtomicInteger()
      val failing = JvmLogging.fileIo { channel =>
        channel.close()
        if closes.incrementAndGet() == 1 then throw new java.io.IOException("marker close failed")
      }
      for
        root <- emptyDirectory
        first = FileOutput(textSettings(root), failing)
        one <- first.write("one\n")
        failed <- first.close
        second = FileOutput(textSettings(root), fileIo)
        two <- second.write("two\n")
        retry <- first.close
        third = FileOutput(textSettings(root), fileIo)
        refused <- third.write("three\n")
        _ <- third.close
        held <- Sync.defer(probe(root.resolve("acme.log.lock")))
        closed <- second.close
        free <- Sync.defer(probe(root.resolve("acme.log.lock")))
        contents <- read(root, "acme.log")
      yield
        assert(one.fault.isEmpty && two.fault.isEmpty)
        assert(failed.map(_.operation) == Vector(SinkOperation.ReleaseOwnership))
        assert(retry.isEmpty && closed.isEmpty)
        assert(held == "held" && free == "free", s"$held $free")
        assert(refused.fault.exists(_.detail == "another writer has the lock"), refused.toString)
        assert(closes.get() == 1)
        assert(contents.contains("one\ntwo\n"))
      end for
    }
  }

  "R345 the JVM adapter" - {
    "the second writer of a file set has the detail of the lock" in Scope.run {
      for
        root <- emptyDirectory
        first = FileOutput(textSettings(root), fileIo)
        one <- first.write("first\n")
        second <- FileOutput(textSettings(root), fileIo).write("second\n")
        closed <- first.close
      yield
        assert(one.fault.isEmpty && closed.isEmpty)
        assert(
          second.fault == Some(
            SinkFault(
              SinkOperation.AcquireOwnership,
              Some(root.resolve("acme.log.lock").toString),
              "another writer has the lock"
            )
          )
        )
    }

    "a step for a directory that the adapter did not make is refused" in Scope.run {
      for
        root <- emptyDirectory
        io = fileIo
        listed <- io.listDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        entries <- names(root)
      yield
        val reason = "the log directory was not created through this adapter"
        assert(listed == Result.fail(reason))
        assert(owned.failure.contains(reason))
        assert(entries == Some(Vector.empty))
    }

    "a symbolic log directory is refused, and no file follows it" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        link = root.resolve("logs")
        linked <- Sync.defer(symbolicLink(link, target))
        written <- FileOutput(textSettings(link), fileIo).write("one\n")
        entries <- names(target)
      yield
        assert(linked || windows, "the platform made no symbolic link")
        // A Windows process with no right to create a link has nothing to refuse.
        if linked then
          assert(
            written.fault == Some(
              SinkFault(
                SinkOperation.CreateDirectory,
                Some(link.toString),
                "symbolic log directory"
              )
            )
          )
        assert(entries == Some(Vector.empty))
    }

    "a symbolic link with the name of a log file is not opened and not removed" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        other = target.resolve("other.txt")
        _ <- Sync.defer(Files.writeString(other, "keep"))
        linked <- Sync.defer(symbolicLink(root.resolve("acme_001.log"), other))
        io = fileIo
        set = textSettings(root).files
        entry = set.parseName("acme_001.log").getOrElse(sys.error("an owned name"))
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, set.markerName)
        opened <- io.openAppend(root, entry)
        removed <- io.removeFile(root, entry)
        listed <- io.listDirectory(root)
        released <- release(owned)
        text <- Sync.defer(Files.readString(other))
      yield
        assert(linked || windows, "the platform made no symbolic link")
        if linked then
          val reason = "not a regular log file"
          assert(opened.failure.contains(reason), opened.toString)
          assert(removed == Result.fail(reason))
          assert(
            listed.map(_.map(entry => entry.name -> entry.regular).toMap) ==
              Result.succeed(Map("acme.log.lock" -> true, "acme_001.log" -> false)),
            listed.toString
          )
        assert(released.isSuccess)
        assert(text == "keep")
    }

    "one adapter value serves one writer in one directory" in Scope.run {
      for
        root <- emptyDirectory
        other <- emptyDirectory
        io = fileIo
        made <- io.makeDirectory(root)
        second <- io.makeDirectory(other)
        owned <- io.takeOwnership(root, "acme.log.lock")
        again <- io.takeOwnership(root, "other.log.lock")
        entries <- names(root)
        released <- release(owned)
        later <- io.takeOwnership(root, "other.log.lock")
        last <- release(later)
        elsewhere <- names(other)
      yield
        assert(made.isSuccess && owned.isSuccess && released.isSuccess, s"$made $owned $released")
        assert(second == Result.fail("this adapter serves another log directory"))
        assert(again.failure.contains("this adapter serves one writer"), again.toString)
        // The refused steps made nothing, and the adapter serves a writer again after the release.
        assert(entries == Some(Vector("acme.log.lock")) && elsewhere == Some(Vector.empty))
        assert(later.isSuccess && last.isSuccess, s"$later $last")
    }

    "a log file that became a symbolic link is not opened" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        other = target.resolve("other.txt")
        _ <- Sync.defer(Files.writeString(other, "keep"))
        linked <- Sync.defer(symbolicLink(root.resolve("acme.log"), other))
        output = FileOutput(textSettings(root), fileIo)
        written <- output.write("one\n")
        closed <- output.close
        text <- Sync.defer(Files.readString(other))
        next <- read(root, "acme_001.log")
      yield
        // The link has an owned name, so the plan counts it and the writer opens the next name.
        assert(linked || windows, "the platform made no symbolic link")
        assert(written.fault.isEmpty && closed.isEmpty)
        assert(text == "keep")
        if linked then assert(next == Some("one\n"))
    }
  }

  "R346 the JVM adapter" - {
    "half of a surrogate pair is written as three bytes, as the byte count of the plan" in Scope
      .run {
        for
          root <- emptyDirectory
          output = FileOutput(textSettings(root), fileIo)
          text = "a\ud800b\n"
          written <- output.write(text)
          closed <- output.close
          bytes <- Sync.defer(Files.readAllBytes(root.resolve("acme.log")).toVector)
        yield
          assert(written.fault.isEmpty && closed.isEmpty)
          assert(bytes == Vector[Byte]('a', 0xef.toByte, 0xbf.toByte, 0xbd.toByte, 'b', '\n'))
          assert(bytes.size.toLong == ByteCount.ofText(text).value)
      }
  }
end JvmFileIoTest

object JvmFileIoTest:
  /** Probe from a second JVM. A failed launch or a timeout cannot count as a held lock. */
  private def probe(marker: Path): String =
    val main = classOf[MarkerLockProbe]
    val classes = Path.of(main.getProtectionDomain.getCodeSource.getLocation.toURI)
    val child = new ProcessBuilder(
      Path.of(sys.props("java.home"), "bin", "java").toString,
      "-cp",
      classes.toString,
      main.getName,
      marker.toString
    ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try
      if !child.waitFor(20, java.util.concurrent.TimeUnit.SECONDS) || child.exitValue() != 0 then
        sys.error("marker lock probe failed")
      scala.util.Using.resource(child.inputReader())(_.readLine())
    finally
      if child.isAlive then
        val _ = child.destroyForcibly().waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
  end probe

  /** Only Windows refuses a symbolic link to a process that has no right to create one. */
  val windows: Boolean = sys.props.get("os.name").exists(_.startsWith("Windows"))

  /** Release the ownership of a step that succeeded. */
  def release(owned: Result[String, Ownership]): Result[String, Unit] < Async = owned match
    case Result.Success(ownership) => ownership.release
    case _ => Result.fail("no ownership")

  /** Create the symbolic link `link` to `target`. It gives false when the platform or the rights of
    * the process do not allow a link.
    */
  def symbolicLink(link: Path, target: Path): Boolean =
    try
      val _ = Files.createSymbolicLink(link, target)
      true
    catch
      case _: java.io.IOException | _: UnsupportedOperationException | _: SecurityException => false
end JvmFileIoTest
