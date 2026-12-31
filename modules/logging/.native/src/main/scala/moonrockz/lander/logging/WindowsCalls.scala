package moonrockz.lander.logging

import java.nio.charset.StandardCharsets.UTF_8
import scala.annotation.tailrec
import scala.scalanative.unsafe.*

/** The functions of `moonrockz_lander_files_windows.c`, which has the meaning of each result. */
@extern
@blocking
private[logging] object WindowsGlue:
  /** The kind, the size, the volume, and the low and the high half of the file number. */
  type Found = CStruct5[Long, Long, Long, Long, Long]

  @name("moonrockz_lander_files_entry")
  def entry(path: CString, follow: CInt, found: Ptr[Found]): CInt = extern

  @name("moonrockz_lander_files_status")
  def status(descriptor: CInt, found: Ptr[Found]): CInt = extern

  @name("moonrockz_lander_files_make_directory")
  def makeDirectory(path: CString): CInt = extern

  @name("moonrockz_lander_files_open")
  def open(path: CString, log: CInt): CInt = extern

  @name("moonrockz_lander_files_lock")
  def lock(descriptor: CInt): CInt = extern

  @name("moonrockz_lander_files_close")
  def close(descriptor: CInt, locked: CInt): CInt = extern

  @name("moonrockz_lander_files_write")
  def write(descriptor: CInt, bytes: Ptr[Byte], length: CInt): CInt = extern

  @name("moonrockz_lander_files_read_byte")
  def readByte(descriptor: CInt, offset: CLongLong, byte: Ptr[Byte]): CInt = extern

  @name("moonrockz_lander_files_remove")
  def remove(path: CString): CInt = extern

  @name("moonrockz_lander_files_list")
  def list(path: CString, error: Ptr[CInt]): CVoidPtr = extern

  @name("moonrockz_lander_files_next")
  def next(listing: CVoidPtr, error: Ptr[CInt]): CString = extern

  @name("moonrockz_lander_files_end")
  def end(listing: CVoidPtr): Unit = extern

  @name("moonrockz_lander_files_text")
  def text(code: CInt, text: CString, size: CInt): Unit = extern
end WindowsGlue

/** The calls of Windows. An error number is one of `GetLastError`. */
private[logging] object WindowsCalls extends NativeCalls:
  import NativeCalls.*

  // The error numbers of winerror.h that the adapter handles.
  private val FileNotFound = 2
  private val PathNotFound = 3
  private val FileExists = 80
  private val AlreadyExists = 183
  private val StoppedOnSymlink = 681

  def error(call: String, code: Int): CallError =
    val failure = code match
      case FileNotFound | PathNotFound => CallFailure.Missing
      case FileExists | AlreadyExists => CallFailure.Exists
      case StoppedOnSymlink => CallFailure.Link
      case _ => CallFailure.Other
    val size = 1024
    val text = stackalloc[Byte](size)
    WindowsGlue.text(code, text, size)
    val reason = fromCString(text, UTF_8)
    CallError(failure, s"$call: ${if reason.isEmpty then s"error $code" else reason}")

  private def done(call: String, result: Int): Called[Unit] = counted(call, result).map(_ => ())

  private def counted(call: String, result: Int): Called[Int] =
    if result < 0 then Left(error(call, -result)) else Right(result)

  private def found(call: String)(read: Ptr[WindowsGlue.Found] => Int): Called[Entry] =
    val at = stackalloc[WindowsGlue.Found]()
    done(call, read(at)).map { _ =>
      val kind = at._1 match
        case 0L => Kind.Regular
        case 1L => Kind.Directory
        case 2L => Kind.Link
        case _ => Kind.Other
      Entry(kind, at._2, Identity(at._3, at._4, at._5))
    }

  def root(path: String): Option[String] =
    if path.startsWith("//") then
      path.substring(2).split("/", -1) match
        case Array(server, share, _*) => Some(s"//$server/$share")
        case _ => None
    else Option.when(!path.startsWith("/") && path.startsWith(":/", 1))(path.take(2))

  def makeDirectory(path: String): Called[Unit] =
    Zone.acquire(implicit zone => done("mkdir", WindowsGlue.makeDirectory(native(path))))

  def entry(path: String): Called[Entry] =
    Zone.acquire(implicit zone => found("stat")(WindowsGlue.entry(native(path), 0, _)))

  def leadsToDirectory(path: String): Boolean =
    Zone
      .acquire(implicit zone => found("stat")(WindowsGlue.entry(native(path), 1, _)))
      .exists(_.kind == Kind.Directory)

  def open(path: String, use: FileUse): Called[Descriptor] =
    val log = use match
      case FileUse.Marker => 0
      case FileUse.Log => 1
    Zone
      .acquire(implicit zone => counted("open", WindowsGlue.open(native(path), log)))
      .map(Descriptor.of)

  def lock(marker: Descriptor): Called[LockAnswer] =
    val state = WindowsGlue.lock(marker.number)
    if state < 0 then Right(LockAnswer.Held)
    else if state > 0 then Left(error("lock", state))
    else Right(LockAnswer.Taken)

  def closeMarker(marker: Descriptor): Called[Unit] =
    done("close", WindowsGlue.close(marker.number, 1))

  def close(file: Descriptor): Called[Unit] = done("close", WindowsGlue.close(file.number, 0))

  def status(file: Descriptor): Called[Entry] = found("stat")(WindowsGlue.status(file.number, _))

  def byteAt(log: Descriptor, offset: Long): Called[Option[Byte]] =
    val byte = stackalloc[Byte]()
    counted("read", WindowsGlue.readByte(log.number, offset, byte))
      .map(count => Option.when(count == 1)(!byte))

  def write(log: Descriptor, bytes: Array[Byte], offset: Int, length: Int): Called[Int] =
    counted("write", WindowsGlue.write(log.number, bytes.at(offset), length))

  def names(path: String): Called[Vector[String]] = Zone.acquire { implicit zone =>
    val failed = stackalloc[CInt]()
    val listing = WindowsGlue.list(native(path), failed)
    if listing == null then Left(error("list", !failed))
    else
      try
        val names = Vector.newBuilder[String]
        @tailrec def next(): Called[Vector[String]] =
          val name = WindowsGlue.next(listing, failed)
          if name != null then
            val text = fromCString(name, UTF_8)
            if text != "." && text != ".." then names += text
            next()
          else if !failed != 0 then Left(error("list", !failed))
          else Right(names.result())
        next()
      finally WindowsGlue.end(listing)
  }

  def remove(path: String): Called[Unit] =
    Zone.acquire(implicit zone => done("remove", WindowsGlue.remove(native(path))))
end WindowsCalls
