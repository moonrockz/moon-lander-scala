import sbtcrossproject.CrossPlugin.autoImport.{CrossType, crossProject}
import scala.concurrent.duration.*

ThisBuild / organization := "io.github.moonrockz"
ThisBuild / organizationName := "Moonrockz"
ThisBuild / organizationHomepage := Some(uri("https://github.com/moonrockz"))
ThisBuild / scalaVersion := "3.9.0"
ThisBuild / versionScheme := Some("early-semver")
ThisBuild / licenses := Seq(License.Apache2)
ThisBuild / homepage := Some(uri("https://github.com/moonrockz/moon-lander-scala"))
ThisBuild / description :=
  "Application framework for Scala 3 and Kyo, ported from moonrockz/moon-lander."
ThisBuild / scmInfo := Some(
  ScmInfo(
    uri("https://github.com/moonrockz/moon-lander-scala"),
    "scm:git:https://github.com/moonrockz/moon-lander-scala.git",
    Some("scm:git:ssh://git@github.com/moonrockz/moon-lander-scala.git")
  )
)
ThisBuild / developers := List(
  Developer(
    id = "DamianReeves",
    name = "Damian Reeves",
    email = "957246+DamianReeves@users.noreply.github.com",
    url = uri("https://github.com/DamianReeves")
  )
)
ThisBuild / publishMavenStyle := true
ThisBuild / Test / publishArtifact := false
ThisBuild / pomIncludeRepository := { _ => false }
ThisBuild / publishTo := {
  if isSnapshot.value then Some(Resolver.sonatypeCentralSnapshots)
  else localStaging.value
}
Global / sonaUploadRequestTimeout := 15.minutes
Global / excludeLintKeys += sonaUploadRequestTimeout
Global / pgpPassphrase := None
Global / useGpgPinentry := false

val kyoVersion = "1.0.0-RC7"
val cucumberScalaVersion = "9.3.0"

// Kyo 1.0.0-RC7 publishes kyo-kernel_3 (JVM) with JMH at compile scope. Exclude it from both
// classpaths and published POMs so consumers never inherit JMH transitively.
lazy val jmhExclusion = ExclusionRule(organization = "org.openjdk.jmh")

def kyo(name: String): ModuleID = ("io.getkyo" %% name % kyoVersion).excludeAll(jmhExclusion)

ThisBuild / excludeDependencies += jmhExclusion

lazy val checkKyoDependencies =
  taskKey[Unit]("Fail when a Kyo dependency does not exclude JMH (use kyo(...) in build.sbt)")

lazy val kyoDependencyCheckSettings = Seq(
  checkKyoDependencies := {
    val missing = libraryDependencies.value.filter { dependency =>
      dependency.organization == "io.getkyo" &&
      !dependency.exclusions.exists(_.organization == "org.openjdk.jmh")
    }
    if missing.nonEmpty then
      sys.error(
        s"Add each Kyo dependency with kyo(...), so the POM excludes JMH: ${missing.mkString(", ")}"
      )
  }
)

lazy val commonScalacOptions = Seq(
  "-deprecation",
  "-feature",
  "-unchecked",
  "-Wunused:all",
  "-Wvalue-discard",
  // Kyo 1.0.0-RC7 inline expansions emit an internal `@nowarn` that Scala 3.9.0 flags as unused.
  // Remove when a Kyo release stops emitting unused `@nowarn` annotations under Scala 3.9.
  "-Wconf:msg=@nowarn annotation does not suppress any warnings:s",
  "-Werror"
)

lazy val kyoTestJvmSettings = Seq(
  libraryDependencies ++= Seq(
    kyo("kyo-test-runner") % Test,
    kyo("kyo-test-prop") % Test
  ),
  Test / testFrameworks += new TestFramework("kyo.test.runner.SbtFramework")
)

lazy val kyoTestJsSettings = Seq(
  libraryDependencies ++= Seq(
    kyo("kyo-test-runner") % Test,
    kyo("kyo-test-prop") % Test
  ),
  Test / testFrameworks += new TestFramework("kyo.test.runner.JsFramework"),
  Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule).withBatchMode(true))
)

