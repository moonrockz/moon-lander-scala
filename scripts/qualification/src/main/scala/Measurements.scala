package moonrockz.qualification

import java.nio.file.{Files, Path}
import java.util.UUID

object Measurements:
  import IO.*

  /** Keep the original baseline and any valid but incompatible raw run. */
  def run(previous: Option[Path]): Unit =
    val head = revision()
    val baseline = output.resolve("measure.json")
    val compare = previous.orElse(Option.when(Files.exists(baseline))(baseline))
    compare.foreach(p => require(Files.isRegularFile(p), s"Missing baseline $p"))
    val destination =
      if compare.isEmpty then baseline else output.resolve(s"repeat-${UUID.randomUUID()}.json")
    temporary { dir =>
      Packages.build(dir)
      // Run SmallestModules attribution before adding Bench.scala so only production Acme is linked.
      exec(
        dir,
        "sbt",
        "--server",
        "--batch",
        """set Compile / scalaJSLinkerConfig ~= (_.withModuleSplitStyle(org.scalajs.linker.interface.ModuleSplitStyle.SmallestModules));set Compile / fullLinkJS / scalaJSLinkerOutputDirectory := baseDirectory.value / "attribution";fullLinkJS"""
      )
      val _ =
        Files.copy(base.resolve("benchmark/Bench.scala"), dir.resolve("src/main/scala/Bench.scala"))
      exec(
        dir,
        "sbt",
        "--server",
        "--batch",
        """reload;set Compile / fullLinkJS / scalaJSLinkerOutputDirectory := baseDirectory.value / "benchmark";fullLinkJS"""
      )
      val args =
        List(node, "measure.mjs", head, System.getProperty("java.runtime.version")) ++ compare.map(
          _.toAbsolutePath.toString
        )
      exec(dir, args*)
      require(revision() == head, "Revision changed during measurement")
      write(destination, Files.readString(dir.resolve("measurement.json")))
      println(s"Raw measurement in $destination")
      val differences = dir.resolve("incompatible.txt")
      if Files.exists(differences) then
        sys.error(s"Incompatible conditions: ${Files.readString(differences)}")
    }
  end run
end Measurements
