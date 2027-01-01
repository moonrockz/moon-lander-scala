package moonrockz.lander.programs

import java.nio.file.Path

/** The log programs as processes of Node.js. */
class NodeLogProgramsTest extends LogProgramsContract:
  def program: Launcher = Launcher.Node(Path.of(sys.props("log.programs.script")))
