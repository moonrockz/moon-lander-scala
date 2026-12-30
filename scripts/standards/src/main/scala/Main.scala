package moonrockz.standards

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Check the main sources under `modules/` of the repository in the current directory. */
object Main:
  private val advice =
    s"""
       |A mutable boolean must not carry a part of a lifecycle (CODING_STANDARDS.md, "State over time").
       |Put the states into one enum. If the flag has two valid states and no other field can
       |contradict it, say why in a comment just above it:
       |
       |  // ${StateFlags.Marker} <why these two states are all there are>
       |""".stripMargin

  private def sources(root: Path): Vector[(String, String)] =
    Using.resource(Files.walk(root.resolve("modules"))) { paths =>
      paths.iterator.asScala
        .map(path => root.relativize(path).toString.replace('\\', '/') -> path)
        .filter((name, _) => name.endsWith(".scala") && name.contains("/src/main/"))
        .filterNot((name, _) => name.contains("/target/"))
        .map((name, path) => name -> Files.readString(path, UTF_8))
        .toVector
        .sortBy(_._1)
    }

  def main(args: Array[String]): Unit =
    val root = Path.of("").toAbsolutePath
    val flags = sources(root).flatMap(StateFlags.scan(_, _))
    val list = Files.readString(root.resolve("scripts/standards/known-flags.txt"), UTF_8)
    val problems = StateFlags.check(flags, list)
    problems.foreach(problem => System.err.println(problem.render))
    if problems.nonEmpty then
      System.err.println(advice)
      sys.exit(1)
    val explained = flags.count(_.reason != Reason.Missing)
    println(
      s"[lint:standards] ${flags.size - explained} known and $explained explained boolean flags, no new one"
    )
end Main
