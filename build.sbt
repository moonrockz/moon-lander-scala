import sbtcrossproject.CrossPlugin.autoImport.{CrossType, crossProject, crossProjectPlatform}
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
// Cap simultaneous in-process Scala 3 compilers so `sbt "Test/compile"` stays bounded on
// many-core workstations across 75+ JVM/JS/Native projects without exhausting the sbt heap.
Global / concurrentRestrictions += Tags.limit(Tags.Compile, 4)

val kyoVersion = "1.0.0-RC7"
val eventingVersion = "0.7.0"
val cucumberScalaVersion = "9.3.0"

// Kyo 1.0.0-RC7 publishes kyo-kernel_3 (JVM) with JMH at compile scope and kyo-*_sjs1_3 (JS)
// with full CLDR currency locales (~10.8 MB) and full TZDB (~606 KB) at compile scope.
// Exclude them from classpaths and published POMs; downstream Scala.js apps that need full
// locales or non-UTC timezones can opt in explicitly.
lazy val jmhExclusion = ExclusionRule(organization = "org.openjdk.jmh")
lazy val jsLocalesDbExclusion =
  ExclusionRule(organization = "io.github.cquiroz", name = "locales-full-currencies-db_sjs1_3")
lazy val jsTzdbExclusion =
  ExclusionRule(organization = "io.github.cquiroz", name = "scala-java-time-tzdb_sjs1_3")
lazy val jsKyoExclusions = Seq(jsLocalesDbExclusion, jsTzdbExclusion)

def kyo(name: String): ModuleID = ("io.getkyo" %% name % kyoVersion).excludeAll(jmhExclusion)

ThisBuild / excludeDependencies += jmhExclusion

lazy val checkKyoDependencies =
  taskKey[Unit](
    "Fail when a Kyo dependency does not carry required POM exclusions (JMH on all targets, CLDR/TZDB on JS)"
  )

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

// eventing-scala 0.7.0 brings Kyo through its own POM. Exclude the databases on that
// dependency edge too, so downstream JS consumers inherit the same lightweight defaults.
def bringsKyoToJs(dependency: ModuleID): Boolean =
  dependency.organization == "io.getkyo" ||
    (dependency.organization == "io.github.moonrockz" && dependency.name.startsWith("eventing-"))

lazy val kyoJsDependencyCheckSettings = Seq(
  checkKyoDependencies := {
    val missingJmh = libraryDependencies.value.filter { dependency =>
      dependency.organization == "io.getkyo" &&
      !dependency.exclusions.exists(_.organization == "org.openjdk.jmh")
    }
    if missingJmh.nonEmpty then
      sys.error(
        s"Add each Kyo dependency with kyo(...), so the POM excludes JMH: ${missingJmh.mkString(", ")}"
      )
    val missingJsDb = libraryDependencies.value.filter { dependency =>
      bringsKyoToJs(dependency) &&
      !jsKyoExclusions.forall(req =>
        dependency.exclusions.exists(ex =>
          ex.organization == req.organization && ex.name == req.name
        )
      )
    }
    if missingJsDb.nonEmpty then
      sys.error(
        s"Scala.js Kyo dependencies must exclude locales-full-currencies-db and scala-java-time-tzdb: ${missingJsDb.mkString(", ")}"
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
  libraryDependencies ~= (_.map { dependency =>
    if bringsKyoToJs(dependency) then dependency.excludeAll(jsKyoExclusions*)
    else dependency
  }),
  excludeDependencies ++= jsKyoExclusions,
  Test / testFrameworks += new TestFramework("kyo.test.runner.JsFramework"),
  Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule).withBatchMode(true))
) ++ kyoJsDependencyCheckSettings

ThisBuild / nativeConfig := Def.uncached {
  val config = (Global / nativeConfig).value
  if scala.util.Properties.isWin then
    WindowsNative.configure(config, (ThisBuild / baseDirectory).value)
  else config
}

// Sources of a module that its JVM and its Scala Native project share, in `.jvm-native`.
def jvmNativeSources(module: String) = Seq(Compile -> "main", Test -> "test").map {
  (configuration, kind) =>
    configuration / unmanagedSourceDirectories +=
      (LocalRootProject / baseDirectory).value / "modules" / module / s".jvm-native/src/$kind/scala"
}

// For a Scala Native project whose programs link `kyo-net`.
lazy val openSslSettings = Seq(nativeConfig := Def.uncached(OpenSsl.configure(nativeConfig.value)))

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

lazy val apiDestination = file("website/target/reference/api")

// Scaladoc 3.9.0 cancels same-origin clicks and calls $.get without shipping jQuery.
// Keep the browser's default action and stop the enclosing sidebar row from clicking
// the link a second time. Only edit the staged copy, never the documentation JARs.
def stageReference(source: File, destination: File): Unit =
  IO.copyDirectory(source, destination)
  val script = destination / "scripts" / "ux.js"
  val ux = IO.read(script)
  if ux.contains("$.get(href,") then
    val fileCheck = """if (window.location.protocol.startsWith("file"))"""
    val fallback = """if (typeof window.$?.get !== "function") return e.stopPropagation();"""
    require(
      ux.contains(fileCheck),
      "Review the Scaladoc navigation fallback for this Scala version"
    )
    IO.write(script, ux.replace(fileCheck, fallback + "\n      " + fileCheck))

// A cold build can exhaust the heap compiling the same large TCK for all platforms at once.
// Keep parallelism within each platform. Standalone projects have no crossProjectPlatform.
def stageApi(platform: Option[sbtcrossproject.Platform]) =
  val published = Def.taskDyn {
    val staged = !(publish / skip).value && !(apiDocs / skip).?.value.getOrElse(false)
    if !staged || crossProjectPlatform.?.value != platform then
      Def.task(Option.empty[(String, File)])
    else Def.task(Option(thisProject.value.id -> (Compile / doc).value))
  }
  Def.task {
    Def.uncached {
      val docs = published.all(ScopeFilter(inAnyProject)).value.flatten
      docs.foreach { case (id, source) => stageReference(source, apiDestination / id) }
    }
  }

