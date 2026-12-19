package moonrockz.qualification

import kyo.Result
import kyo.test.*
import java.nio.file.Files
import Packages.*

class PackageTest extends Test[Any]:
  "R63 a warm classpath cannot mask missing or substituted dependencies" in
    IO.temporary { dir =>
      val jar = Files.writeString(dir.resolve("moon-lander-core.jar"), "new")
      val other = Files.writeString(dir.resolve("moon-lander-old.jar"), "old")
      val staged = Staged(Map(jar -> IO.digest(Files.readAllBytes(jar))))
      assert(staged.verify(Vector(jar)).isSuccess)
      assert(staged.verify(Vector(other)) == Result.fail(Problem.WrongClasspath))
      assert(staged.verify(Vector(jar, other)) == Result.fail(Problem.WrongClasspath))
      val _ = Files.writeString(jar, "old")
      assert(staged.verify(Vector(jar)) == Result.fail(Problem.Substituted("moon-lander-core.jar")))
      Files.delete(jar)
      assert(staged.verify(Vector(jar)) == Result.fail(Problem.Missing("moon-lander-core.jar")))
    }
