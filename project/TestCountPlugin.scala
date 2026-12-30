import sbt.*
import sbt.Keys.*
import sbt.plugins.JvmPlugin
import _root_.sbt.testing.{Event, Status, TestSelector, NestedTestSelector}

/** Require test results in projects that opt in, even when discovery finds no suites, and name each
  * test that failed.
  */
object TestCountPlugin extends AutoPlugin:
  override def requires: Plugins = JvmPlugin
  override def trigger: PluginTrigger = noTrigger

  /** Logs the name of each failed test as sbt gets its event. The output of a Scala Native test
    * program is not in the log, and the summary of kyo-test covers one of several programs, so
    * without this a failed run can name no test.
    */
  private def failureNames(projId: String, log: Logger): TestReportListener =
    new TestReportListener:
      private def name(event: Event): String = event.selector match
        case test: TestSelector => test.testName
        case test: NestedTestSelector => s"${test.suiteId} > ${test.testName}"
        case other => other.toString

      override def startGroup(name: String): Unit = ()
      override def testEvent(event: TestEvent): Unit =
        event.detail
          .filter(one => one.status == Status.Failure || one.status == Status.Error)
          .foreach(one =>
            log.error(s"[failed-test] $projId: ${one.fullyQualifiedName}: ${name(one)}")
          )
      override def endGroup(name: String, t: Throwable): Unit =
        log.error(s"[failed-test] $projId: $name: $t")
      override def endGroup(name: String, result: TestResult): Unit = ()
    end new
  end failureNames

  private def wrapResultLogger(projId: String, underlying: TestResultLogger): TestResultLogger =
    new TestResultLogger:
      override def run(log: Logger, results: Tests.Output, taskName: String): Unit =
        run(log, results, taskName, Vector.empty)

      override def run(
          log: Logger,
          results: Tests.Output,
          taskName: String,
          cached: Vector[String]
      ): Unit =
        val suites = results.events.size
        val passed = results.events.values.map(_.passedCount).sum
        val failed = results.events.values.map(r => r.failureCount + r.errorCount).sum
        val skipped = results.events.values
          .map(r => r.skippedCount + r.ignoredCount + r.canceledCount + r.pendingCount)
          .sum
        val total = passed + failed + skipped
        if suites > 0 || total > 0 then
          log.info(
            s"[test-counts] $projId: $suites suite(s), $total test(s) ($passed passed, $failed failed, $skipped skipped)"
          )
        underlying.run(log, results, taskName, cached)
        if total == 0 && cached.isEmpty then
          throw new MessageOnlyException(
            s"[test-counts] $projId reported 0 test leaves across $suites suite(s) (zero-test guard tripped)"
          )
      end run

  override def projectSettings: Seq[Setting[?]] = Seq(
    Test / testListeners += failureNames(thisProject.value.id, streams.value.log),
    Test / testResultLogger := wrapResultLogger(
      thisProject.value.id,
      (Test / testResultLogger).value
    ),
    Test / testFull / testResultLogger := wrapResultLogger(
      thisProject.value.id,
      (Test / testFull / testResultLogger).value
    )
  )
end TestCountPlugin
