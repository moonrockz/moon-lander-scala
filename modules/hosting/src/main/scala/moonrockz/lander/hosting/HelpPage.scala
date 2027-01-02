package moonrockz.lander.hosting

import moonrockz.lander.core.AppName

/** The help of one command.
  *
  * @param path
  *   the words that select the command, without any for the root
  * @param options
  *   the options that the command can read, also the shared ones of the commands above
  */
final case class HelpPage private[hosting] (
    app: AppName,
    path: Vector[CommandName],
    spec: CommandSpec,
    options: Vector[CliOption[?]]
):
  /** The usage line alone. */
  def usage: String =
    val command = spec.subcommands match
      case Subcommands.Optional(Vector()) => Vector.empty
      case Subcommands.Optional(_) => Vector("[command]")
      case Subcommands.Required(_, _) => Vector("<command>")
    ("Usage:" +: app.value +: (path.map(_.value) ++ Vector("[options]") ++ command)).mkString(" ")

  /** The complete text, without the end of its last line. */
  def text: String =
    val answers = ("-h, --help", "Show help information.") +:
      spec.version.map(_ => ("-V, --version", "Show version information.")).toVector
    val commands = spec.subcommands.all.map(one => (one.name.value, one.spec.about.getOrElse("")))
    Vector(
      Some(usage),
      spec.about,
      section("Commands:", commands),
      section("Options:", answers ++ options.map(HelpPage.entry))
    ).flatten.mkString("\n\n")

  private def section(title: String, entries: Vector[(String, String)]): Option[String] =
    Option.when(entries.nonEmpty) {
      val width = entries.map(_._1.length).max
      (title +: entries.map((name, about) => s"  ${name.padTo(width, ' ')}  $about".stripTrailing))
        .mkString("\n")
    }
end HelpPage

private object HelpPage:
  def entry(option: CliOption[?]): (String, String) =
    val long = option match
      case CliOption.Flag(_, _, Negation.Allowed) => s"--[no-]${option.long.name}"
      case CliOption.Flag(_, _, _) | CliOption.Count(_, _) => option.long.flag
      case _ => s"${option.long.flag} <${option.long.name}>"
    val details = option.described
    val names = details.short.map(_.flag).toVector :+ long
    val about = details.about.toVector ++ details.variable.map(name => s"[env: ${name.value}]")
    (names.mkString(", "), about.mkString(" "))
