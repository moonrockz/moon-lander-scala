package moonrockz.lander.programs

/** The configured programs as processes of the JVM. */
class JvmConfiguredProgramsTest extends ConfiguredProgramsContract:
  def program: Launcher = Launcher.Jvm(sys.props("log.programs.classpath"))
