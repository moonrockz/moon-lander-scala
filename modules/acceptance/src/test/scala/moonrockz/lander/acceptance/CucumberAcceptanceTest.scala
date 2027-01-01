package moonrockz.lander.acceptance

import io.cucumber.core.options.RuntimeOptionsBuilder
import io.cucumber.core.runtime.Runtime
import io.cucumber.plugin.ConcurrentEventListener
import io.cucumber.plugin.event.{EventPublisher, Status, TestCaseFinished}
import java.net.URI
import java.nio.file.{Files, Path}
import kyo.Json
import moonrockz.tck.{Execution, Kit, Observation}
import java.util.concurrent.ConcurrentLinkedQueue
import kyo.test.*
import scala.jdk.CollectionConverters.*

/** Executes Cucumber-Scala Gherkin user-journey `.feature` suites inside `kyo-test`, enforcing
  * non-zero scenario execution and surfacing exact scenario failures.
  */
class CucumberAcceptanceTest extends Test[Any]:
  final private case class ScenarioOutcome(
      name: String,
      tags: Vector[String],
      status: Status,
      error: Option[Throwable]
  )

  final private class OutcomeCollector extends ConcurrentEventListener:
    private val outcomes = new ConcurrentLinkedQueue[ScenarioOutcome]()

    override def setEventPublisher(publisher: EventPublisher): Unit =
      publisher.registerHandlerFor(
        classOf[TestCaseFinished],
        (event: TestCaseFinished) =>
          val result = event.getResult
          val _ = outcomes.add(
            ScenarioOutcome(
              name = event.getTestCase.getName,
              tags = event.getTestCase.getTags.asScala.toVector,
              status = result.getStatus,
              error = Option(result.getError)
            )
          )
      )

    def snapshot: Vector[ScenarioOutcome] = outcomes.asScala.toVector
  end OutcomeCollector

  "Cucumber-Scala BDD user journeys" - {
    "execute all Gherkin scenarios cleanly with zero undefined or failed steps" in {
      // Read the same files the audit hashed, even after an incremental sbt resource copy.
      val features = Path.of(sys.props("lander.features"))
      val kit = Kit.read(features.resolve("tck"))
      val collector = new OutcomeCollector
      val options = new RuntimeOptionsBuilder()
        .addGlue(URI.create("classpath:moonrockz/lander/acceptance/steps"))
        .addFeature(
          io.cucumber.core.feature.FeatureWithLines
            .create(features.toUri, java.util.Collections.emptySet())
        )
        .setFailIfNoTests(true)
        .build()

      // Cucumber discovers Gherkin parsers via ServiceLoader on the Kyo worker thread.
      val thread = Thread.currentThread()
      val previous = thread.getContextClassLoader
      thread.setContextClassLoader(getClass.getClassLoader)
      val exitStatus = try
        val runtime = Runtime
          .builder()
          .withRuntimeOptions(options)
          .withAdditionalPlugins(collector)
          .withClassLoader(() => this.getClass.getClassLoader)
          .build()

        runtime.run()
        runtime.exitStatus()
      finally thread.setContextClassLoader(previous)

      val results = collector.snapshot
      assert(results.nonEmpty, "Cucumber-Scala executed 0 scenarios (zero-scenario guard tripped)")
      val failures = results.filterNot(_.status == Status.PASSED)
      if failures.nonEmpty then
        val details = failures
          .map { f =>
            val errMsg = f.error.map(e => s": ${e.getMessage}").getOrElse("")
            s"- [${f.status}] ${f.tags.filter(_.startsWith("@case.")).mkString} ${f.name}$errMsg"
          }
          .mkString("\n")
        fail(s"Cucumber-Scala scenario failures (${failures.size}/${results.size}):\n$details")
      assert(exitStatus == 0, s"Cucumber exited with status $exitStatus")

      val ciJourneys = List("@j01.live-label", "@j01.retry", "@j01.reuse")
      ciJourneys.foreach { tag =>
        val matches = results.filter(_.tags.contains(tag))
        assert(matches.size == 1, s"Expected one $tag scenario, ran ${matches.size}")
        assert(!matches.head.tags.contains("@tck"))
      }
      assert(results.count(_.tags.exists(ciJourneys.contains)) == ciJourneys.size)

      val mediator =
        results.filterNot(_.tags.contains("@tck")).filter(_.tags.exists(_.startsWith("@j2.")))
      val requirements = mediator.flatMap(_.tags).filter(_.startsWith("@R")).toSet
      assert(
        mediator.size >= 3 && (69 to 75).forall(n => requirements(s"@R$n")),
        s"Missing mediator journey coverage, ran ${mediator.size} scenarios with $requirements"
      )

      val actors = results.filter(_.tags.exists(_.startsWith("@j22.")))
      val actorTags = actors.flatMap(_.tags).toSet
      assert(actors.size >= 3 && (76 to 80).forall(n => actorTags(s"@R$n")))
      assert(List("start", "send", "ask", "stop").forall(step => actorTags(s"@j22.$step")))

      val board = results.filter(_.tags.exists(_.startsWith("@j23.")))
      val boardTags = board.flatMap(_.tags).toSet
      assert(
        board.size >= 3 && List("observe", "schedule", "route", "gather", "stop").forall(step =>
          boardTags(s"@j23.$step")
        )
      )
      assert(List(90, 91, 92, 93, 94, 95, 96, 98, 100, 102, 103).forall(n => boardTags(s"@R$n")))

      val signalr = results.filter(_.tags.exists(_.startsWith("@j31.")))
      val signalrTags = signalr.flatMap(_.tags).toSet
      assert(
        signalr.size >= 4 && (110 to 119).forall(n => signalrTags(s"@R$n")),
        s"Missing signalr J3.1 coverage, ran ${signalr.size} scenarios with $signalrTags"
      )
      assert(
        List("handshake", "frame", "codec", "hub", "stream").forall(step =>
          signalrTags(s"@j31.$step")
        )
      )
      assert(signalr.forall(s => !s.tags.contains("@tck")))

      val limits = results.filter(_.tags.contains("@j1.limit-text"))
      val limitTags = limits.flatMap(_.tags).toSet
      assert(
        limits.size >= 4 && limitTags("@R302") && limitTags("@R303"),
        s"Missing time limit journey coverage, ran ${limits.size} scenarios with $limitTags"
      )

      val network = results.filter(_.tags.exists(_.startsWith("@j32.")))
      val networkTags = network.flatMap(_.tags).toSet
      assert(
        network.size >= 6 && (120 to 144).forall(n => networkTags(s"@R$n")),
        s"Missing signalr J3.2 coverage, ran ${network.size} scenarios with $networkTags"
      )
      assert(
        List("endpoint", "attach", "guard", "connect", "call", "drain").forall(step =>
          networkTags(s"@j32.$step")
        )
      )
      assert(network.forall(s => !s.tags.contains("@tck")))

      val compatibility = results.filter(_.tags.exists(_.startsWith("@j33.")))
      val compatibilityTags = compatibility.flatMap(_.tags).toSet
      assert(
        compatibility.size >= 8 && ((145 to 150) :+ 158).forall(n => compatibilityTags(s"@R$n")),
        s"Missing signalr J3.3 coverage, ran ${compatibility.size} scenarios with $compatibilityTags"
      )
      assert(
        List("scenarios", "task", "peers", "payloads", "pins", "browser", "silent").forall(step =>
          compatibilityTags(s"@j33.$step")
        )
      )
      assert(compatibility.forall(s => !s.tags.contains("@tck")))

      val signalLeg = results.filter(_.tags.contains("@j34.signal"))
      assert(
        signalLeg.size >= 4 && signalLeg.forall(_.tags.contains("@R159")),
        s"Missing signalr J3.4 coverage, ran ${signalLeg.size} scenarios"
      )
      assert(signalLeg.forall(s => !s.tags.contains("@tck")))

      val signalSystems = results.filter(_.tags.contains("@j35.signal"))
      assert(
        signalSystems.size >= 2 && signalSystems.forall(_.tags.contains("@R169")),
        s"Missing signalr J3.5 coverage, ran ${signalSystems.size} scenarios"
      )
      assert(signalSystems.forall(s => !s.tags.contains("@tck")))

      val auth = results.filter(_.tags.exists(_.startsWith("@J4.1.")))
      val authTags = auth.flatMap(_.tags).toSet
      assert(
        auth.size >= 3 && List("verify", "model", "delegate", "decide", "enforce").forall(step =>
          authTags(s"@J4.1.$step")
        ),
        s"Missing J4.1 authorization coverage, ran ${auth.size} scenarios with $authTags"
      )
      assert((130 to 138).forall(n => authTags(s"@R$n")), s"Missing R130-R138 tags in $authTags")

      val openrpc = results.filter(_.tags.exists(_.startsWith("@J4.2.")))
      val openrpcTags = openrpc.flatMap(_.tags).toSet
      assert(
        openrpc.size >= 3 && List("read", "edit", "schema", "validate", "write").forall(step =>
          openrpcTags(s"@J4.2.$step")
        ),
        s"Missing J4.2 OpenRPC coverage, ran ${openrpc.size} scenarios with $openrpcTags"
      )
      assert(
        (160 to 168).forall(n => openrpcTags(s"@R$n")),
        s"Missing R160-R168 tags in $openrpcTags"
      )
      assert(openrpc.forall(s => !s.tags.contains("@tck")))

      val notebooks = results.filter(_.tags.exists(_.startsWith("@J4.3.")))
      val notebookTags = notebooks.flatMap(_.tags).toSet
      assert(
        notebooks.size >= 3 && List("dib", "codec", "trees", "convert", "navigate").forall(step =>
          notebookTags(s"@J4.3.$step")
        ),
        s"Missing J4.3 Notebooks coverage, ran ${notebooks.size} scenarios with $notebookTags"
      )
      assert(
        (170 to 183).forall(n => notebookTags(s"@R$n")),
        s"Missing R170-R183 tags in $notebookTags"
      )
      assert(notebooks.forall(s => !s.tags.contains("@tck")))

      val logEvents = results.filter(_.tags.exists(_.startsWith("@j1.log-")))
      val logTags = logEvents.flatMap(_.tags).toSet
      assert(
        logEvents.size >= 5 && Set("@j1.log-write", "@j1.log-route").subsetOf(logTags) &&
          List(307, 311, 313, 318, 323, 324).forall(n => logTags(s"@R$n")),
        s"Missing log event journey coverage, ran ${logEvents.size} scenarios with $logTags"
      )

      val logSettings = results.filter(_.tags.exists(_.startsWith("@j1.settings-")))
      val settingsTags = logSettings.flatMap(_.tags).toSet
      assert(
        logSettings.size >= 7 && Set("@j1.settings-bind", "@j1.settings-blame").subsetOf(
          settingsTags
        ) && List(327, 328, 329, 330, 332).forall(n => settingsTags(s"@R$n")),
        s"Missing logging settings journey coverage, ran ${logSettings.size} scenarios with $settingsTags"
      )
      assert(logSettings.forall(_.tags.contains("@logging-configuration")))

      val named = results.filter(_.tags.exists(_.startsWith("@j1.named-")))
      val namedTags = named.flatMap(_.tags).toSet
      assert(
        named.size >= 6 && Set("@j1.named-read", "@j1.named-history", "@j1.named-roll").subsetOf(
          namedTags
        ) && List(333, 334, 335, 336, 337).forall(n => namedTags(s"@R$n")),
        s"Missing named properties journey coverage, ran ${named.size} scenarios with $namedTags"
      )
      assert(named.forall(_.tags.contains("@object-json-properties")))

      val rolling = results.filter(_.tags.exists(_.startsWith("@j1.roll-")))
      val rollingTags = rolling.flatMap(_.tags).toSet
      assert(
        rolling.size >= 6 && Set("@j1.roll-name", "@j1.roll-plan", "@j1.roll-retain").subsetOf(
          rollingTags
        ) && List(338, 339, 340, 341).forall(n => rollingTags(s"@R$n")),
        s"Missing rolling plan journey coverage, ran ${rolling.size} scenarios with $rollingTags"
      )
      assert(rolling.forall(_.tags.contains("@logging-sinks")))

      val writer = results.filter(_.tags.exists(_.startsWith("@j1.file-")))
      val writerTags = writer.flatMap(_.tags).toSet
      assert(
        writer.size >= 6 &&
          Set("@j1.file-own", "@j1.file-roll", "@j1.file-retain", "@j1.file-fail").subsetOf(
            writerTags
          ) && (344 to 348).forall(n => writerTags(s"@R$n")),
        s"Missing file writer journey coverage, ran ${writer.size} scenarios with $writerTags"
      )
      assert(writer.forall(_.tags.contains("@logging-sinks")))

      val receives = results.filter(_.tags.exists(_.startsWith("@j212.")))
      val receiveTags = receives.flatMap(_.tags).toSet
      assert(receives.size >= 4 && (581 to 589).forall(n => receiveTags(s"@R$n")))
      assert(
        List("compose", "select", "replay", "time", "join", "end", "loop").forall(step =>
          receiveTags(s"@j212.$step")
        )
      )

      val directories = results.filter(_.tags.exists(_.startsWith("@j213.")))
      val directoryTags = directories.flatMap(_.tags).toSet
      assert(directories.size >= 3 && (590 to 602).forall(n => directoryTags(s"@R$n")))
      assert(
        List("name", "reserve", "discover", "compose", "conflict", "replace", "lifetime").forall(
          step => directoryTags(s"@j213.$step")
        )
      )

      val servicesTopics = results.filter(_.tags.exists(_.startsWith("@j214.")))
      val servicesTopicsTags = servicesTopics.flatMap(_.tags).toSet
      assert(servicesTopics.size >= 5 && (603 to 612).forall(n => servicesTopicsTags(s"@R$n")))
      assert(
        List("respond", "service", "destination", "topic", "ownership", "cleanup", "parity").forall(
          step => servicesTopicsTags(s"@j214.$step")
        )
      )

      val scheduling = results.filter(_.tags.exists(_.startsWith("@j211.")))
      val schedulingTags = scheduling.flatMap(_.tags).toSet
      assert(scheduling.size >= 2 && (573 to 579).forall(n => schedulingTags(s"@R$n")))
      assert(List("clock", "send", "plan", "keys").forall(step => schedulingTags(s"@j211.$step")))

      val required = kit.required
      val portable = results.filter(_.tags.contains("@tck"))
      val observations = portable.map { result =>
        val ids = result.tags.filter(_.startsWith("@case."))
        assert(ids.size == 1, s"Expected one case ID for ${result.name}, got $ids")
        Observation(ids.head, result.name, result.status.name().toLowerCase(java.util.Locale.ROOT))
      }.toList
      val executed = observations.map(_.id).sorted
      assert(required.nonEmpty && required.distinct == required)
      assert(executed == required.sorted, s"Expected $required, executed $executed")
      assert(Kit.read(features.resolve("tck")) == kit, "Kit changed during acceptance")
      sys.env.get("LANDER_TCK_OUTPUT").foreach { output =>
        val _ = Files.writeString(Path.of(output), Json.encode(Execution(kit.sha256, observations)))
      }
    }
  }
end CucumberAcceptanceTest
