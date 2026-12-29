package moonrockz.lander.logging

import kyo.{Async, Result, Scope, Sync, <}
import kyo.test.*
import moonrockz.lander.core.AbsolutePath
import scala.scalajs.js as sjs
import scala.scalajs.js.typedarray.Int8Array

/** The rules of the Node.js adapter that need a runtime with no module `fs`, or a write that the
  * operating system stops. `NodeFileIoTest` of `moon-lander-logging-tck` runs the adapter under the
  * contract of the TCK.
  */
class NodeFilesTest extends Test[Async]:
  import NodeFilesTest.*

  "R350 the Node.js adapter" - {
    "a runtime with no Node.js module fails each write with one error text" in Scope.run {
      // A browser has no `process` and no `require`. A bundle can give a `process` object that has
      // no `getBuiltinModule`.
      val bare = sjs.Dynamic.literal(platform = "browser")
      for
        root <- emptyDirectory
        logs = child(root, "logs")
        io = NodeFiles.fileIo(sjs.undefined, sjs.undefined)
        none <- io.makeDirectory(logs)
        listed <- io.listDirectory(logs)
        owned <- io.takeOwnership(logs, "acme.log.lock")
        opened <- io.openAppend(logs, fileName(logs, "acme.log"))
        removed <- io.removeFile(logs, fileName(logs, "acme.log"))
        shim <- NodeFiles.fileIo(bare, sjs.undefined).makeDirectory(logs)
        written <- FileOutput(settings(logs), NodeFiles.fileIo(sjs.undefined, sjs.undefined))
          .write("one\n")
        made <- Sync.defer(real.existsSync(logs.value).asInstanceOf[Boolean])
      yield
        val reason = "the Node.js file system is not available: this runtime has no " +
          "process.getBuiltinModule and no require"
        assert(NodeFiles.unavailable == reason)
        assert(none == Result.fail(reason) && shim == Result.fail(reason))
        assert(listed.failure.contains(reason) && owned.failure.contains(reason))
        assert(opened.failure.contains(reason) && removed.failure.contains(reason))
        assert(
          written.fault == Some(FileFault(SinkOperation.CreateDirectory, Some(logs.value), reason))
        )
        assert(!made)
      end for
    }

    "the module comes from process.getBuiltinModule, or from require where the process has none" in Scope
      .run {
        val bare = sjs.Dynamic.literal(platform = sjs.Dynamic.global.process.platform)
        for
          root <- emptyDirectory
          first = FileOutput(
            settings(child(root, "builtin")),
            NodeFiles.fileIo(sjs.Dynamic.global.process, sjs.undefined)
          )
          builtin <- first.write("one\n")
          firstClosed <- first.close
          second = FileOutput(
            settings(child(root, "required")),
            NodeFiles.fileIo(bare, sjs.Dynamic.global.require)
          )
          required <- second.write("two\n")
          secondClosed <- second.close
          one <- Sync.defer(text(child(root, "builtin"), "acme.log"))
          two <- Sync.defer(text(child(root, "required"), "acme.log"))
        yield
          assert(builtin.fault.isEmpty && required.fault.isEmpty, s"$builtin $required")
          assert(firstClosed.isEmpty && secondClosed.isEmpty)
          assert(one == "one\n" && two == "two\n")
        end for
      }

    "a real unlink failure keeps the ownership until release succeeds" in Scope.run {
      var deny = true
      val module = sjs.Object.create(real.asInstanceOf[sjs.Object])
      val unlink: sjs.Function1[String, Unit] = path =>
        if deny then throw sjs.JavaScriptException(new sjs.Error("EACCES: denied"))
        else
          val _ = real.unlinkSync(path)
      module.asInstanceOf[sjs.Dynamic].updateDynamic("unlinkSync")(unlink)
      val close: sjs.Function1[Int, Unit] = fd =>
        val _ = real.closeSync(fd)
        throw sjs.JavaScriptException(new sjs.Error("close failed after closing"))
      module.asInstanceOf[sjs.Dynamic].updateDynamic("closeSync")(close)
      for
        root <- emptyDirectory
        io = NodeFiles.fileIo(module.asInstanceOf[NodeFs])
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        owner = owned.getOrElse(fail(owned.toString))
        failed <- owner.release
        again <- io.takeOwnership(root, "other.lock")
        _ <- Sync.defer { deny = false }
        released <- owner.release
        later <- io.takeOwnership(root, "other.lock")
        last <- later.getOrElse(fail(later.toString)).release
      yield
        assert(failed.failure.contains("Error: EACCES: denied"))
        assert(again.failure.contains("this adapter serves one writer"))
        assert(released.isSuccess && last.isSuccess)
      end for
    }

    "inode zero never authorizes deletion of a marker" in Scope.run {
      val module = sjs.Object.create(real.asInstanceOf[sjs.Object])
      val status: sjs.Function2[Int, sjs.Any, sjs.Any] = (fd, options) =>
        val found = real.fstatSync(fd, options)
        found.updateDynamic("ino")(sjs.Dynamic.global.BigInt("0"))
        found
      module.asInstanceOf[sjs.Dynamic].updateDynamic("fstatSync")(status)
      val inspect: sjs.Function2[String, sjs.Any, sjs.Any] = (path, options) =>
        val found = real.lstatSync(path, options)
        if !sjs.isUndefined(found) then found.updateDynamic("ino")(sjs.Dynamic.global.BigInt("0"))
        found
      module.asInstanceOf[sjs.Dynamic].updateDynamic("lstatSync")(inspect)
      for
        root <- emptyDirectory
        io = NodeFiles.fileIo(module.asInstanceOf[NodeFs])
        _ <- io.makeDirectory(root)
        owned <- io.takeOwnership(root, "acme.log.lock")
        _ <- Sync.defer {
          val marker = s"${root.value}/acme.log.lock"
          val _ = real.unlinkSync(marker)
          val _ = real.writeFileSync(marker, "replacement")
        }
        released <- owned.getOrElse(fail(owned.toString)).release
        remains <- Sync.defer(real.existsSync(s"${root.value}/acme.log.lock").asInstanceOf[Boolean])
        later <- io.takeOwnership(root, "other.lock")
        last <- later.getOrElse(fail(later.toString)).release
      yield assert(released.isSuccess && remains && later.isSuccess && last.isSuccess)
      end for
    }

    "a foreign path is refused before mkdir" in Scope.run {
      val module = sjs.Object.create(real.asInstanceOf[sjs.Object])
      val mkdir: sjs.Function2[String, sjs.Any, sjs.Any] =
        (_, _) => throw sjs.JavaScriptException(new sjs.Error("mkdir called on a foreign path"))
      module.asInstanceOf[sjs.Dynamic].updateDynamic("mkdirSync")(mkdir)
      val path = directory(if windows then "/lander-no-drive/logs" else "C:/lander-drive/logs")
      NodeFiles.fileIo(module.asInstanceOf[NodeFs]).makeDirectory(path).map { made =>
        assert(made.failure.contains("the log directory is not an absolute path of this platform"))
      }
    }

    "EMLINK and ELOOP at append or tail reopen are nonregular file refusals" in Scope.run {
      val module = sjs.Object.create(real.asInstanceOf[sjs.Object])
      val open: sjs.Function2[String, sjs.Any, sjs.Any] = (path, flags) =>
        val readOnly = (flags.asInstanceOf[Int] & real.constants.O_WRONLY.asInstanceOf[Int]) == 0
        if path.endsWith("/acme.log") || readOnly then
          val error = new sjs.Error("too many links")
          val code = if path.endsWith("/acme_002.log") then "ELOOP" else "EMLINK"
          error.asInstanceOf[sjs.Dynamic].updateDynamic("code")(code)
          throw sjs.JavaScriptException(error)
        real.openSync(path, flags)
      module.asInstanceOf[sjs.Dynamic].updateDynamic("openSync")(open)
      for
        root <- emptyDirectory
        io = NodeFiles.fileIo(module.asInstanceOf[NodeFs])
        _ <- io.makeDirectory(root)
        opened <- io.openAppend(root, fileName(root, "acme.log"))
        first <- io.openAppend(root, fileName(root, "acme_001.log"))
        second <- io.openAppend(root, fileName(root, "acme_002.log"))
        one = first.getOrElse(fail(first.toString)).file
        two = second.getOrElse(fail(second.toString)).file
        _ <- one.write("x")
        _ <- two.write("y")
        many <- one.wholeLines
        loop <- two.wholeLines
        closed <- one.close
        alsoClosed <- two.close
      yield
        val refusal = "not a regular log file"
        assert(opened.failure.contains(refusal), opened.toString)
        assert(many.failure.contains(refusal), many.toString)
        assert(loop.failure.contains(refusal), loop.toString)
        assert(closed.isSuccess && alsoClosed.isSuccess)
      end for
    }

    "a FIFO substituted at append or tail read cannot block the event loop" in Scope.run {
      // The seam asserts O_NONBLOCK before opening a real FIFO, so a removed flag fails safely.
      def swapping(readOnly: Boolean): NodeFs =
        val module = sjs.Object.create(real.asInstanceOf[sjs.Object])
        val open: sjs.Function2[String, sjs.Any, sjs.Any] = (path, flags) =>
          if path.endsWith("/acme.log") && sjs.typeOf(flags) == "number" then
            val bits = flags.asInstanceOf[Int]
            val reading = bits == (real.constants.O_RDONLY.asInstanceOf[Int] |
              real.constants.O_NOFOLLOW.asInstanceOf[Int] | real.constants.O_NONBLOCK
                .asInstanceOf[Int])
            if reading == readOnly then
              if (bits & real.constants.O_NONBLOCK.asInstanceOf[Int]) == 0 then
                throw sjs.JavaScriptException(new sjs.Error("missing O_NONBLOCK"))
              val _ = real.rmSync(path, sjs.Dynamic.literal(force = true))
              val _ = sjs.Dynamic.global
                .require("node:child_process")
                .execFileSync("mkfifo", sjs.Array(path))
          real.openSync(path, flags)
        module.asInstanceOf[sjs.Dynamic].updateDynamic("openSync")(open)
        module.asInstanceOf[NodeFs]
      end swapping
      if windows then Sync.defer(assert(windows))
      else
        for
          root <- emptyDirectory
          appendIo = NodeFiles.fileIo(swapping(false))
          _ <- appendIo.makeDirectory(root)
          append <- appendIo.openAppend(root, fileName(root, "acme.log"))
          _ <- Sync.defer {
            val _ = real.unlinkSync(s"${root.value}/acme.log")
            val _ = real.writeFileSync(s"${root.value}/acme.log", "one\n")
          }
          tailIo = NodeFiles.fileIo(swapping(true))
          _ <- tailIo.makeDirectory(root)
          opened <- tailIo.openAppend(root, fileName(root, "acme.log"))
          file = opened.getOrElse(fail(opened.toString)).file
          tail <- file.wholeLines
          closed <- file.close
        yield
          assert(append.failure.exists(_.contains("ENXIO")), append.toString)
          assert(tail.failure.contains("not a regular log file"), tail.toString)
          assert(closed.isSuccess)
      end if
    }

    "a regular replacement cannot approve the truncated file receiving writes" in Scope.run {
      val module = sjs.Object.create(real.asInstanceOf[sjs.Object])
      val open: sjs.Function2[String, sjs.Any, sjs.Any] = (path, flags) =>
        if path.endsWith("/acme.jsonl") && sjs.typeOf(flags) == "number" &&
          (flags.asInstanceOf[Int] & real.constants.O_WRONLY.asInstanceOf[Int]) == 0
        then
          val _ = real.renameSync(path, path.stripSuffix("acme.jsonl") + "saved.jsonl")
          val _ = real.writeFileSync(path, "ab\n", "utf8")
        real.openSync(path, flags)
      module.asInstanceOf[sjs.Dynamic].updateDynamic("openSync")(open)
      for
        root <- emptyDirectory
        _ <- Sync.defer(real.writeFileSync(s"${root.value}/acme.jsonl", "abc", "utf8"))
        base = settings(root)
        files = base.copy(files = FileSet(base.files.stem, FileFormat.JsonLines, base.files.policy))
        output = FileOutput(files, NodeFiles.fileIo(module.asInstanceOf[NodeFs]))
        written <- output.write("{\"safe\":true}\n")
        closed <- output.close
        original <- Sync.defer(text(root, "saved.jsonl"))
        replacement <- Sync.defer(text(root, "acme.jsonl"))
      yield
        assert(written.fault.exists(_.detail == "logging file changed"), written.toString)
        assert(closed.isEmpty)
        assert(original == "abc" && replacement == "ab\n")
    }

    "a partial write names the bytes that the file has, and the writer does not write them again" in Scope
      .run {
        for
          root <- emptyDirectory
          // The module accepts 5 bytes, and then the disk is full.
          output = FileOutput(settings(root), NodeFiles.fileIo(limited(5, "ENOSPC: no space left")))
          one <- output.write("abc\n")
          two <- output.write("defgh\n")
          three <- output.write("ijk\n")
          closed <- output.close
          end <- Sync.defer(text(root, "acme.log"))
        yield
          assert(one.fault.isEmpty && closed.isEmpty)
          assert(
            two.fault == Some(
              FileFault(SinkOperation.Write, None, "Error: ENOSPC: no space left (after 1 bytes)")
            ),
            two.toString
          )
          // A write that the module stops before its first byte has no byte count.
          assert(
            three.fault == Some(
              FileFault(SinkOperation.Write, None, "Error: ENOSPC: no space left")
            ),
            three.toString
          )
          assert(end == "abc\nd")
      }

    "a write that takes no byte is a short write" in Scope.run {
      for
        root <- emptyDirectory
        output = FileOutput(settings(root), NodeFiles.fileIo(stalled(3)))
        written <- output.write("abcdef\n")
        closed <- output.close
        end <- Sync.defer(text(root, "acme.log"))
      yield
        assert(
          written.fault == Some(
            FileFault(SinkOperation.Write, None, "short log write (after 3 bytes)")
          ),
          written.toString
        )
        assert(closed.isEmpty && end == "abc")
    }

    "a log file that becomes a symbolic link after the check of its kind is not followed, where the platform has O_NOFOLLOW" in Scope
      .run {
        for
          root <- emptyDirectory
          target <- emptyDirectory
          _ <- Sync.defer(real.writeFileSync(s"${target.value}/other.txt", "keep", "utf8"))
          swap = new Linking("/acme.log", s"${target.value}/other.txt")
          io = NodeFiles.fileIo(swap.module)
          made <- io.makeDirectory(root)
          owned <- io.takeOwnership(root, "acme.log.lock")
          opened <- io.openAppend(root, fileName(root, "acme.log"))
          closed <- opened match
            case Result.Success(found) => found.file.close
            case _ => Result.succeed(()): Result[String, Unit] < Async
          released <- owned match
            case Result.Success(ownership) => ownership.release
            case _ => Result.fail("no ownership"): Result[String, Unit] < Async
          kept <- Sync.defer(text(target, "other.txt"))
        yield
          assert(made.isSuccess && closed.isSuccess && released.isSuccess, s"$made $released")
          // Only Windows refuses a link to a file to a process that has no right to create one,
          // and only Windows has no O_NOFOLLOW: the check of the kind is its one guard there.
          assert(swap.linked || windows, "the platform made no symbolic link")
          assert(noFollow || windows, "the platform has no O_NOFOLLOW")
          if noFollow then
            assert(opened.failure.contains("not a regular log file"), opened.toString)
          assert(kept == "keep")
      }
  }
