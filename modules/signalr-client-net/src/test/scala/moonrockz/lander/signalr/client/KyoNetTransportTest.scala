package moonrockz.lander.signalr.client

import java.net.SocketTimeoutException
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kyo.*
import kyo.net.{Connection, NetTlsConfig}
import moonrockz.lander.signalr.HubUrl
import moonrockz.lander.testkit.{OwnThread, must}
import scala.scalanative.meta.LinktimeInfo
import scala.scalanative.unsafe.*

/** The cases of both targets on Scala Native, and TLS with the OpenSSL that the program links
  * (`R154`).
  *
  * The `openssl` program makes the certificates and gives the SHA-1 of the server, because the
  * library of Scala Native has no `MessageDigest`.
  */
class KyoNetTransportTest extends KyoNetTransportContract:
  import KyoNetTransportTest.*

  protected def sha1(bytes: Array[Byte]): Array[Byte] =
    openssl(bytes, "dgst", "-sha1", "-binary")

  /** Serve one connection over TLS with the certificate of `identity`: answer the upgrade, send
    * "hello", and give the head of the request that came.
    */
  private def serveTls(identity: Identity): TlsServed < (Scope & Async & Abort[Any]) =
    val config = NetTlsConfig.default.copy(
      certChainPath = Present(identity.certificate.toString),
      privateKeyPath = Present(identity.key.toString)
    )
    val head = new AtomicReference("")
    def session(connection: Connection): Unit < Async =
      def read(before: String): String < (Async & Abort[Closed]) =
        connection.inbound.safe.take.map { bytes =>
          val whole = before + new String(bytes.toArray, "US-ASCII")
          if whole.contains("\r\n\r\n") then whole else read(whole)
        }
      Abort
        .run[Closed] {
          for
            request <- read("")
            _ <- Sync.defer(head.set(request))
            // A final text frame with "hello".
            hello = Array[Byte](0x81.toByte, 0x05, 'h', 'e', 'l', 'l', 'o')
            answer = switching(request).getBytes("US-ASCII") ++ hello
            _ <- connection.outbound.safe.put(Span.fromUnsafe(answer))
          yield ()
        }
        .unit
    end session
    for
      transport <- NetHost.transport
      listener <- Scope.acquireRelease(
        Sync.Unsafe.defer {
          transport
            .listenTls("127.0.0.1", 0, 8, config)(connection =>
              val _ = Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(session(connection)))
            )
            .safe
            .get
        }
      )(bound => Sync.Unsafe.defer(bound.close()))
    yield TlsServed(url("https", listener.port), head)
  end serveTls

  /** Open over TLS with the trust files of OpenSSL, and give the first event and what the server
    * read.
    */
  private def openOver(identity: Identity) =
    for
      served <- serveTls(identity)
      result <- Abort.run[TransportFailure](
        Scope.run(
          new KyoNetTransport().open(served.address, Some(token)).map(_.receive)
        )
      )
    yield (result, served.head.get())

  if LinktimeInfo.isLinux then
    overTheNetwork()

    "R154 a wss URL connects with TLS to a server whose certificate the trust files hold, and the files that SSL_CERT_FILE adds count" in
      Sync.defer(identities).map { known =>
        openOver(known.trusted).map { (result, head) =>
          assert(must(result) == ClientSocketEvent.Text("hello"))
          assert(head.startsWith("GET /chat?id=abc HTTP/1.1\r\n"))
          assert(head.contains("\r\nAuthorization: Bearer t-ana\r\n"))
        }
      }

    "R154 a wss URL fails before the upgrade request when no trust file holds the certificate" in
      Sync.defer(identities).map { known =>
        openOver(known.unknown).map { (result, head) =>
          assert(result.failure.exists(_.isInstanceOf[TransportFailure.Unreachable]))
          assert(!result.toString.contains("t-ana"))
          assert(head == "")
        }
      }

    "R154 a wss URL fails before the upgrade request when the trusted certificate names another host" in
      Sync.defer(identities).map { known =>
        openOver(known.otherHost).map { (result, head) =>
          assert(result.failure.exists(_.isInstanceOf[TransportFailure.Unreachable]))
          assert(head == "")
        }
      }
  else
    "R613 a system without a backend of this client refuses negotiate and the open, and makes no connection" in {
      val refused = Result.fail(TransportFailure.Unreachable("UnsupportedNetBackend"))
      for
        server <- Scope.acquireRelease(Sync.defer(RawServer.plainListener()))(server =>
          Sync.defer(server.close())
        )
        _ <- Sync.defer(server.setSoTimeout(200))
        address = url("http", server.getLocalPort)
        negotiated <- Abort.run[TransportFailure](
          new KyoNetTransport().negotiate(address, Some(token))
        )
        opened <- Abort.run[TransportFailure](new KyoNetTransport().open(address, Some(token)))
        accepted <- OwnThread.run(scala.util.Try(server.accept()))
      yield
        assert(negotiated == refused && opened == refused)
        assert(accepted.failed.toOption.exists(_.isInstanceOf[SocketTimeoutException]))
    }
  end if
