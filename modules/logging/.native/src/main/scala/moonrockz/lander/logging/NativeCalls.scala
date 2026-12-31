package moonrockz.lander.logging

import java.nio.charset.StandardCharsets.UTF_8
import scala.scalanative.meta.LinktimeInfo
import scala.scalanative.unsafe.*

/** The calls of the operating system that the file system adapter needs, on one platform. A test
  * replaces one of them. Each path is absolute, with `/` separators.
  */
private[logging] trait NativeCalls:
  import NativeCalls.*

  /** The part of `path` that names no directory of its own, such as `C:` or `//server/share` on
    * Windows and the empty text on a POSIX platform. None when `path` is not an absolute path here.
    */
  def root(path: String): Option[String]

  /** Create one directory. */
  def makeDirectory(path: String): Called[Unit]

  /** The entry at `path`. A link is not followed. */
  def entry(path: String): Called[Entry]

  /** True when `path` leads to a directory. A link is followed, as for each parent of a path. */
  def leadsToDirectory(path: String): Boolean

  /** Open the file at `path`, and create it when it is missing. The open follows no link at the
    * last name, waits for no other process and truncates nothing. A program that this process
    * starts does not get the open file.
    */
  def open(path: String, use: FileUse): Called[Descriptor]

  /** Take the exclusive lock of an open marker without a wait. */
  def lock(marker: Descriptor): Called[LockAnswer]

  /** Close a marker, which ends its lock. The marker is closed also when the call fails. */
  def closeMarker(marker: Descriptor): Called[Unit]

  /** Close a file that has no lock. */
  def close(file: Descriptor): Called[Unit]

  /** The entry of an open file. */
  def status(file: Descriptor): Called[Entry]

  /** The byte at `offset` of an open log file, or none when the file has no such byte. */
  def byteAt(log: Descriptor, offset: Long): Called[Option[Byte]]

  /** Write `length` bytes of `bytes` from `offset` to the end of a log file: the number of bytes
    * that the file took.
    */
  def write(log: Descriptor, bytes: Array[Byte], offset: Int, length: Int): Called[Int]

  /** The names of the entries of the directory at `path`, without `.` and `..`. */
  def names(path: String): Called[Vector[String]]

  /** Remove the entry at `path`, which is no directory. A link is removed and not followed. */
  def remove(path: String): Called[Unit]
end NativeCalls

private[logging] object NativeCalls:
  type Called[A] = Either[CallError, A]

  /** The number of an open file of this process: a descriptor of POSIX or a handle of Windows. */
  opaque type Descriptor = Int

  object Descriptor:
    def of(number: Int): Descriptor = number
    extension (descriptor: Descriptor) def number: Int = descriptor

  /** What the adapter does with a file that it opens. */
  enum FileUse derives CanEqual:
    /** Lock it. */
    case Marker

    /** Append to it, and read its last byte. */
    case Log

  enum LockAnswer derives CanEqual:
    case Taken

    /** Another open file has a lock on the marker. */
    case Held

  /** The failures that the adapter handles in a way of their own. */
  enum CallFailure derives CanEqual:
    /** No entry has the name. */
    case Missing

    /** An entry has the name already. */
    case Exists

    /** The entry is a link, and the open follows none. */
    case Link

    /** A signal stopped the call before it did anything. */
    case Interrupted

    case Other

  /** A failed call, with the text for people: the name of the call and the reason of the operating
    * system.
    */
  final case class CallError(failure: CallFailure, text: String) derives CanEqual

  /** The kind of an entry of a directory. */
  enum Kind derives CanEqual:
    case Regular, Directory, Link, Other

  /** The volume and the file number of an entry. The number has 128 bits on Windows. */
  final case class Identity(volume: Long, low: Long, high: Long) derives CanEqual

  final case class Entry(kind: Kind, size: Long, identity: Identity)

  /** The calls of this platform. Only the chosen branch is linked. */
  def system: NativeCalls = if LinktimeInfo.isWindows then WindowsCalls else PosixCalls

  /** The failure of `call` for an error number of this platform. */
  def error(call: String, code: Int): CallError =
    if LinktimeInfo.isWindows then WindowsCalls.error(call, code) else PosixCalls.error(call, code)

  /** The text of `path` for the operating system. */
  def native(path: String)(using Zone): CString = toCString(path, UTF_8)
end NativeCalls
