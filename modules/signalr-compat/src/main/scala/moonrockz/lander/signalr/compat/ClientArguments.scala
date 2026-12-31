package moonrockz.lander.signalr.compat

import moonrockz.lander.signalr.{HubUrl, PeerProfile}

/** The URL of the silent server that sends nothing after the WebSocket opened. */
final case class MuteServer(url: HubUrl) derives CanEqual

/** The URL of the silent server that answers the handshake request and sends nothing more. */
final case class QuietServer(url: HubUrl) derives CanEqual

/** What a client program of this port is asked to do. */
enum ClientTask derives CanEqual:
  /** Run scenarios of the list against the hubs of `target`. */
  case Scenarios(target: Target, scenarios: Vector[Scenario])

  /** Run silent checks: `mute` sends nothing after the WebSocket opened, and `quiet` sends nothing
    * after its handshake response.
    */
  case Silent(mute: MuteServer, quiet: QuietServer, checks: Vector[SilentCheck])

/** The arguments of each client program of this port. Shared source, so the JVM program and the
  * Scala.js program read them in the same way.
  *
  * For scenarios they are `<hub URL> <short hub URL> <peer> <run key> <scenario>…`, as for each
  * client of the suite. For the silent leg they are `silent <mute URL> <quiet URL> <check>…`.
  */
object ClientArguments:
  /** The first argument of a silent run. No URL is this word. */
  val SilentWord = "silent"

  private def peer(text: String): Option[PeerProfile] = text match
    case "moon-lander" => Some(PeerProfile.MoonLander)
    case "net10" => Some(PeerProfile.DotNet10)
    case "net11" => Some(PeerProfile.DotNet11)
    case _ => None

  private def url(text: String, what: String): Either[String, HubUrl] =
    HubUrl.parse(text).toEither.left.map(_ => s"The $what URL is not valid.")

  /** Each name as a value of its list, or the text of the first one that is not. */
  private def named[A](names: Vector[String], kind: String)(
      find: String => Option[A]
  ): Either[String, Vector[A]] =
    names.foldLeft[Either[String, Vector[A]]](Right(Vector.empty)) { (found, name) =>
      found.flatMap(list => find(name).toRight(s"The $kind '$name' is not known.").map(list :+ _))
    }

  /** The task of the arguments, or the text of what is wrong with them. */
  def parse(arguments: Vector[String]): Either[String, ClientTask] =
    arguments match
      case SilentWord +: mute +: quiet +: names =>
        for
          muteUrl <- url(mute, "mute")
          quietUrl <- url(quiet, "quiet")
          checks <- named(names, "silent check")(SilentCheck.named)
        yield ClientTask.Silent(MuteServer(muteUrl), QuietServer(quietUrl), checks)
      case hub +: shortHub +: profile +: key +: names =>
        for
          hubUrl <- url(hub, "hub")
          shortUrl <- url(shortHub, "short hub")
          server <- peer(profile).toRight(s"The peer '$profile' is not known.")
          runKey <- RunKey.parse(key).toRight("The run key is not valid.")
          scenarios <- named(names, "scenario")(Scenario.named)
        yield ClientTask.Scenarios(Target(hubUrl, shortUrl, server, runKey), scenarios)
      case _ =>
        Left(
          "Usage: <hub URL> <short hub URL> <peer> <run key> <scenario>... or " +
            "silent <mute URL> <quiet URL> <check>..."
        )
end ClientArguments
