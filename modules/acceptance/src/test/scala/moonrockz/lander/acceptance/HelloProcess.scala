package moonrockz.lander.acceptance

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Using

final private[acceptance] case class Output(status: Int, out: String, err: String)

private[acceptance] object HelloProcess:
  def inDirectory[A](run: Path => A): A =
    val dir = Files.createTempDirectory("lander-hello")
    try run(dir)
    finally
      Using.resource(Files.list(dir))(_.iterator.asScala.foreach(Files.delete))
      Files.delete(dir)

  /** Run `main` in its own process and keep what it wrote.
    *
    * @param console
    *   The charset of stdout and stderr of the process. With `None` the JVM takes the one of the
    *   machine, such as Windows-1252 on Windows, and the output is read as UTF-8. A caller that
    *   expects characters outside ASCII names the charset, unless `main` picks its own.
    */
  def apply(
      dir: Path,
      args: Vector[String] = Vector.empty,
      env: Map[String, String] = Map.empty,
      main: String = "moonrockz.lander.Hello",
      interact: Option[(Process, java.io.BufferedReader) => Unit] = None,
      prefix: Vector[String] = Vector.empty,
      console: Option[Charset] = None
  ): Output =
    val written = console.getOrElse(UTF_8)
    val streams = console.toVector.flatMap(charset =>
      Vector("stdout", "stderr").map(stream => s"-D$stream.encoding=${charset.name}")
    )
    val javaBin = Path.of(sys.props("java.home"), "bin", "java").toString
    val runtime =
      if main.endsWith(".Toolchain") || main.endsWith(".Parent") || main.endsWith(
          "Worker"
        ) || main == "moonrockz.lander.Check" || main.endsWith(
          ".ObservedFailure"
        )
      then Vector(sys.props("lander.check.runtime"))
      else Vector.empty
    val command =
      prefix ++ Vector(javaBin) ++ runtime ++ streams ++ Vector(
        "-cp",
        sys.props("lander.test.classpath"),
        main
      ) ++ args
    val out = dir.resolve("stdout")
    val err = dir.resolve("stderr")
    val builder = new ProcessBuilder(command.asJava)
      .directory(dir.toFile)
      .redirectOutput(out.toFile)
      .redirectError(err.toFile)
    val variables = builder.environment().asScala
    variables.filterInPlace((k, _) =>
      !k.toUpperCase(java.util.Locale.ROOT).startsWith("HELLO_") &&
        !k.toUpperCase(java.util.Locale.ROOT).startsWith("WORKER_") &&
        !k.toUpperCase(java.util.Locale.ROOT).startsWith("CHECK_") &&
        !k.equalsIgnoreCase("MOON_LANDER_TRACE") && !k.equalsIgnoreCase("MOON_LANDER_DIAGNOSTICS")
    )
    variables ++= env
    if interact.isDefined then
      val _ = builder.redirectOutput(ProcessBuilder.Redirect.PIPE)
    val child = builder.start()
    try
      interact.foreach(f => f(child, child.inputReader()))
      if !child.waitFor(30, TimeUnit.SECONDS) then sys.error(s"$main did not terminate")
      val stdout = if interact.isEmpty then Files.readString(out, written)
      else child.inputReader().lines().iterator().asScala.mkString("\n")
      Output(child.exitValue(), stdout, Files.readString(err, written))
    finally
      if child.isAlive then
        val _ = child.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
      child.getInputStream.close()
  end apply
end HelloProcess
