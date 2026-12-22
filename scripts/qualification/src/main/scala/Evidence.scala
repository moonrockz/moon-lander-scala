package moonrockz.qualification

import java.nio.file.{Files, Path}
import javax.xml.parsers.DocumentBuilderFactory
import kyo.{Json, Schema}
import org.w3c.dom.Element

final case class Hit(target: String, key: String) derives Schema
final case class Size(raw: Int, gzip: Int) derives Schema
final case class Consumer(size: Size, passed: List[Hit]) derives Schema
final case class Shared(
    implementation: String,
    target: String,
    kitRevision: String,
    required: List[String]
) derives Schema
final case class Report(
    format: Int,
    revision: String,
    pin: String,
    size: Size,
    evidence: List[Pass],
    rows: List[Row],
    shared: Option[Shared]
) derives Schema

object Evidence:
  import IO.*
  private def read[A: Schema](path: Path): A =
    Json.decode[A](Files.readString(path)).getOrElse(sys.error(s"Invalid evidence in $path"))

  private def tests(file: Path, suite: String, since: Long): List[String] =
    require(Files.getLastModifiedTime(file).toMillis >= since, s"Stale suite $file")
    val factory = DocumentBuilderFactory.newInstance()
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    val cases = factory.newDocumentBuilder().parse(file.toFile).getElementsByTagName("testcase")
    (0 until cases.getLength).toList.map { i =>
      val c = cases.item(i).asInstanceOf[Element]
      val name = c.getAttribute("name")
      require(
        c.getAttribute("classname") == suite && List("failure", "error", "skipped").forall(tag =>
          c.getElementsByTagName(tag).getLength == 0
        ),
        s"Unsuccessful $suite $name"
      )
      name
    }
  end tests

  private def portable(): List[Hit] =
    val targets = List(
      (Target.JVM, "JVM", "jvm"),
      (Target.JS, "JS", "sjs1"),
      (Target.Native, "Native", "native0.5")
    )
    val suites = List(
      "config-tck" -> "moonrockz.qualification.ProfileTest",
      "config-tck" -> "moonrockz.lander.config.tck.BrowserReplayTest",
      "config-tck" -> "moonrockz.lander.config.tck.TypedTest",
      "logging" -> "moonrockz.lander.logging.LoggerTest",
      "logging" -> "moonrockz.lander.logging.SettingsTest",
      "logging-tck" -> "moonrockz.lander.logging.tck.ConsoleTest",
      "logging-tck" -> "moonrockz.lander.logging.tck.DeliveryTest"
    )
    val settings = targets.map { (_, t, _) =>
      s"""configTck.${t.toLowerCase(
          java.util.Locale.ROOT
        )} / Test / unmanagedSources += file("scripts/qualification/probes/ProfileTest.scala")"""
    }
    val tasks = for (_, t, _) <- targets; m <- List("configTck", "logging", "loggingTck")
    yield s"$m$t/testFull"
    val started = System.currentTimeMillis()
    exec(
      root,
      "sbt",
      "--server",
      "--batch",
      (settings.mkString("set Seq(", ",", ")") :: tasks).mkString(";")
    )
    for
      (target, _, folder) <- targets
      (module, suite) <- suites
      path = root.resolve(
        s"target/out/$folder/scala-3.9.0/moon-lander-$module/test-reports/TEST-$suite.xml"
      )
      name <- tests(path, suite, started)
    yield Hit(target.name, name)
  end portable

  private[qualification] def overlayHits(file: Path): List[Hit] =
    val engines = read[List[String]](file)
    require(
      engines.sorted == Target.pages.map(_.name).sorted,
      "Expected one overlay result each for chromium, firefox and webkit"
    )
    engines.map(Hit(_, Mappings.overlay))

  private def pages(): Consumer =
    // The existing full reporter requires a successful Console case on each engine.
    exec(root, "mise", "run", "test:browser:full")
    temporary { dir =>
      Packages.build(dir)
      exec(dir, node, "consumer.mjs")
      exec(dir, node, "overlay.mjs", root.resolve("browser-tests/dist/app.js").toString)
      val consumer = read[Consumer](dir.resolve("consumer.json"))
      val console = Target.pages.map(t => Hit(t.name, Mappings.console))
      val overlays = overlayHits(dir.resolve("overlay.json"))
      consumer.copy(passed = consumer.passed ++ console ++ overlays)
    }

  /** This report qualifies configuration and logging only. The paired run covers the full kit. */
  private[qualification] def j1Evidence(shared: Shared): Shared =
    val baseline = Files.readString(root.resolve("conformance/j1.txt")).linesIterator.toList
    val messaging = Files.readString(root.resolve("conformance/j2.txt")).linesIterator.toList
    require(
      baseline.size == 33 && baseline.distinct == baseline && messaging.nonEmpty &&
        shared.required == (baseline ++ messaging).sorted && shared.required == shared.required.distinct,
      "Incomplete shared comparison"
    )
    shared.copy(required = baseline)

  def publish(dir: Path, local: Report)(compare: => Shared): Unit =
    val combined = dir.resolve("report.json")
    val _ = Files.deleteIfExists(combined)
    write(dir.resolve("local.json"), Json.encode(local) + "\n")
    val shared = compare
    require(
      shared.implementation == local.revision && shared.target == "scala-jvm",
      "Invalid shared comparison"
    )
    write(combined, Json.encode(local.copy(shared = Some(j1Evidence(shared)))) + "\n")

  def run(): Unit =
    List("local.json", "report.json").foreach { f =>
      val _ = Files.deleteIfExists(output.resolve(f))
    }
    val rows = Inventory.reviewed()
    val plans = Mappings.plans(rows)
    val head = revision()
    val hits = portable()
    val page = pages()
    val evidence = (hits ++ page.passed).map(h => Pass(head, h.target, h.key, "passed"))
    val results = Coverage
      .assess(head, rows, plans, evidence)
      .foldOrThrow(identity, e => sys.error(s"${e.at}: ${e.reason}"))
    require(revision() == head, "Revision changed during qualification")
    val local = Report(1, head, Inventory.pin, page.size, evidence, results, None)
    println(
      s"${results.size} requirements, ${results.flatMap(_.targets).count(_.status == "partial")} partial observations. Saving local.json before reference comparison."
    )
    publish(output, local) {
      exec(root, "mise", "run", "tck:compare")
      require(revision() == head, "Revision changed during comparison")
      read[Shared](root.resolve("target/tck/scala.json"))
    }
    println(s"Qualified $head. See $output/report.json")
  end run
end Evidence
