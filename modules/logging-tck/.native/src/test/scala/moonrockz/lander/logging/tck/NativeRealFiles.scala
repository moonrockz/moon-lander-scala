package moonrockz.lander.logging.tck

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Paths}
import java.util.concurrent.atomic.AtomicLong
import kyo.{Async, Scope, Sync, <}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.{FileIo, LogDirectory, NativeFiles}
import scala.scalanative.unsafe.*

/** The Scala Native file system adapter and a second way to its directories, in a temporary
  * directory of the process. The second way is the Java library of Scala Native and the C source
  * `moonrockz_lander_files_test.c`, and shares no code with the adapter. The ownership of the
  * adapter is a lock of the operating system on the marker file.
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
    Option.when(kind(file) == "file")(new String(content(file), UTF_8))
  }

  def putFile(directory: LogDirectory, name: String, text: String): Unit < Async = Sync.defer {
    val _ = Files.write(Paths.get(s"${directory.value}/$name"), text.getBytes(UTF_8))
  }

  def putDirectory(directory: LogDirectory, name: String): Unit < Async = Sync.defer {
    if !new File(s"${directory.value}/$name").mkdir() then
      sys.error(s"no directory $name in ${directory.value}")
  }
end NativeRealFiles

/** The functions of `moonrockz_lander_files_test.c`, which has the meaning of each result. */
@extern
private object TestGlue:
  @name("moonrockz_lander_files_test_lock")
  def lock(path: CString, jvm: CInt): CInt = extern
  @name("moonrockz_lander_files_test_holds")
  def holds(file: CInt, jvm: CInt): CInt = extern
  @name("moonrockz_lander_files_test_unlock")
  def unlock(file: CInt, jvm: CInt): CInt = extern
  @name("moonrockz_lander_files_test_close")
  def close(file: CInt): Unit = extern
  @name("moonrockz_lander_files_test_open")
  def open(path: CString): CInt = extern
  @name("moonrockz_lander_files_test_read")
  def read(file: CInt, bytes: Ptr[Byte], size: CInt): CInt = extern
  @name("moonrockz_lander_files_test_link")
  def link(link: CString, target: CString): CInt = extern
  @name("moonrockz_lander_files_test_fifo")
  def fifo(path: CString): CInt = extern
  @name("moonrockz_lander_files_test_junction")
  def junction(link: CString, target: CString): CInt = extern
end TestGlue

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
      s"${base.stripSuffix("/").stripSuffix("\\")}/lander-file-io-${System.nanoTime()}-${made.incrementAndGet()}"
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
    content(path).iterator.map(_ & 0xff).toVector

  private def content(path: String): Array[Byte] = Zone.acquire { implicit zone =>
    val file = TestGlue.open(toCString(path, UTF_8))
    if file < 0 then sys.error(s"no open of $path")
    try
      val part = new Array[Byte](4096)
      Iterator
        .continually(TestGlue.read(file, part.at(0), part.length))
        .map(count => if count < 0 then sys.error(s"no read of $path") else count)
        .takeWhile(_ > 0)
        .foldLeft(Array.empty[Byte])((all, count) => all ++ part.take(count))
    finally TestGlue.close(file)
  }

  /** Create the symbolic link `link` to `target`. It gives false when the platform made no link. */
  def symbolicLink(link: String, target: String): Boolean = Zone.acquire { implicit zone =>
    TestGlue.link(toCString(link, UTF_8), toCString(target, UTF_8)) != 0
  }

  /** Create the junction `link` to the directory `target`. Only Windows has junctions. */
  def junction(link: String, target: String): Boolean = Zone.acquire { implicit zone =>
    TestGlue.junction(toCString(link, UTF_8), toCString(target, UTF_8)) != 0
  }

  /** Create a FIFO at `path`. It gives false when the platform made none. */
  def fifo(path: String): Boolean =
    Zone.acquire(implicit zone => TestGlue.fifo(toCString(path, UTF_8)) != 0)

  /** Move the directory `from` to `to`, and create a new directory at `from`. */
  def replace(from: String, to: String): Boolean =
    new File(from).renameTo(new File(to)) && new File(from).mkdir()

  /** Create the file at `path`. It gives false when the process cannot. */
  def opens(path: String): Boolean =
    Zone.acquire(implicit zone => TestGlue.lock(toCString(path, UTF_8), Writer.Pinned.jvm)) match
      case file if file < 0 => false
      case file =>
        new TestLock(file, Writer.Pinned).unlock()
        true

  /** An open file that has the exclusive lock of the test. */
  final class TestLock private[NativeRealFiles] (file: Int, writer: Writer):
    /** True when the file is open and has its lock. */
    def holds: Boolean = TestGlue.holds(file, writer.jvm) != 0

    /** End the lock and close the file. */
    def unlock(): Unit =
      if TestGlue.unlock(file, writer.jvm) == 0 then sys.error("no end of the test lock")

  /** The part of a marker that another kind of writer locks. */
  enum Writer derives CanEqual:
    /** The pinned adapter, and on a POSIX platform each writer that takes `flock(2)`. */
    case Pinned

    /** `FileChannel.tryLock` of a JVM on Windows. */
    case Jvm

    private[NativeRealFiles] def jvm: Int = this match
      case Pinned => 0
      case Jvm => 1

  /** Open the file at `path`, create it when it is missing, and take the exclusive lock of `writer`
    * without a wait: none when another open file has the lock.
    */
  def lock(path: String, writer: Writer = Writer.Pinned): Option[TestLock] =
    Zone.acquire(implicit zone => TestGlue.lock(toCString(path, UTF_8), writer.jvm)) match
      case -1 => None
      case file if file < 0 => sys.error(s"no open of $path")
      case file => Some(new TestLock(file, writer))
end NativeRealFiles
