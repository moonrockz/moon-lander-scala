package moonrockz.lander.acceptance

import io.cucumber.core.options.RuntimeOptionsBuilder
import io.cucumber.core.runtime.Runtime
import io.cucumber.plugin.ConcurrentEventListener
import io.cucumber.plugin.event.{EventPublisher, Status, TestCaseFinished}
import java.net.URI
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
      val collector = new OutcomeCollector
      val options = new RuntimeOptionsBuilder()
        .addGlue(URI.create("classpath:moonrockz/lander/acceptance/steps"))
        .addFeature(
          io.cucumber.core.feature.FeatureWithLines.parse("classpath:features")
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
            s"- [${f.status}] ${f.name}$errMsg"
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

      val required = scala.util.Using.resource(
        scala.io.Source.fromResource("features/tck/required.txt", getClass.getClassLoader)
      )(_.getLines().toVector)
      val portable = results.filter(_.tags.contains("@tck"))
      val executed = portable.map { result =>
        val ids = result.tags.filter(_.startsWith("@case."))
        assert(ids.size == 1, s"Expected one case ID for ${result.name}, got $ids")
        ids.head
      }
      assert(required.nonEmpty && required.distinct == required)
      assert(executed.sorted == required.sorted, s"Expected $required, executed $executed")
    }
  }
end CucumberAcceptanceTest
