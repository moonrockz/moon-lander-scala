package moonrockz.lander.logging.tck

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Paths}
import java.util.concurrent.atomic.AtomicLong
import kyo.{Async, Scope, Sync, <}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.{FileIo, LogDirectory, NativeFiles}
import scala.scalanative.posix.{fcntl, unistd}
import scala.scalanative.posix.sys.stat
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/** The Scala Native file system adapter and a second way to its directories, in a temporary
  * directory of the process. The second way is the Java library of Scala Native and its own
  * declaration of `flock(2)`, and shares no code with the adapter. The ownership of the adapter is
  * a lock of the operating system on the marker file.
  */
trait NativeRealFiles extends RealFiles[LogDirectory]:
  import NativeRealFiles.*

  def fileIo: FileIo[LogDirectory] = NativeFiles.fileIo()

  def ownership: OwnershipRule = OwnershipRule.Lock

  def emptyDirectory: LogDirectory < (Async & Scope) =
    Scope.acquireRelease(Sync.defer(temporary()))(made =>
      Sync.defer(deleteTree(new File(made.value)))
    )

  def child(parent: LogDirectory, name: String): LogDirectory =
    directory(s"${parent.value}/$name")

  def names(directory: LogDirectory): Option[Vector[String]] < Async = Sync.defer {
    Option.when(kind(directory.value) == "directory")(entries(new File(directory.value)).sorted)
  }

  def read(directory: LogDirectory, name: String): Option[String] < Async = Sync.defer {
    val file = s"${directory.value}/$name"
    Option.when(kind(file) == "file")(new String(Files.readAllBytes(Paths.get(file)), UTF_8))
  }

  def putFile(directory: LogDirectory, name: String, text: String): Unit < Async = Sync.defer {
    val _ = Files.write(Paths.get(s"${directory.value}/$name"), text.getBytes(UTF_8))
  }

  def putDirectory(directory: LogDirectory, name: String): Unit < Async = Sync.defer {
    if !new File(s"${directory.value}/$name").mkdir() then
      sys.error(s"no directory $name in ${directory.value}")
  }
end NativeRealFiles

/** `flock(2)` as the C library has it, for the lock that a test takes itself. */
@extern
private object TestLock:
  def flock(descriptor: CInt, operation: CInt): CInt = extern

object NativeRealFiles:
  private val made = new AtomicLong(0L)

  /** The log directory of an absolute path of the platform. */
  def directory(path: String): LogDirectory =
    AbsolutePath
      .parse(path)
      .flatMap(LogDirectory.fromAbsolute)
      .getOrElse(sys.error(s"not a log directory: $path"))

  /** A new directory below the temporary directory of the process. */
  def temporary(): LogDirectory =
    val base = Option(System.getProperty("java.io.tmpdir")).filter(_.nonEmpty).getOrElse("/tmp")
    val path =
      s"${base.stripSuffix("/")}/lander-file-io-${System.nanoTime()}-${made.incrementAndGet()}"
    if !new File(path).mkdir() then sys.error(s"no temporary directory $path")
    directory(path)

  /** The names of the entries of `folder`. */
  def entries(folder: File): Vector[String] =
    Option(folder.list()).fold(Vector.empty[String])(found => found.iterator.toVector)

  /** Delete `file` with each entry below it. A link is deleted and not followed. */
  def deleteTree(file: File): Unit =
    if kind(file.getPath) == "directory" then
      entries(file).foreach(name => deleteTree(new File(file, name)))
    val _ = file.delete()

  /** The kind of the entry at `path`, without following a link: `file`, `directory`, `link`,
    * `other`, or `none` when no entry is there.
    */
  def kind(path: String): String =
    import java.nio.file.LinkOption.NOFOLLOW_LINKS
    val entry = Paths.get(path)
    if Files.isSymbolicLink(entry) then "link"
    else if Files.isDirectory(entry, NOFOLLOW_LINKS) then "directory"
    else if Files.isRegularFile(entry, NOFOLLOW_LINKS) then "file"
    else if Files.exists(entry, NOFOLLOW_LINKS) then "other"
    else "none"

  /** The bytes of the file at `path`. */
  def bytes(path: String): Vector[Int] =
    Files.readAllBytes(Paths.get(path)).iterator.map(_ & 0xff).toVector

  /** Create the symbolic link `link` to `target`. It gives false when the platform made no link. */
  def symbolicLink(link: String, target: String): Boolean =
    try
      val _ = Files.createSymbolicLink(Paths.get(link), Paths.get(target))
      kind(link) == "link"
    catch case _: java.io.IOException => false

  /** Create a FIFO at `path`. It gives false when the platform made none. */
  def fifo(path: String): Boolean = Zone.acquire { implicit zone =>
    stat.mkfifo(toCString(path), 0x1b6.toUInt) == 0
  }

  /** Move the directory `from` to `to`, and create a new directory at `from`. */
  def replace(from: String, to: String): Boolean =
    new File(from).renameTo(new File(to)) && new File(from).mkdir()

  // `LOCK_EX | LOCK_NB`, which have the same numbers on Linux, macOS and the BSD family.
  private val exclusiveNow = 2 | 4

  /** Open the file at `path`, create it when it is missing, and take the exclusive lock of
    * `flock(2)` without a wait: the descriptor that has the lock, or none when another open file
    * has the lock.
    */
  def lock(path: String): Option[Int] = Zone.acquire { implicit zone =>
    val descriptor = fcntl.open(toCString(path), fcntl.O_RDWR | fcntl.O_CREAT, 0x1b6.toUInt)
    if descriptor < 0 then sys.error(s"no open of $path")
    else if TestLock.flock(descriptor, exclusiveNow) == 0 then Some(descriptor)
    else
      val _ = unistd.close(descriptor)
      None
  }

  /** True when `descriptor` is an open file that has its exclusive lock. */
  def holds(descriptor: Int): Boolean = TestLock.flock(descriptor, exclusiveNow) == 0

  /** Close `descriptor`, which releases its lock. */
  def unlock(descriptor: Int): Unit =
    val _ = unistd.close(descriptor)
end NativeRealFiles
