package moonrockz.lander.logging.tck

import kyo.{Async, Result, Scope, Sync, <}
import kyo.test.*
import moonrockz.lander.logging.*

/** The Node.js file system adapter under the contract of the TCK, and the rules that only this
  * adapter has.
  */
class NodeFileIoTest extends FileIoContract[LogDirectory] with NodeRealFiles:
  import NodeFileIoTest.*
  import NodeRealFiles.{bytes, directory, fs, kind, symbolicLink, windows}

  private def textSettings(directory: LogDirectory): FileSettings[LogDirectory] =
    FileSettings(
      SinkName.file(SinkName.parse("acme.log").getOrElse(sys.error("a sink name"))),
      directory,
      FileSet(
        Stem.parse("acme").getOrElse(sys.error("a stem")),
        FileFormat.Text,
        RollingPolicy.Size(FileByteLimit.bytes(1024L).getOrElse(sys.error("a limit")))
      ),
      Retention.KeepAll,
      JsonProperties.OrderedArray,
      false
    )

  private def entry(root: LogDirectory, name: String): LogFileName =
    textSettings(root).files.parseName(name).getOrElse(sys.error("an owned name"))

  "R350 the Node.js adapter" - {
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
        // The release deleted the marker, and the directory stays.
        assert(entries == Some(Vector("acme_001.log")))
    }

    "the second writer of a file set has the error of the exclusive create, and the release deletes the marker" in Scope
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
          val marker = s"${root.value}/acme.log.lock"
          assert(
            second.fault == Some(
              FileFault(
                SinkOperation.AcquireOwnership,
                Some(marker),
                s"Error: EEXIST: file already exists, open '$marker'"
              )
            ),
            second.toString
          )
          assert(held == Some(Vector("acme.log", "acme.log.lock")))
          assert(released == Some(Vector("acme.log")))
      }

    "a missing marker ends the ownership and a later writer can acquire it" in Scope.run {
      for
        root <- emptyDirectory
        io = fileIo
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        _ <- Sync.defer(fs.unlinkSync(s"${root.value}/acme.log.lock"))
        released <- release(owned)
        again <- io.takeOwnership(root, "acme.log.lock")
        last <- release(again)
        entries <- names(root)
      yield
        assert(owned.isSuccess && released.isSuccess && again.isSuccess && last.isSuccess)
        assert(entries == Some(Vector.empty))
    }

    "a release preserves a replacement marker and its active writer" in Scope.run {
      for
        root <- emptyDirectory
        first = fileIo
        _ <- first.makeDirectory(root)
        owned <- first.takeOwnership(root, "acme.log.lock")
        _ <- Sync.defer(fs.unlinkSync(s"${root.value}/acme.log.lock"))
        second = fileIo
        _ <- second.makeDirectory(root)
        replacement <- second.takeOwnership(root, "acme.log.lock")
        released <- release(owned)
        held <- names(root)
        stillOwned <- second.takeOwnership(root, "other.lock")
        third = fileIo
        _ <- third.makeDirectory(root)
        refused <- third.takeOwnership(root, "acme.log.lock")
        last <- release(replacement)
      yield
        assert(owned.isSuccess && replacement.isSuccess && released.isSuccess && last.isSuccess)
        assert(held == Some(Vector("acme.log.lock")))
        assert(stillOwned.failure.contains("this adapter serves one writer"))
        assert(refused.isFailure, refused.toString)
    }

    "a release preserves the marker in a replacement directory" in Scope.run {
      for
        parent <- emptyDirectory
        root = child(parent, "logs")
        first = fileIo
        _ <- first.makeDirectory(root)
        owned <- first.takeOwnership(root, "acme.log.lock")
        moved <- Sync.defer {
          try
            fs.renameSync(root.value, s"${parent.value}/moved")
            fs.mkdirSync(root.value)
            true
          catch case _: scala.scalajs.js.JavaScriptException => false
        }
        second = fileIo
        _ <- second.makeDirectory(root)
        replacement <-
          if moved then second.takeOwnership(root, "acme.log.lock")
          else Sync.defer(Result.fail("not moved"))
        released <- release(owned)
        held <- names(root)
        stillOwned <-
          if moved then second.takeOwnership(root, "other.lock")
          else Sync.defer(Result.fail("not moved"))
        third = fileIo
        _ <- third.makeDirectory(root)
        refused <-
          if moved then third.takeOwnership(root, "acme.log.lock")
          else Sync.defer(Result.fail("not moved"))
        last <- if moved then release(replacement) else Sync.defer(Result.succeed(()))
      yield
        assert(moved || windows, "the platform did not move the directory")
        assert(owned.isSuccess && released.isSuccess && last.isSuccess)
        if moved then
          assert(replacement.isSuccess && held == Some(Vector("acme.log.lock")))
          assert(stillOwned.failure.contains("this adapter serves one writer"))
          assert(refused.isFailure, refused.toString)
    }

    "a closed appender never touches a reused descriptor" in Scope.run {
      for
        root <- emptyDirectory
        io = fileIo
        _ <- io.makeDirectory(root)
        opened <- io.openAppend(root, entry(root, "acme.log"))
        file = opened.getOrElse(fail(opened.toString)).file
        one <- file.write("one\n")
        closed <- file.close
        other <- Sync.defer(fs.openSync(s"${root.value}/other.txt", "w"))
        written <- file.write("two\n")
        empty <- file.write("")
        whole <- file.wholeLines
        twice <- file.close
        live <- Sync.defer {
          try
            val _ = fs.fstatSync(other)
            true
          finally
            val _ = fs.closeSync(other)
        }
        kept <- read(root, "acme.log")
        untouched <- read(root, "other.txt")
      yield
        assert(one.isSuccess && closed.isSuccess && twice.isSuccess && live)
        assert(written == Result.fail("the log file is closed"))
        assert(empty == Result.fail("the log file is closed"))
        assert(whole == Result.fail("the log file is closed"))
        assert(kept == Some("one\n") && untouched == Some(""))
    }

    "a second release deletes nothing, and the marker of the next writer stays" in Scope.run {
      for
        root <- emptyDirectory
        io = fileIo
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        first <- release(owned)
        next = fileIo
        _ <- next.makeDirectory(root)
        taken <- next.takeOwnership(root, "acme.log.lock")
        second <- release(owned)
        held <- names(root)
        last <- release(taken)
        entries <- names(root)
      yield
        assert(first.isSuccess && taken.isSuccess)
        assert(second.isSuccess, second.toString)
        assert(held == Some(Vector("acme.log.lock")))
        assert(last.isSuccess)
        assert(entries == Some(Vector.empty))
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
      val foreign = directory(if windows then "/lander-no-drive/logs" else "C:/lander-drive/logs")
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
        assert(kind(foreign.value) == "none" && kind(foreign.value.stripPrefix("/")) == "none")
    }

    "a symbolic log directory is refused, and no file follows it" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        link = child(root, "logs")
        linked <- Sync.defer(symbolicLink(link.value, target.value, toDirectory = true))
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
        // Windows does not move a directory that holds an open file.
        moved <- Sync.defer {
          try
            fs.renameSync(root.value, s"${parent.value}/moved")
            fs.mkdirSync(root.value)
            true
          catch case _: scala.scalajs.js.JavaScriptException => false
        }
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
        assert(moved || windows, "the platform did not move the directory")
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
        _ <- Sync.defer {
          fs.renameSync(root.value, s"${parent.value}/moved")
          fs.mkdirSync(root.value)
        }
        owned <- io.takeOwnership(root, "acme.log.lock")
        listed <- io.listDirectory(root)
        opened <- io.openAppend(root, entry(root, "acme.log"))
        removed <- io.removeFile(root, entry(root, "acme.log"))
        again <- io.makeDirectory(root)
        entries <- names(root)
        moved <- read(child(parent, "moved"), "acme.log")
      yield
        assert(one.fault.isEmpty && closed.isEmpty && made.isSuccess)
        val reason = "logging directory changed"
        assert(owned.failure.contains(reason), owned.toString)
        assert(listed == Result.fail(reason))
        assert(opened.failure.contains(reason), opened.toString)
        assert(removed == Result.fail(reason))
        // A writer that owns no file set can make the directory again.
        assert(again.isSuccess)
        assert(entries == Some(Vector.empty) && moved == Some("one\n"))
    }

    "a symbolic link with the name of a log file is not opened and not removed" in Scope.run {
      for
        root <- emptyDirectory
        target <- emptyDirectory
        _ <- putFile(target, "other.txt", "keep")
        linked <- Sync.defer(
          symbolicLink(s"${root.value}/acme_001.log", s"${target.value}/other.txt", false)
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
        // Only Windows refuses a link to a file to a process that has no right to create one.
        assert(linked || windows, "the platform made no symbolic link")
        if linked then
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
        linked <- Sync.defer(
          symbolicLink(s"${root.value}/acme.log", s"${target.value}/other.txt", false)
        )
        output = FileOutput(textSettings(root), fileIo)
        written <- output.write("one\n")
        closed <- output.close
        text <- read(target, "other.txt")
        next <- read(root, "acme_001.log")
      yield
        // The link has an owned name, so the plan counts it and the writer opens the next name.
        assert(linked || windows, "the platform made no symbolic link")
        assert(written.fault.isEmpty && closed.isEmpty)
        assert(text == Some("keep"))
        if linked then assert(next == Some("one\n"))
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
        assert(end == Some(Vector.empty))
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
end NodeFileIoTest

object NodeFileIoTest:
  /** Release the ownership of a step that succeeded. */
  def release(owned: Result[String, Ownership]): Result[String, Unit] < Async = owned match
    case Result.Success(ownership) => ownership.release
    case _ => Result.fail("no ownership")
