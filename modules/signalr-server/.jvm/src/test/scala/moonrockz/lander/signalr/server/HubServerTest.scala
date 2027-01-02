package moonrockz.lander.signalr.server

import java.lang.management.ManagementFactory
import kyo.*
import kyo.net.NetPlatform

/** The listener on the JVM: the cases of both targets, and the `kyo-net` backend of the JVM. */
class HubServerTest extends HubServerContract:
  protected def descriptors: Option[Long] < Sync =
    Sync.defer {
      ManagementFactory.getOperatingSystemMXBean match
        case unix: com.sun.management.UnixOperatingSystemMXBean =>
          Some(unix.getOpenFileDescriptorCount)
        case _ => None
    }

  "R129 the kyo-net transport of this JVM is the NIO class that the listener names" in
    Sync.defer(NetPlatform.transport.getClass.getName).map { name =>
      assert(name == ServerHost.NioTransportClass)
    }

  "R129 the backend check accepts NIO and a backend forced by name, and refuses any other" in {
    val other = "kyo.net.internal.SomeOtherTransport"
    assert(ServerHost.checkBackend(ServerHost.NioTransportClass, None).isSuccess)
    assert(ServerHost.checkBackend(other, Some(" NIO ")).isSuccess)
    assert(ServerHost.checkBackend(other, Some("epoll")).isSuccess)
    assert(ServerHost.checkBackend(other, Some("io_uring")).isFailure)
    ServerHost.checkBackend(other, None) match
      case Result.Failure(ServerError.UnsupportedBackend(detail)) =>
        assert(detail.contains(other))
        assert(detail.contains(ServerHost.BackendProperty))
      case result => fail(s"Expected an unsupported backend, got $result")
  }

  overTheNetwork()
end HubServerTest