end NodeFilesTest

object NodeFilesTest:
  /** The module `fs` of the test process, which is a CommonJS module. */
  private val real: sjs.Dynamic = sjs.Dynamic.global.require("node:fs")

  private val os: sjs.Dynamic = sjs.Dynamic.global.require("node:os")

  private def directory(path: String): LogDirectory =
    AbsolutePath
      .parse(path)
      .flatMap(LogDirectory.fromAbsolute)
      .getOrElse(sys.error(s"not a log directory: $path"))

  private def child(parent: LogDirectory, name: String): LogDirectory =
    directory(s"${parent.value}/$name")

  /** A new directory below the temporary directory of the process. The scope deletes it. */
  private def emptyDirectory: LogDirectory < (Async & Scope) =
    Scope.acquireRelease(
      Sync.defer(
        directory(
          real
            .mkdtempSync(os.tmpdir().asInstanceOf[String] + "/lander-node-files-")
            .asInstanceOf[String]
        )
      )
    )(made =>
      Sync.defer {
        val _ = real.rmSync(made.value, sjs.Dynamic.literal(recursive = true, force = true))
      }
    )

  private def text(directory: LogDirectory, name: String): String =
    real.readFileSync(s"${directory.value}/$name", "utf8").asInstanceOf[String]

  private def settings(directory: LogDirectory): FileSettings[LogDirectory] =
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

  private val windows: Boolean =
    sjs.Dynamic.global.process.platform.asInstanceOf[String] == "win32"

  /** True when the module `fs` of the platform has the open flag `O_NOFOLLOW`. */
  private val noFollow: Boolean = !sjs.isUndefined(real.constants.O_NOFOLLOW)

  private def fileName(root: LogDirectory, text: String): LogFileName =
    settings(root).files.parseName(text).getOrElse(sys.error("an owned name"))

  /** The module `fs` that replaces the entry whose path ends with `suffix` by a symbolic link to
    * `target`, just before the open of that entry. Each other function is the real one.
    */
  final private class Linking(suffix: String, target: String):
    private var made = false

    /** True when the platform made the link. */
    def linked: Boolean = made

    val module: NodeFs =
      val open: sjs.Function2[String, sjs.Any, sjs.Any] = (path, flags) =>
        if path.endsWith(suffix) then
          try
            val _ = real.rmSync(path, sjs.Dynamic.literal(force = true))
            val _ = real.symlinkSync(target, path, "file")
            made = true
          catch case _: sjs.JavaScriptException => ()
        real.openSync(path, flags)
      val changed = sjs.Object.create(real.asInstanceOf[sjs.Object])
      changed.asInstanceOf[sjs.Dynamic].updateDynamic("openSync")(open)
      changed.asInstanceOf[NodeFs]
  end Linking

  /** The module `fs` with `write` in place of `writeSync`. Each other function is the real one. */
  private def withWrite(write: sjs.Function4[Int, Int8Array, Int, Int, Int]): NodeFs =
    val module = sjs.Object.create(real.asInstanceOf[sjs.Object])
    module.asInstanceOf[sjs.Dynamic].updateDynamic("writeSync")(write)
    module.asInstanceOf[NodeFs]

  /** A module whose disk takes `budget` bytes in all, and then fails each write with `error`. */
  private def limited(budget: Int, error: String): NodeFs =
    var left = budget
    withWrite { (fd, bytes, offset, length) =>
      if left == 0 then throw sjs.JavaScriptException(new sjs.Error(error))
      else
        val count = math.min(left, length)
        left -= count
        real.writeSync(fd, bytes, offset, count).asInstanceOf[Int]
    }

  /** A module that takes `budget` bytes in all, and then takes no byte and raises nothing. */
  private def stalled(budget: Int): NodeFs =
    var left = budget
    withWrite { (fd, bytes, offset, length) =>
      val count = math.min(left, length)
      left -= count
      if count == 0 then
        // A retry after zero progress must fail this test without blocking the event loop.
        left = -1
        0
      else if count < 0 then throw sjs.JavaScriptException(new sjs.Error("retried stalled write"))
      else real.writeSync(fd, bytes, offset, count).asInstanceOf[Int]
    }
end NodeFilesTest
