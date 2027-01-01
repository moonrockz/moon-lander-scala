package moonrockz.lander.programs

import java.nio.channels.FileChannel
import java.nio.file.{Files, LinkOption, Path, StandardOpenOption}
import java.nio.file.attribute.PosixFilePermissions
import kyo.{Path as _, *}
import kyo.test.*
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.{FileFormat, LogDirectory}
import moonrockz.lander.logging.tck.OwnershipRule
import moonrockz.lander.testkit.must
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The tests of `tests/logging-sinks-acceptance` of `moonrockz/moon-lander` whose program has a log
  * session and no host, with their pinned names and values. Each test starts a program of one
  * target as a process, and reads what the process wrote and the files that it left.
  */
abstract class LogProgramsContract extends Test[Async]:
  import LogProgramsContract.*

  /** The program of the target under test. */
  def program: Launcher

  /** Programs of other targets that own a file set in the same way. A writer of one target must
    * stop a writer of each other one.
    */
  def neighbors: Vector[Launcher] = Vector.empty

  private def show(scenario: Scenario, directory: Path)(using AssertScope): Ran < Async =
    program.run(Program.Show(scenario, portable(directory))).map { ran =>
      assert(ran.code == 0, ran.toString)
      ran
    }

  /** A line of `text` ends with each of `expected`, in this order. */
  private def assertSuffixes(text: String, expected: Vector[String])(using AssertScope): Unit =
    val rest = lines(text).iterator
    expected.foreach(end =>
      assert(rest.exists(_.endsWith(end)), s"missing or out of order: $end\n${text.take(4000)}")
    )

  /** No ownership stays after a clean close: no marker, or a marker that nobody has a lock on. */
  private def assertNoOwner(directory: Path)(using AssertScope): Unit =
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

  "R613 a standalone session writes the console and both files, then drains before exit" in
    inDirectory { directory =>
      show(Scenario.Standalone, directory).map { ran =>
        assertSuffixes(
          ran.out,
          standaloneLines :+ "closed accepted=3 queue_full=0 failed=false written=3,3,3"
        )
        val text = read(directory, "acme", FileFormat.Text)
        assertSuffixes(text, standaloneLines)
        assert(!text.contains('\u001b'))
        val records = json(read(directory, "acme", FileFormat.JsonLines))
        assert(records.size == 3)
        assert(records(0)("schemaVersion") == ujson.Num(1))
        assert(
          records(0)("properties") ==
            ujson.read("""[{"name":"Count","value":3},{"name":"Path","value":"src"}]""")
        )
        assert(records(1)("message") == ujson.Str("Unicode é 😀 ✓"))
        assert(
          records(1)("properties") == ujson.read("""[{"name":"Text","value":"é 😀 ✓"}]""")
        )
        assert(records(2)("level") == ujson.Str("Error"))
        assert(
          records(2)("error") ==
            ujson.Str("CompilerError: Unknown identifier calculate_total\n  at app.mbt:42")
        )
        assertNoOwner(directory)
      }
    }

  "R613 a session with no file event creates no directory, marker or file" in
    inDirectory { directory =>
      show(Scenario.Quiet, directory).map { ran =>
        assertSuffixes(
          ran.out,
          Vector(
            "INF] only on the console",
            "closed accepted=1 queue_full=0 failed=false written=1,0"
          )
        )
        assert(names(directory).isEmpty)
      }
    }

  "R613 a large volume reaches the pipe and the file completely and in order" in
    inDirectory { directory =>
      show(Scenario.Volume, directory).map { ran =>
        val count = 4000
        val expected = LogPrograms.volumeLines.map(line => s"INF] $line")
        val shown = lines(ran.out)
        assert(expected.size == count)
        assert(shown.size == count + 1)
        assertSuffixes(ran.out, expected)
        assert(
          shown.last == s"closed accepted=$count queue_full=0 failed=false written=$count,$count"
        )
        val text = read(directory, "volume", FileFormat.Text)
        assert(lines(text).size == count)
        assertSuffixes(text, expected)
      }
    }

  "R613 a file that cannot be made stops its destination, and the console goes on" in
    inDirectory { directory =>
      val _ = Files.writeString(directory.resolve("blocker"), "a file, not a directory\n")
      show(Scenario.Standalone, directory.resolve("blocker/logs")).map { ran =>
        assertSuffixes(
          ran.out,
          standaloneLines :+ "closed accepted=3 queue_full=0 failed=true written=3,0,0"
        )
        assert(names(directory) == Vector("blocker"))
      }
    }

  // Windows has no POSIX permission for a directory.
  if !windows then
    "R613 a log directory without write permission is a visible ownership failure" in
      inDirectory { directory =>
        def permit(text: String): Unit =
          val _ = Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString(text))
        permit("r-xr-xr-x")
        assert(!Files.isWritable(directory), "the user of this test can write everywhere")
        Sync.ensure(Sync.defer(permit("rwxr-xr-x"))) {
          show(Scenario.Standalone, directory).map { ran =>
            assertSuffixes(
              ran.out,
              Vector("closed accepted=3 queue_full=0 failed=true written=3,0,0")
            )
            assert(names(directory).isEmpty)
          }
        }
      }
  end if

  "R613 fan-out, filtering, burst drops, rolling, retention and restart through the public API" in
    inDirectory { directory =>
      inDirectory { outside =>
        val target = Files.writeString(outside.resolve("target.txt"), "outside\n")
        unrelated.foreach(name => Files.writeString(directory.resolve(name), "unrelated\n"))
        val _ = Files.createDirectory(directory.resolve("acme-20261001.jsonl"))
        // Windows needs a privilege for a link, so only Linux and macOS have one.
        val link = directory.resolve("acme.log")
        if !windows then
          val _ = Files.createSymbolicLink(link, target)
        def untouched(): Unit =
          unrelated.foreach(name =>
            assert(Files.readString(directory.resolve(name)) == "unrelated\n", name)
          )
          assert(Files.isDirectory(directory.resolve("acme-20261001.jsonl")))
          if !windows then assert(Files.isSymbolicLink(link))
          assert(Files.readString(target) == "outside\n")
        for
          first <- show(Scenario.Fanout, directory)
          rolls = sizeRolls(directory)
          _ =
            assert(first.out.contains("\u001b["))
            val plain = first.out.replaceAll("\u001b\\[[0-9;]*m", "")
            val accepted = 3 + LogPrograms.BurstLimit
            val dropped = LogPrograms.BurstEvents - LogPrograms.BurstLimit
            assertSuffixes(
              plain,
              Vector(
                "[23:59:58.000Z INF] Loaded 3 files from src",
                "[00:00:01.000Z INF] Next day 28 with true and null"
              ) ++ Vector.tabulate(LogPrograms.BurstLimit)(i => s"[00:00:01.000Z INF] burst $i") :+
                s"closed accepted=$accepted queue_full=$dropped failed=false " +
                s"written=${accepted - 1},$accepted,${accepted - 1}"
            )
            assert(!plain.contains("Only in the text file"))
            assert(!plain.contains(s"burst ${LogPrograms.BurstLimit}"))
            assertNoOwner(directory)
            untouched()
            val dayOne = json(Files.readString(directory.resolve("acme-20261027.jsonl")))
            assert(dayOne.map(_("timestamp").str) == Vector("2026-10-27T23:59:58.000Z"))
            assert(dayOne.map(_("message").str) == Vector("Loaded 3 files from src"))
            val dayTwo = json(Files.readString(directory.resolve("acme-20261028.jsonl")))
            assert(dayTwo.size == 1 + LogPrograms.BurstLimit)
            assert(
              dayTwo.head("properties") == ujson.read(
                """[{"name":"Day","value":28},{"name":"Flag","value":true},""" +
                  """{"name":"Nothing","value":null}]"""
              )
            )
            assert(rolls.size == 3, rolls.toString)
            assert(
              Files
                .readString(directory.resolve(rolls.last))
                .endsWith(s"burst ${LogPrograms.BurstLimit - 1}\n")
            )
            rolls.foreach(name => assert(Files.size(directory.resolve(name)) <= 400L, name))
          _ <- show(Scenario.Fanout, directory)
        yield
          // The second process continues the files of the first one.
          assertNoOwner(directory)
          untouched()
          assert(json(Files.readString(directory.resolve("acme-20261027.jsonl"))).size == 2)
          val after = sizeRolls(directory)
          assert(after.size == 3, after.toString)
          assert(after.last > rolls.last, s"$rolls then $after")
          after.foreach(name => assert(Files.size(directory.resolve(name)) <= 400L, name))
        end for
      }
    }

  "R613 per-sink category routing and a live filter switch work across runtimes" in
    inDirectory { directory =>
      show(Scenario.Routing, directory).map { ran =>
        val text = read(directory, "diag", FileFormat.Text)
        assert(lines(ran.err).size == 1 && ran.err.contains("after switch"), ran.toString)
        assertSuffixes(text, Vector("before switch", "after switch"))
        assert(lines(text).size == 2, text)
        assertNoOwner(directory)
      }
    }

  "R613 context enrichment reaches opt-in console, text, and JSONL v2 across runtimes" in
    inDirectory { directory =>
      show(Scenario.Context, directory).map { ran =>
        val rendered = "Built wasm {Target=native RequestId=req-99}"
        assertSuffixes(ran.err, Vector(rendered))
        assertSuffixes(read(directory, "plain", FileFormat.Text), Vector("Built wasm"))
        assertSuffixes(read(directory, "textctx", FileFormat.Text), Vector(rendered))
        val records = json(read(directory, "jsonctx", FileFormat.JsonLines))
        assert(records.size == 1)
        assert(records.head("schemaVersion") == ujson.Num(2))
        assert(records.head("message") == ujson.Str("Built wasm"))
        assert(
          records.head("properties") == ujson.read("""{"Target":"wasm","RequestId":"req-99"}""")
        )
        assert(
          records.head("duplicateProperties") == ujson.read("""{"Target":["native","wasm"]}""")
        )
        assertNoOwner(directory)
      }
    }

  /** An owner that is killed while it writes: what a second writer printed while the owner had the
    * file set, and what a third one printed after the kill.
    */
  private def killed(
      owner: Launcher,
      other: Launcher,
      directory: Path,
      mode: OwnerMode = OwnerMode.Hold,
      answer: String = "written"
  )(using AssertScope) =
    def once(message: String) =
      other.run(Program.Own(OwnerMode.Once, portable(directory), message)).map(_.out.trim)
    Scope.run {
      for
        running <- owner.start(Program.Own(mode, portable(directory), "from the owner"))
        first <- running.firstLine
        second <- once("from the second")
        alive <- running.kill
        third <- once("from the third")
      yield
        assert(first.contains(answer) && alive, s"$first $alive")
        (second, third)
    }
  end killed

  /** A session with two file sets, and the marker of the text files is there before it starts. */
  private def leftMarker(directory: Path)(using AssertScope): Ran < Async =
    val _ = Files.createFile(directory.resolve("acme.log.lock"))
    show(Scenario.Standalone, directory)

  program.ownership match
    case OwnershipRule.Lock =>
      "R613 a marker file without a lock does not stop the writer" in inDirectory { directory =>
        leftMarker(directory).map { ran =>
          assertSuffixes(
            ran.out,
            Vector("closed accepted=3 queue_full=0 failed=false written=3,3,3")
          )
          assertSuffixes(read(directory, "acme", FileFormat.Text), standaloneLines)
        }
      }
      for
        owner <- program +: neighbors
        other <- program +: neighbors
        if owner == program || other == program
      do
        s"R613 a writer in another process stops a second one, and only until its process is killed: ${owner.label} owner, ${other.label} writer" in
          inDirectory { directory =>
            killed(owner, other, directory).map { (second, third) =>
              assert(second == "failed: another writer has the lock")
              assert(third == "written")
              assert(names(directory).contains("acme.log.lock"))
              val text = read(directory, "acme", FileFormat.Text)
              assert(text.contains("INF] from the owner\n"), text)
              assert(!text.contains("from the second"), text)
              assert(text.endsWith("INF] from the third\n"), text)
            }
          }
        // A process loses an ordinary record lock when it closes any other descriptor of the file.
        s"R613 a second writer in the process of the owner does not end its lock: ${owner.label} owner, ${other.label} writer" in
          inDirectory { directory =>
            val refused = "failed: another writer has the lock"
            killed(owner, other, directory, OwnerMode.Contest, s"written, rival $refused").map {
              (second, third) =>
                assert(second == refused && third == "written", s"$second $third")
                val text = read(directory, "acme", FileFormat.Text)
                assert(!text.contains("from a rival") && !text.contains("from the second"), text)
            }
          }
      end for
    case OwnershipRule.Marker =>
      "R613 an ownership marker left by a crash stops only its file set" in
        inDirectory { directory =>
          leftMarker(directory).map { ran =>
            assertSuffixes(
              ran.out,
              standaloneLines :+ "closed accepted=3 queue_full=0 failed=true written=3,0,3"
            )
            val left = names(directory)
            assert(left.contains("acme.log.lock"), left.toString)
            assert(!left.exists(_.endsWith(".log")), left.toString)
            assert(lines(read(directory, "acme", FileFormat.JsonLines)).size == 3)
          }
        }
      s"R613 a writer in another process stops a second one, and its marker stays after a kill: ${program.label}" in
        inDirectory { directory =>
          killed(program, program, directory).map { (second, third) =>
            Vector(second, third).foreach(answer =>
              assert(answer.startsWith("failed: Error: EEXIST"), answer)
            )
            Files.delete(directory.resolve("acme.log.lock"))
            program
              .run(Program.Own(OwnerMode.Once, portable(directory), "from the fourth"))
              .map { fourth =>
                assert(fourth.out.trim == "written")
                val text = read(directory, "acme", FileFormat.Text)
                assert(text.contains("INF] from the owner\n"), text)
                assert(!text.contains("from the second") && !text.contains("from the third"), text)
                assert(text.endsWith("INF] from the fourth\n"), text)
              }
          }
        }
  end match