lazy val kyoTestNativeSettings = Seq(
  libraryDependencies ++= Seq(
    kyo("kyo-test-runner") % Test,
    kyo("kyo-test-prop") % Test
  ),
  Test / testFrameworks += new TestFramework("kyo.test.runner.NativeFramework")
)

lazy val fetchDependencies =
  taskKey[Unit]("Download dependencies and build tools of every project for offline CI jobs")

lazy val fetchScalafmt = Def.sequential(
  Def.task(Def.uncached(IO.write(file("target/fetch/Probe.scala"), "object Probe\n"))),
  (Compile / scalafmtOnly).toTask(" target/fetch/Probe.scala")
)

lazy val fetchDependenciesSettings = Seq(
  fetchDependencies := Def.uncached {
    val _ = (
      update.all(ScopeFilter(inAnyProject)).value,
      scalaInstance.all(ScopeFilter(inAnyProject)).value,
      (Global / scalaJSLinkerImpl / fullClasspath).value,
      fetchScalafmt.value
    )
  }
)

lazy val checkTestCounts =
  taskKey[Unit]("Check zero-test enforcement on the configured testFull loggers")

lazy val root = (project in file("."))
  .aggregate(
    core.jvm,
    core.js,
    core.native,
    acceptance
  )
  .settings(
    name := "moon-lander-scala",
    publish / skip := true,
    kyoDependencyCheckSettings,
    fetchDependenciesSettings,
    checkTestCounts := Def.uncached {
      // Use the installed loggers so removing the plugin from a target also fails this check.
      val log = sbt.util.Logger.Null
      val empty = Tests.Output(sbt.protocol.testing.TestResult.Empty, Map.empty, Nil)
      val emptySuite = Tests.Output(
        sbt.protocol.testing.TestResult.Passed,
        Map("EmptySuite" -> SuiteResult.Empty),
        Nil
      )
      val modules = Seq(
        "coreJVM" -> (core.jvm / Test / testFull / testResultLogger).value,
        "coreJS" -> (core.js / Test / testFull / testResultLogger).value,
        "coreNative" -> (core.native / Test / testFull / testResultLogger).value,
        "acceptance" -> (acceptance / Test / testFull / testResultLogger).value
      )
      (Test / testFull / testResultLogger).value.run(log, empty, "testFull")
      modules.foreach { case (id, logger) =>
        logger.run(log, empty, "testFull", Vector("CachedSuite"))
        Seq(empty, emptySuite).foreach { output =>
          try
            logger.run(log, output, "testFull")
            sys.error(s"$id accepted zero tests in ${output.events.size} suites")
          catch
            case e: MessageOnlyException if e.getMessage.contains("zero-test guard tripped") => ()
        }
      }
    }
  )

// Pure shared domain types (AppName, TimeLimit, etc.) cross-compiled across JVM, JS, and Native.
lazy val core = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/core"))
  .settings(
    name := "moon-lander-core",
    scalacOptions ++= commonScalacOptions,
    kyoDependencyCheckSettings,
    libraryDependencies ++= Seq(
      kyo("kyo-data"),
      kyo("kyo-prelude")
    )
  )
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// JVM-only BDD acceptance module: cucumber-scala 9.x targets the JVM runtime and executes
// user-journey Gherkin `.feature` files driven by a kyo-test runner harness.
lazy val acceptance = (project in file("modules/acceptance"))
  .enablePlugins(TestCountPlugin)
  .dependsOn(core.jvm)
  .settings(
    name := "moon-lander-acceptance",
    publish / skip := true,
    scalacOptions ++= commonScalacOptions,
    kyoDependencyCheckSettings,
    kyoTestJvmSettings,
    libraryDependencies ++= Seq(
      kyo("kyo-core") % Test,
      "io.cucumber" %% "cucumber-scala" % cucumberScalaVersion % Test
    )
  )
