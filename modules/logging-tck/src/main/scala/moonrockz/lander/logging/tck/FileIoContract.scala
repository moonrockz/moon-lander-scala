package moonrockz.lander.logging.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.logging.*

/** The contract of a file system adapter, for each of the two ownership rules.
  *
  * With `OwnershipRule.Lock` the marker file stays after a close, and a marker with no owner does
  * not stop the next writer. With `OwnershipRule.Marker` the marker file is gone after a close, and
  * a marker that exists stops the next writer. The two rules have the same number of leaves. One
  * leaf has a name and a body for each rule.
  *
  * Supply the adapter, its rule and a second way to the same directories (`RealFiles`). The
  * contract writes only through `FileOutput` and `FileIo`, and it reads the directory only through
  * the second way, so it does not trust the adapter about what the adapter wrote. Each leaf uses
  * the file set `acme` in the text format with a size policy, so no file name depends on the clock.
  */
abstract class FileIoContract[P] extends Test[Async] with RealFiles[P]:
  import FileIoContract.*

  /** The entries of a directory in which no writer of `acme` is active: the files, and the marker
    * when the marker stays after a release.
    */
  private def atRest(files: String*): Option[Vector[String]] =
    val kept = if ownership == OwnershipRule.Lock then files :+ marker else files
    Some(kept.toVector.sorted)

  private def settings(
      directory: P,
      limit: Long = 1024L,
      retention: Retention = Retention.KeepAll
  ): FileSettings[P] =
    FileSettings(
      sinkName,
      directory,
      FileSet(stem, FileFormat.Text, RollingPolicy.Size(byteLimit(limit))),
      retention,
      JsonProperties.OrderedArray,
      false
    )

  private def writer(
      directory: P,
      limit: Long = 1024L,
      retention: Retention = Retention.KeepAll
  ): FileOutput[P] = FileOutput(settings(directory, limit, retention), fileIo)

  /** The entries of `directory` with the text of each regular file, without the marker. The
    * contract does not read a marker that a writer can hold: an operating system can refuse to read
    * a locked file.
    */
  private def texts(directory: P): Map[String, Option[String]] < Async =
    names(directory).map { found =>
      Kyo
        .foreach(found.getOrElse(Vector.empty).filter(_ != marker))(name =>
          read(directory, name).map(name -> _)
        )
        .map(_.toMap)
    }

  "R344 the file system port" - {
    "each step gives an error text for a failure and raises nothing" in Scope.run {
      for
        root <- emptyDirectory
        _ <- putDirectory(root, "acme_001.log")
        io = fileIo
        set = settings(root).files
        made <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, set.markerName)
        listed <- io.listDirectory(root)
        folder <- io.openAppend(root, owned001(set))
        missing <- io.removeFile(root, fileName(set, "acme_002.log"))
        notMade <- fileIo.listDirectory(child(root, "missing"))
        released <- release(owned)
      yield
        assert(made.isSuccess && owned.isSuccess && released.isSuccess, s"$made $owned $released")
        assert(
          entries(listed).map(entry => entry.name -> entry.regular).toMap ==
            Map(marker -> true, "acme_001.log" -> false),
          listed.toString
        )
        assert(refused(folder), folder.toString)
        assert(refused(missing), missing.toString)
        assert(refused(notMade), notMade.toString)
    }

    "an open gives the size in UTF-8 bytes and whether the file ends with a line feed" in Scope
      .run {
        for
          root <- emptyDirectory
          io = fileIo
          set = settings(root).files
          active = fileName(set, "acme.log")
          _ <- io.makeDirectory(root)
          owned <- io.takeOwnership(root, set.markerName)
          // Open, write `text`, close, and give the size and the line state that the open saw.
          step = (text: String) =>
            io.openAppend(root, active).map {
              case Result.Success(opened) =>
                opened.file.wholeLines.map { whole =>
                  opened.file.write(text).map { wrote =>
                    opened.file.close.map { closed =>
                      assert(wrote.isSuccess && closed.isSuccess, s"$wrote $closed")
                      (opened.size.value, whole)
                    }
                  }
                }
              case other => fail(other.toString)
            }
          first <- step("é界")
          second <- step("\nab")
          third <- step("c\n")
          fourth <- step("")
          listed <- io.listDirectory(root)
          text <- read(root, "acme.log")
          _ <- release(owned)
        yield
          // A new file is empty, and an empty file has only whole lines.
          def seen(size: Long, whole: Boolean) = (size, Result.succeed[String, Boolean](whole))
          assert(first == seen(0L, true))
          assert(second == seen(5L, false) && third == seen(8L, false) && fourth == seen(10L, true))
          assert(text == Some("é界\nabc\n"))
          assert(entries(listed).find(_.name == "acme.log").map(_.size.value) == Some(10L))
      }
  }

  "R345 ownership" - {
    "a file set with no event has no lock file (adapted from ownership_wbtest.mbt)" in Scope.run {
      for
        root <- emptyDirectory
        // The directory and its parent are missing, so the first record creates the two.
        logs = child(child(root, "var"), "logs")
        idle = writer(logs)
        faults <- idle.close
        session <- Session.open(Vector(FileOutput.destination(settings(logs), fileIo)))
        report <- session.close
        before <- names(logs)
        top <- names(root)
        // The first record creates the directory, the marker and the file.
        active = writer(logs)
        written <- active.write("one\n")
        after <- names(logs)
        text <- read(logs, "acme.log")
        _ <- active.close
      yield
        assert(faults.isEmpty && report.successful)
        assert(before.isEmpty && top == Some(Vector.empty), s"$before $top")
        assert(written == clean)
        assert(after == Some(Vector("acme.log", marker)) && text == Some("one\n"))
    }

    "a second writer fails while the first one is active, and works after it (adapted from ownership_wbtest.mbt)" in Scope
      .run {
        for
          root <- emptyDirectory
          first = writer(root)
          one <- first.write("first\n")
          second = writer(root)
          refused <- second.write("second\n")
          again <- second.write("second\n")
          session <- Session.open(Vector(FileOutput.destination(settings(root), fileIo)))
          _ <- session.logger.info("from a session")
          report <- session.close
          held <- texts(root)
          entries <- names(root)
          // The close of a writer that owns nothing releases nothing.
          none <- second.close
          third <- writer(root).write("third\n")
          more <- first.write("more\n")
          closed <- first.close
          released <- names(root)
          later = writer(root)
          fourth <- later.write("fourth\n")
          _ <- later.close
          last <- names(root)
          end <- read(root, "acme.log")
        yield
          assert(one == clean)
          val markerPath = second.target.stripPrefix("files ")
          assert(markerPath.endsWith(marker))
          Vector(refused, again, third).foreach { written =>
            assert(written.warnings.isEmpty)
            assert(written.fault.map(_.operation) == Some(SinkOperation.AcquireOwnership))
            assert(written.fault.flatMap(_.subject) == Some(markerPath))
            assert(written.fault.exists(_.detail.nonEmpty))
          }
          assert(report.failures == Vector(SinkFailure(sinkName, Operation.Write)))
          // The refused writers changed nothing.
          assert(entries == Some(Vector("acme.log", marker)))
          assert(held == Map("acme.log" -> Some("first\n")))
          assert(none.isEmpty && more == clean && closed.isEmpty && fourth == clean)
          // The marker of a lock stays after each close. A marker that is the ownership is gone.
          assert(released == atRest("acme.log") && last == released, s"$released $last")
          assert(end == Some("first\nmore\nfourth\n"))
      }

    ownership match
      case OwnershipRule.Lock =>
        "a lock file without an owner does not stop the next writer (adapted from ownership_wbtest.mbt)" in Scope
          .run {
            for
              root <- emptyDirectory
              _ <- putFile(root, "acme.log.lock", "left by a crash")
              first = writer(root)
              one <- first.write("after the crash\n")
              closed <- first.close
              // The marker stays after the close, and the next writer owns the set.
              kept <- names(root)
              second = writer(root)
              two <- second.write("next\n")
              again <- second.close
              last <- names(root)
              end <- texts(root)
            yield
              assert(one == clean && closed.isEmpty && two == clean && again.isEmpty)
              assert(kept == Some(Vector("acme.log", marker)) && last == kept)
              assert(end == Map("acme.log" -> Some("after the crash\nnext\n")))
          }
      case OwnershipRule.Marker =>
        "a marker file that exists stops the next writer, and a close deletes the marker of its writer" in Scope
          .run {
            for
              root <- emptyDirectory
              _ <- putFile(root, "acme.log.lock", "left by a crash")
              stale = writer(root)
              refused <- stale.write("after the crash\n")
              none <- stale.close
              // The refused writer made no file, and the marker is the file that the crash left.
              kept <- names(root)
              left <- read(root, marker)
              // In a directory with no marker the writer owns the set, and its close deletes the
              // marker, so the next writer owns the set.
              other <- emptyDirectory
              first = writer(other)
              one <- first.write("one\n")
              held <- names(other)
              closed <- first.close
              released <- names(other)
              second = writer(other)
              two <- second.write("two\n")
              again <- second.close
              last <- names(other)
              end <- texts(other)
            yield
              assert(refused.warnings.isEmpty)
              assert(refused.fault.map(_.operation) == Some(SinkOperation.AcquireOwnership))
              assert(
                refused.fault.flatMap(_.subject) == Some(stale.target.stripPrefix("files "))
              )
              assert(refused.fault.exists(_.detail.nonEmpty))
              assert(none.isEmpty)
              assert(kept == Some(Vector(marker)) && left == Some("left by a crash"))
              assert(one == clean && closed.isEmpty && two == clean && again.isEmpty)
              assert(held == Some(Vector("acme.log", marker)))
              assert(released == Some(Vector("acme.log")) && last == released)
              assert(end == Map("acme.log" -> Some("one\ntwo\n")))
          }
    end match
  }

  "R346 rolling" - {
    "the rolls and a restart keep the contents of each file" in Scope.run {
      for
        root <- emptyDirectory
        first = writer(root, limit = 8L)
        a <- first.write("aaaa\n")
        b <- first.write("bbbb\n")
        closed <- first.close
        second = writer(root, limit = 8L)
        // The restart continues the newest file while the record fits, then it rolls.
        c <- second.write("cc\n")
        d <- second.write("dddd\n")
        again <- second.close
        end <- texts(root)
      yield
        assert(Vector(a, b, c, d).forall(_ == clean) && closed.isEmpty && again.isEmpty)
        assert(
          end == Map(
            "acme.log" -> Some("aaaa\n"),
            "acme_001.log" -> Some("bbbb\ncc\n"),
            "acme_002.log" -> Some("dddd\n")
          ),
          end.toString
        )
    }

    "a directory with an owned name is not written to, and the next name opens" in Scope.run {
      for
        root <- emptyDirectory
        _ <- putDirectory(root, "acme.log")
        _ <- putDirectory(root, "acme_001.log")
        output = writer(root)
        written <- output.write("one\n")
        closed <- output.close
        end <- texts(root)
      yield
        assert(written == clean && closed.isEmpty)
        assert(
          end == Map(
            "acme.log" -> None,
            "acme_001.log" -> None,
            "acme_002.log" -> Some("one\n")
          ),
          end.toString
        )
    }
  }

  "R347 retention" - {
    "the retention deletes only old regular files that the file set owns" in Scope.run {
      for
        root <- emptyDirectory
        _ <- putFile(root, "acme.log", "old0\n")
        _ <- putDirectory(root, "acme_001.log")
        _ <- putFile(root, "acme_002.log", "old2\n")
        _ <- putFile(root, "acme_003.log", "old3\n")
        _ <- putFile(root, "acme-old.log", "keep\n")
        _ <- putFile(root, "acme.log.bak", "keep\n")
        _ <- putFile(root, "acme_04.log", "keep\n")
        _ <- putFile(root, "other.log", "keep\n")
        _ <- putDirectory(root, "notes")
        output = writer(root, limit = 4L, retention = Retention.KeepNewest(fileCount(2)))
        written <- output.write("new\n")
        closed <- output.close
        end <- texts(root)
      yield
        assert(written == clean && closed.isEmpty)
        // The open file and the newest other file stay. The directory with an owned name stays.
        assert(
          end == Map(
            "acme_001.log" -> None,
            "acme_003.log" -> Some("old3\n"),
            "acme_004.log" -> Some("new\n"),
            "acme-old.log" -> Some("keep\n"),
            "acme.log.bak" -> Some("keep\n"),
            "acme_04.log" -> Some("keep\n"),
            "other.log" -> Some("keep\n"),
            "notes" -> None
          ),
          end.toString
        )
    }
  }

  "R348 failures" - {
    "a failed open stops the write, deletes nothing and leaves the earlier file" in Scope.run {
      for
        root <- emptyDirectory
        output = writer(root, limit = 4L, retention = Retention.KeepNewest(fileCount(1)))
        one <- output.write("aaaa\n")
        // A directory takes the next name after the first open, so no listing shows it.
        _ <- putDirectory(root, "acme_001.log")
        two <- output.write("bbbb\n")
        three <- output.write("cccc\n")
        closed <- output.close
        end <- texts(root)
      yield
        assert(one == clean && closed.isEmpty)
        Vector(two, three).foreach { written =>
          assert(written.warnings.isEmpty)
          assert(written.fault.map(_.operation) == Some(SinkOperation.OpenFile))
          assert(written.fault.flatMap(_.subject) == Some("acme_001.log"))
        }
        assert(
          end == Map("acme.log" -> Some("aaaa\n"), "acme_001.log" -> None),
          end.toString
        )
    }
  }
