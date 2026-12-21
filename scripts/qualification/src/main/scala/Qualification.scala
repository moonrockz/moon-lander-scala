package moonrockz.qualification

import java.nio.file.{Files, Path, StandardCopyOption}
import java.security.MessageDigest
import java.util.{HexFormat, UUID}
import kyo.{Result, Sync}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

object IO:
  val root = Path.of("").toAbsolutePath
  val base = root.resolve("scripts/qualification")
  val output = root.resolve("target/qualification")
  def digest(bytes: Array[Byte]): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

  lazy val node = capture("mise", "which", "node").trim

  def exec(dir: Path, args: String*): Unit =
    val process = new ProcessBuilder(args*).directory(dir.toFile).inheritIO()
    val env = process.environment()
    val _ = env.put(
      "PATH",
      Path.of(node).getParent.toString + java.io.File.pathSeparator + env.get("PATH")
    )
    val status = process.start().waitFor()
    require(status == 0, s"${args.head} failed ($status)")

  def capture(args: String*): String =
    val p = new ProcessBuilder(args*).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val data = Using.resource(p.getInputStream)(_.readAllBytes())
    require(p.waitFor() == 0, s"${args.head} failed")
    new String(data, java.nio.charset.StandardCharsets.UTF_8)

  def revision(): String =
    require(
      capture("git", "status", "--porcelain", "--untracked-files=all").isEmpty,
      "Commit or set aside changes before collecting evidence"
    )
    capture("git", "rev-parse", "HEAD").trim

  def write(path: Path, data: String): Unit =
    val parent = Files.createDirectories(path.getParent)
    val temp = Files.createTempFile(parent, ".writing-", ".tmp")
    try
      val _ = Files.writeString(temp, data)
      val _ =
        Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    finally
      val _ = Files.deleteIfExists(temp)

  def temporary[A](use: Path => A): A =
    val dir = Files.createTempDirectory("acme-")
    try use(dir)
    finally
      Using.resource(Files.walk(dir))(_.iterator.asScala.toVector.reverse.foreach(Files.delete))

  def copyTree(from: Path, dest: Path): Unit =
    Using.resource(Files.walk(from))(_.iterator.asScala.foreach { src =>
      val target = dest.resolve(from.relativize(src))
      if Files.isDirectory(src) then
        val _ = Files.createDirectories(target)
      else
        val _ = Files.copy(src, target)
    })
end IO

object Packages:
  import IO.*
  private val modules = Vector("core", "config", "diagnostics", "logging", "browser")
  enum Problem:
    case Missing(file: String)
    case Substituted(file: String)
    case ForbiddenDependency(file: String)
    case WrongClasspath

  private val forbiddenPrefixes = Vector("locales-full-currencies-db", "scala-java-time-tzdb")

  final case class Staged(files: Map[Path, String]):
    def verify(resolved: Vector[Path]): Result[Problem, Unit] =
      val jars = files.keySet.filter(_.toString.endsWith(".jar"))
      val actual = resolved.filter(_.getFileName.toString.startsWith("moon-lander-"))
      val forbidden = resolved.collectFirst {
        case p if forbiddenPrefixes.exists(p.getFileName.toString.startsWith) =>
          Problem.ForbiddenDependency(p.getFileName.toString)
      }
      files.keysIterator
        .collectFirst {
          case p if !Files.isRegularFile(p) => Problem.Missing(p.getFileName.toString)
          case p if digest(Files.readAllBytes(p)) != files(p) =>
            Problem.Substituted(p.getFileName.toString)
        }
        .orElse(forbidden) match
        case Some(error) => Result.fail(error)
        case None if jars.isEmpty || actual.size != jars.size || actual.toSet != jars =>
          Result.fail(Problem.WrongClasspath)
        case None => Result.succeed(())
    end verify
  end Staged

  def stage(dir: Path): Staged =
    val version = "0.0.0-q" + UUID.randomUUID().toString
    val commands = modules.map { name =>
      val project = if name == "browser" then name else name + "JS"
      s"$project/Compile/packageBin;$project/makePom"
    }
    exec(
      root,
      "sbt",
      "--server",
      "--batch",
      (s"""set ThisBuild / version := "$version"""" +: commands).mkString(";")
    )
    write(dir.resolve("version.txt"), version)
    val pairs = for
      name <- modules
      id = s"moon-lander-${name}_sjs1_3"
      folder = Files.createDirectories(dir.resolve(s"repo/io/github/moonrockz/$id/$version"))
      suffix <- Vector("jar", "pom")
      filename = s"$id-$version.$suffix"
      src = root.resolve(s"target/out/sjs1/scala-3.9.0/moon-lander-$name/$filename")
      dest = Files.copy(src, folder.resolve(filename))
    yield dest -> digest(Files.readAllBytes(src))
    Staged(pairs.toMap)
  end stage

  def build(dir: Path): Unit =
    copyTree(base.resolve("consumer"), dir)
    val staged = stage(dir)
    val driver = base.resolve("driver")
    Using.resource(Files.list(driver))(
      _.iterator.asScala.filter(p => Files.isRegularFile(p)).foreach { p =>
        val _ = Files.copy(p, dir.resolve(p.getFileName))
      }
    )
    exec(dir, "npm", "ci", "--no-audit", "--no-fund")
    exec(dir, "sbt", "--server", "--batch", "recordClasspath;fullLinkJS")
    val paths =
      Files.readAllLines(dir.resolve("resolved.txt")).asScala.map(p => Path.of(p)).toVector
    def verify() = staged.verify(paths)
    verify() match
      case Result.Failure(error) => sys.error(error.toString)
      case Result.Panic(e) => throw e
      case _ => ()
    val transitive = paths.find(_.getFileName.toString.startsWith("moon-lander-core_")).get
    val withheld = Files.move(transitive, dir.resolve("withheld"))
    try
      require(
        verify() == Result.fail(Problem.Missing(transitive.getFileName.toString)),
        "Missing transitive dependency was accepted"
      )
    finally
      val _ = Files.move(withheld, transitive)
    require(verify().isSuccess, "Could not restore staged package")
  end build
end Packages

object Qualification:
  import IO.*
  def main(args: Array[String]): Unit =
    import kyo.AllowUnsafe.embrace.danger
    try
      Sync.Unsafe.evalOrThrow(Sync.defer {
        args.toList match
          case List("source", repo) => Inventory.check(Path.of(repo))
          case List("report") => Evidence.run()
          case List("measure") => Measurements.run(None)
          case List("measure", "--baseline", path) => Measurements.run(Some(Path.of(path)))
          case List("consumer") =>
            temporary { dir =>
              Packages.build(dir)
              exec(dir, node, "consumer.mjs")
            }
          case _ => sys.error("Expected consumer, source, report or measure")
      })
    catch
      case NonFatal(e) =>
        System.err.println(e.getMessage)
        sys.exit(1)
    end try
  end main
end Qualification
