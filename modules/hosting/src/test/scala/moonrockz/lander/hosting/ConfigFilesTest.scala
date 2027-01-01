package moonrockz.lander.hosting

import kyo.*
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.{AbsolutePath, AppName}
import moonrockz.lander.testkit.must

/** Real files on each target. */
class ConfigFilesTest extends Test[Async]:
  private val app = must(AppName.parse("acme"))
  private val value = must(KeyPath.parse("a.value"))
  private def names[A](text: String, parse: String => Result[ConfigError, A]): A = must(parse(text))

  /** Write `files` into a new directory, and load the configuration there. */
  private def load(
      files: Map[String, String],
      options: DiscoveryOptions = DiscoveryOptions(),
      env: Map[String, String] = Map.empty
  ): Result[ConfigError, LayeredSnapshot] < (Async & Abort[FileSystemException]) =
    in(files)((_, root) => Abort.run[ConfigError](ConfigFiles.discover(root, app, options, env)))

  private def in[A](files: Map[String, String])(
      body: (Path, AbsolutePath) => A < Async
  ): A < (Async & Abort[FileSystemException]) =
    Scope.run {
      for
        directory <- Path.run(Path.tempDir("lander-config"))
        _ <- Path.run(
          Kyo.foreachDiscard(files.toVector)((name, text) => (directory / name).write(text))
        )
        result <- body(directory, must(AbsolutePath.parse(directory.toString)))
      yield result
    }

  private def found(loaded: Result[ConfigError, LayeredSnapshot]) =
    must(loaded).section(value).map(node => (node.value, node.origin.map(_.label)))

  private def explicit(path: String) =
    DiscoveryOptions(primary = Selection.ExplicitFile(path))

  "R627 the default file gives its values, and the variables win over it" in {
    val files = Map("acme.toml" -> "[a]\nvalue = \"é ✓ 😀\"\n")
    for
      plain <- load(files)
      changed <- load(files, env = Map("ACME_A__VALUE" -> "env"))
    yield
      assert(found(plain).contains((Value.Text("é ✓ 😀"), Some("file acme.toml"))))
      assert(
        found(changed).contains((Value.Text("env"), Some("environment ACME_A__VALUE")))
      )
  }

  "R627 only an explicit file must exist" in {
    for
      none <- load(Map.empty)
      missing <- load(Map.empty, explicit("other.toml"))
      nowhere <- load(Map.empty, explicit("no/such/other.toml"))
    yield
      assert(
        must(none).candidates.map(_.outcome) == Vector(moonrockz.lander.config.Outcome.NotFound)
      )
      assert(missing.failure.contains(ConfigError.File("other.toml", FileProblem.Missing)))
      assert(
        nowhere.failure.contains(ConfigError.File("no/such/other.toml", FileProblem.Missing))
      )
  }

  "R627 an explicit path starts at the root or is absolute" in
    in(Map("conf/one.toml" -> "a.value = 1\n")) { (directory, root) =>
      val nested = s"conf${Path.fileSeparator}one.toml"
      for
        below <- Abort.run[ConfigError](
          ConfigFiles.discover(root, app, explicit(nested), Map.empty)
        )
        absolute = (directory / "conf" / "one.toml").toString
        full <- Abort.run[ConfigError](
          ConfigFiles.discover(root, app, explicit(absolute), Map.empty)
        )
      yield
        assert(found(below).contains((Value.Whole(1), Some("file conf/one.toml"))))
        assert(found(full).map(_._1).contains(Value.Whole(1)))
    }

  "R627 a file that cannot be used names its path and the problem" in {
    def problem(name: String, kind: FileProblem) = ConfigError.File(name, kind)
    for
      malformed <- load(Map("acme.toml" -> "not valid toml = [[\n"))
      format <- load(Map("acme.yaml" -> "a: 1\n"), explicit("acme.yaml"))
      directory <- load(Map("acme.toml/file" -> "text"))
      bytes <- Scope.run {
        for
          place <- Path.run(Path.tempDir("lander-config"))
          _ <- Path.run((place / "acme.toml").writeBytes(Span('#'.toByte, 0xff.toByte)))
          root = must(AbsolutePath.parse(place.toString))
          result <- Abort.run[ConfigError](
            ConfigFiles.discover(root, app, DiscoveryOptions(), Map.empty)
          )
        yield result
      }
    yield
      assert(malformed.failure.contains(problem("acme.toml", FileProblem.InvalidToml)))
      assert(format.failure.contains(problem("acme.yaml", FileProblem.UnsupportedFormat)))
      assert(directory.failure.contains(problem("acme.toml", FileProblem.Unreadable)))
      assert(bytes.failure.contains(problem("acme.toml", FileProblem.Unreadable)))
    end for
  }

  "R627 the files of an environment and of profiles come after the primary file" in {
    val options = DiscoveryOptions(
      environments = Some(EnvironmentPolicy()),
      environment = Some(names("Prod", EnvironmentName.parse(_))),
      profiles = Some(ProfilePolicy()),
      selection = SelectionMode.Selected(
        Vector(names("metrics", ProfileName.parse(_)), names("absent", ProfileName.parse(_)))
      )
    )
    load(
      Map(
        "acme.toml" -> "a.value = 1\n[profiles.groups]\nall = [\"metrics\"]\n",
        "acme.Prod.toml" -> "a.value = 2\n",
        "acme.profile.metrics.toml" -> "a.value = 3\n"
      ),
      options
    ).map { loaded =>
      import moonrockz.lander.config.Outcome.*
      assert(found(loaded).contains((Value.Whole(3), Some("file acme.profile.metrics.toml"))))
      assert(must(loaded).candidates.map(_.outcome) == Vector(Loaded, Loaded, Loaded, NotFound))
    }
  }

  // macOS and Windows open the file by this name too.
  "R627 a file next to the primary one counts only with its exact spelling" in {
    val options = DiscoveryOptions(
      environments = Some(EnvironmentPolicy()),
      environment = Some(names("prod", EnvironmentName.parse(_)))
    )
    load(Map("acme.toml" -> "a.value = 1\n", "acme.Prod.toml" -> "a.value = 2\n"), options)
      .map(loaded => assert(found(loaded).map(_._1).contains(Value.Whole(1))))
  }
end ConfigFilesTest
