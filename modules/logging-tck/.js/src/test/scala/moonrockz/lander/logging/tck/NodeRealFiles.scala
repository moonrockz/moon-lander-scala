package moonrockz.lander.logging.tck

import kyo.{Async, Scope, Sync, <}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.{FileIo, LogDirectory, NodeFiles}
import scala.scalajs.js

/** The Node.js file system adapter and a second way to its directories, in a temporary directory of
  * the process. The second way calls the module `fs` itself, and shares no code with the adapter.
  * The ownership of the adapter is the marker file.
  */
trait NodeRealFiles extends RealFiles[LogDirectory]:
  import NodeRealFiles.*

  def fileIo: FileIo[LogDirectory] = NodeFiles.fileIo()

  def ownership: OwnershipRule = OwnershipRule.Marker

  def emptyDirectory: LogDirectory < (Async & Scope) =
    Scope.acquireRelease(Sync.defer(temporary()))(directory =>
      Sync.defer {
        val _ = fs.rmSync(directory.value, js.Dynamic.literal(recursive = true, force = true))
      }
    )

  def child(parent: LogDirectory, name: String): LogDirectory =
    directory(s"${parent.value}/$name")

  def names(directory: LogDirectory): Option[Vector[String]] < Async = Sync.defer {
    Option.when(kind(directory.value) == "directory")(
      fs.readdirSync(directory.value).asInstanceOf[js.Array[String]].toVector.sorted
    )
  }

  def read(directory: LogDirectory, name: String): Option[String] < Async = Sync.defer {
    val file = s"${directory.value}/$name"
    Option.when(kind(file) == "file")(fs.readFileSync(file, "utf8").asInstanceOf[String])
  }

  def putFile(directory: LogDirectory, name: String, text: String): Unit < Async = Sync.defer {
    val _ = fs.writeFileSync(s"${directory.value}/$name", text, "utf8")
  }

  def putDirectory(directory: LogDirectory, name: String): Unit < Async = Sync.defer {
    val _ = fs.mkdirSync(s"${directory.value}/$name")
  }
end NodeRealFiles

object NodeRealFiles:
  /** The module `fs` of the test process, which is a CommonJS module. */
  val fs: js.Dynamic = js.Dynamic.global.require("node:fs")

  private val os: js.Dynamic = js.Dynamic.global.require("node:os")

  /** True when the platform of the process is Windows. */
  val windows: Boolean = js.Dynamic.global.process.platform.asInstanceOf[String] == "win32"

  /** The log directory of an absolute path of the platform. */
  def directory(path: String): LogDirectory =
    AbsolutePath
      .parse(path)
      .flatMap(LogDirectory.fromAbsolute)
      .getOrElse(sys.error(s"not a log directory: $path"))

  /** A new directory below the temporary directory of the process. */
  def temporary(): LogDirectory =
    directory(
      fs.mkdtempSync(os.tmpdir().asInstanceOf[String] + "/lander-file-io-").asInstanceOf[String]
    )

  /** The kind of the entry at `path`, without following a link: `file`, `directory`, `link`,
    * `other`, or `none` when no entry is there.
    */
  def kind(path: String): String =
    val stats = fs.lstatSync(path, js.Dynamic.literal(throwIfNoEntry = false))
    if js.isUndefined(stats) then "none"
    else if stats.isSymbolicLink().asInstanceOf[Boolean] then "link"
    else if stats.isDirectory().asInstanceOf[Boolean] then "directory"
    else if stats.isFile().asInstanceOf[Boolean] then "file"
    else "other"

  /** The bytes of the file at `path`. */
  def bytes(path: String): Vector[Int] =
    val buffer = fs.readFileSync(path).asInstanceOf[js.typedarray.Uint8Array]
    (0 until buffer.length).toVector.map(index => buffer(index).toInt)

  /** Create the symbolic link `link` to `target`. A link to a directory is a junction on Windows,
    * which needs no right. It gives false when the platform or the rights of the process do not
    * allow a link.
    */
  def symbolicLink(link: String, target: String, toDirectory: Boolean): Boolean =
    try
      val _ = fs.symlinkSync(target, link, if toDirectory then "junction" else "file")
      true
    catch case _: js.JavaScriptException => false
end NodeRealFiles
