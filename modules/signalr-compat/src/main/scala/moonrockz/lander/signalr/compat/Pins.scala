package moonrockz.lander.signalr.compat

/** A version of the .NET SDK as a pin writes it, such as `11.0.101` or `11.0.100-rc.1`. */
opaque type SdkVersion = String

object SdkVersion:
  private val Shape = """[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}(-[0-9A-Za-z.]{1,40})?""".r

  /** Parse a version: three numeric parts, and a pre-release label after them or nothing. */
  def parse(text: String): Option[SdkVersion] =
    if Shape.matches(text) then Some(text) else None

  extension (version: SdkVersion) def text: String = version
  given CanEqual[SdkVersion, SdkVersion] = CanEqual.derived

/** The text of `signalr-peers/dotnet/global.json`, which names the SDK that builds the fixtures. */
final case class GlobalJson(text: String)

/** The text of `.config/mise/config.toml`, which pins the SDKs that mise installs. */
final case class MiseConfig(text: String)

/** Why the SDK pins cannot be trusted. */
enum PinFault derives CanEqual:
  /** `global.json` names no SDK version that can be read. */
  case NoGlobalJsonSdk

  /** The mise configuration pins no `dotnet` version that can be read. */
  case NoMisePin

  /** The two files name different SDKs. */
  case Drift(globalJson: SdkVersion, mise: SdkVersion)

  /** The text of the fault in the output of the task. */
  def text: String = this match
    case NoGlobalJsonSdk => s"${Pins.GlobalJsonPath} names no SDK version."
    case NoMisePin => s"${Pins.MiseConfigPath} pins no dotnet version."
    case Drift(globalJson, mise) =>
      s"${Pins.GlobalJsonPath} names the .NET SDK ${globalJson.text}, and the first dotnet pin of " +
        s"${Pins.MiseConfigPath} is ${mise.text}. Give both files the same version."
end PinFault

/** The rule that keeps the SDK of the fixtures and the SDK that mise installs the same (`R150`).
  * Pure.
  */
object Pins:
  /** The path of `global.json` from the root of the repository. */
  val GlobalJsonPath = "signalr-peers/dotnet/global.json"

  /** The path of the mise configuration from the root of the repository. */
  val MiseConfigPath = ".config/mise/config.toml"

  private val GlobalJsonSdk = """"sdk"\s*:\s*\{[^{}]*?"version"\s*:\s*"([^"]*)"""".r.unanchored
  // One line of the file. Scala.js has no multi-line mode at its default language level.
  private val MiseDotnet = """[ \t]*dotnet[ \t]*=[ \t]*\[?[ \t]*"([^"]*)".*""".r

  /** The SDK version in the `sdk` object of `global.json`. */
  def sdkOf(file: GlobalJson): Option[SdkVersion] =
    file.text match
      case GlobalJsonSdk(version) => SdkVersion.parse(version)
      case _ => None

  /** The first `dotnet` version of the mise configuration: the one that `dotnet` resolves to, and
    * so the one that builds the fixtures. A line in a comment is no pin.
    */
  def sdkOf(config: MiseConfig): Option[SdkVersion] =
    config.text.linesIterator
      .collectFirst { case MiseDotnet(version) => version }
      .flatMap(SdkVersion.parse)

  /** The SDK that both files name, or the fault. */
  def check(file: GlobalJson, config: MiseConfig): Either[PinFault, SdkVersion] =
    for
      globalJson <- sdkOf(file).toRight(PinFault.NoGlobalJsonSdk)
      mise <- sdkOf(config).toRight(PinFault.NoMisePin)
      same <- Either.cond(globalJson == mise, globalJson, PinFault.Drift(globalJson, mise))
    yield same
end Pins
