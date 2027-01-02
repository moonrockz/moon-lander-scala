package moonrockz.lander.logging

import java.nio.charset.StandardCharsets.UTF_8
import kyo.Result
import scala.scalanative.meta.LinktimeInfo
import scala.scalanative.unsafe.*

/** The calls of the operating system that the file system adapter needs, on one platform. A test
  * replaces one of them.
  */
private[logging] trait NativeCalls:
  import NativeCalls.*

  /** The path of `directory` on this platform, or none when it is the path of another platform. */
  def place(directory: LogDirectory): Option[HostPath]

  /** Create one directory. */
  def makeDirectory(path: HostPath): Called[Unit]

  /** The entry at `path`. A link is not followed. */
  def entry(path: HostPath): Called[Entry]

  /** True when `path` leads to a directory. A link is followed, as for each parent of a path. */
  def leadsToDirectory(path: HostPath): Boolean

  /** Open the marker at `path` to lock it, and create it when it is missing. The open follows no
    * link at the last name, waits for no other process and truncates nothing. A program that this
    * process starts does not get the open file.
    */
  def openMarker(path: HostPath): Called[OpenMarker]

  /** Open the log file at `path` to append to it and to read its last byte, as `openMarker`. */
  def openLog(path: HostPath): Called[OpenLog]

  /** Take the exclusive lock of an open marker without a wait. */
  def lock(marker: OpenMarker): Called[LockAnswer]

  /** End the lock of a marker and close it. The marker is closed also when the call fails. */
  def closeMarker(marker: LockedMarker): Called[Unit]

  /** Close a file that has no lock. */
  def close(file: Unlocked): Called[Unit]

  /** The entry of an open file. */
  def status(file: Descriptor): Called[Entry]

  /** The byte at `offset` of an open log file, or none when the file has no such byte. */
  def byteAt(log: OpenLog, offset: ByteOffset): Called[Option[Byte]]

  /** Write `part` to the end of a log file: the number of bytes that the file took. */
  def write(log: OpenLog, part: Part): Called[Int]

  /** The names of the entries of the directory at `path`. */
  def names(path: HostPath): Called[Vector[EntryName]]

  /** Remove the entry at `path`, which is no directory. A link is removed and not followed. */
  def remove(path: HostPath): Called[Unit]
end NativeCalls

private[logging] object NativeCalls:
  type Called[A] = Either[CallError, A]

  /** An absolute path of one platform, with `/` separators.
    *
    * @param root
    *   the part of the path that names no directory of its own, such as `C:` or `//server/share` on
    *   Windows and the empty text on a POSIX platform
    * @param text
    *   the complete path
    */
  final class HostPath private (root: String, val text: String):
    /** The path of the entry `name` of this directory. */
    def below(name: EntryName): HostPath =
      new HostPath(root, if text.endsWith("/") then text + name else s"$text/$name")

    /** The directories that lead to this path, from the one below the root on. */
    def parents: Vector[HostPath] =
      text
        .substring(root.length)
        .split('/')
        .toVector
        .filter(_.nonEmpty)
        .dropRight(1)
        .scanLeft(root)((parent, name) => s"$parent/$name")
        .drop(1)
        .map(new HostPath(root, _))
  end HostPath

  object HostPath:
    def posix(directory: LogDirectory): Option[HostPath] =
      Option.when(directory.value.startsWith("/"))(new HostPath("", directory.value))

    def windows(directory: LogDirectory): Option[HostPath] =
      val text = directory.value
      val root =
        if text.startsWith("//") then
          text.substring(2).split("/", -1) match
            case Array(server, share, _*) => Some(s"//$server/$share")
            case _ => None
        else Option.when(!text.startsWith("/") && text.startsWith(":/", 1))(text.take(2))
      root.map(new HostPath(_, text))

  /** The name of one entry of a directory. It leads to no other directory. */
  opaque type EntryName = String

  object EntryName:
    /** The entry name `text`: none for the directory itself and its parent, and for a text with a
      * separator. On Windows `:` starts the name of a stream of a file.
      */
    def parse(text: String): Option[EntryName] =
      val separators = if LinktimeInfo.isWindows then "/\\:\u0000" else "/\u0000"
      Option.when(
        text.nonEmpty && text != "." && text != ".." && !text.exists(separators.contains(_))
      )(text)

    /** The rules of a log file name leave no separator. */
    def of(name: LogFileName): EntryName = name.value

    extension (name: EntryName) def text: String = name

  /** The position of a byte of a file. */
  opaque type ByteOffset = Long

  object ByteOffset:
    /** The position of the last byte of a file with `size` bytes, or none for an empty file. */
    def last(size: ByteCount): Option[ByteOffset] =
      Option.when(size.value > 0L)(size.value - 1L)

    extension (offset: ByteOffset) def number: Long = offset

  /** Bytes of an array that one write sends. */
  final class Part private (array: Array[Byte], start: Int, val length: Int):
    /** The first `count` bytes, or all of them when there are less. */
    def first(count: Int): Part = new Part(array, start, within(count))

    /** The bytes after the first `count`. */
    def after(count: Int): Part =
      new Part(array, start + within(count), length - within(count))

    /** The address of the first byte, or null without a byte. */
    def address: Ptr[Byte] = if length == 0 then null else array.at(start)

    private def within(count: Int): Int = count.max(0).min(length)

  object Part:
    def all(array: Array[Byte]): Part = new Part(array, 0, array.length)

  /** The number of an open file of this process: a descriptor of POSIX or a handle of Windows. */
  opaque type Descriptor = Int

  /** An open file that has no lock. */
  opaque type Unlocked <: Descriptor = Int

  /** An open marker before its lock. */
  opaque type OpenMarker <: Unlocked = Int

  /** An open log file. */
  opaque type OpenLog <: Unlocked = Int

  /** An open marker with its lock. */
  opaque type LockedMarker <: Descriptor = Int

  /** The numbers that the operating system gives. Only the calls of a platform make one. */
  object Descriptor:
    def marker(number: Int): OpenMarker = number
    def log(number: Int): OpenLog = number
    def locked(marker: OpenMarker): LockedMarker = marker
    extension (descriptor: Descriptor) def number: Int = descriptor

  enum LockAnswer:
    case Taken(marker: LockedMarker)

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

  final case class Entry(kind: Kind, size: ByteCount, identity: Identity)

  object Entry:
    /** The entry with the size that the operating system gave. */
    def read(kind: Kind, size: Long, identity: Identity): Called[Entry] =
      ByteCount.of(size) match
        case Result.Success(bytes) => Right(Entry(kind, bytes, identity))
        case _ => Left(CallError(CallFailure.Other, s"the file system gave the size $size"))

  /** The calls of this platform. Only the chosen branch is linked. */
  def system: NativeCalls = if LinktimeInfo.isWindows then WindowsCalls else PosixCalls

  /** The failure of `call` for an error number of this platform. */
  def error(call: String, code: Int): CallError =
    if LinktimeInfo.isWindows then WindowsCalls.error(call, code) else PosixCalls.error(call, code)

  /** The text of `path` for the operating system. */
  def native(path: HostPath)(using Zone): CString = toCString(path.text, UTF_8)
end NativeCalls
