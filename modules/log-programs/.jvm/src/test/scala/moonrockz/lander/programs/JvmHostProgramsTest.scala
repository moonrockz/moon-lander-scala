package moonrockz.lander.programs

import moonrockz.lander.hosting.SignalKind

/** The programs with a host as processes of the JVM. */
class JvmHostProgramsTest extends HostProgramsContract:
  def program: Launcher = Launcher.Jvm(sys.props("log.programs.classpath"))

  // The JVM keeps SIGQUIT for its thread dump.
  override def signals: Vector[SignalKind] = Vector(SignalKind.Interrupt, SignalKind.Terminate)
