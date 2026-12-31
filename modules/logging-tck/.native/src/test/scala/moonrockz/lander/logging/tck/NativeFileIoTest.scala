package moonrockz.lander.logging.tck

import java.io.File
import kyo.{Async, Result, Scope, Sync, <}
import kyo.test.*
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must
import scala.scalanative.meta.LinktimeInfo

/** The Scala Native file system adapter under the contract of the TCK, and the rules that only this
  * adapter has.
  */
class NativeFileIoTest extends FileIoContract[LogDirectory] with NativeRealFiles:
  import NativeFileIoTest.*
  import NativeRealFiles.*

  private def textSettings(
      directory: LogDirectory,
      limit: Long = 1024L
  ): FileSettings[LogDirectory] =
    FileSettings(
      SinkName.file(must(SinkName.parse("acme.log"))),
      directory,
      FileSet(
        must(Stem.parse("acme")),
        FileFormat.Text,
        RollingPolicy.Size(must(FileByteLimit.bytes(limit)))
      ),
      Retention.KeepAll,
      JsonProperties.OrderedArray,
      false
    )

  private def entry(root: LogDirectory, name: String): LogFileName =
    textSettings(root).files.parseName(name).getOrElse(sys.error("an owned name"))

  "R351 the Scala Native adapter" - {
    "a directory with the name of a log file is not opened and not removed" in Scope.run {
      for
        root <- emptyDirectory
        _ <- putDirectory(root, "acme_001.log")
        io = fileIo
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        opened <- io.openAppend(root, entry(root, "acme_001.log"))
        removed <- io.removeFile(root, entry(root, "acme_001.log"))
        released <- release(owned)
        entries <- names(root)
      yield
        val reason = "not a regular log file"
        assert(opened.failure.contains(reason), opened.toString)
        assert(removed == Result.fail(reason))
        assert(released.isSuccess)
        // The marker stays after the release, and the directory stays.
        assert(entries == Some(Vector("acme.log.lock", "acme_001.log")))
    }

    "the second writer of a file set has the detail of the lock, and the marker stays after the release" in Scope
      .run {
        for
          root <- emptyDirectory
          first = FileOutput(textSettings(root), fileIo)
          one <- first.write("first\n")
          second <- FileOutput(textSettings(root), fileIo).write("second\n")
          held <- names(root)
          closed <- first.close
          released <- names(root)
        yield
          assert(one.fault.isEmpty && closed.isEmpty)
          assert(
            second.fault == Some(
              FileFault(
                SinkOperation.AcquireOwnership,
                Some(s"${root.value}/acme.log.lock"),
                "another writer has the lock"
              )
            ),
            second.toString
          )
          assert(held == Some(Vector("acme.log", "acme.log.lock")))
          assert(released == held)
      }

    "the ownership is the lock of the operating system on the marker file" in Scope.run {
      for
        root <- emptyDirectory
        io = fileIo
        _ <- io.makeDirectory(root)
        marker = s"${root.value}/acme.log.lock"
        // The test has the lock, as a writer of another program has it.
        mine <- Sync.defer(lock(marker))
        refused <- io.takeOwnership(root, "acme.log.lock")
        _ <- Sync.defer(mine.foreach(_.unlock()))
        owned <- io.takeOwnership(root, "acme.log.lock")
        // The lock belongs to the open file of the adapter: a second open file of this process
        // does not get it, and the close of that file does not end the ownership.
        probe <- Sync.defer(lock(marker))
        again <- Sync.defer(lock(marker))
        released <- release(owned)
        free <- Sync.defer(lock(marker))
        _ <- Sync.defer(free.foreach(_.unlock()))
      yield
        assert(mine.nonEmpty)
        assert(refused.failure.contains("another writer has the lock"), refused.toString)
        assert(owned.isSuccess, owned.toString)
        assert(probe.isEmpty && again.isEmpty, s"$probe $again")
        assert(released.isSuccess && free.nonEmpty, s"$released $free")
    }

    "a symbolic link with the name of the marker is not followed" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        _ <- putFile(target, "other.txt", "keep")
        linked <- Sync.defer(
          symbolicLink(s"${root.value}/acme.log.lock", s"${target.value}/other.txt")
        )
        io = fileIo
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        written <- FileOutput(textSettings(root), fileIo).write("one\n")
        // No open file has a lock on the file that the link leads to.
        free <- Sync.defer(lock(s"${target.value}/other.txt"))
        _ <- Sync.defer(free.foreach(_.unlock()))
        text <- read(target, "other.txt")
        entries <- names(root)
      yield
        assert(linked, "the platform made no symbolic link")
        assert(owned.failure.exists(_.startsWith("open: ")), owned.toString)
        assert(
          written.fault.map(_.operation) == Some(SinkOperation.AcquireOwnership),
          written.toString
        )
        assert(free.nonEmpty && text == Some("keep"))
        assert(entries == Some(Vector("acme.log.lock")))
    }

    if LinktimeInfo.isWindows then
      "a junction with the name of the marker or of the log directory is refused" in Scope.run {
        for
          root <- emptyDirectory
          target <- emptyDirectory
          marked <- Sync.defer(junction(s"${root.value}/acme.log.lock", target.value))
          logs = child(root, "logs")
          linked <- Sync.defer(junction(logs.value, target.value))
          io = fileIo
          _ <- io.makeDirectory(root)
          owned <- io.takeOwnership(root, "acme.log.lock")
          listed <- io.listDirectory(root)
          made <- fileIo.makeDirectory(logs)
          entries <- names(target)
        yield
          assert(marked && linked, "the platform made no junction")
          assert(owned.failure.exists(_.startsWith("open: ")), owned.toString)
          assert(listed.map(_.map(_.regular)) == Result.succeed(Seq(false, false)), listed.toString)
          assert(made == Result.fail("symbolic log directory"))
          assert(entries == Some(Vector.empty))
      }

      "the lock of the marker also stops a JVM writer" in Scope.run {
        for
          root <- emptyDirectory
          io = fileIo
          _ <- io.makeDirectory(root)
          marker = s"${root.value}/acme.log.lock"
          theirs <- Sync.defer(lock(marker, Writer.Jvm))
          refused <- io.takeOwnership(root, "acme.log.lock")
          _ <- Sync.defer(theirs.foreach(_.unlock()))
          owned <- io.takeOwnership(root, "acme.log.lock")
          probe <- Sync.defer(lock(marker, Writer.Jvm))
          released <- release(owned)
          free <- Sync.defer(lock(marker, Writer.Jvm))
          _ <- Sync.defer(free.foreach(_.unlock()))
        yield
          assert(theirs.nonEmpty)
          assert(refused.failure.contains("another writer has the lock"), refused.toString)
          assert(owned.isSuccess && probe.isEmpty, s"$owned $probe")
          assert(released.isSuccess && free.nonEmpty, s"$released $free")
      }

      "a log directory on a network share is used" in Scope.run {
        for
          root <- emptyDirectory
          // Each Windows has this share of the drive. Only an administrator can use it.
          share = s"//localhost/${root.value.take(1)}$$" + root.value.drop(2)
          _ <- Sync.defer(assume(opens(s"$share/probe.txt"), s"no right to use $share"))
          logs = directory(share + "/var/logs")
          output = FileOutput(textSettings(logs), fileIo)
          one <- output.write("one\n")
          second <- FileOutput(textSettings(logs), fileIo).write("second\n")
          closed <- output.close
          text <- read(child(child(root, "var"), "logs"), "acme.log")
        yield
          assert(one.fault.isEmpty && closed.isEmpty, s"$one $closed")
          assert(second.fault.map(_.detail) == Some("another writer has the lock"), second.toString)
          assert(text == Some("one\n"))
      }
    else
      "a FIFO with the name of the marker fails the ownership and does not stop the writer" in Scope
        .run {
          for
            root <- emptyDirectory
            piped <- Sync.defer(fifo(s"${root.value}/acme.log.lock"))
            io = fileIo
            _ <- io.makeDirectory(root)
            // An open for a write waits for a reader of the FIFO, unless the open asks for no wait.
            owned <- io.takeOwnership(root, "acme.log.lock")
            entries <- names(root)
          yield
            assert(piped, "the platform made no FIFO")
            assert(owned.failure.exists(_.startsWith("open: ")), owned.toString)
            assert(entries == Some(Vector("acme.log.lock")))
        }
    end if

    "a log directory whose path has more than 260 characters is used" in Scope.run {
      val part = "d" * 100
      for
        root <- emptyDirectory
        logs = Vector.fill(3)(part).foldLeft(root)(child)
        output = FileOutput(textSettings(logs, limit = 4L), fileIo)
        one <- output.write("one\n")
        two <- output.write("two\n")
        closed <- output.close
        io = fileIo
        _ <- io.makeDirectory(logs)
        listed <- io.listDirectory(logs)
        removed <- io.removeFile(logs, entry(logs, "acme.log"))
        // The Java library of the test cannot read or delete such a path on Windows, so the
        // directories move up, one after the other, until each path is short.
        moved <- Sync.defer {
          Vector("" -> "a", "a" -> "b", "b" -> "c").forall { (parent, name) =>
            new File(s"${root.value}/$parent/$part").renameTo(new File(root.value, name))
          }
        }
        left <- names(child(root, "c"))
        text <- read(child(root, "c"), "acme_001.log")
      yield
        assert(logs.value.length > 260)
        assert(one.fault.isEmpty && two.fault.isEmpty && closed.isEmpty, s"$one $two $closed")
        assert(
          listed.map(_.map(_.name)) ==
            Result.succeed(Seq("acme.log", "acme.log.lock", "acme_001.log")),
          listed.toString
        )
        assert(removed.isSuccess && moved, s"$removed $moved")
        assert(left == Some(Vector("acme.log.lock", "acme_001.log")) && text == Some("two\n"))
      end for
    }

    "a step for a directory that the adapter did not make is refused" in Scope.run {
      for
        root <- emptyDirectory
        io = fileIo
        listed <- io.listDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        opened <- io.openAppend(root, entry(root, "acme.log"))
        removed <- io.removeFile(root, entry(root, "acme.log"))
        entries <- names(root)
      yield
        val reason = "the log directory was not created through this adapter"
        assert(listed == Result.fail(reason))
        assert(owned.failure.contains(reason))
        assert(opened.failure.contains(reason))
        assert(removed == Result.fail(reason))
        assert(entries == Some(Vector.empty))
    }

    "a log directory that is not an absolute path of the platform is refused" in Scope.run {
      // A path from `/` names no drive on Windows, and a drive is a relative name elsewhere.
      val foreign =
        directory(if LinktimeInfo.isWindows then "/lander-no-drive/logs"
        else "C:/lander-drive/logs")
      for
        made <- fileIo.makeDirectory(foreign)
        written <- FileOutput(textSettings(foreign), fileIo).write("one\n")
      yield
        val reason = "the log directory is not an absolute path of this platform"
        assert(made == Result.fail(reason))
        assert(
          written.fault == Some(
            FileFault(SinkOperation.CreateDirectory, Some(foreign.value), reason)
          )
        )
        // The adapter made no directory below the working directory of the process.
        assert(kind(foreign.value) == "none")
        assert(LinktimeInfo.isWindows || kind("C:") == "none")
    }

    "a symbolic log directory is refused, and no file follows it" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        link = child(root, "logs")
        linked <- Sync.defer(symbolicLink(link.value, target.value))
        written <- FileOutput(textSettings(link), fileIo).write("one\n")
        entries <- names(target)
      yield
        assert(linked, "the platform made no link to a directory")
        assert(
          written.fault == Some(
            FileFault(SinkOperation.CreateDirectory, Some(link.value), "symbolic log directory")
          )
        )
        assert(entries == Some(Vector.empty))
    }

    "a log directory below a parent that is a symbolic link is created" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        linked <- Sync.defer(symbolicLink(s"${root.value}/var", target.value))
        logs = child(child(child(root, "var"), "app"), "logs")
        output = FileOutput(textSettings(logs), fileIo)
        written <- output.write("one\n")
        closed <- output.close
        text <- read(child(child(target, "app"), "logs"), "acme.log")
      yield
        // Only the last name of a log directory must be no link, as `/var/log` on some platforms.
        assert(linked, "the platform made no link to a directory")
        assert(written.fault.isEmpty && closed.isEmpty, s"$written $closed")
        assert(text == Some("one\n"))
    }

    "a write to a file below a log directory that was replaced is refused" in Scope.run {
      for
        parent <- emptyDirectory
        root = child(parent, "logs")
        io = fileIo
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        opened <- io.openAppend(root, entry(root, "acme.log"))
        file = opened.getOrElse(fail(opened.toString)).file
        one <- file.write("one\n")
        moved <- Sync.defer(replace(root.value, s"${parent.value}/moved"))
        two <- file.write("two\n")
        whole <- file.wholeLines
        closed <- file.close
        afterClose <- file.write("")
        lateRead <- file.wholeLines
        _ <- release(owned)
        kept <- read(child(parent, if moved then "moved" else "logs"), "acme.log")
        entries <- names(root)
      yield
        assert(one.isSuccess && closed.isSuccess)
        assert(afterClose.failure.contains("the log file is closed"))
        assert(lateRead.failure.contains("the log file is closed"))
        // Windows does not move a directory that holds an open file.
        assert(moved != LinktimeInfo.isWindows, s"moved: $moved")
        if moved then
          val reason = "logging directory changed"
          assert(two == Result.fail(reason) && whole == Result.fail(reason), s"$two $whole")
          assert(kept == Some("one\n") && entries == Some(Vector.empty))
        else assert(two.isSuccess && kept == Some("one\ntwo\n"))
    }

    "a log directory that was replaced is refused at each step" in Scope.run {
      for
        parent <- emptyDirectory
        root = child(parent, "logs")
        output = FileOutput(textSettings(root), fileIo)
        one <- output.write("one\n")
        closed <- output.close
        io = fileIo
        made <- io.makeDirectory(root)
        // The directory moves away, and a new directory takes its path.
        moved <- Sync.defer(replace(root.value, s"${parent.value}/moved"))
        owned <- io.takeOwnership(root, "acme.log.lock")
        listed <- io.listDirectory(root)
        opened <- io.openAppend(root, entry(root, "acme.log"))
        removed <- io.removeFile(root, entry(root, "acme.log"))
        again <- io.makeDirectory(root)
        entries <- names(root)
        text <- read(child(parent, "moved"), "acme.log")
      yield
        assert(one.fault.isEmpty && closed.isEmpty && made.isSuccess && moved)
        val reason = "logging directory changed"
        assert(owned.failure.contains(reason), owned.toString)
        assert(listed == Result.fail(reason))
        assert(opened.failure.contains(reason), opened.toString)
        assert(removed == Result.fail(reason))
        // A writer that owns no file set can make the directory again.
        assert(again.isSuccess)
        assert(entries == Some(Vector.empty) && text == Some("one\n"))
    }

    "a symbolic link with the name of a log file is not opened and not removed" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        _ <- putFile(target, "other.txt", "keep")
        linked <- Sync.defer(
          symbolicLink(s"${root.value}/acme_001.log", s"${target.value}/other.txt")
        )
        io = fileIo
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        opened <- io.openAppend(root, entry(root, "acme_001.log"))
        removed <- io.removeFile(root, entry(root, "acme_001.log"))
        listed <- io.listDirectory(root)
        released <- release(owned)
        text <- read(target, "other.txt")
        left <- Sync.defer(kind(s"${root.value}/acme_001.log"))
      yield
        assert(linked, "the platform made no symbolic link")
        val reason = "not a regular log file"
        assert(opened.failure.contains(reason), opened.toString)
        assert(removed == Result.fail(reason))
        assert(
          listed.map(_.map(entry => entry.name -> entry.regular).toMap) ==
            Result.succeed(Map("acme.log.lock" -> true, "acme_001.log" -> false)),
          listed.toString
        )
        assert(left == "link")
        assert(released.isSuccess)
        assert(text == Some("keep"))
    }

    "a log file that became a symbolic link is not opened" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        _ <- putFile(target, "other.txt", "keep")
        linked <- Sync.defer(symbolicLink(s"${root.value}/acme.log", s"${target.value}/other.txt"))
        output = FileOutput(textSettings(root), fileIo)
        written <- output.write("one\n")
        closed <- output.close
        text <- read(target, "other.txt")
        next <- read(root, "acme_001.log")
      yield
        // The link has an owned name, so the plan counts it and the writer opens the next name.
        assert(linked, "the platform made no symbolic link")
        assert(written.fault.isEmpty && closed.isEmpty)
        assert(text == Some("keep"))
        assert(next == Some("one\n"))
    }

    "one adapter value serves one writer in one directory" in Scope.run {
      for
        root <- emptyDirectory
        other <- emptyDirectory
        io = fileIo
        made <- io.makeDirectory(root)
        second <- io.makeDirectory(other)
        owned <- io.takeOwnership(root, "acme.log.lock")
        again <- io.takeOwnership(root, "other.log.lock")
        entries <- names(root)
        released <- release(owned)
        later <- io.takeOwnership(root, "other.log.lock")
        last <- release(later)
        end <- names(root)
        elsewhere <- names(other)
      yield
        assert(made.isSuccess && owned.isSuccess && released.isSuccess, s"$made $owned $released")
        assert(second == Result.fail("this adapter serves another log directory"))
        assert(again.failure.contains("this adapter serves one writer"), again.toString)
        // The refused steps made nothing, and the adapter serves a writer again after the release.
        assert(entries == Some(Vector("acme.log.lock")) && elsewhere == Some(Vector.empty))
        assert(later.isSuccess && last.isSuccess, s"$later $last")
        assert(end == Some(Vector("acme.log.lock", "other.log.lock")))
    }

    "a closed file and a released ownership take no call of the operating system again" in Scope
      .run {
        for
          root <- emptyDirectory
          io = fileIo
          _ <- io.makeDirectory(root)
          owned <- io.takeOwnership(root, "acme.log.lock")
          opened <- io.openAppend(root, entry(root, "acme.log"))
          file = opened.getOrElse(fail(opened.toString)).file
          one <- file.write("one\n")
          closed <- file.close
          // The operating system gives the number of the closed descriptor to the next open file.
          other <- Sync.defer(lock(s"${root.value}/other.txt"))
          two <- file.write("two\n")
          whole <- file.wholeLines
          again <- file.close
          stillOpen <- Sync.defer(other.exists(_.holds))
          _ <- Sync.defer(other.foreach(_.unlock()))
          released <- release(owned)
          mine <- Sync.defer(lock(s"${root.value}/acme.log.lock"))
          second <- release(owned)
          stillMine <- Sync.defer(mine.exists(_.holds))
          _ <- Sync.defer(mine.foreach(_.unlock()))
          text <- read(root, "acme.log")
          elsewhere <- read(root, "other.txt")
        yield
          assert(one.isSuccess && closed.isSuccess && released.isSuccess)
          val reason = "the log file is closed"
          assert(two == Result.fail(reason) && whole == Result.fail(reason), s"$two $whole")
          // The second close and the second release succeed, and close no file of another owner.
          assert(again.isSuccess && stillOpen, s"$again $stillOpen")
          assert(second.isSuccess && stillMine, s"$second $stillMine")
          assert(text == Some("one\n") && elsewhere == Some(""))
      }

    "half of a surrogate pair is written as three bytes, as the byte count of the plan" in Scope
      .run {
        for
          root <- emptyDirectory
          output = FileOutput(textSettings(root), fileIo)
          text = "a\ud800b\n"
          written <- output.write(text)
          closed <- output.close
          found <- Sync.defer(bytes(s"${root.value}/acme.log"))
        yield
          assert(written.fault.isEmpty && closed.isEmpty)
          assert(found == Vector(0x61, 0xef, 0xbf, 0xbd, 0x62, 0x0a))
          assert(found.size.toLong == ByteCount.ofText(text).value)
      }
  }
end NativeFileIoTest

object NativeFileIoTest:
  /** Release the ownership of a step that succeeded. */
  def release(owned: Result[String, Ownership]): Result[String, Unit] < Async = owned match
    case Result.Success(ownership) => ownership.release
    case _ => Result.fail("no ownership")
