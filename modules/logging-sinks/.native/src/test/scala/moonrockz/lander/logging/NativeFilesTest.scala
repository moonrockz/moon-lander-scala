package moonrockz.lander.logging

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Paths}
import java.util.concurrent.atomic.AtomicLong
import kyo.{Async, Kyo, Result, Scope, Sync, <}
import kyo.test.*
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.testkit.must
import scala.scalanative.meta.LinktimeInfo
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/** The rules of the Scala Native adapter that need a call of the operating system that a test
  * replaces: a write that the operating system stops, and an entry that changes between the check
  * of its kind and its open. `NativeFileIoTest` of `moon-lander-logging-tck` runs the adapter under
  * the contract of the TCK.
  */
class NativeFilesTest extends Test[Async]:
  import NativeCalls.*
  import NativeFilesTest.*

  "R351 the Scala Native adapter" - {
    "takes and directory steps that run at the same time leave no marker locked" in {
      val markers = Vector("a.lock", "b.lock", "c.lock", "d.lock")
      val round = Scope.run {
        for
          root <- emptyDirectory
          io = NativeFiles.fileIo()
          _ <- io.makeDirectory(root)
          taken <- Async.foreach(markers)(marker =>
            io.makeDirectory(root).andThen(io.takeOwnership(root, marker))
          )
          _ <- Kyo.foreachDiscard(taken)(_.foldError(_.release.unit, _ => ()))
          // Another adapter gets each marker, one after the other, when none is locked any more.
          next <- Kyo.foreach(markers) { marker =>
            val other = NativeFiles.fileIo()
            other.makeDirectory(root).andThen(other.takeOwnership(root, marker)).map { owned =>
              owned.foldError(_.release.andThen(owned.isSuccess), _ => false)
            }
          }
        yield (taken.count(_.isSuccess), next.forall(identity))
      }
      Kyo.fill(200)(round).map(rounds => assert(rounds.forall(_ == (1, true)), rounds.toString))
    }

    "a failed marker close cannot authorize a roll under another writer's lock" in Scope.run {
      val calls = new Forwarding:
        private val failures = new AtomicLong(1L)
        override def closeMarker(marker: LockedMarker): Called[Unit] =
          super.closeMarker(marker).flatMap { _ =>
            if failures.getAndDecrement() > 0L then Left(brokenDisk("close")) else Right(())
          }
      for
        root <- emptyDirectory
        first = FileOutput(settings(root), NativeFiles.fileIo(calls))
        written <- first.write("one\n")
        failed <- first.close
        other = NativeFiles.fileIo()
        _ <- other.makeDirectory(root)
        owned <- other.takeOwnership(root, "acme.log.lock")
        owner = owned.getOrElse(fail(owned.toString))
        rolled <- first.write("x" * 1024 + "\n")
        retried <- first.close
        blocked <- first.write("two\n")
        exists <- Sync.defer(new File(s"${root.value}/acme_001.log").exists())
        _ <- Sync.defer(put(root, "acme_001.log", "other\n"))
        released <- owner.release
        resumed <- first.write("three\n")
        last <- first.close
        kept <- Sync.defer(text(root, "acme.log"))
        newest <- Sync.defer(text(root, "acme_001.log"))
      yield
        assert(written.fault.isEmpty)
        assert(failed.map(_.operation) == Vector(SinkOperation.ReleaseOwnership))
        assert(rolled.fault == failed.headOption, rolled.toString)
        assert(!exists && retried.isEmpty && released.isSuccess)
        assert(blocked.fault.exists(_.operation == SinkOperation.AcquireOwnership))
        assert(last.isEmpty && resumed.fault.isEmpty)
        assert(kept == "one\n" && newest == "other\nthree\n")
      end for
    }

    "a directory created by another process during mkdir is accepted" in Scope.run {
      def raced(asLink: Boolean, target: LogDirectory): NativeCalls = new Forwarding:
        override def makeDirectory(path: HostPath): Called[Unit] =
          if asLink then
            val _ = Files.createSymbolicLink(Paths.get(path.text), Paths.get(target.value))
          else if !new File(path.text).mkdir() then
            sys.error("race fixture did not create directory")
          // The entry is there now, so the operating system gives its own error.
          super.makeDirectory(path)
      for
        root <- emptyDirectory
        target <- emptyDirectory
        accepted <- NativeFiles
          .fileIo(raced(false, target))
          .makeDirectory(directory(s"${root.value}/logs"))
        rejected <- NativeFiles
          .fileIo(raced(true, target))
          .makeDirectory(directory(s"${root.value}/link"))
      yield
        assert(accepted.isSuccess, accepted.toString)
        assert(rejected.isFailure, rejected.toString)
    }

    "a foreign path is refused before mkdir" in Scope.run {
      val calls = new Forwarding:
        override def makeDirectory(path: HostPath): Called[Unit] =
          sys.error("mkdir called on a foreign path")
      val path = directory(
        if LinktimeInfo.isWindows then "/lander-no-drive/logs" else "C:/lander-drive/logs"
      )
      NativeFiles.fileIo(calls).makeDirectory(path).map { made =>
        assert(made.failure.contains("the log directory is not an absolute path of this platform"))
      }
    }

    "a marker name that leads to another directory is refused" in Scope.run {
      for
        root <- emptyDirectory
        io = NativeFiles.fileIo()
        _ <- io.makeDirectory(directory(s"${root.value}/logs"))
        taken <- io.takeOwnership(directory(s"${root.value}/logs"), "../acme.log.lock")
        made <- Sync.defer(new File(s"${root.value}/acme.log.lock").exists())
      yield assert(taken.isFailure && !made, taken.toString)
    }

    "a log directory has a path on its own platform, with the directories that lead to it" in {
      def parents(path: Option[HostPath]): Option[Vector[String]] =
        path.map(_.parents.map(_.text))
      def posix(path: String) = parents(HostPath.posix(directory(path)))
      def windows(path: String) = parents(HostPath.windows(directory(path)))
      assert(posix("/var/log/acme") == Some(Vector("/var", "/var/log")))
      assert(posix("/") == Some(Vector.empty))
      assert(posix("C:/log/acme") == None)
      assert(windows("C:/log/acme") == Some(Vector("C:/log")))
      assert(windows("C:/") == Some(Vector.empty))
      assert(windows("//server/share/log/acme") == Some(Vector("//server/share/log")))
      assert(windows("/log/acme") == None)
    }

    "a name of an entry leads to no other directory" in {
      val refused = Vector("", ".", "..", "a/b", "a\u0000b")
      val ofWindows = Vector("a\\b", "a:b")
      assert(refused.forall(EntryName.parse(_).isEmpty))
      val isWindows = if LinktimeInfo.isWindows then true else false
      assert(ofWindows.forall(EntryName.parse(_).isEmpty == isWindows))
      assert(EntryName.parse("acme..log").map(_.text) == Some("acme..log"))
    }

    "each error of an open that meets a link is a nonregular file refusal" in Scope.run {
      def refusing(code: Int): NativeCalls = new Forwarding:
        override def openLog(path: HostPath): Called[OpenLog] =
          Left(NativeCalls.error("open", code))
      Kyo.foreachDiscard(linkCodes) { code =>
        for
          root <- emptyDirectory
          io = NativeFiles.fileIo(refusing(code))
          _ <- io.makeDirectory(root)
          opened <- io.openAppend(root, fileName(root, "acme.log"))
        yield assert(opened.failure.contains("not a regular log file"), opened.toString)
      }
    }

    "a partial write names the bytes that the file has, and the writer does not write them again" in Scope
      .run {
        for
          root <- emptyDirectory
          // The disk takes 5 bytes, and then it is full.
          output = FileOutput(settings(root), NativeFiles.fileIo(limited(5)))
          one <- output.write("abc\n")
          two <- output.write("defgh\n")
          three <- output.write("ijk\n")
          closed <- output.close
          end <- Sync.defer(text(root, "acme.log"))
        yield
          assert(one.fault.isEmpty && closed.isEmpty)
          assert(
            two.fault == Some(
              SinkFault(
                SinkOperation.Write,
                None,
                s"$fullDiskText (after 1 bytes)"
              )
            ),
            two.toString
          )
          // A write that the operating system stops before its first byte has no byte count.
          assert(
            three.fault == Some(
              SinkFault(SinkOperation.Write, None, fullDiskText)
            ),
            three.toString
          )
          assert(end == "abc\nd")
      }

    "a write that takes no byte is a short write" in Scope.run {
      for
        root <- emptyDirectory
        output = FileOutput(settings(root), NativeFiles.fileIo(stalled(3)))
        written <- output.write("abcdef\n")
        closed <- output.close
        end <- Sync.defer(text(root, "acme.log"))
      yield
        assert(
          written.fault == Some(
            SinkFault(SinkOperation.Write, None, "short log write (after 3 bytes)")
          ),
          written.toString
        )
        assert(closed.isEmpty && end == "abc")
    }

    "a write that a signal stops before its first byte is tried again" in Scope.run {
      for
        root <- emptyDirectory
        calls = interrupted(2)
        output = FileOutput(settings(root), NativeFiles.fileIo(calls))
        written <- output.write("abcdef\n")
        closed <- output.close
        end <- Sync.defer(text(root, "acme.log"))
      yield
        assert(written.fault.isEmpty && closed.isEmpty, written.toString)
        // Two calls took no byte, and each later call took 4 bytes at most.
        assert(end == "abcdef\n" && calls.writes.get() == 4L, calls.writes.toString)
    }

    "a log file that becomes a symbolic link after the check of its kind is not followed" in Scope
      .run {
        for
          root <- emptyDirectory
          target <- emptyDirectory
          _ <- Sync.defer(put(target, "other.txt", "keep"))
          io = NativeFiles.fileIo(linking(s"${target.value}/other.txt"))
          made <- io.makeDirectory(root)
          owned <- io.takeOwnership(root, "acme.log.lock")
          opened <- io.openAppend(root, fileName(root, "acme.log"))
          released <- owned.getOrElse(fail(owned.toString)).release
          kept <- Sync.defer(text(target, "other.txt"))
          link <- Sync.defer(Files.isSymbolicLink(Paths.get(s"${root.value}/acme.log")))
        yield
          assert(made.isSuccess && owned.isSuccess, s"$made $owned")
          assert(link, "the platform made no symbolic link")
          assert(opened.failure.contains("not a regular log file"), opened.toString)
          assert(released.isSuccess && kept == "keep")
      }

    // Windows has no FIFO in a directory.
    if !LinktimeInfo.isWindows then
      "a log file that becomes a FIFO after the check of its kind is not written" in Scope.run {
        for
          root <- emptyDirectory
          io = NativeFiles.fileIo(piping)
          made <- io.makeDirectory(root)
          owned <- io.takeOwnership(root, "acme.log.lock")
          // The open of a FIFO for a read and a write succeeds, so the descriptor says the kind.
          opened <- io.openAppend(root, fileName(root, "acme.log"))
          released <- owned.getOrElse(fail(owned.toString)).release
          regular <- Sync.defer(Files.isRegularFile(Paths.get(s"${root.value}/acme.log")))
          present <- Sync.defer(new File(s"${root.value}/acme.log").exists())
        yield
          assert(made.isSuccess && owned.isSuccess, s"$made $owned")
          assert(released.isSuccess && present && !regular, "the platform made no FIFO")
          assert(opened.failure.contains("not a regular log file"), opened.toString)
      }
    end if

    "no descriptor of the adapter stays open in a program that the process starts" in Scope.run {
      for
        root <- emptyDirectory
        calls = recording()
        io = NativeFiles.fileIo(calls)
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        opened <- io.openAppend(root, fileName(root, "acme.log"))
        inherited <- Sync.defer(calls.opened.map(file => isInherited(file)))
        closed <- opened.getOrElse(fail(opened.toString)).file.close
        released <- owned.getOrElse(fail(owned.toString)).release
      yield
        assert(closed.isSuccess && released.isSuccess)
        // The marker and the log file.
        assert(inherited == Vector(false, false), inherited.toString)
    }
  }