lazy val apiDocs =
  taskKey[Unit]("Stage searchable Scaladoc for each published target on the website")

lazy val root = (project in file("."))
  .aggregate(
    tui.jvm,
    tui.js,
    tui.native,
    tuiTerminal,
    tuiTreesitter,
    tuiDemo,
    core.jvm,
    core.js,
    core.native,
    testkit.jvm,
    testkit.js,
    testkit.native,
    config.jvm,
    config.js,
    config.native,
    hosting.jvm,
    hosting.js,
    hosting.native,
    configTck.jvm,
    configTck.js,
    configTck.native,
    diagnostics.jvm,
    diagnostics.js,
    diagnostics.native,
    logging.jvm,
    logging.js,
    logging.native,
    loggingSinks.jvm,
    loggingSinks.js,
    loggingSinks.native,
    loggingConfig.jvm,
    loggingConfig.js,
    loggingConfig.native,
    loggingTck.jvm,
    loggingTck.js,
    loggingTck.native,
    hostingTck.jvm,
    hostingTck.js,
    hostingTck.native,
    hostingLogging.jvm,
    hostingLogging.js,
    hostingLogging.native,
    mediator.jvm,
    mediator.js,
    mediator.native,
    mediatorTck.jvm,
    mediatorTck.js,
    mediatorTck.native,
    actors.jvm,
    actors.js,
    actors.native,
    actorsTck.jvm,
    actorsTck.js,
    actorsTck.native,
    eventing.jvm,
    eventing.js,
    eventing.native,
    eventingMediator.jvm,
    eventingMediator.js,
    eventingMediator.native,
    eventingActors.jvm,
    eventingActors.js,
    eventingActors.native,
    eventingTck.jvm,
    eventingTck.js,
    eventingTck.native,
    signalr.jvm,
    signalr.js,
    signalr.native,
    signalrTestkit.jvm,
    signalrTestkit.js,
    signalrTestkit.native,
    hubs.jvm,
    hubs.js,
    hubs.native,
    signalrServer.jvm,
    signalrServer.js,
    signalrServer.native,
    signalrClient.jvm,
    signalrClient.js,
    signalrClient.native,
    signalrNet.native,
    signalrClientNet.native,
    signalrServerNet.native,
    signalrTck.jvm,
    signalrTck.js,
    signalrTck.native,
    signalrCompat.jvm,
    signalrCompat.js,
    signalrCompat.native,
    auth.jvm,
    auth.js,
    auth.native,
    authTck.jvm,
    authTck.js,
    authTck.native,
    openrpc.jvm,
    openrpc.js,
    openrpc.native,
    openrpcTck.jvm,
    openrpcTck.js,
    openrpcTck.native,
    notebooks.jvm,
    notebooks.js,
    notebooks.native,
    notebooksTck.jvm,
    notebooksTck.js,
    notebooksTck.native,
    logPrograms.jvm,
    logPrograms.js,
    logPrograms.native,
    nodeLogPrograms,
    nativeLogPrograms,
    browser,
    browserExample,
    lander,
    acceptance
  )
  .settings(
    name := "moon-lander-scala",
    apiDocs := Def
      .sequential(
        Def.task(Def.uncached(IO.delete(apiDestination))),
        stageApi(Some(JVMPlatform)),
        stageApi(Some(JSPlatform)),
        stageApi(Some(NativePlatform)),
        stageApi(None)
      )
      .value,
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
        "tuiJVM" -> (tui.jvm / Test / testFull / testResultLogger).value,
        "tuiJS" -> (tui.js / Test / testFull / testResultLogger).value,
        "tuiNative" -> (tui.native / Test / testFull / testResultLogger).value,
        "tuiTerminal" -> (tuiTerminal / Test / testFull / testResultLogger).value,
        "tuiTreesitter" -> (tuiTreesitter / Test / testFull / testResultLogger).value,
        "coreJVM" -> (core.jvm / Test / testFull / testResultLogger).value,
        "coreJS" -> (core.js / Test / testFull / testResultLogger).value,
        "coreNative" -> (core.native / Test / testFull / testResultLogger).value,
        "testkitJVM" -> (testkit.jvm / Test / testFull / testResultLogger).value,
        "testkitJS" -> (testkit.js / Test / testFull / testResultLogger).value,
        "testkitNative" -> (testkit.native / Test / testFull / testResultLogger).value,
        "configJVM" -> (config.jvm / Test / testFull / testResultLogger).value,
        "configJS" -> (config.js / Test / testFull / testResultLogger).value,
        "configNative" -> (config.native / Test / testFull / testResultLogger).value,
        "hostingJVM" -> (hosting.jvm / Test / testFull / testResultLogger).value,
        "hostingJS" -> (hosting.js / Test / testFull / testResultLogger).value,
        "hostingNative" -> (hosting.native / Test / testFull / testResultLogger).value,
        "configTckJVM" -> (configTck.jvm / Test / testFull / testResultLogger).value,
        "configTckJS" -> (configTck.js / Test / testFull / testResultLogger).value,
        "configTckNative" -> (configTck.native / Test / testFull / testResultLogger).value,
        "diagnosticsJVM" -> (diagnostics.jvm / Test / testFull / testResultLogger).value,
        "diagnosticsJS" -> (diagnostics.js / Test / testFull / testResultLogger).value,
        "diagnosticsNative" -> (diagnostics.native / Test / testFull / testResultLogger).value,
        "loggingJVM" -> (logging.jvm / Test / testFull / testResultLogger).value,
        "loggingJS" -> (logging.js / Test / testFull / testResultLogger).value,
        "loggingNative" -> (logging.native / Test / testFull / testResultLogger).value,
        "loggingSinksJVM" -> (loggingSinks.jvm / Test / testFull / testResultLogger).value,
        "loggingSinksJS" -> (loggingSinks.js / Test / testFull / testResultLogger).value,
        "loggingSinksNative" -> (loggingSinks.native / Test / testFull / testResultLogger).value,
        "loggingConfigJVM" -> (loggingConfig.jvm / Test / testFull / testResultLogger).value,
        "loggingConfigJS" -> (loggingConfig.js / Test / testFull / testResultLogger).value,
        "loggingConfigNative" -> (loggingConfig.native / Test / testFull / testResultLogger).value,
        "loggingTckJVM" -> (loggingTck.jvm / Test / testFull / testResultLogger).value,
        "loggingTckJS" -> (loggingTck.js / Test / testFull / testResultLogger).value,
        "loggingTckNative" -> (loggingTck.native / Test / testFull / testResultLogger).value,
        "hostingTckJVM" -> (hostingTck.jvm / Test / testFull / testResultLogger).value,
        "hostingTckJS" -> (hostingTck.js / Test / testFull / testResultLogger).value,
        "hostingTckNative" -> (hostingTck.native / Test / testFull / testResultLogger).value,
        "hostingLoggingJVM" -> (hostingLogging.jvm / Test / testFull / testResultLogger).value,
        "hostingLoggingJS" -> (hostingLogging.js / Test / testFull / testResultLogger).value,
        "hostingLoggingNative" -> (hostingLogging.native / Test / testFull / testResultLogger).value,
        "mediatorJVM" -> (mediator.jvm / Test / testFull / testResultLogger).value,
        "mediatorJS" -> (mediator.js / Test / testFull / testResultLogger).value,
        "mediatorNative" -> (mediator.native / Test / testFull / testResultLogger).value,
        "mediatorTckJVM" -> (mediatorTck.jvm / Test / testFull / testResultLogger).value,
        "mediatorTckJS" -> (mediatorTck.js / Test / testFull / testResultLogger).value,
        "mediatorTckNative" -> (mediatorTck.native / Test / testFull / testResultLogger).value,
        "actorsJVM" -> (actors.jvm / Test / testFull / testResultLogger).value,
        "actorsJS" -> (actors.js / Test / testFull / testResultLogger).value,
        "actorsNative" -> (actors.native / Test / testFull / testResultLogger).value,
        "actorsTckJVM" -> (actorsTck.jvm / Test / testFull / testResultLogger).value,
        "actorsTckJS" -> (actorsTck.js / Test / testFull / testResultLogger).value,
        "actorsTckNative" -> (actorsTck.native / Test / testFull / testResultLogger).value,
        "eventingJVM" -> (eventing.jvm / Test / testFull / testResultLogger).value,
        "eventingJS" -> (eventing.js / Test / testFull / testResultLogger).value,
        "eventingNative" -> (eventing.native / Test / testFull / testResultLogger).value,
        "eventingMediatorJVM" -> (eventingMediator.jvm / Test / testFull / testResultLogger).value,
        "eventingMediatorJS" -> (eventingMediator.js / Test / testFull / testResultLogger).value,
        "eventingMediatorNative" -> (eventingMediator.native / Test / testFull / testResultLogger).value,
        "eventingActorsJVM" -> (eventingActors.jvm / Test / testFull / testResultLogger).value,
        "eventingActorsJS" -> (eventingActors.js / Test / testFull / testResultLogger).value,
        "eventingActorsNative" -> (eventingActors.native / Test / testFull / testResultLogger).value,
        "eventingTckJVM" -> (eventingTck.jvm / Test / testFull / testResultLogger).value,
        "eventingTckJS" -> (eventingTck.js / Test / testFull / testResultLogger).value,
        "eventingTckNative" -> (eventingTck.native / Test / testFull / testResultLogger).value,
        "signalrJVM" -> (signalr.jvm / Test / testFull / testResultLogger).value,
        "signalrJS" -> (signalr.js / Test / testFull / testResultLogger).value,
        "signalrNative" -> (signalr.native / Test / testFull / testResultLogger).value,
        "signalrTestkitJVM" -> (signalrTestkit.jvm / Test / testFull / testResultLogger).value,
        "signalrTestkitJS" -> (signalrTestkit.js / Test / testFull / testResultLogger).value,
        "signalrTestkitNative" -> (signalrTestkit.native / Test / testFull / testResultLogger).value,
        "hubsJVM" -> (hubs.jvm / Test / testFull / testResultLogger).value,
        "hubsJS" -> (hubs.js / Test / testFull / testResultLogger).value,
        "hubsNative" -> (hubs.native / Test / testFull / testResultLogger).value,
        "signalrServerJVM" -> (signalrServer.jvm / Test / testFull / testResultLogger).value,
        "signalrServerJS" -> (signalrServer.js / Test / testFull / testResultLogger).value,
        "signalrServerNative" -> (signalrServer.native / Test / testFull / testResultLogger).value,
        "signalrClientJVM" -> (signalrClient.jvm / Test / testFull / testResultLogger).value,
        "signalrClientJS" -> (signalrClient.js / Test / testFull / testResultLogger).value,
        "signalrClientNative" -> (signalrClient.native / Test / testFull / testResultLogger).value,
        "signalrNetNative" -> (signalrNet.native / Test / testFull / testResultLogger).value,
        "signalrServerNetNative" -> (signalrServerNet.native / Test / testFull / testResultLogger).value,
        "signalrClientNetNative" -> (signalrClientNet.native / Test / testFull / testResultLogger).value,
        "signalrTckJVM" -> (signalrTck.jvm / Test / testFull / testResultLogger).value,
        "signalrTckJS" -> (signalrTck.js / Test / testFull / testResultLogger).value,
        "signalrTckNative" -> (signalrTck.native / Test / testFull / testResultLogger).value,
        "signalrCompatJVM" -> (signalrCompat.jvm / Test / testFull / testResultLogger).value,
        "signalrCompatJS" -> (signalrCompat.js / Test / testFull / testResultLogger).value,
        "signalrCompatNative" -> (signalrCompat.native / Test / testFull / testResultLogger).value,
        "authJVM" -> (auth.jvm / Test / testFull / testResultLogger).value,
        "authJS" -> (auth.js / Test / testFull / testResultLogger).value,
        "authNative" -> (auth.native / Test / testFull / testResultLogger).value,
        "authTckJVM" -> (authTck.jvm / Test / testFull / testResultLogger).value,
        "authTckJS" -> (authTck.js / Test / testFull / testResultLogger).value,
        "authTckNative" -> (authTck.native / Test / testFull / testResultLogger).value,
        "openrpcJVM" -> (openrpc.jvm / Test / testFull / testResultLogger).value,
        "openrpcJS" -> (openrpc.js / Test / testFull / testResultLogger).value,
        "openrpcNative" -> (openrpc.native / Test / testFull / testResultLogger).value,
        "openrpcTckJVM" -> (openrpcTck.jvm / Test / testFull / testResultLogger).value,
        "openrpcTckJS" -> (openrpcTck.js / Test / testFull / testResultLogger).value,
        "openrpcTckNative" -> (openrpcTck.native / Test / testFull / testResultLogger).value,
        "notebooksJVM" -> (notebooks.jvm / Test / testFull / testResultLogger).value,
        "notebooksJS" -> (notebooks.js / Test / testFull / testResultLogger).value,
        "notebooksNative" -> (notebooks.native / Test / testFull / testResultLogger).value,
        "notebooksTckJVM" -> (notebooksTck.jvm / Test / testFull / testResultLogger).value,
        "notebooksTckJS" -> (notebooksTck.js / Test / testFull / testResultLogger).value,
        "notebooksTckNative" -> (notebooksTck.native / Test / testFull / testResultLogger).value,
        "logProgramsJVM" -> (logPrograms.jvm / Test / testFull / testResultLogger).value,
        "logProgramsJS" -> (logPrograms.js / Test / testFull / testResultLogger).value,
        "logProgramsNative" -> (logPrograms.native / Test / testFull / testResultLogger).value,
        "nodeLogPrograms" -> (nodeLogPrograms / Test / testFull / testResultLogger).value,
        "nativeLogPrograms" -> (nativeLogPrograms / Test / testFull / testResultLogger).value,
        "browser" -> (browser / Test / testFull / testResultLogger).value,
        "lander" -> (lander / Test / testFull / testResultLogger).value,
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

lazy val sharedSettings = Seq(
  scalacOptions ++= commonScalacOptions
) ++ kyoDependencyCheckSettings

lazy val tui = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/tui"))
  .settings(sharedSettings, name := "moon-lander-tui")
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// Only the JVM driver and its standalone demo need JLine's native system terminal.
lazy val tuiTerminal = (project in file("modules/tui-terminal"))
  .enablePlugins(TestCountPlugin)
  .dependsOn(tui.jvm)
  .settings(
    sharedSettings,
    kyoTestJvmSettings,
    name := "moon-lander-tui-terminal",
    libraryDependencies ++= Seq(kyo("kyo-core"), "org.jline" % "jline-terminal-jni" % "3.30.17")
  )

// JVM-only optional Tree-sitter AST highlighter: bundles native Tree-sitter grammars via
// io.github.bonede:tree-sitter (Linux/macOS/Windows JNI). Pure capture mapping and UTF-8 span
// translation stay cross-compiled in moon-lander-tui.
lazy val tuiTreesitter = (project in file("modules/tui-treesitter"))
  .enablePlugins(TestCountPlugin)
  .dependsOn(tui.jvm)
  .settings(
    sharedSettings,
    kyoTestJvmSettings,
    name := "moon-lander-tui-treesitter",
    Test / fork := true,
    Test / javaOptions += "--enable-native-access=ALL-UNNAMED",
    libraryDependencies ++= Seq(
      kyo("kyo-core"),
      "io.github.bonede" % "tree-sitter" % "0.26.6",
      "io.github.bonede" % "tree-sitter-scala" % "0.24.0",
      "io.github.bonede" % "tree-sitter-json" % "0.24.8"
    )
  )

lazy val prepareTui = taskKey[Unit]("Write an argument file to run the terminal demo outside sbt")
lazy val tuiDemo = (project in file("modules/tui-demo"))
  .dependsOn(tuiTerminal, tuiTreesitter, config.jvm)
  .settings(
    sharedSettings,
    publish / skip := true,
    exampleClasspathSettings,
    prepareTui := Def.uncached {
      IO.write(
        file("target/tui.args"),
        s"""$checkRuntimeOption --enable-native-access=ALL-UNNAMED -cp "${exampleClasspath.value}" moonrockz.lander.tui.demo.Toolchain
           |""".stripMargin
      )
    }
  )

lazy val core = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/core"))
  .dependsOn(testkit % Test)
  .settings(sharedSettings, name := "moon-lander-core")
  .settings(libraryDependencies ++= Seq(kyo("kyo-data"), kyo("kyo-prelude")))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// Helpers that the tests of every area share. A TCK is published and uses them in its main sources,
// so this module is published too.
lazy val testkit = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/testkit"))
  .settings(sharedSettings, name := "moon-lander-testkit")
  .settings(libraryDependencies ++= Seq(kyo("kyo-core"), kyo("kyo-test-api")))
  .jvmSettings(kyoTestJvmSettings, jvmNativeSources("testkit"))
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings, jvmNativeSources("testkit"))

