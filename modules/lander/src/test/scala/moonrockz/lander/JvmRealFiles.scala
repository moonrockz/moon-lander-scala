package moonrockz.lander

import java.nio.file.{Files, LinkOption, Path}
import kyo.{Async, Scope, Sync, <}
import moonrockz.lander.logging.FileIo
import moonrockz.lander.logging.tck.{OwnershipRule, RealFiles}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The JVM file system adapter and a second way to its directories, on a temporary directory of the
  * process. The ownership of the adapter is a lock of the operating system.
  */
trait JvmRealFiles extends RealFiles[Path]:
  def fileIo: FileIo[Path] = JvmLogging.fileIo()

  def ownership: OwnershipRule = OwnershipRule.Lock

  def emptyDirectory: Path < (Async & Scope) =
    Scope.acquireRelease(Sync.defer(Files.createTempDirectory("lander-file-io")))(directory =>
      Sync.defer(JvmRealFiles.deleteTree(directory))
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
end JvmRealFiles

object JvmRealFiles:
  /** Delete `directory` with each entry below it, and do not follow a link. */
  def deleteTree(directory: Path): Unit =
    if Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) then
      Using.resource(Files.list(directory))(_.iterator.asScala.toVector).foreach(deleteTree)
    Files.deleteIfExists(directory): Unit
