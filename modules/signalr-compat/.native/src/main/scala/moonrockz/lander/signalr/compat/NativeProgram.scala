package moonrockz.lander.signalr.compat

/** The program that Scala Native links for the suite. The first argument names its role, and the
  * role gets the others.
  */
object NativeProgram:
  def main(arguments: Array[String]): Unit =
    val rest = arguments.drop(1)
    arguments.headOption.flatMap(NativeRole.named) match
      case Some(NativeRole.Client) => ClientProgram.main(rest)
      case Some(NativeRole.Hub) => HubProgram.main(rest)
      case Some(NativeRole.SignalHub) => signalrpeers.SignalHubProgram.main(rest)
      case Some(NativeRole.BackendCheck) => BackendCheck.main(rest)
      case None =>
        java.lang.System.err.println(
          s"Usage: ${NativeRole.values.map(_.word).mkString("|")} [arguments]"
        )
        java.lang.System.exit(ProgramEnd.BadArguments.code)
