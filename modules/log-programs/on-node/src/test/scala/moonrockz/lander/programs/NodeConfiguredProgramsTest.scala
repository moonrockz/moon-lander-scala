package moonrockz.lander.programs

import java.nio.file.Path

/** The configured programs as processes of Node.js. */
class NodeConfiguredProgramsTest extends ConfiguredProgramsContract:
  def program: Launcher = Launcher.Node(Path.of(sys.props("log.programs.script")))
