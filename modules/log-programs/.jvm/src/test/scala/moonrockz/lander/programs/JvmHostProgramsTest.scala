package moonrockz.lander.programs

/** The programs with a host as processes of the JVM. */
class JvmHostProgramsTest extends HostProgramsContract:
  def program: Launcher = Launcher.Jvm(sys.props("log.programs.classpath"))
