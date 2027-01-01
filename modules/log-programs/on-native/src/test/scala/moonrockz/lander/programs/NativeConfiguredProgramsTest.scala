package moonrockz.lander.programs

import java.nio.file.Path

/** The configured programs as processes of Scala Native. */
class NativeConfiguredProgramsTest extends ConfiguredProgramsContract:
  def program: Launcher = Launcher.Native(Path.of(sys.props("log.programs.executable")))
