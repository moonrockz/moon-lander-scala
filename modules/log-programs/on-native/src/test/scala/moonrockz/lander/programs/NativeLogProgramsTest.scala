package moonrockz.lander.programs

import java.nio.file.Path

/** The log programs as processes of Scala Native, and next to the ones of the JVM. */
class NativeLogProgramsTest extends LogProgramsContract:
  def program: Launcher = Launcher.Native(Path.of(sys.props("log.programs.executable")))
  override def neighbors: Vector[Launcher] =
    Vector(Launcher.Jvm(sys.props("log.programs.classpath")))