end KyoNetTransportTest

object KyoNetTransportTest:
  /** A server over TLS that runs: the URL of its hub, and the request head that it read, or
    * nothing.
    */
  final case class TlsServed(address: HubUrl, head: AtomicReference[String])

  /** A certificate that signs itself, and its key, as PEM files. */
  final case class Identity(certificate: Path, key: Path)

  /** `SSL_CERT_FILE` names the certificates of `trusted` and `otherHost`, and not of `unknown`. */
  final case class Identities(trusted: Identity, otherHost: Identity, unknown: Identity)

  /** Run the `openssl` program with `input`, and give what it wrote. */
  def openssl(input: Array[Byte], arguments: String*): Array[Byte] =
    val errors = Files.createTempFile("signalr-openssl", ".log")
    try
      val process =
        new ProcessBuilder(("openssl" +: arguments)*).redirectError(errors.toFile).start()
      process.getOutputStream.write(input)
      process.getOutputStream.close()
      val output = process.getInputStream.readAllBytes()
      if !process.waitFor(60, TimeUnit.SECONDS) then
        val _ = process.destroyForcibly()
        throw new IllegalStateException("openssl did not end in 60 seconds.")
      else if process.exitValue() != 0 then
        throw new IllegalStateException(s"openssl failed: ${Files.readString(errors)}")
      output
    finally Files.delete(errors)
  end openssl

  /** The servers of the tests: the name of the files and of the certificate, and the host that the
    * certificate is for, as OpenSSL writes it.
    */
  private enum Holder(val name: String, val host: String):
    case Trusted extends Holder("trusted", "IP:127.0.0.1")
    case OtherHost extends Holder("other", "DNS:other.test")
    case Unknown extends Holder("unknown", "IP:127.0.0.1")

  private def identity(directory: Path, of: Holder): Identity =
    val made =
      Identity(directory.resolve(s"${of.name}.pem"), directory.resolve(s"${of.name}.key"))
    val _ = openssl(
      Array.empty,
      "req",
      "-x509",
      "-newkey",
      "rsa:2048",
      "-nodes",
      "-days",
      "2",
      "-subj",
      s"/CN=${of.name}",
      "-addext",
      s"subjectAltName=${of.host}",
      "-keyout",
      made.key.toString,
      "-out",
      made.certificate.toString
    )
    made.certificate.toFile.deleteOnExit()
    made.key.toFile.deleteOnExit()
    made
  end identity

  /** The certificates of the tests. OpenSSL reads `SSL_CERT_FILE` when it loads the trust files, so
    * the variable is set one time, before the first connection over TLS of this process.
    */
  lazy val identities: Identities =
    val directory = Files.createTempDirectory("signalr-client-tls")
    directory.toFile.deleteOnExit()
    val made = Identities(
      trusted = identity(directory, Holder.Trusted),
      otherHost = identity(directory, Holder.OtherHost),
      unknown = identity(directory, Holder.Unknown)
    )
    val bundle = directory.resolve("bundle.pem")
    val _ = Files.writeString(
      bundle,
      Files.readString(made.trusted.certificate) + Files.readString(made.otherHost.certificate)
    )
    bundle.toFile.deleteOnExit()
    val set = Zone(Environment.setenv(toCString("SSL_CERT_FILE"), toCString(bundle.toString), 1))
    if set != 0 then throw new IllegalStateException("SSL_CERT_FILE could not be set.")
    made
  end identities
end KyoNetTransportTest

@extern
private object Environment:
  def setenv(name: CString, value: CString, overwrite: CInt): CInt = extern
