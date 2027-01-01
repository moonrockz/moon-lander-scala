package moonrockz.lander.programs

/** The log programs as processes of the JVM. */
class JvmLogProgramsTest extends LogProgramsContract:
  def program: Launcher = Launcher.Jvm(sys.props("log.programs.classpath"))
