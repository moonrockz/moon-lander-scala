package moonrockz.lander.programs

import java.nio.file.Path

/** The programs with a host as processes of Node.js. */
class NodeHostProgramsTest extends HostProgramsContract:
  def program: Launcher = Launcher.Node(Path.of(sys.props("log.programs.script")))