end NativeFilesTest

/** The function of Windows that says whether a started program gets a handle. A `HANDLE` of a
  * 64-bit program has the size of a `CLongLong`.
  */
@extern
private object HandleTestGlue:
  @name("GetHandleInformation")
  def information(handle: CLongLong, flags: Ptr[CUnsignedInt]): CInt = extern

object NativeFilesTest:
  import NativeCalls.*

  /** The calls of the operating system. A test overrides one of them. */
  private class Forwarding extends NativeCalls:
    private val to = NativeCalls.system
    def place(directory: LogDirectory): Option[HostPath] = to.place(directory)
    def makeDirectory(path: HostPath): Called[Unit] = to.makeDirectory(path)
    def entry(path: HostPath): Called[Entry] = to.entry(path)
    def leadsToDirectory(path: HostPath): Boolean = to.leadsToDirectory(path)
    def openMarker(path: HostPath): Called[OpenMarker] = to.openMarker(path)
    def openLog(path: HostPath): Called[OpenLog] = to.openLog(path)
    def lock(marker: OpenMarker): Called[LockAnswer] = to.lock(marker)
    def closeMarker(marker: LockedMarker): Called[Unit] = to.closeMarker(marker)
    def close(file: Unlocked): Called[Unit] = to.close(file)
    def status(file: Descriptor): Called[Entry] = to.status(file)
    def byteAt(log: OpenLog, offset: ByteOffset): Called[Option[Byte]] = to.byteAt(log, offset)
    def write(log: OpenLog, part: Part): Called[Int] = to.write(log, part)
    def names(path: HostPath): Called[Vector[EntryName]] = to.names(path)
    def remove(path: HostPath): Called[Unit] = to.remove(path)
  end Forwarding

  // The numbers of winerror.h: ERROR_STOPPED_ON_SYMLINK, ERROR_DISK_FULL and ERROR_IO_DEVICE.
  private def linkCodes: Vector[Int] =
    if LinktimeInfo.isWindows then Vector(681)
    else
      import scala.scalanative.posix.errno.{ELOOP, EMLINK}
      Vector(ELOOP, EMLINK)

  private def fullDisk: CallError =
    val code = if LinktimeInfo.isWindows then 112 else scala.scalanative.posix.errno.ENOSPC
    NativeCalls.error("write", code)

  private def fullDiskText: String =
    if LinktimeInfo.isWindows then "write: There is not enough space on the disk."
    else "write: No space left on device"

  private def brokenDisk(call: String): CallError =
    val code = if LinktimeInfo.isWindows then 1117 else scala.scalanative.posix.errno.EIO
    NativeCalls.error(call, code)

  /** The error of a write that a signal stopped, which only a POSIX platform gives. */
  private def stopped: CallError =
    if LinktimeInfo.isWindows then CallError(CallFailure.Interrupted, "write: stopped")
    else NativeCalls.error("write", scala.scalanative.posix.errno.EINTR)

  /** True when a program that this process starts gets the open file. */
  private def isInherited(file: Descriptor): Boolean =
    if LinktimeInfo.isWindows then
      val flags = stackalloc[CUnsignedInt]()
      if HandleTestGlue.information(file.number.toLong, flags) == 0 then
        sys.error("not an open handle")
      (!flags & 1.toUInt) != 0.toUInt
    else
      import scala.scalanative.posix.fcntl
      val flags = fcntl.fcntl(file.number, fcntl.F_GETFD, 0)
      if flags < 0 then sys.error("not an open descriptor")
      // The open does not wait for the reader of a FIFO.
      if (fcntl.fcntl(file.number, fcntl.F_GETFL, 0) & fcntl.O_NONBLOCK) == 0 then
        sys.error("missing O_NONBLOCK")
      (flags & fcntl.FD_CLOEXEC) == 0

  private val made = new AtomicLong(0L)

  private def directory(path: String): LogDirectory =
    AbsolutePath
      .parse(path)
      .flatMap(LogDirectory.fromAbsolute)
      .getOrElse(sys.error(s"not a log directory: $path"))

  private def deleteTree(file: File): Unit =
    if !Files.isSymbolicLink(file.toPath) && file.isDirectory then
      Option(file.list()).foreach(_.iterator.foreach(name => deleteTree(new File(file, name))))
    val _ = file.delete()

  /** A new directory below the temporary directory of the process. The scope deletes it. */
  private def emptyDirectory: LogDirectory < (Async & Scope) =
    Scope.acquireRelease(
      Sync.defer {
        val base = Option(System.getProperty("java.io.tmpdir")).filter(_.nonEmpty).getOrElse("/tmp")
        val path =
          s"${base.stripSuffix("/").stripSuffix("\\")}/lander-native-files-${System.nanoTime()}-${made.incrementAndGet()}"
        if !new File(path).mkdir() then sys.error(s"no temporary directory $path")
        directory(path)
      }
    )(made => Sync.defer(deleteTree(new File(made.value))))

  private def text(directory: LogDirectory, name: String): String =
    new String(Files.readAllBytes(Paths.get(s"${directory.value}/$name")), UTF_8)

  private def put(directory: LogDirectory, name: String, text: String): Unit =
    val _ = Files.write(Paths.get(s"${directory.value}/$name"), text.getBytes(UTF_8))

  private def settings(directory: LogDirectory): FileSettings[LogDirectory] =
    FileSettings(
      SinkName.file(must(SinkName.parse("acme.log"))),
      directory,
      FileSet(
        must(Stem.parse("acme")),
        FileFormat.Text,
        RollingPolicy.Size(must(FileByteLimit.bytes(1024L)))
      ),
      Retention.KeepAll,
      JsonProperties.OrderedArray,
      false
    )

  private def fileName(root: LogDirectory, text: String): LogFileName =
    settings(root).files.parseName(text).getOrElse(sys.error("an owned name"))

  /** The calls of the operating system, with `replaced` in place of its `write`. */
  private def withWrite(replaced: (OpenLog, Part) => Called[Int]): NativeCalls =
    new Forwarding:
      override def write(log: OpenLog, part: Part): Called[Int] = replaced(log, part)

  /** A disk that takes `budget` bytes in all, and is full after that. */
  private def limited(budget: Int): NativeCalls =
    var left = budget
    withWrite { (log, part) =>
      if left == 0 then Left(fullDisk)
      else
        val taken = part.first(left)
        left -= taken.length
        NativeCalls.system.write(log, taken)
    }

  /** A disk that takes `budget` bytes in all, and then takes no byte and reports no error. */
  private def stalled(budget: Int): NativeCalls =
    var left = budget
    withWrite { (log, part) =>
      val taken = part.first(left)
      left -= taken.length
      NativeCalls.system.write(log, taken)
    }

  /** Calls that count each `write`. */
  final private class Interrupted(signals: Int) extends Forwarding:
    val writes = new AtomicLong(0L)
    override def write(log: OpenLog, part: Part): Called[Int] =
      // A signal stops each of the first `signals` calls, and each later call takes 4 bytes.
      if writes.incrementAndGet() <= signals.toLong then Left(stopped)
      else super.write(log, part.first(4))

  private def interrupted(signals: Int): Interrupted = new Interrupted(signals)

  /** Calls that run `change` on the path of a log file, just before its open. */
  private def changing(change: String => Unit): NativeCalls =
    new Forwarding:
      override def openLog(path: HostPath): Called[OpenLog] =
        val _ = new File(path.text).delete()
        change(path.text)
        super.openLog(path)

  /** Calls that replace the entry by a symbolic link to `target`. */
  private def linking(target: String): NativeCalls =
    changing { path =>
      val _ = Files.createSymbolicLink(Paths.get(path), Paths.get(target))
    }

  /** Calls that replace the entry by a FIFO. */
  private def piping: NativeCalls =
    changing { path =>
      Zone.acquire { implicit zone =>
        val _ = scala.scalanative.posix.sys.stat.mkfifo(toCString(path), 0x1b6.toUInt)
      }
    }

  /** Calls that remember each file that an open gave. */
  final private class Recording extends Forwarding:
    private var found = Vector.empty[Descriptor]
    def opened: Vector[Descriptor] = found
    override def openMarker(path: HostPath): Called[OpenMarker] =
      super.openMarker(path).map(recorded)
    override def openLog(path: HostPath): Called[OpenLog] = super.openLog(path).map(recorded)
    private def recorded[A <: Descriptor](file: A): A =
      found = found :+ file
      file

  private def recording(): Recording = new Recording
end NativeFilesTest
