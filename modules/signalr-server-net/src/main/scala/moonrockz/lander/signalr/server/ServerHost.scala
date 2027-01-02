package moonrockz.lander.signalr.server

import java.util.concurrent.{ScheduledThreadPoolExecutor, ThreadFactory}
import java.util.concurrent.atomic.AtomicInteger
import kyo.*
import kyo.net.Transport
import moonrockz.lander.signalr.net.NetBackend

/** What `HubServer` needs of its target, on Scala Native. The JVM has an object with the same
  * members.
  */
private[server] object ServerHost:
  /** The transport of `kyo-net`, or the reason why the listener does not run on it. */
  def transport: Transport < (Sync & Abort[ServerError]) =
    Abort.run[NetBackend.Refusal](NetBackend.transport).map {
      case Result.Success(transport) => transport
      case Result.Failure(refusal) => Abort.fail(ServerError.UnsupportedBackend(describe(refusal)))
      case Result.Panic(error) => Abort.panic(error)
    }

  private def describe(refusal: NetBackend.Refusal): String = refusal match
    case NetBackend.Refusal.OtherSystem =>
      "On Scala Native the hub server runs on Linux only, on epoll. Use the JVM on this system."
    case NetBackend.Refusal.OtherName =>
      "The program names a kyo-net backend that is not epoll. Set KYO_NET_BACKEND=epoll, or name none."
    case NetBackend.Refusal.RingChosen =>
      "kyo-net takes io_uring here. Set KYO_NET_BACKEND=epoll, or bind the server before another " +
        "part of the program uses kyo-net."
    case NetBackend.Refusal.NoBackend => "kyo-net cannot run on epoll in this process."

  /** The queue of the timers of `clock`. */
  private[server] lazy val timers: ScheduledThreadPoolExecutor =
    val made = new AtomicInteger(0)
    val daemons: ThreadFactory = work =>
      val thread = new Thread(work, s"signalr-server-clock-${made.incrementAndGet()}")
      thread.setDaemon(true)
      thread
    val executor = new ScheduledThreadPoolExecutor(2, daemons)
    executor.setRemoveOnCancelPolicy(true)
    executor

  /** `Clock.live` with the difference that a cancelled timer leaves the queue at once. */
  private lazy val clock: Clock =
    import AllowUnsafe.embrace.danger
    Clock(Clock.Unsafe(timers))

  /** The clock of a listener whose caller has `caller`.
    *
    * `Clock.live` keeps a cancelled timer until its time comes. The collector of Scala Native does
    * not move objects, so each of these small objects keeps the memory around it from use, and a
    * busy server runs out of memory. Another clock is the choice of the program and stays.
    *
    * This goes away when `Clock.live` of Kyo removes cancelled timers itself.
    */
  def clockFor(caller: Clock): Clock =
    if caller.unsafe eq Clock.live.unsafe then clock else caller
end ServerHost
