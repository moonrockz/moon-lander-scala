package moonrockz.lander.logging.tck

import kyo.*
import moonrockz.lander.logging.FileIo

/** How a file system adapter keeps the ownership of a file set. */
enum OwnershipRule:
  /** A lock of the operating system on the marker file. The marker file stays after the release,
    * and a marker file with no lock does not stop the next writer.
    */
  case Lock

  /** The marker file is the ownership. The adapter creates it only when no entry has its name, and
    * deletes it at the release. A marker file that exists stops the next writer.
    */
  case Marker

/** A file system adapter and a second way to its directories, for `FileIoContract` and
  * `FileDeliveryContract`. A contract writes only through the adapter, and reads and fills a
  * directory only through the second way, so it does not trust the adapter about what the adapter
  * wrote.
  */
trait RealFiles[P]:
  /** A new adapter value. One value serves one writer. */
  def fileIo: FileIo[P]

  /** The ownership rule of the adapter. A contract reads it while it registers its leaves, so give
    * it as a `def` of a constant.
    */
  def ownership: OwnershipRule

  /** A new empty directory. The scope deletes it with its entries. */
  def emptyDirectory: P < (Async & Scope)

  /** The directory `name` in `parent`. This does not create it. */
  def child(parent: P, name: String): P

  /** The names of the entries of `directory` in the order of their characters, or none when the
    * directory does not exist.
    */
  def names(directory: P): Option[Vector[String]] < Async

  /** The text of the regular file `name` of `directory`, or none when it is no regular file. */
  def read(directory: P, name: String): Option[String] < Async

  /** Create the regular file `name` of `directory` with `text`. */
  def putFile(directory: P, name: String, text: String): Unit < Async

  /** Create the directory `name` in `directory`. */
  def putDirectory(directory: P, name: String): Unit < Async
end RealFiles