end LogProgramsContract

object LogProgramsContract:
  private val windows = scala.util.Properties.isWin

  /** Entries with names like those of the file set `acme`, which are not of it. */
  private val unrelated =
    Vector("acme-old.log", "acme_001.log.bak", "acmex.log", "acme_x.log")

  private val standaloneLines = Vector(
    "INF] Loaded 3 files from src",
    "WRN] Unicode é 😀 ✓",
    "ERR] Compilation failed for app.mbt",
    "    CompilerError: Unknown identifier calculate_total",
    "      at app.mbt:42"
  )

  private def portable(directory: Path): LogDirectory =
    must(
      LogDirectory.fromAbsolute(must(AbsolutePath.parse(directory.toString.replace('\\', '/'))))
    )

  /** Run `body` in a new empty directory, which goes with all that is in it. */
  private def inDirectory[A, S](body: Path => A < (S & Async)): A < (S & Async) =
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

  private def names(directory: Path): Vector[String] =
    children(directory).map(_.getFileName.toString).sorted

  /** The text of the daily files of `stem` in this format, in the order of their days. */
  private def read(directory: Path, stem: String, format: FileFormat): String =
    names(directory)
      .filter(name => name.startsWith(s"$stem-") && name.endsWith(s".${format.extension}"))
      .map(name => Files.readString(directory.resolve(name)))
      .mkString

  private def lines(text: String): Vector[String] = text.linesIterator.filter(_.nonEmpty).toVector
  private def json(text: String): Vector[ujson.Value] = lines(text).map(ujson.read(_))

  /** The text files of `acme` with a size limit: `acme.log` and `acme_NNN.log`. No link counts. */
  private def sizeRolls(directory: Path): Vector[String] =
    names(directory).filter { name =>
      name.matches("acme(_[0-9]+)?\\.log") &&
      Files.isRegularFile(directory.resolve(name), LinkOption.NOFOLLOW_LINKS)
    }
end LogProgramsContract