lazy val config = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/config"))
  .dependsOn(core, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-config")
  .settings(libraryDependencies ++= Seq(kyo("kyo-schema"), "com.lihaoyi" %% "ujson" % "4.3.2"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val hosting = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/hosting"))
  .dependsOn(config, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-hosting")
  // `ConfigFiles` reads files with the portable file API of `kyo-system`.
  .settings(libraryDependencies ++= Seq(kyo("kyo-core"), kyo("kyo-system")))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

def browserCases = Def.setting {
  (LocalRootProject / baseDirectory).value / "browser-tests" / "cases" / "BrowserCases.scala"
}

lazy val configTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/config-tck"))
  .dependsOn(config, testkit)
  .settings(sharedSettings, name := "moon-lander-config-tck")
  .settings(Test / unmanagedSources += browserCases.value)
  .settings(libraryDependencies += kyo("kyo-test-api"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val diagnostics = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/diagnostics"))
  .dependsOn(core, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-diagnostics")
  .settings(libraryDependencies ++= Seq("com.lihaoyi" %% "ujson" % "4.3.2"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// The log for a library: events, loggers, formats and the plan of a rolling file. No output.
lazy val logging = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/logging"))
  .dependsOn(core, diagnostics, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-logging")
  .settings(libraryDependencies ++= Seq(kyo("kyo-core"), kyo("kyo-schema-json")))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// The outputs of a program: the log session, the console, and the files of each target.
lazy val loggingSinks = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/logging-sinks"))
  .dependsOn(logging % "compile->compile;test->test", testkit % Test)
  .settings(sharedSettings, name := "moon-lander-logging-sinks")
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// The settings of a log session from a configuration.
lazy val loggingConfig = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/logging-config"))
  .dependsOn(loggingSinks % "compile->compile;test->test", config, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-logging-config")
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val loggingTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/logging-tck"))
  .dependsOn(loggingConfig, testkit)
  .settings(sharedSettings, name := "moon-lander-logging-tck")
  // `FileDeliveryContract` decodes each JSON Lines record with ujson, apart from the formatter.
  .settings(
    libraryDependencies ++= Seq(kyo("kyo-test-api"), "com.lihaoyi" %% "ujson" % "4.3.2")
  )
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val hostingTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/hosting-tck"))
  .dependsOn(hosting, testkit, loggingSinks % Test)
  .settings(sharedSettings, name := "moon-lander-hosting-tck")
  .settings(libraryDependencies += kyo("kyo-test-api"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// A host with a log session, on each target. The JVM launcher of `lander` uses it.
lazy val hostingLogging = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/hosting-logging"))
  .dependsOn(hosting, loggingSinks, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-hosting-logging")
  .settings(libraryDependencies += kyo("kyo-core"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val mediator = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/mediator"))
  .dependsOn(logging, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-mediator")
  .settings(libraryDependencies += kyo("kyo-core"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val mediatorTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/mediator-tck"))
  .dependsOn(mediator, testkit)
  .settings(sharedSettings, name := "moon-lander-mediator-tck")
  .settings(libraryDependencies += kyo("kyo-test-api"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val actors = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/actors"))
  .dependsOn(core, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-actors")
  .settings(libraryDependencies ++= Seq(kyo("kyo-core"), kyo("kyo-schema-json")))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val actorsTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/actors-tck"))
  .dependsOn(actors, testkit)
  .settings(sharedSettings, name := "moon-lander-actors-tck")
  .settings(libraryDependencies += kyo("kyo-test-api"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val eventing = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/eventing"))
  .dependsOn(core, logging, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-eventing")
  .settings(
    libraryDependencies ++= Seq(
      kyo("kyo-core"),
      "io.github.moonrockz" %% "eventing-core" % eventingVersion
    )
  )
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val eventingMediator = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/eventing-mediator"))
  .dependsOn(eventing, mediator, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-eventing-mediator")
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val eventingActors = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/eventing-actors"))
  .dependsOn(eventing, actors, hosting, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-eventing-actors")
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val eventingTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/eventing-tck"))
  .dependsOn(eventingMediator, eventingActors, testkit)
  .settings(sharedSettings, name := "moon-lander-eventing-tck")
  .settings(
    libraryDependencies ++= Seq(
      kyo("kyo-test-api"),
      "io.github.moonrockz" %% "eventing-memory" % eventingVersion % Test
    )
  )
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val signalr = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/signalr"))
  .dependsOn(core, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-signalr")
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// The Object Mothers of SignalR values. It is a module of its own, because the hub, server, and
// client tests need it and `signalrTck` depends on those three.
lazy val signalrTestkit = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/signalr-testkit"))
  .dependsOn(signalr, testkit)
  .settings(sharedSettings, name := "moon-lander-signalr-testkit")
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val hubs = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/hubs"))
  .dependsOn(signalr, signalrTestkit % Test)
  .settings(sharedSettings, name := "moon-lander-hubs")
  .settings(libraryDependencies += kyo("kyo-core"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// The hub endpoint core and the HTTP/1.1 and WebSocket codecs are shared sources. The listener
// needs `kyo-net` and `hosting`, so the JVM has it here and Scala Native in `signalrServerNet`. The
// directory `.jvm-native` holds its sources for both.
lazy val hubServerSources = jvmNativeSources("signalr-server")

lazy val signalrServer = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/signalr-server"))
  .dependsOn(hubs, signalrTestkit % Test)
  .settings(sharedSettings, name := "moon-lander-signalr-server")
  .settings(libraryDependencies += kyo("kyo-core"))
  .jvmConfigure(_.dependsOn(hosting.jvm))
  .jvmSettings(libraryDependencies += kyo("kyo-net"), hubServerSources)
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// The connection core and the WebSocket of the client are shared sources over a transport port.
// On the JVM `kyo-http` sends the negotiate request and `kyo-net` carries the WebSocket. The
// directory `.jvm-native` holds that transport for this project and for `signalrClientNet`.
lazy val kyoNetTransportSources = jvmNativeSources("signalr-client")

lazy val signalrClient = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/signalr-client"))
  .dependsOn(hubs, signalrTestkit % Test)
  .settings(sharedSettings, name := "moon-lander-signalr-client")
  .settings(libraryDependencies += kyo("kyo-core"))
  .jvmSettings(libraryDependencies ++= Seq(kyo("kyo-http"), kyo("kyo-net")), kyoNetTransportSources)
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// The backend of `kyo-net` and the random source that the client and the server take on Scala
// Native. `kyo-net` has one transport for a process, so there is one place for the rule.
lazy val signalrNet = crossProject(NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/signalr-net"))
  .settings(sharedSettings, name := "moon-lander-signalr-net")
  // It has no public type, so it has no page of the website.
  .settings(apiDocs / skip := true)
  .settings(libraryDependencies += kyo("kyo-net"))
  .settings(openSslSettings)
  .nativeSettings(kyoTestNativeSettings)

// The transport of the client for Scala Native on Linux. `kyo-http` and `kyo-net` bring C
// sources that need OpenSSL and do not compile on Windows, so a program with the connection core
// only does not get them.
lazy val signalrClientNet = crossProject(NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/signalr-client-net"))
  .dependsOn(signalrClient, signalrNet, signalrTestkit % Test)
  .settings(sharedSettings, name := "moon-lander-signalr-client-net")
  .settings(libraryDependencies ++= Seq(kyo("kyo-http"), kyo("kyo-net")), kyoNetTransportSources)
  .settings(openSslSettings)
  .nativeSettings(kyoTestNativeSettings)

// The network contract over a loopback socket, for the JVM and for `signalrServerNet`.
lazy val liveNetworkSources = jvmNativeSources("signalr-tck")

lazy val signalrTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/signalr-tck"))
  .dependsOn(signalr, hubs, signalrServer, signalrClient, signalrTestkit)
  .settings(sharedSettings, name := "moon-lander-signalr-tck")
  .settings(libraryDependencies += kyo("kyo-test-api"))
  // The live fixture reuses the raw socket client of the listener tests.
  .jvmConfigure(_.dependsOn(signalrServer.jvm % "test->test"))
  .jvmSettings(kyoTestJvmSettings, liveNetworkSources)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

// The listener for Scala Native on Linux, apart from the endpoint core for the reason of
// `signalrClientNet`. Its tests run the live network contract, because `signalrTck` also links on
// Windows, where `kyo-net` does not. Another system than Linux has no listener to run it on.
lazy val signalrServerNet = crossProject(NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/signalr-server-net"))
  .dependsOn(signalrServer, hosting, signalrNet)
  .dependsOn(signalrTck % Test, signalrClientNet % Test)
  .settings(sharedSettings, name := "moon-lander-signalr-server-net")
  .settings(libraryDependencies += kyo("kyo-net"), hubServerSources)
  .settings(if scala.util.Properties.isLinux then liveNetworkSources else Nil)
  .settings(openSslSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val linkNativeProgram =
  taskKey[Unit](
    "Link the Scala Native program of the compatibility suite to where the runner finds it"
  )

// The compatibility suite: the scenario list, the scenario hub and the driver are shared sources,
// and the JVM holds the fixture programs and the runner that starts each pair. Not published.
lazy val signalrCompat = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/signalr-compat"))
  .dependsOn(signalrServer, signalrClient)
  .settings(sharedSettings, name := "moon-lander-signalr-compat", publish / skip := true)
  .settings(libraryDependencies += kyo("kyo-core"))
  .jvmSettings(kyoTestJvmSettings)
  .jvmSettings(
    Compile / run / fork := true,
    Compile / run / mainClass := Some("moonrockz.lander.signalr.compat.Runner"),
    // The runner starts the linked clients of Scala.js and Scala Native, so a run links them first
    // and never starts an old file. The program of Scala Native has a network on Linux only.
    Compile / run := (Compile / run)
      .dependsOn(
        (LocalProject("signalrCompatJS") / Compile / fastLinkJS) +:
          Option
            .when(scala.util.Properties.isLinux)(
              LocalProject("signalrCompatNative") / linkNativeProgram
            )
            .toSeq*
      )
      .evaluated,
    Compile / run / baseDirectory := (LocalRootProject / baseDirectory).value,
    Compile / run / javaOptions += "-Dsignalr.compat.root=" +
      (LocalRootProject / baseDirectory).value.getAbsolutePath,
    // sbt 2 starts a forked program with the launcher on its class path only. The runner gives the
    // class path of the fixture programs to each child JVM.
    Compile / run / javaOptions += {
      val converter = fileConverter.value
      val paths = (Compile / fullClasspath).value
        .map(entry => converter.toPath(entry.data).toAbsolutePath.toString)
      "-Dsignalr.compat.classpath=" + paths.mkString(java.io.File.pathSeparator)
    }
  )
  .jsSettings(kyoTestJsSettings)
  // The client of Scala.js is one script with no module, so Node.js, Bun and a page load the same
  // file. The runner and the page find it in a fixed directory.
  .jsSettings(
    Compile / scalaJSUseMainModuleInitializer := true,
    Compile / mainClass := Some("moonrockz.lander.signalr.compat.JsClientProgram"),
    Compile / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.NoModule)),
    Compile / fastLinkJS / scalaJSLinkerOutputDirectory :=
      (LocalRootProject / baseDirectory).value / "signalr-peers" / "scala-js" / "linked"
  )
  .jvmSettings(jvmNativeSources("signalr-compat"))
  .nativeConfigure(_.dependsOn(signalrClientNet.native, signalrServerNet.native))
  .nativeSettings(kyoTestNativeSettings)
  .nativeSettings(openSslSettings, jvmNativeSources("signalr-compat"))
  .nativeSettings(
    Compile / mainClass := Some("moonrockz.lander.signalr.compat.NativeProgram"),
    linkNativeProgram := Def.uncached {
      val linked = fileConverter.value.toPath((Compile / nativeLink).value).toFile
      val program =
        (LocalRootProject / baseDirectory).value / "signalr-peers" / "scala-native" / "linked" / "program"
      IO.copyFile(linked, program)
      val _ = program.setExecutable(true)
    }
  )

lazy val auth = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/auth"))
  .dependsOn(core, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-auth")
  .settings(libraryDependencies ++= Seq(kyo("kyo-core"), kyo("kyo-schema-json")))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val authTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/auth-tck"))
  .dependsOn(auth, testkit)
  .settings(sharedSettings, name := "moon-lander-auth-tck")
  .settings(libraryDependencies += kyo("kyo-test-api"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val openrpc = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/openrpc"))
  .dependsOn(core, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-openrpc")
  .settings(libraryDependencies += kyo("kyo-schema-json"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val openrpcTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/openrpc-tck"))
  .dependsOn(openrpc, testkit)
  .settings(sharedSettings, name := "moon-lander-openrpc-tck")
  .settings(libraryDependencies += kyo("kyo-test-api"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val notebooks = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/notebooks"))
  .dependsOn(core, testkit % Test)
  .settings(sharedSettings, name := "moon-lander-notebooks")
  .settings(libraryDependencies += kyo("kyo-schema-json"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val notebooksTck = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/notebooks-tck"))
  .dependsOn(notebooks, testkit)
  .settings(sharedSettings, name := "moon-lander-notebooks-tck")
  .settings(libraryDependencies += kyo("kyo-test-api"))
  .jvmSettings(kyoTestJvmSettings)
  .jsSettings(kyoTestJsSettings)
  .nativeSettings(kyoTestNativeSettings)

lazy val exampleClasspath = taskKey[String]("Escaped JVM classpath for the example argument files")
lazy val exampleClasspathSettings = Seq(
  exampleClasspath := Def.uncached {
    val converter = fileConverter.value
    val paths = (Runtime / fullClasspath).value
      .map(entry => converter.toPath(entry.data).toAbsolutePath.toString)
    paths.mkString(java.io.File.pathSeparator).replace("\\", "\\\\").replace("\"", "\\\"")
  }
)
lazy val prepareHello = taskKey[Unit]("Write an argument file for running hello outside sbt")
// Scala 3.9 lazy vals in Kyo RC7 scheduler initialization emit a JVM warning on stderr.
// Remove this JDK 25 launcher option once those lazy vals no longer use sun.misc.Unsafe.
lazy val checkRuntimeOption = "--sun-misc-unsafe-memory-access=allow"
lazy val prepareCheck = taskKey[Unit]("Write an argument file for checking settings outside sbt")
lazy val prepareWorker = taskKey[Unit]("Write an argument file for the hosted worker")
lazy val prepareParent = taskKey[Unit]("Write an argument file for the enclosing parent")

lazy val lander = (project in file("modules/lander"))
  .enablePlugins(TestCountPlugin)
  .dependsOn(
    hosting.jvm,
    loggingConfig.jvm,
    hostingLogging.jvm,
    diagnostics.jvm,
    loggingTck.jvm % Test,
    testkit.jvm % Test
  )
  .settings(
    sharedSettings,
    kyoTestJvmSettings,
    name := "moon-lander",
    Test / unmanagedSources += browserCases.value,
    libraryDependencies += kyo("kyo-core"),
    libraryDependencies += "org.tomlj" % "tomlj" % "1.1.1",
    libraryDependencies += "com.google.jimfs" % "jimfs" % "1.3.1" % Test,
    Compile / mainClass := Some("moonrockz.lander.Hello"),
    prepareParent := Def.uncached {
      IO.write(
        file("target/parent.args"),
        s"$checkRuntimeOption -cp \"${exampleClasspath.value}\" moonrockz.lander.Parent\n"
      )
    },
    prepareWorker := Def.uncached {
      IO.write(
        file("target/worker.args"),
        s"$checkRuntimeOption -cp \"${exampleClasspath.value}\" moonrockz.lander.Worker\n"
      )
    },
    prepareCheck := Def.uncached {
      IO.write(
        file("target/check.args"),
        s"$checkRuntimeOption -cp \"${exampleClasspath.value}\" moonrockz.lander.Check\n"
      )
    },
    prepareHello := Def.uncached {
      IO.write(
        file("target/hello.args"),
        s"-cp \"${exampleClasspath.value}\" moonrockz.lander.Hello\n"
      )
    },
    exampleClasspathSettings
  )

// Programs with a log session, one for each target. The tests start them as processes. `logPrograms`
// has the programs, the tests of their arguments on each target, and the process tests of the JVM.
// Two more projects run the same process tests on the linked program of Node.js and of Scala Native,
// so a run for one target links no program of another one. Not published.
lazy val logPrograms = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .enablePlugins(TestCountPlugin)
  .in(file("modules/log-programs"))
  .dependsOn(loggingConfig, hostingLogging, testkit)
  .settings(
    sharedSettings,
    name := "moon-lander-log-programs",
    publish / skip := true,
    Compile / mainClass := Some("moonrockz.lander.programs.LogProgram")
  )
  .jvmConfigure(_.dependsOn(lander, loggingTck.jvm % Test))
  .jvmSettings(kyoTestJvmSettings, logProgramTestSettings)
  .jsSettings(
    kyoTestJsSettings,
    Compile / scalaJSUseMainModuleInitializer := true,
    Compile / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .nativeSettings(kyoTestNativeSettings)

// A process test reads the place of each program from a system property, so it runs in a JVM of its
// own.
lazy val logProgramTestSettings = Seq(
  Test / fork := true,
  Test / javaOptions += {
    val converter = fileConverter.value
    val paths = (LocalProject("logProgramsJVM") / Compile / fullClasspath).value
      .map(entry => converter.toPath(entry.data).toAbsolutePath.toString)
    "-Dlog.programs.classpath=" + paths.mkString(java.io.File.pathSeparator)
  }
)

def logProgramsOn(target: String) = Seq(
  name := s"moon-lander-log-programs-on-$target",
  publish / skip := true
)

lazy val nodeLogPrograms = (project in file("modules/log-programs/on-node"))
  .enablePlugins(TestCountPlugin)
  .dependsOn(logPrograms.jvm % "test->test")
  .settings(
    sharedSettings,
    kyoTestJvmSettings,
    logProgramTestSettings,
    logProgramsOn("node"),
    Test / javaOptions += Def.uncached {
      val _ = (logPrograms.js / Compile / fastLinkJS).value
      val linked = (logPrograms.js / Compile / fastLinkJS / scalaJSLinkerOutputDirectory).value
      "-Dlog.programs.script=" + (linked / "main.js").getAbsolutePath
    }
  )

lazy val nativeLogPrograms = (project in file("modules/log-programs/on-native"))
  .enablePlugins(TestCountPlugin)
  .dependsOn(logPrograms.jvm % "test->test")
  .settings(
    sharedSettings,
    kyoTestJvmSettings,
    logProgramTestSettings,
    logProgramsOn("native"),
    Test / javaOptions += Def.uncached {
      val linked = (logPrograms.native / Compile / nativeLink).value
      "-Dlog.programs.executable=" + fileConverter.value.toPath(linked).toAbsolutePath
    }
  )

// JVM-only BDD acceptance module: cucumber-scala 9.x targets the JVM runtime and executes
// user-journey Gherkin `.feature` files driven by a kyo-test runner harness.
lazy val acceptance = (project in file("modules/acceptance"))
  .enablePlugins(TestCountPlugin)
  .dependsOn(
    lander,
    tuiDemo % Test,
    mediator.jvm,
    actors.jvm,
    eventingMediator.jvm,
    eventingActors.jvm,
    signalr.jvm,
    hubs.jvm % "compile->compile;test->test",
    signalrServer.jvm,
    signalrClient.jvm,
    auth.jvm,
    openrpc.jvm,
    notebooks.jvm,
    signalrTestkit.jvm % Test,
    signalrCompat.jvm % Test
  )
  .settings(
    libraryDependencies += "io.github.moonrockz" %% "eventing-memory" % eventingVersion % Test
  )
  .settings(
    Test / fork := true,
    // Acceptance suites spawn child JVMs (WorkerProcessTest, HelloProcessTest, Cucumber);
    // run suites sequentially so process-timing checks are not starved on 2-vCPU CI runners.
    Test / parallelExecution := false,
    Test / javaOptions += "--enable-native-access=ALL-UNNAMED",
    Test / javaOptions += "-Dlander.check.runtime=" + checkRuntimeOption,
    Test / javaOptions += "-Dlander.features=" + ((Test / resourceDirectory).value / "features").getAbsolutePath,
    // The compatibility steps read the SDK pins of the repository itself.
    Test / javaOptions += "-Dsignalr.compat.root=" + (LocalRootProject / baseDirectory).value.getAbsolutePath,
    Test / unmanagedSources += (LocalRootProject / baseDirectory).value / "scripts" / "tck" / "src" / "main" / "scala" / "Evidence.scala",
    // sbt 2's worker classpath contains only the runner. Pass the actual test classpath to child JVMs.
    Test / javaOptions += {
      val converter = fileConverter.value
      val paths = (Test / fullClasspath).value
        .map(entry => converter.toPath(entry.data).toAbsolutePath.toString)
      "-Dlander.test.classpath=" + paths.mkString(java.io.File.pathSeparator)
    }
  )
  .settings(
    name := "moon-lander-acceptance",
    // Exercise the actual CI adapter in JVM test scope without requiring Scala CLI on JVM runners.
    Test / unmanagedSources ++= {
      val scripts = (LocalRootProject / baseDirectory).value / "scripts" / "ci" / "src"
      ((scripts / "main" / "scala") * "*.scala")
        .get() :+ (scripts / "test" / "scala" / "GitFixture.scala")
    },
    libraryDependencies += kyo("kyo-schema-json") % Test,
    publish / skip := true,
    scalacOptions ++= commonScalacOptions,
    kyoDependencyCheckSettings,
    kyoTestJvmSettings,
    libraryDependencies ++= Seq(
      kyo("kyo-core") % Test,
      "io.cucumber" %% "cucumber-scala" % cucumberScalaVersion % Test
    )
  )

// Browser APIs and the ESM TOML parser only exist on Scala.js. The example tests a separate consumer.
lazy val browser = (project in file("modules/browser"))
  .enablePlugins(ScalaJSPlugin, TestCountPlugin)
  .dependsOn(config.js, loggingSinks.js)
  .settings(
    sharedSettings,
    kyoTestJsSettings,
    name := "moon-lander-browser",
    Compile / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.ESModule))
  )

lazy val browserExample = (project in file("modules/browser-example"))
  .settings(Compile / unmanagedSources += browserCases.value)
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(browser)
  .settings(
    sharedSettings,
    kyoJsDependencyCheckSettings,
    excludeDependencies ++= jsKyoExclusions,
    publish / skip := true,
    Compile / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.ESModule)),
    Compile / fastLinkJS / scalaJSLinkerOutputDirectory := (LocalRootProject / baseDirectory).value / "browser-tests" / "dist" / "linked"
  )
