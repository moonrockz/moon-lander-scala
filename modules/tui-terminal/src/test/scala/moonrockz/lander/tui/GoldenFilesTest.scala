package moonrockz.lander.tui

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kyo.test.*
import moonrockz.lander.tui.app.{View as _, *}
import scala.compiletime.testing.typeChecks

class GoldenFilesTest extends Test[Any]:
  private def withTempDir[A](f: java.nio.file.Path => A): A =
    val dir = Files.createTempDirectory("moon-lander-golden-test-")
    try f(dir)
    finally
      val stream = Files.walk(dir)
      try
        stream.sorted(java.util.Comparator.reverseOrder()).forEach { p =>
          val _ = Files.deleteIfExists(p)
        }
      finally stream.close()

  "JDev.golden R60 ByteCount/ByteLimit reject invalid values and argument swaps at compile time" in {
    assert(ByteCount.parse(-1L).isEmpty && ByteCount.parse(0L).contains(ByteCount.zero))
    assert(ByteLimit.parse(0L).isEmpty && ByteLimit.parse(1L).isDefined)
    assert(!typeChecks("""val c: moonrockz.lander.tui.ByteCount = 1L"""))
    assert(!typeChecks("""val l: moonrockz.lander.tui.ByteLimit = 1L"""))
    assert(
      !typeChecks(
        """moonrockz.lander.tui.GoldenFileError.FileTooLarge(moonrockz.lander.tui.app.GoldenName.parse("ok").get, moonrockz.lander.tui.GoldenFiles.maxFileBytes, moonrockz.lander.tui.ByteCount.zero)"""
      )
    )
  }

  "JDev.golden R60 GoldenFiles.verify enforces VerifyOnly vs Update, overwrite, macOS/system temp symlinks, symlink/dangling-symlink containment on files and dirs, non-regular files, and size cap" in {
    withTempDir { root =>
      val name = GoldenName.parse("sample-frame").get
      val vp = Viewport(Columns(12), Rows(2))
      val frameA = GoldenFrame.capture(
        Snapshot(
          vp,
          View(Vector(Line.styled("東京 OK", Style.fg(Ink.Green).bold), Line.plain("row2")))
        ),
        GoldenMode.Styled,
        ThemeTag.parse("dark")
      )
      val frameB = GoldenFrame.capture(
        Snapshot(
          vp,
          View(Vector(Line.styled("東京 NO", Style.fg(Ink.Red).bold), Line.plain("row2")))
        ),
        GoldenMode.Styled,
        ThemeTag.parse("dark")
      )

      // 1. VerifyOnly on missing directory/baseline fails with MissingBaseline and creates NO files
      val nestedDir = root.resolve("baselines/sub")
      assert(
        GoldenFiles.verify(nestedDir, name, frameA, GoldenPolicy.VerifyOnly) ==
          Left(GoldenFileError.MissingBaseline(name))
      )
      assert(!Files.exists(nestedDir))

      // 2. Update creates nested directory and writes canonical baseline atomically
      assert(
        GoldenFiles.verify(nestedDir, name, frameA, GoldenPolicy.Update) ==
          Right(GoldenVerdict.Match)
      )
      val writtenFile = nestedDir.resolve(s"${name.value}.golden")
      assert(Files.isRegularFile(writtenFile))

      // 3. VerifyOnly matches identical frame and reports Diff on mismatch without modifying file
      assert(
        GoldenFiles.verify(nestedDir, name, frameA, GoldenPolicy.VerifyOnly) ==
          Right(GoldenVerdict.Match)
      )
      val beforeBytes = Files.readAllBytes(writtenFile)
      GoldenFiles.verify(nestedDir, name, frameB, GoldenPolicy.VerifyOnly) match
        case Right(GoldenVerdict.Diff(rows)) => assert(rows.size == 1)
        case other => fail(s"expected Diff, got $other")
      assert(java.util.Arrays.equals(beforeBytes, Files.readAllBytes(writtenFile)))

      // 3b. Update overwrites existing baseline atomically so subsequent VerifyOnly matches frameB
      assert(
        GoldenFiles.verify(nestedDir, name, frameB, GoldenPolicy.Update) ==
          Right(GoldenVerdict.Match)
      )
      assert(
        GoldenFiles.verify(nestedDir, name, frameB, GoldenPolicy.VerifyOnly) ==
          Right(GoldenVerdict.Match)
      )

      // 3c. Oversized frame viewport on Update returns EncodeFailed without creating file
      val overName = GoldenName.parse("over-vp").get
      val overFrame = GoldenFrame.capture(Snapshot(Viewport(Columns(513), Rows(1)), View.empty))
      assert(
        GoldenFiles.verify(nestedDir, overName, overFrame, GoldenPolicy.Update) ==
          Left(
            GoldenFileError.EncodeFailed(
              GoldenError.ViewportLimitExceeded(Viewport(Columns(513), Rows(1)))
            )
          )
      )
      assert(!Files.exists(nestedDir.resolve(s"${overName.value}.golden")))

      // 4. Directory sitting at baseline path returns NotRegularFile
      val dirName = GoldenName.parse("dir-target").get
      Files.createDirectory(nestedDir.resolve(s"${dirName.value}.golden"))
      assert(
        GoldenFiles.verify(nestedDir, dirName, frameA, GoldenPolicy.VerifyOnly) ==
          Left(GoldenFileError.NotRegularFile(dirName))
      )

      // 5. File sitting at `dir` returns DirectoryInvalid
      val fakeDir = root.resolve("not-a-dir")
      Files.writeString(fakeDir, "file", StandardCharsets.UTF_8)
      assert(
        GoldenFiles.verify(fakeDir, name, frameA, GoldenPolicy.Update) match
          case Left(GoldenFileError.DirectoryInvalid(_)) => true
          case _ => false
      )

      // 6. Oversized baseline returns FileTooLarge before decoding
      val bigName = GoldenName.parse("oversized").get
      val bigFile = nestedDir.resolve(s"${bigName.value}.golden")
      val overBytes = GoldenFiles.maxFileBytes.value + 16L
      Files.write(bigFile, new Array[Byte](overBytes.toInt))
      assert(
        GoldenFiles.verify(nestedDir, bigName, frameA, GoldenPolicy.VerifyOnly) ==
          Left(
            GoldenFileError.FileTooLarge(
              bigName,
              ByteCount.parse(overBytes).get,
              GoldenFiles.maxFileBytes
            )
          )
      )

      // 7. Corrupt baseline returns DecodeFailed
      val corruptName = GoldenName.parse("corrupt").get
      Files.writeString(
        nestedDir.resolve(s"${corruptName.value}.golden"),
        "not a golden\n",
        StandardCharsets.UTF_8
      )
      assert(
        GoldenFiles.verify(nestedDir, corruptName, frameA, GoldenPolicy.VerifyOnly) ==
          Left(GoldenFileError.DecodeFailed(GoldenError.InvalidHeader(LineNumber.first)))
      )

      // 8. Symlink escape (live file, dangling file, AND dangling dir/ancestor) rejected in VerifyOnly AND Update
      val outside = root.resolve("outside-secret.golden")
      Files.writeString(outside, "SECRET", StandardCharsets.UTF_8)
      val liveLinkName = GoldenName.parse("live-link").get
      val liveLink = nestedDir.resolve(s"${liveLinkName.value}.golden")
      val danglingLinkName = GoldenName.parse("dangling-link").get
      val danglingLink = nestedDir.resolve(s"${danglingLinkName.value}.golden")
      val danglingDir = root.resolve("dangling-dir")
      val symlinksSupported =
        try
          Files.createSymbolicLink(liveLink, outside)
          Files.createSymbolicLink(danglingLink, root.resolve("does-not-exist.golden"))
          Files.createSymbolicLink(danglingDir, root.resolve("nonexistent-dir-target"))
          true
        catch
          case _: UnsupportedOperationException | _: java.nio.file.FileSystemException |
              _: SecurityException =>
            false
      if symlinksSupported then
        assert(
          GoldenFiles.verify(nestedDir, liveLinkName, frameA, GoldenPolicy.VerifyOnly) ==
            Left(GoldenFileError.PathEscape(liveLinkName))
        )
        assert(
          GoldenFiles.verify(nestedDir, liveLinkName, frameA, GoldenPolicy.Update) ==
            Left(GoldenFileError.PathEscape(liveLinkName))
        )
        assert(Files.readString(outside, StandardCharsets.UTF_8) == "SECRET")
        assert(
          GoldenFiles.verify(nestedDir, danglingLinkName, frameA, GoldenPolicy.Update) ==
            Left(GoldenFileError.PathEscape(danglingLinkName))
        )
        assert(!Files.exists(root.resolve("does-not-exist.golden")))
        assert(
          GoldenFiles.verify(danglingDir, name, frameA, GoldenPolicy.VerifyOnly) match
            case Left(GoldenFileError.DirectoryInvalid(_)) => true
            case _ => false
        )
        assert(
          GoldenFiles.verify(danglingDir, name, frameA, GoldenPolicy.Update) match
            case Left(GoldenFileError.DirectoryInvalid(_)) => true
            case _ => false
        )
        assert(
          GoldenFiles.verify(danglingDir.resolve("nested"), name, frameA, GoldenPolicy.Update) match
            case Left(GoldenFileError.DirectoryInvalid(_)) => true
            case _ => false
        )
        assert(!Files.exists(root.resolve("nonexistent-dir-target")))
      end if
    }
  }
end GoldenFilesTest
