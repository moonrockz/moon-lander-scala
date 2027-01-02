package moonrockz.lander.tui

import java.nio.charset.StandardCharsets
import java.nio.file.{AtomicMoveNotSupportedException, Files, LinkOption, Path, StandardCopyOption}
import moonrockz.lander.tui.app.{
  Golden,
  GoldenCodec,
  GoldenError,
  GoldenFrame,
  GoldenName,
  GoldenVerdict
}
import scala.util.control.NonFatal

/** Non-negative file byte size (`>= 0L`). */
opaque type ByteCount = Long

object ByteCount:
  val zero: ByteCount = 0L

  def parse(value: Long): Option[ByteCount] =
    Option.when(value >= 0L)(value)

  given Ordering[ByteCount] = Ordering.Long

  extension (count: ByteCount) def value: Long = count

/** Strictly positive file byte ceiling (`>= 1L`), unswappable with `ByteCount`. */
opaque type ByteLimit = Long

object ByteLimit:
  def parse(value: Long): Option[ByteLimit] =
    Option.when(value >= 1L)(value)

  given Ordering[ByteLimit] = Ordering.Long

  extension (limit: ByteLimit) def value: Long = limit

/** Explicit baseline persistence policy: default `VerifyOnly` never writes to disk. */
enum GoldenPolicy:
  case VerifyOnly, Update

/** Typed file-boundary errors for JVM `GoldenFiles.verify`. */
enum GoldenFileError:
  case EncodeFailed(error: GoldenError)
  case DecodeFailed(error: GoldenError)
  case MissingBaseline(name: GoldenName)
  case PathEscape(name: GoldenName)
  case NotRegularFile(name: GoldenName)
  case DirectoryInvalid(detail: String)
  case FileTooLarge(name: GoldenName, actual: ByteCount, max: ByteLimit)
  case IoFailure(detail: String)

/** Cross-platform (Linux, macOS, Windows) symlink-safe JVM golden baseline helper. */
object GoldenFiles:
  /** Hard byte ceiling before reading or writing a baseline file on disk (`4 MiB`). */
  val maxFileBytes: ByteLimit = ByteLimit.parse(4L * 1024L * 1024L).get

  private def isDanglingSymlink(path: Path): Boolean =
    Files.exists(path, LinkOption.NOFOLLOW_LINKS) &&
      Files.isSymbolicLink(path) &&
      !Files.exists(path)

  private def resolveExistingAncestor(path: Path): Either[GoldenFileError, Path] =
    val abs = path.toAbsolutePath.normalize()
    var cur: Path = abs
    while cur != null && !Files.exists(cur, LinkOption.NOFOLLOW_LINKS) do cur = cur.getParent
    if cur == null then Left(GoldenFileError.DirectoryInvalid(s"no existing ancestor for '$path'"))
    else if isDanglingSymlink(cur) then
      Left(GoldenFileError.DirectoryInvalid(s"ancestor '$cur' is a dangling symbolic link"))
    else if !Files.isDirectory(cur) then
      Left(GoldenFileError.DirectoryInvalid(s"ancestor '$cur' is not a directory"))
    else
      try Right(cur.toRealPath())
      catch
        case NonFatal(e) =>
          Left(GoldenFileError.DirectoryInvalid(Option(e.getMessage).getOrElse(e.toString)))

  private def resolveTargetDir(
      dir: Path,
      policy: GoldenPolicy,
      name: GoldenName
  ): Either[GoldenFileError, Path] =
    try
      if isDanglingSymlink(dir) then
        Left(GoldenFileError.DirectoryInvalid(s"'$dir' is a dangling symbolic link"))
      else if Files.exists(dir) then
        if !Files.isDirectory(dir) then
          Left(GoldenFileError.DirectoryInvalid(s"'$dir' exists and is not a directory"))
        else Right(dir.toRealPath())
      else
        resolveExistingAncestor(dir).flatMap { _ =>
          policy match
            case GoldenPolicy.VerifyOnly =>
              Left(GoldenFileError.MissingBaseline(name))
            case GoldenPolicy.Update =>
              Files.createDirectories(dir)
              Right(dir.toRealPath())
        }
    catch
      case NonFatal(e) =>
        Left(GoldenFileError.IoFailure(Option(e.getMessage).getOrElse(e.toString)))

  /** Verify `actual` against `<dir>/<name>.golden`, or atomically update it when
    * `policy == GoldenPolicy.Update`. Resolves `dir.toRealPath()` (supporting macOS `/var` ->
    * `/private/var`), rejects live and dangling symlinks via `NOFOLLOW_LINKS`, caps read and write
    * sizes, and falls back gracefully on `AtomicMoveNotSupportedException`.
    */
  def verify(
      dir: Path,
      name: GoldenName,
      actual: GoldenFrame,
      policy: GoldenPolicy = GoldenPolicy.VerifyOnly
  ): Either[GoldenFileError, GoldenVerdict] =
    resolveTargetDir(dir, policy, name).flatMap { realDir =>
      val target = realDir.resolve(s"${name.value}.golden").normalize()
      if target.getParent != realDir then Left(GoldenFileError.PathEscape(name))
      else if Files.isSymbolicLink(target) then Left(GoldenFileError.PathEscape(name))
      else
        val existsNoFollow = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        if existsNoFollow && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) then
          Left(GoldenFileError.NotRegularFile(name))
        else
          try
            if existsNoFollow && target.toRealPath().getParent != realDir then
              Left(GoldenFileError.PathEscape(name))
            else
              policy match
                case GoldenPolicy.VerifyOnly =>
                  if !existsNoFollow then Left(GoldenFileError.MissingBaseline(name))
                  else
                    val byteSize = Files.size(target)
                    if byteSize > maxFileBytes.value then
                      val actualCount = ByteCount.parse(byteSize).getOrElse(ByteCount.zero)
                      Left(GoldenFileError.FileTooLarge(name, actualCount, maxFileBytes))
                    else
                      val raw = Files.readString(target, StandardCharsets.UTF_8)
                      GoldenCodec.decode(raw) match
                        case Left(err) => Left(GoldenFileError.DecodeFailed(err))
                        case Right(expected) => Right(Golden.compare(expected, actual))
                case GoldenPolicy.Update =>
                  GoldenCodec.encode(actual) match
                    case Left(err) => Left(GoldenFileError.EncodeFailed(err))
                    case Right(doc) =>
                      val encoded = doc.raw.getBytes(StandardCharsets.UTF_8)
                      if encoded.length.toLong > maxFileBytes.value then
                        val actualCount =
                          ByteCount.parse(encoded.length.toLong).getOrElse(ByteCount.zero)
                        Left(GoldenFileError.FileTooLarge(name, actualCount, maxFileBytes))
                      else
                        val tmp = Files.createTempFile(realDir, s".${name.value}.", ".tmp")
                        try
                          Files.write(tmp, encoded)
                          try
                            Files.move(
                              tmp,
                              target,
                              StandardCopyOption.ATOMIC_MOVE,
                              StandardCopyOption.REPLACE_EXISTING
                            )
                          catch
                            case _: AtomicMoveNotSupportedException =>
                              Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                          Right(GoldenVerdict.Match)
                        finally
                          val _ = Files.deleteIfExists(tmp)
                        end try
                      end if
          catch
            case NonFatal(e) =>
              Left(GoldenFileError.IoFailure(Option(e.getMessage).getOrElse(e.toString)))
        end if
      end if
    }
  end verify
end GoldenFiles
