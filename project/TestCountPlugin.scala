import sbt.*
import sbt.Keys.*
import sbt.plugins.JvmPlugin

/** Emits exact per-project test leaf counts from sbt's merged `Tests.Output` and enforces the
  * repository's non-zero test execution guard when executed suites run zero leaves.
  */
object TestCountPlugin extends AutoPlugin:
  override def requires: Plugins = JvmPlugin
  override def trigger: PluginTrigger = allRequirements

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
        if suites > 0 && total == 0 && cached.isEmpty then
          throw new MessageOnlyException(
            s"[test-counts] $projId ran $suites suite(s) but 0 test leaves (zero-test guard tripped)"
          )
      end run

  override def projectSettings: Seq[Setting[?]] = Seq(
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
