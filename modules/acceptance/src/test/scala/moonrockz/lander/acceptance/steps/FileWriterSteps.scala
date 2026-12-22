package moonrockz.lander.acceptance.steps

import io.cucumber.datatable.DataTable
import io.cucumber.scala.{EN, ScalaDsl}
import java.nio.file.{Files, LinkOption, Path}
import java.util.Comparator
import kyo.{Async, Duration, Fiber, Result, Scope, Sync, <}
import moonrockz.lander.JvmLogging
import moonrockz.lander.logging.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Steps of the J1.18 journey: an operator keeps rolling log files that one writer owns. Each
  * writer is the portable `FileOutput` over the JVM file system adapter, on a temporary directory
  * of the process. The steps read the directory with `java.nio`, not through the adapter.
  */
final class FileWriterSteps extends ScalaDsl with EN:
  import kyo.AllowUnsafe.embrace.danger

  private def runAsync[A](effect: A < Async): A =
    Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(effect).map(_.block(Duration.Infinity))) match
      case Result.Success(value) => value
      case Result.Failure(error) => throw new AssertionError(s"Kyo failure: $error")
      case Result.Panic(error) => throw error

  private var root = Option.empty[Path]
  private var settings = Option.empty[FileSettings[Path]]
  private var writers = Map.empty[String, FileOutput[Path]]
  private var written = Map.empty[String, FileOutput.Written]

  private def logs: Path = root.getOrElse(sys.error("no log directory")).resolve("logs")
  private def current: FileSettings[Path] = settings.getOrElse(sys.error("no file set"))

  /** A text of a feature file, where `\n` is a line feed. */
  private def plain(text: String): String = text.replace("\\n", "\n")

  private def entries: Vector[String] =
    Using.resource(Files.list(logs))(_.iterator.asScala.map(_.getFileName.toString).toVector).sorted

  private def writer(name: String): FileOutput[Path] =
    writers.getOrElse(
      name, {
        val made = FileOutput(current, JvmLogging.fileIo())
        writers = writers.updated(name, made)
        made
      }
    )

  private def last(name: String): FileOutput.Written =
    written.getOrElse(name, sys.error(s"the file writer $name wrote nothing"))

  After {
    // A writer that a scenario left open holds the lock of its marker.
    writers.values.foreach(open => runAsync(open.close): Unit)
    root.foreach { dir =>
      Using.resource(Files.walk(dir))(
        _.sorted(Comparator.reverseOrder[Path]()).iterator.asScala.foreach(Files.delete)
      )
    }
  }

  Given("a new log directory for the file writer") { () =>
    root = Some(Files.createTempDirectory("file-writer"))
  }
  Given("the file writer uses the {word} file set {string} with a size limit of {int} bytes") {
    (format: String, stem: String, bytes: Int) =>
      val chosen = format match
        case "text" => FileFormat.Text
        case "jsonl" => FileFormat.JsonLines
        case other => sys.error(s"not a file format: $other")
      val limit = FileByteLimit.bytes(bytes.toLong).getOrElse(sys.error(s"not a limit: $bytes"))
      settings = Some(
        FileSettings(
          SinkName.file(SinkName.parse(stem).getOrElse(sys.error(s"not a sink name: $stem"))),
          logs,
          FileSet(
            Stem.parse(stem).getOrElse(sys.error(s"not a stem: $stem")),
            chosen,
            RollingPolicy.Size(limit)
          ),
          Retention.KeepAll,
          JsonProperties.OrderedArray,
          false
        )
      )
  }
  Given("the file writer keeps the newest {int} files") { (files: Int) =>
    val count = RetainedFileCount.count(files).getOrElse(sys.error(s"not a file count: $files"))
    settings = Some(current.copy(retention = Retention.KeepNewest(count)))
  }
  Given("the file writer log directory holds the file {string} with the text {string}") {
    (name: String, text: String) =>
      val _ = Files.createDirectories(logs)
      val _ = Files.writeString(logs.resolve(name), plain(text))
  }
  Given("the file writer log directory holds the directory {string}") { (name: String) =>
    val _ = Files.createDirectories(logs)
    val _ = Files.createDirectory(logs.resolve(name))
  }
  When("a log session of the file writer opens and closes with no event") { () =>
    val closed = runAsync {
      Scope.run {
        Session.open(Vector(JvmLogging.file(current))).map(_.closeSnapshot)
      }
    }
    assert(closed.successful, closed.toString)
  }
  When("the file writer {string} writes the record {string}") { (name: String, record: String) =>
    written = written.updated(name, runAsync(writer(name).write(record + "\n")))
  }
  When("the file writer {string} closes") { (name: String) =>
    val faults = runAsync(writer(name).close)
    writers = writers - name
    assert(faults.isEmpty, faults.toString)
  }
  Then("the file writer log directory does not exist") { () =>
    assert(!Files.exists(logs, LinkOption.NOFOLLOW_LINKS), logs.toString)
  }
  Then("the file writer log directory holds only the entries:") { (table: DataTable) =>
    val expected = table.asLists().asScala.toVector.map(_.get(0)).sorted
    assert(entries == expected, entries.toString)
  }
  Then("the log file {string} of the file writer holds the lines:") {
    (name: String, table: DataTable) =>
      val expected = table.asLists().asScala.toVector.map(_.get(0) + "\n").mkString
      val found = Files.readString(logs.resolve(name))
      assert(found == expected, found)
  }
  Then("the log file {string} of the file writer holds the text {string}") {
    (name: String, text: String) =>
      val found = Files.readString(logs.resolve(name))
      assert(found == plain(text), found)
  }
  Then("the last write of the file writer {string} succeeded") { (name: String) =>
    assert(last(name) == FileOutput.Written(Vector.empty, None), last(name).toString)
  }
  Then("the last write of the file writer {string} failed with the message:") {
    (name: String, expected: String) =>
      val marker = logs.resolve(current.files.markerName).toString
      val message = last(name).fault.map(_.message(writer(name).target))
      assert(message == Some(expected.trim.replace("<marker>", marker)), message.toString)
      assert(last(name).warnings.isEmpty, last(name).toString)
  }
end FileWriterSteps
