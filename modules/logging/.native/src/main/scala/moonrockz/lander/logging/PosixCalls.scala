package moonrockz.lander.logging

import java.nio.charset.StandardCharsets.UTF_8
import scala.annotation.tailrec
import scala.scalanative.libc.string.strerror
import scala.scalanative.posix.{dirent, fcntl, unistd}
import scala.scalanative.posix.errno as codes
import scala.scalanative.posix.sys.stat
import scala.scalanative.posix.sys.statOps.*
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/** The functions of `moonrockz_lander_files.c`. */
@extern
private[logging] object PosixGlue:
  /** The open flag `O_NOFOLLOW` of this platform. */
  @name("moonrockz_lander_o_nofollow")
  def noFollow(): CInt = extern

  /** Take the exclusive lock of `flock(2)` for the open file of `descriptor`, without a wait: 0
    * when the open file has the lock, -1 when another open file has it, and the error number
    * otherwise.
    */
  @name("moonrockz_lander_lock")
  def lock(descriptor: CInt): CInt = extern

  /** The name of the next entry of the directory stream, or null at the end and at an error.
    * `error` is 0 at the end.
    */
  @name("moonrockz_lander_next_name")
  def nextName(stream: CVoidPtr, error: Ptr[CInt]): CString = extern
end PosixGlue

/** The calls of a POSIX platform. An error number is one of `errno`. */
private[logging] object PosixCalls extends NativeCalls:
  import NativeCalls.*

  // No open follows a link at its last name, waits for the reader of a FIFO, or stays open in a
  // program that this process starts.
  private lazy val guard: Int = PosixGlue.noFollow() | fcntl.O_NONBLOCK | fcntl.O_CLOEXEC

  def error(call: String, code: Int): CallError =
    val failure =
      if code == codes.ENOENT then CallFailure.Missing
      else if code == codes.EEXIST then CallFailure.Exists
      // The error of O_NOFOLLOW is ELOOP, and EMLINK on FreeBSD.
      else if code == codes.ELOOP || code == codes.EMLINK then CallFailure.Link
      else if code == codes.EINTR then CallFailure.Interrupted
      else CallFailure.Other
    CallError(failure, s"$call: ${fromCString(strerror(code))}")

  /** The result of a call that is below zero when it failed, with the reason in `errno`. */
  private def counted(call: String, result: Int): Called[Int] =
    if result < 0 then Left(error(call, codes.errno)) else Right(result)

  /** The result of a call that is 0 when it succeeded. A failed `lstat` of Scala Native gives 1. */
  private def done(call: String, result: Int): Called[Unit] =
    if result == 0 then Right(()) else Left(error(call, codes.errno))

  private def read(found: Ptr[stat.stat]): Entry =
    val mode = found.st_mode
    val kind =
      if stat.S_ISREG(mode) != 0 then Kind.Regular
      else if stat.S_ISDIR(mode) != 0 then Kind.Directory
      else if stat.S_ISLNK(mode) != 0 then Kind.Link
      else Kind.Other
    Entry(kind, found.st_size, Identity(found.st_dev.toLong, found.st_ino.toLong, 0L))

  def root(path: String): Option[String] = Option.when(path.startsWith("/"))("")

  def makeDirectory(path: String): Called[Unit] =
    Zone.acquire(implicit zone => done("mkdir", stat.mkdir(native(path), 0x1ff.toUInt)))

  def entry(path: String): Called[Entry] = Zone.acquire { implicit zone =>
    val found = stackalloc[stat.stat]()
    done("lstat", stat.lstat(native(path), found)).map(_ => read(found))
  }

  def leadsToDirectory(path: String): Boolean = Zone.acquire { implicit zone =>
    val found = stackalloc[stat.stat]()
    stat.stat(native(path), found) == 0 && stat.S_ISDIR(found.st_mode) != 0
  }

  // A new file is for the owner, the group and the others, as the mask of the process allows.
  def open(path: String, use: FileUse): Called[Descriptor] =
    val flags = use match
      case FileUse.Marker => fcntl.O_WRONLY | fcntl.O_CREAT
      case FileUse.Log => fcntl.O_RDWR | fcntl.O_APPEND | fcntl.O_CREAT
    Zone
      .acquire { implicit zone =>
        counted("open", fcntl.open(native(path), flags | guard, 0x1b6.toUInt))
      }
      .map(Descriptor.of)

  def lock(marker: Descriptor): Called[LockAnswer] =
    val state = PosixGlue.lock(marker.number)
    if state < 0 then Right(LockAnswer.Held)
    else if state > 0 then Left(error("flock", state))
    else Right(LockAnswer.Taken)

  def closeMarker(marker: Descriptor): Called[Unit] = close(marker)

  def close(file: Descriptor): Called[Unit] = done("close", unistd.close(file.number))

  def status(file: Descriptor): Called[Entry] =
    val found = stackalloc[stat.stat]()
    done("fstat", stat.fstat(file.number, found)).map(_ => read(found))

  def byteAt(log: Descriptor, offset: Long): Called[Option[Byte]] =
    val byte = stackalloc[Byte]()
    val count = unistd.pread(log.number, byte, 1.toCSize, offset.toCSSize).toInt
    counted("pread", count).map(found => Option.when(found == 1)(!byte))

  def write(log: Descriptor, bytes: Array[Byte], offset: Int, length: Int): Called[Int] =
    counted("write", unistd.write(log.number, bytes.at(offset), length.toCSize))

  def names(path: String): Called[Vector[String]] = Zone.acquire { implicit zone =>
    val stream = dirent.opendir(native(path))
    if stream == null then Left(error("opendir", codes.errno))
    else
      try
        val failed = stackalloc[CInt]()
        val names = Vector.newBuilder[String]
        @tailrec def next(): Called[Vector[String]] =
          val name = PosixGlue.nextName(stream, failed)
          if name != null then
            val text = fromCString(name, UTF_8)
            if text != "." && text != ".." then names += text
            next()
          else if !failed != 0 then Left(error("readdir", !failed))
          else Right(names.result())
        next()
      finally
        val _ = dirent.closedir(stream)
    end if
  }

  def remove(path: String): Called[Unit] =
    Zone.acquire(implicit zone => done("unlink", unistd.unlink(native(path))))
end PosixCalls
