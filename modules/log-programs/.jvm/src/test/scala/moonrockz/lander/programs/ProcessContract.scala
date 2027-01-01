package moonrockz.lander.programs

import java.nio.channels.FileChannel
import java.nio.file.{Files, LinkOption, Path, StandardOpenOption}
import kyo.{Path as _, *}
import kyo.test.*
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.{FileFormat, LogDirectory}
import moonrockz.lander.logging.tck.OwnershipRule
import moonrockz.lander.testkit.must
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Tests that start the log program of one target as a process. */
abstract class ProcessContract extends Test[Async]:
  import ProcessContract.*

  /** The program of the target under test. */
  def program: Launcher

  // By default twice as many tests run at once as the machine has processors, and each of these
  // starts programs. They then wait for a processor or for memory until their time limits run out.
  // Kyo RC7 knows no number between that and one test at a time.
  override def config: RunConfig = super.config.sequential

  /** A line of `text` ends with each of `expected`, in this order. */
  final protected def assertSuffixes(text: String, expected: Vector[String])(using
      AssertScope
  ): Unit =
    val rest = lines(text).iterator
    expected.foreach(end =>
      assert(rest.exists(_.endsWith(end)), s"missing or out of order: $end\n${text.take(4000)}")
    )

  /** No ownership stays after a clean close: no marker, or a marker that nobody has a lock on. */
  final protected def assertNoOwner(directory: Path)(using AssertScope): Unit =
    val markers = names(directory).filter(_.endsWith(".lock"))
    program.ownership match
      case OwnershipRule.Marker => assert(markers.isEmpty, markers.toString)
      case OwnershipRule.Lock =>
        assert(markers.nonEmpty)
        markers.foreach { name =>
          Using.resource(FileChannel.open(directory.resolve(name), StandardOpenOption.WRITE)) {
            marker => assert(marker.tryLock() != null, name)
          }
        }
end ProcessContract

object ProcessContract:
  val windows: Boolean = scala.util.Properties.isWin

  def portable(directory: Path): LogDirectory =
    must(
      LogDirectory.fromAbsolute(must(AbsolutePath.parse(directory.toString.replace('\\', '/'))))
    )

  /** Run `body` in a new empty directory, which goes with all that is in it. */
  def inDirectory[A, S](body: Path => A < (S & Async)): A < (S & Async) =
    Scope.run {
      Scope
        .acquireRelease(Sync.defer(Files.createTempDirectory("lander-log-program").toRealPath()))(
          directory => Sync.defer(delete(directory))
        )
        .map(body)
    }

  private def delete(path: Path): Unit =
    if Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) then children(path).foreach(delete)
    val _ = Files.deleteIfExists(path)

  private def children(directory: Path): Vector[Path] =
    Using.resource(Files.list(directory))(_.iterator.asScala.toVector)

  def names(directory: Path): Vector[String] =
    children(directory).map(_.getFileName.toString).sorted

  /** The text of the daily files of `stem` in this format, in the order of their days. */
  def read(directory: Path, stem: String, format: FileFormat): String =
    names(directory)
      .filter(name => name.startsWith(s"$stem-") && name.endsWith(s".${format.extension}"))
      .map(name => Files.readString(directory.resolve(name)))
      .mkString

  def lines(text: String): Vector[String] = text.linesIterator.filter(_.nonEmpty).toVector
end ProcessContract
