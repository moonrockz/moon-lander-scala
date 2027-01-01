import sbt.*
import scala.scalanative.build.NativeConfig

/** Where a Scala Native program that links `kyo-net` finds OpenSSL. `kyo-net` compiles C sources
  * that include its headers.
  */
object OpenSsl:
  /** The directory with `include` and `lib`. The system directories need none. */
  private def prefix: Option[File] =
    sys.env
      .get("OPENSSL_PREFIX")
      .filter(_.nonEmpty)
      .map(file)
      .orElse(
        if scala.util.Properties.isMac then
          Seq("/opt/homebrew/opt/openssl@3", "/usr/local/opt/openssl@3")
            .map(file)
            .find(_.isDirectory)
        else None
      )

  /** `kyo-net` compiles its `io_uring` code where it finds the liburing headers. */
  private def ring: Seq[String] =
    if scala.util.Properties.isLinux && file("/usr/include/liburing.h").exists then Seq("-luring")
    else Nil

  def configure(config: NativeConfig): NativeConfig =
    // `kyo-net` has no backend for Windows, so nothing that needs these settings links there.
    if scala.util.Properties.isWin then config
    else
      config
        .withCompileOptions(_ ++ prefix.map(dir => s"-I$dir/include"))
        .withLinkingOptions(
          _ ++ prefix.map(dir => s"-L$dir/lib") ++ Seq("-lssl", "-lcrypto") ++ ring
        )
end OpenSsl
