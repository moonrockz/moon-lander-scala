enablePlugins(ScalaJSPlugin)

scalaVersion := "3.9.0"
name := "acme"
resolvers += "staged" at (baseDirectory.value / "repo").toURI.toString
libraryDependencies += "io.github.moonrockz" %% "moon-lander-browser" % IO
  .read(file("version.txt"))
  .trim
Compile / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.ESModule))
Compile / fullLinkJS / scalaJSLinkerOutputDirectory := baseDirectory.value / "linked"

val recordClasspath = taskKey[Unit]("Record resolved dependencies for package verification")
recordClasspath := {
  val converter = fileConverter.value
  val paths =
    (Compile / dependencyClasspath).value.map(e => converter.toPath(e.data).toAbsolutePath.toString)
  IO.writeLines(baseDirectory.value / "resolved.txt", paths)
}
