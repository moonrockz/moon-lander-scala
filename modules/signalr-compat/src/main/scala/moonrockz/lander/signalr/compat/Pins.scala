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

/** The exact version of a package of npm, such as `1.66.0`. */
opaque type PackageVersion = String

object PackageVersion:
  private val Shape = """[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}(-[0-9A-Za-z.-]{1,60})?""".r

  /** A version of three numeric parts and at most one pre-release label, which can hold hyphens as
    * the labels of Playwright do. A range is none.
    */
  def parse(text: String): Option[PackageVersion] =
    if Shape.matches(text) then Some(text) else None

  extension (version: PackageVersion) def text: String = version
  given CanEqual[PackageVersion, PackageVersion] = CanEqual.derived

/** The text of a `package.json`. */
final case class PackageJson(text: String)

/** Why the pins cannot be trusted. */
enum PinFault derives CanEqual:
  /** `global.json` names no SDK version that can be read. */
  case NoGlobalJsonSdk

  /** The mise configuration pins no `dotnet` version that can be read. */
  case NoMisePin

  /** The two files name different SDKs. */
  case Drift(globalJson: SdkVersion, mise: SdkVersion)

  /** The package file at `path` pins no Playwright version that can be read. */
  case NoPlaywrightPin(path: String)

  /** The suite and the browser tests pin different versions of Playwright, so they would run
    * different builds of Chromium.
    */
  case PlaywrightDrift(peers: PackageVersion, browserTests: PackageVersion)

  /** The text of the fault in the output of the task. */
  def text: String = this match
    case NoGlobalJsonSdk => s"${Pins.GlobalJsonPath} names no SDK version."
    case NoMisePin => s"${Pins.MiseConfigPath} pins no dotnet version."
    case Drift(globalJson, mise) =>
      s"${Pins.GlobalJsonPath} names the .NET SDK ${globalJson.text}, and the first dotnet pin of " +
        s"${Pins.MiseConfigPath} is ${mise.text}. Give both files the same version."
    case NoPlaywrightPin(path) => s"$path pins no Playwright version."
    case PlaywrightDrift(peers, browserTests) =>
      s"${Pins.PeersPackagePath} pins Playwright ${peers.text}, and ${Pins.BrowserTestsPackagePath} " +
        s"pins ${browserTests.text}. Give both files the same version."
end PinFault

/** The rule that keeps the SDK of the fixtures and the SDK that mise installs the same (`R150`).
  * Pure.
  */
object Pins:
  /** The path of `global.json` from the root of the repository. */
  val GlobalJsonPath = "signalr-peers/dotnet/global.json"

  /** The path of the mise configuration from the root of the repository. */
  val MiseConfigPath = ".config/mise/config.toml"

  /** The package file of the JavaScript peers, which pins the Playwright of the browser pair. */
  val PeersPackagePath = "signalr-peers/js/package.json"

  /** The package file of the browser tests. */
  val BrowserTestsPackagePath = "browser-tests/package.json"

  // An exact version of `playwright` or of `@playwright/test`. A range is no pin.
  private val Playwright = """"(?:@playwright/test|playwright)"\s*:\s*"([^"]*)"""".r.unanchored

  /** The exact Playwright version that a package file pins. */
  def playwrightOf(file: PackageJson): Option[PackageVersion] =
    file.text match
      case Playwright(version) => PackageVersion.parse(version)
      case _ => None

  /** The Playwright version that both package files pin, or the fault. One version means one build
    * of Chromium for the browser pair and for the browser tests.
    */
  def browser(peers: PackageJson, browserTests: PackageJson): Either[PinFault, PackageVersion] =
    for
      ours <- playwrightOf(peers).toRight(PinFault.NoPlaywrightPin(PeersPackagePath))
      theirs <- playwrightOf(browserTests).toRight(
        PinFault.NoPlaywrightPin(BrowserTestsPackagePath)
      )
      same <- Either.cond(ours == theirs, ours, PinFault.PlaywrightDrift(ours, theirs))
    yield same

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
