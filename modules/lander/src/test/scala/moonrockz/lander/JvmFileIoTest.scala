package moonrockz.lander

import java.nio.file.{Files, LinkOption, Path}
import kyo.{Async, Result, Scope, Sync, <}
import kyo.test.*
import moonrockz.lander.logging.*
import moonrockz.lander.logging.tck.FileIoContract
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The JVM file system adapter under the contract of the TCK, on a temporary directory of the
  * process, and the rules that only this adapter has.
  */
class JvmFileIoTest extends FileIoContract[Path]:
  import JvmFileIoTest.*

  def fileIo: FileIo[Path] = JvmLogging.fileIo()

  def emptyDirectory: Path < (Async & Scope) =
    Scope.acquireRelease(Sync.defer(Files.createTempDirectory("lander-file-io")))(directory =>
      Sync.defer(deleteTree(directory))
    )

  def child(parent: Path, name: String): Path = parent.resolve(name)

  def names(directory: Path): Option[Vector[String]] < Async = Sync.defer {
    Option.when(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))(
      Using
        .resource(Files.list(directory))(_.iterator.asScala.map(_.getFileName.toString).toVector)
        .sorted
    )
  }

  def read(directory: Path, name: String): Option[String] < Async = Sync.defer {
    val file = directory.resolve(name)
    Option.when(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))(Files.readString(file))
  }

  def putFile(directory: Path, name: String, text: String): Unit < Async =
    Sync.defer(Files.writeString(directory.resolve(name), text)).unit

  def putDirectory(directory: Path, name: String): Unit < Async =
    Sync.defer(Files.createDirectory(directory.resolve(name))).unit

  private def textSettings(directory: Path): FileSettings[Path] =
    FileSettings(
      SinkName.file(SinkName.parse("acme.log").getOrElse(sys.error("a sink name"))),
      directory,
      FileSet(
        Stem.parse("acme").getOrElse(sys.error("a stem")),
        FileFormat.Text,
        RollingPolicy.Size(FileByteLimit.bytes(1024L).getOrElse(sys.error("a limit")))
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
            FileFault(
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
              FileFault(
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
  /** Only Windows refuses a symbolic link to a process that has no right to create one. */
  val windows: Boolean = sys.props.get("os.name").exists(_.startsWith("Windows"))

  /** Release the ownership of a step that succeeded. */
  def release(owned: Result[String, Ownership]): Result[String, Unit] < Async = owned match
    case Result.Success(ownership) => ownership.release
    case _ => Result.fail("no ownership")

  /** Delete `directory` with each entry below it, and do not follow a link. */
  def deleteTree(directory: Path): Unit =
    if Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) then
      Using.resource(Files.list(directory))(_.iterator.asScala.toVector).foreach(deleteTree)
    Files.deleteIfExists(directory): Unit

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