end FileIoContract

object FileIoContract:
  private val clean: FileOutput.Written = FileOutput.Written(Vector.empty, None)

  private val sinkName: SinkName =
    SinkName.file(SinkName.parse("acme.log").getOrElse(sys.error("a sink name")))

  private val stem: Stem = Stem.parse("acme").getOrElse(sys.error("a stem"))

  /** The name of the ownership marker of the file set of the contract. */
  private val marker = "acme.log.lock"

  private def byteLimit(bytes: Long): FileByteLimit =
    FileByteLimit.bytes(bytes).getOrElse(sys.error(s"not a file byte limit: $bytes"))

  private def fileCount(files: Int): RetainedFileCount =
    RetainedFileCount.count(files).getOrElse(sys.error(s"not a file count: $files"))

  private def fileName(set: FileSet, text: String): LogFileName =
    set.parseName(text).getOrElse(sys.error(s"not owned: $text"))

  private def owned001(set: FileSet): LogFileName = fileName(set, "acme_001.log")

  /** Release the ownership of a step that succeeded. */
  private def release(owned: Result[String, Ownership]): Result[String, Unit] < Async = owned match
    case Result.Success(ownership) => ownership.release
    case _ => Result.fail("no ownership")

  /** The entries of a listing that succeeded, or none. */
  private def entries(listed: Result[String, Seq[ListedFile]]): Seq[ListedFile] = listed match
    case Result.Success(found) => found
    case _ => Seq.empty

  /** True when the step failed with an error text. */
  private def refused(result: Result[String, Any]): Boolean = result match
    case Result.Failure(text) => text.nonEmpty
    case _ => false
end FileIoContract
