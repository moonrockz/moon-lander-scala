package moonrockz.lander.signalr.client

import java.net.{InetAddress, ServerSocket}
import java.nio.file.{Files, Path}
import java.security.{KeyStore, MessageDigest}
import java.util.concurrent.TimeUnit
import javax.net.ssl.{KeyManagerFactory, SSLContext}
import kyo.*
import kyo.net.{NetPlatform, NetTlsConfig}
import moonrockz.lander.signalr.{SignalRTimeDefaults, SizeLimit}
import moonrockz.lander.testkit.{OwnThread, must}

/** The cases of both targets on the JVM, and what only the JVM has: TLS with a server of the JDK
  * (`R154`), and the NIO backend.
  */
class KyoNetTransportTest extends KyoNetTransportContract:
  import KyoNetTransportTest.*
  import RawServer.*

  protected def sha1(bytes: Array[Byte]): Array[Byte] =
    MessageDigest.getInstance("SHA-1").digest(bytes)

  private def tlsTransport(trust: NetTlsConfig): KyoNetTransport =
    new KyoNetTransport(SignalRTimeDefaults.CloseGrace, SizeLimit.DefaultWebSocketMessage, trust)

  overTheNetwork()

  "R154 a wss URL connects with TLS to a server whose certificate the client trusts" in {
    val material = TlsMaterial.make()
    serve(tlsListener(material))(fragmentedSession).map { served =>
      val trust = NetTlsConfig.default.copy(caCertPath = Present(material.certificate.toString))
      Abort
        .run[TransportFailure](
          exchange(tlsTransport(trust), url("https", served.port), served)
        )
        .map { result =>
          val (first, last, seen) = must(result)
          assert(first == ClientSocketEvent.Text("hello"))
          assert(last == ClientSocketEvent.Closed(Some(1000)))
          assert(seen.head.contains("\r\nAuthorization: Bearer t-ana\r\n"))
        }
    }
  }

  "R154 a wss URL fails at the WebSocket step when the trust store of the platform does not hold the certificate" in {
    val material = TlsMaterial.make()
    serve(tlsListener(material), silence = 10.seconds)(fragmentedSession).map { served =>
      Abort
        .run[TransportFailure](
          new KyoNetTransport().open(url("https", served.port), Some(token))
        )
        .map(result => OwnThread.run(scala.util.Try(served.seen.get())).map((result, _)))
        .map { (result, seen) =>
          // The server never saw a request head: the handshake of TLS failed first.
          assert(result.isFailure)
          assert(result.failure.exists(_.isInstanceOf[TransportFailure.Unreachable]))
          assert(!result.toString.contains("t-ana"))
          assert(seen.isFailure)
        }
    }
  }

  "R154 a wss URL fails when the trusted certificate names another host" in {
    val material = TlsMaterial.make(subject = "dns:other.test")
    serve(tlsListener(material), silence = 10.seconds)(fragmentedSession).map { served =>
      val trust = NetTlsConfig.default.copy(caCertPath = Present(material.certificate.toString))
      Abort
        .run[TransportFailure](
          tlsTransport(trust).open(url("https", served.port), Some(token))
        )
        .map(result => OwnThread.run(scala.util.Try(served.seen.get())).map((result, _)))
        .map { (result, seen) =>
          assert(result.failure.exists(_.isInstanceOf[TransportFailure.Unreachable]))
          assert(seen.isFailure)
        }
    }
  }

  "R154 the WebSocket runs on the NIO backend of kyo-net, and another backend is refused unless it is forced by name" in {
    val nio = NetHost.NioTransportClass
    val refused = Present(TransportFailure.Unreachable("UnsupportedNetBackend"))
    assert(NetPlatform.transport.getClass.getName == nio)
    assert(NetHost.checkBackend(nio, None).isEmpty)
    assert(NetHost.checkBackend("kyo.net.internal.IoUringTransport", None) == refused)
    assert(
      NetHost.checkBackend("kyo.net.internal.IoUringTransport", Some("io_uring")) == refused
    )
    assert(NetHost.checkBackend("kyo.net.internal.EpollTransport", Some(" EPOLL ")).isEmpty)
    assert(NetHost.checkBackend("kyo.net.internal.EpollTransport", Some("nio")).isEmpty)
  }
end KyoNetTransportTest

object KyoNetTransportTest:
  def tlsListener(material: TlsMaterial): ServerSocket =
    material.context.getServerSocketFactory.createServerSocket(
      0,
      1,
      InetAddress.getLoopbackAddress
    )

  /** A certificate for `127.0.0.1` that signs itself, made by `keytool` of the running JDK for one
    * test: the server context that holds its key, and the certificate as a PEM file.
    */
  final case class TlsMaterial(context: SSLContext, certificate: Path)

  object TlsMaterial:
    private val password = "test-only".toCharArray

    private def keytool(arguments: String*): Unit =
      val tool = Path.of(java.lang.System.getProperty("java.home"), "bin", "keytool").toString
      val process = new ProcessBuilder((tool +: arguments)*).redirectErrorStream(true).start()
      if !process.waitFor(60, TimeUnit.SECONDS) then
        val _ = process.destroyForcibly()
        throw new IllegalStateException("keytool did not end in 60 seconds.")
      else if process.exitValue() != 0 then
        val output = new String(process.getInputStream.readAllBytes())
        throw new IllegalStateException(s"keytool failed: $output")

    /** `subject` is the one name of the certificate, in the form of a `keytool` extension. */
    def make(subject: String = "ip:127.0.0.1"): TlsMaterial =
      val directory = Files.createTempDirectory("signalr-client-tls")
      directory.toFile.deleteOnExit()
      val store = directory.resolve("server.p12")
      val certificate = directory.resolve("server.pem")
      keytool(
        "-genkeypair",
        "-alias",
        "hub",
        "-keyalg",
        "RSA",
        "-keysize",
        "2048",
        "-dname",
        "CN=127.0.0.1",
        "-ext",
        s"san=$subject",
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        store.toString,
        "-storepass",
        new String(password),
        "-keypass",
        new String(password)
      )
      keytool(
        "-exportcert",
        "-rfc",
        "-alias",
        "hub",
        "-keystore",
        store.toString,
        "-storepass",
        new String(password),
        "-file",
        certificate.toString
      )
      val keys = KeyStore.getInstance("PKCS12")
      val input = Files.newInputStream(store)
      try keys.load(input, password)
      finally input.close()
      // The key is in memory now. The certificate stays for the client until the tests end.
      Files.delete(store)
      certificate.toFile.deleteOnExit()
      val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
      managers.init(keys, password)
      val context = SSLContext.getInstance("TLS")
      context.init(managers.getKeyManagers, null, null)
      TlsMaterial(context, certificate)
    end make
  end TlsMaterial
end KyoNetTransportTest
