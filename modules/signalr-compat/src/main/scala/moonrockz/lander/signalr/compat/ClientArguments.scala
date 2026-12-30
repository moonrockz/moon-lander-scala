package moonrockz.lander.signalr.compat

import moonrockz.lander.signalr.{HubUrl, PeerProfile}

/** The arguments of each client program of this port: `<hub URL> <short hub URL> <peer> <run key>
  * <scenario>…`, as for each client of the suite. Shared source, so the JVM program and the
  * Scala.js program read them in the same way.
  */
object ClientArguments:
  private def peer(text: String): Option[PeerProfile] = text match
    case "moon-lander" => Some(PeerProfile.MoonLander)
    case "net10" => Some(PeerProfile.DotNet10)
    case "net11" => Some(PeerProfile.DotNet11)
    case _ => None

  /** The target and the scenarios of the arguments, or the text of what is wrong with them. */
  def parse(arguments: Vector[String]): Either[String, (Target, Vector[Scenario])] =
    arguments match
      case hub +: shortHub +: profile +: key +: names =>
        for
          hubUrl <- HubUrl.parse(hub).toEither.left.map(_ => "The hub URL is not valid.")
          shortUrl <- HubUrl
            .parse(shortHub)
            .toEither
            .left
            .map(_ => "The short hub URL is not valid.")
          server <- peer(profile).toRight(s"The peer '$profile' is not known.")
          runKey <- RunKey.parse(key).toRight("The run key is not valid.")
          scenarios <- names.foldLeft[Either[String, Vector[Scenario]]](Right(Vector.empty)) {
            (found, name) =>
              found.flatMap(list =>
                Scenario.named(name).toRight(s"The scenario '$name' is not known.").map(list :+ _)
              )
          }
        yield (Target(hubUrl, shortUrl, server, runKey), scenarios)
      case _ => Left("Usage: <hub URL> <short hub URL> <peer> <run key> <scenario>...")
end ClientArguments
