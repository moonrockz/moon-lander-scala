package moonrockz.lander.hosting

import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, StandardCharsets}
import kyo.*
import moonrockz.lander.config.*
import moonrockz.lander.core.{AbsolutePath, AppName}

/** Reads the TOML files of a configuration on the JVM, Node.js and Scala Native. */
object ConfigFiles:
  /** Load the primary file of `options` and the files next to it that the options select, and merge
    * them with `env` and the values of the command line.
    *
    * A relative path starts at `root`. The name of a file next to the primary one must have the
    * exact spelling, also on a file system that ignores the case. The files are read one time each,
    * and nothing is written.
    */
  def discover(
      root: AbsolutePath,
      app: AppName,
      options: DiscoveryOptions,
      env: Map[String, String]
  ): LayeredSnapshot < (Sync & Abort[ConfigError]) =
    val primary = options.primary match
      case Selection.ExplicitFile(path) =>
        Selection.ExplicitFile(path.replace(Path.fileSeparator, "/"))
      case implicitFile => implicitFile
    drive(root, Discovery.resolve(app, options.copy(primary = primary), RunSnapshot(env)))

  private def drive(
      root: AbsolutePath,
      step: Result[ConfigError, LoadStep]
  ): LayeredSnapshot < (Sync & Abort[ConfigError]) =
    Abort.get(step).map {
      case LoadStep.Done(snapshot) => snapshot
      case LoadStep.Need(request, state) =>
        read(root, request)
          .map(content => drive(root, Discovery.resume(state, FileReply(request, content))))
    }

  private def read(root: AbsolutePath, request: FileRequest): FileContent < Sync =
    if !request.path.endsWith(".toml") then Result.fail(FileProblem.UnsupportedFormat)
    else
      val file = AbsolutePath.parse(request.path) match
        case Result.Success(absolute) => Path(absolute.value)
        case _ => Path(root.value) / request.path
      val present = request.layer match
        case FileLayer.Primary => exists(file)
        case FileLayer.Environment(_) | FileLayer.Profile(_) => Path.runReadOnly(spelled(file))
      val content = present.map {
        case false => Result.fail(FileProblem.Missing)
        case true =>
          Path.runReadOnly(file.isDirectory.map {
            // Scala Native on Windows reads a directory as an empty file.
            case true => Result.fail(FileProblem.Unreadable)
            case false => file.readBytes.map(parse(_, request.path))
          })
      }
      Abort.run[FileSystemException](content).map {
        case Result.Success(answer) => answer
        case _ => Result.fail(FileProblem.Unreadable)
      }
    end if
  end read

  /** True when the system finds `file`, which can ignore the case of its name.
    *
    * Scala Native on Windows does not say that a file is absent. It fails as for a file that nobody
    * may see. So a failure counts as absence when there is no directory for the file, or when that
    * directory can be listed and has no such entry.
    */
  private def exists(file: Path): Boolean < (Sync & Abort[FileSystemException]) =
    Abort.run[FileSystemException](Path.runReadOnly(file.exists)).map {
      case Result.Success(answer) => answer
      case failed =>
        Path
          .runReadOnly(file.parent match
            case Present(directory) =>
              directory.isDirectory.map(if _ then spelled(file) else false)
            case Absent => false)
          .map(listed => if listed then Abort.get(failed) else false)
    }

  /** True when the directory of `file` has an entry with exactly its name. */
  private def spelled(file: Path): Boolean < PathRead =
    file.parent match
      case Present(directory) => directory.list.map(_.exists(_.name == file.name))
      case Absent => false

  private def parse(content: Span[Byte], path: String): FileContent =
    try
      // A new decoder refuses malformed bytes and does not replace them.
      val text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content.toArray))
      TomlFormat.parse(text.toString, path).mapFailure(_ => FileProblem.InvalidToml)
    catch case _: CharacterCodingException => Result.fail(FileProblem.Unreadable)
end ConfigFiles
