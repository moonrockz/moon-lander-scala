package moonrockz.lander.programs

import java.nio.file.Path

/** The programs with a host as processes of Scala Native. */
class NativeHostProgramsTest extends HostProgramsContract:
  def program: Launcher = Launcher.Native(Path.of(sys.props("log.programs.executable")))
