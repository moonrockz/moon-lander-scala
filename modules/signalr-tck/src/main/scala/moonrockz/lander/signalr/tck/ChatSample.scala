package moonrockz.lander.signalr.tck

import kyo.{Hub as _, *}
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec
import moonrockz.lander.signalr.testkit.{Contracts, Names}
import moonrockz.lander.signalr.testkit.Names.method
import moonrockz.lander.testkit.must

/** What a test sees of the sample chat hub, and the gates it holds its handlers with. */
final class ChatProbe private (
    private val logRef: AtomicRef[Vector[String]],
    private val connectedRef: AtomicRef[Vector[(ConnectionId, Option[UserId])]],
    private val disconnectedRef: AtomicRef[Vector[(ConnectionId, DisconnectCause)]],
    private val disconnectSignal: AtomicRef[Fiber.Promise[Unit, Any]],
    private val heldRef: AtomicRef[Int],
    private val heldSignal: AtomicRef[Fiber.Promise[Unit, Any]],
    private val releasePromise: Fiber.Promise[Unit, Any],
    private val cancelledRef: AtomicRef[Int],
    private val greetingRef: AtomicRef[Option[(String, String)]]
):
  /** Texts the hub got through `log`, oldest first. */
  def logged: Vector[String] < Sync = logRef.get

  /** Connections the hub saw connect, with their user IDs. */
  def connected: Vector[(ConnectionId, Option[UserId])] < Sync = connectedRef.get

  /** Connections the hub saw disconnect, with the cause. */
  def disconnected: Vector[(ConnectionId, DisconnectCause)] < Sync = disconnectedRef.get

  /** Wait until the hub saw at least `count` connections disconnect, and give them all. */
  def awaitDisconnected(count: Int): Vector[(ConnectionId, DisconnectCause)] < Async =
    // The signal is read before the record, so a disconnect between the two reads is not missed.
    disconnectSignal.get.map { signal =>
      disconnectedRef.get.map { seen =>
        if seen.length >= count then seen else signal.get.andThen(awaitDisconnected(count))
      }
    }

  /** Number of `hold`, `holdResult`, `ticks`, `gated` and `refuseUpload` handlers that started and
    * wait for the release.
    */
  def held: Int < Sync = heldRef.get

  /** Number of held handlers that were interrupted before the release. */
  def cancelled: Int < Sync = cancelledRef.get

  /** Wait until at least `count` handlers are held. */
  def awaitHeld(count: Int): Unit < Async =
    heldSignal.get.map { signal =>
      heldRef.get.map { now =>
        if now >= count then () else signal.get.andThen(awaitHeld(count))
      }
    }

  /** Let every held handler finish. */
  def release: Unit < Sync = releasePromise.completeUnitDiscard

  /** Make the hub send `receiveMessage(user, text)` to each client from its connected handler. */
  def greetWith(user: String, text: String): Unit < Sync = greetingRef.set(Some((user, text)))

  private[tck] def log(text: String): Unit < Sync = logRef.updateAndGet(_ :+ text).unit

  private[tck] def sawConnect(context: HubContext): Unit < Sync =
    connectedRef.updateAndGet(_ :+ (context.connectionId -> context.userId)).unit

  private[tck] def sawDisconnect(context: HubContext, cause: DisconnectCause): Unit < Sync =
    for
      fresh <- Fiber.Promise.init[Unit, Any]
      _ <- disconnectedRef.updateAndGet(_ :+ (context.connectionId -> cause))
      previous <- disconnectSignal.getAndSet(fresh)
      _ <- previous.completeUnitDiscard
    yield ()

  private[tck] def greeting: Option[(String, String)] < Sync = greetingRef.get

  private def countCancelled(failure: Maybe[Result.Error[Any]]): Unit < Sync =
    if failure.isDefined then cancelledRef.updateAndGet(_ + 1).unit else ()

  /** Wait for the release. An interrupt before it is counted, and it leaves the gate closed for the
    * other handlers.
    */
  private[tck] def hold: Unit < Async =
    for
      fresh <- Fiber.Promise.init[Unit, Any]
      _ <- heldRef.updateAndGet(_ + 1)
      previous <- heldSignal.getAndSet(fresh)
      _ <- previous.completeUnitDiscard
      _ <- Sync.ensure((failure: Maybe[Result.Error[Any]]) => countCancelled(failure))(
        releasePromise.uninterruptible.map(_.get)
      )
    yield ()
end ChatProbe

object ChatProbe:
  /** Make a probe with no record and closed gates. */
  def init: ChatProbe < Sync =
    for
      log <- AtomicRef.init(Vector.empty[String])
      connected <- AtomicRef.init(Vector.empty[(ConnectionId, Option[UserId])])
      disconnected <- AtomicRef.init(Vector.empty[(ConnectionId, DisconnectCause)])
      disconnect <- Fiber.Promise.init[Unit, Any]
      disconnectSignal <- AtomicRef.init(disconnect)
      held <- AtomicRef.init(0)
      signal <- Fiber.Promise.init[Unit, Any]
      heldSignal <- AtomicRef.init(signal)
      release <- Fiber.Promise.init[Unit, Any]
      cancelled <- AtomicRef.init(0)
      greeting <- AtomicRef.init(Option.empty[(String, String)])
    yield new ChatProbe(
      log,
      connected,
      disconnected,
      disconnectSignal,
      held,
      heldSignal,
      release,
      cancelled,
      greeting
    )
end ChatProbe

/** The hub that the network contracts serve: a small chat hub at `/chat`. */
object ChatSample:

  /** Endpoint path of the sample hub. */
  val endpoint: EndpointPath = Names.path("/chat")

  /** `add(a, b)` gives the sum. */
  val add: HubMethod[(Int, Int), Int] =
    HubMethod.call(method("add"), Arguments.args2(Codec.int, Codec.int), Codec.int)

  /** `echo(text)` gives the text back. */
  val echo: HubMethod[String, String] =
    HubMethod.call(method("echo"), Arguments.args1(Codec.string), Codec.string)

  /** `log(text)` records the text in the probe. */
  val log: HubMethod[String, Unit] =
    HubMethod.call(method("log"), Arguments.args1(Codec.string), Codec.unit)

  /** `refuse(text)` fails with the text as its hub error. */
  val refuse: HubMethod[String, Unit] =
    HubMethod.call(method("refuse"), Arguments.args1(Codec.string), Codec.unit)

  /** `whoAmI()` gives the user ID of the caller, or `anonymous`. */
  val whoAmI: HubMethod[Unit, String] =
    HubMethod.call(method("whoAmI"), Arguments.args0, Codec.string)

  /** `adminOnly()` gives `ok` to a caller that holds the claim `role = admin`. */
  val adminOnly: HubMethod[Unit, String] =
    HubMethod.call(method("adminOnly"), Arguments.args0, Codec.string)

  /** `hold()` waits for the release of the probe. */
  val hold: HubMethod[Unit, Unit] =
    HubMethod.call(method("hold"), Arguments.args0, Codec.unit)

  /** `holdResult(text)` waits for the release of the probe and then gives the text back. */
  val holdResult: HubMethod[String, String] =
    HubMethod.call(method("holdResult"), Arguments.args1(Codec.string), Codec.string)

  /** `ask(text)` invokes the client call `confirm(text)` on the caller and gives its answer. */
  val ask: HubMethod[String, Boolean] =
    HubMethod.call(method("ask"), Arguments.args1(Codec.string), Codec.bool)

  /** `shout(text)` sends `receiveMessage(user, text)` to every client. */
  val shout: HubMethod[String, Unit] =
    HubMethod.call(method("shout"), Arguments.args1(Codec.string), Codec.unit)

  /** `whisper(user, text)` sends `receiveMessage(caller, text)` to each connection of the user. */
  val whisper: HubMethod[(String, String), Unit] =
    HubMethod.call(method("whisper"), Arguments.args2(Codec.string, Codec.string), Codec.unit)

  /** `poke()` invokes the client method `unknownMethod`, which no sample client handles. */
  val poke: HubMethod[Unit, Unit] =
    HubMethod.call(method("poke"), Arguments.args0, Codec.unit)

  /** `countTo(n)` streams 1 to n. */
  val countTo: HubMethod[Int, Int] =
    HubMethod.stream(method("countTo"), Arguments.args1(Codec.int), Codec.int)

  /** `ticks(n)` streams 1 to n and then waits for the release of the probe. */
  val ticks: HubMethod[Int, Int] =
    HubMethod.stream(method("ticks"), Arguments.args1(Codec.int), Codec.int)

  /** `nap(millis)` sleeps for that time on the clock and then gives `rested`. */
  val nap: HubMethod[Int, String] =
    HubMethod.call(method("nap"), Arguments.args1(Codec.int), Codec.string)

  /** `gated(n)` streams 1, waits for the release of the probe, and then streams 2 to n. */
  val gated: HubMethod[Int, Int] =
    HubMethod.stream(method("gated"), Arguments.args1(Codec.int), Codec.int)

  /** `total(start)` with an upload stream of numbers gives `start` plus their sum. */
  val total: UploadMethod[Int, Int, Int] =
    UploadMethod.call(method("total"), Arguments.args1(Codec.int), Codec.int, Codec.int)

  /** `refuseUpload()` with an upload stream waits for the release, then fails, and reads no item.
    */
  val refuseUpload: UploadMethod[Unit, Int, Unit] =
    UploadMethod.call(method("refuseUpload"), Arguments.args0, Codec.int, Codec.unit)

  /** Client method `receiveMessage(user, text)`. */
  val receiveMessage: ClientMethod[(String, String)] =
    ClientMethod(method("receiveMessage"), Arguments.args2(Codec.string, Codec.string))

  /** Client method `unknownMethod()`, which the contract declares and no sample client handles. */
  val unknownMethod: ClientMethod[Unit] = ClientMethod(method("unknownMethod"), Arguments.args0)

  /** Client call `confirm(text)` with a boolean answer. */
  val confirm: ClientCall[String, Boolean] =
    ClientCall(method("confirm"), Arguments.args1(Codec.string), Codec.bool)

  /** A variant of `echo` whose result a client reads as an integer, for decode failures. */
  val echoAsInt: HubMethod[String, Int] =
    HubMethod.call(method("echo"), Arguments.args1(Codec.string), Codec.int)

  /** Contract of the sample hub. */
  val contract: HubContract = must(
    Contracts
      .serving(
        Names.hub("chat"),
        add,
        echo,
        log,
        refuse,
        whoAmI,
        adminOnly,
        hold,
        holdResult,
        ask,
        shout,
        whisper,
        poke,
        countTo,
        ticks,
        nap,
        gated,
        total.method,
        refuseUpload.method
      )
      .client(receiveMessage)
      .flatMap(_.client(unknownMethod))
      .flatMap(_.clientCall(confirm))
  )

  private def userName(context: HubContext): String =
    context.userId.fold("anonymous")(_.value)

  private def emitUpTo(
      limit: Int,
      emit: Int => Unit < (Async & Abort[HubFailure]),
      from: Int = 1
  ): Unit < (Async & Abort[HubFailure]) =
    def loop(next: Int): Unit < (Async & Abort[HubFailure]) =
      if next > limit then () else emit(next).andThen(loop(next + 1))
    loop(from)

  /** The sample hub, with its handlers bound to `probe`. */
  def hub(probe: ChatProbe): Hub = must(
    for
      b1 <- Hub.bind(contract).on(add)((_, numbers) => numbers._1 + numbers._2)
      b2 <- b1.on(echo)((_, text) => text)
      b3 <- b2.on(log)((_, text) => probe.log(text))
      b4 <- b3.on(refuse)((_, text) => Abort.fail(HubFailure.HubError(text)))
      b5 <- b4.on(whoAmI)((context, _) => userName(context))
      b6 <- b5.on(adminOnly, policy = _.hasClaim("role", "admin"))((_, _) => "ok")
      b7 <- b6.on(hold)((_, _) => probe.hold)
      b8 <- b7.on(holdResult)((_, text) => probe.hold.andThen(text))
      b9 <- b8.on(ask) { (context, text) =>
        Abort.run[ClientCallError](context.clients.caller.invoke(confirm, text)).map {
          case Result.Success(answer) => answer
          case Result.Failure(error) => Abort.fail(HubFailure.HubError(s"confirm failed: $error"))
          case Result.Panic(error) => Abort.fail(HubFailure.Unexpected(String.valueOf(error)))
        }
      }
      b10 <- b9.on(shout) { (context, text) =>
        context.clients.all.send(receiveMessage, (userName(context), text))
      }
      b11 <- b10.on(whisper) { (context, pair) =>
        UserId.parse(pair._1) match
          case Result.Success(user) =>
            context.clients.user(user).send(receiveMessage, (userName(context), pair._2))
          case _ => Abort.fail(HubFailure.HubError("The user ID is not valid."))
      }
      b12 <- b11.on(poke)((context, _) => context.clients.caller.send(unknownMethod, ()))
      b13 <- b12.onStream(countTo)((_, limit, emit) => emitUpTo(limit, emit))
      b14 <- b13.onStream(ticks)((_, limit, emit) => emitUpTo(limit, emit).andThen(probe.hold))
      b15 <- b14.on(nap)((_, millis) => Async.sleep(millis.millis).andThen("rested"))
      b16 <- b15.onStream(gated) { (_, limit, emit) =>
        emitUpTo(math.min(1, limit), emit)
          .andThen(probe.hold)
          .andThen(emitUpTo(limit, emit, from = 2))
      }
      b17 <- b16.on(total.method) { (context, start) =>
        context.uploads.headOption match
          case None => Abort.fail(HubFailure.HubError("The call has no upload stream."))
          case Some(stream) =>
            def read(sum: Int): Int < (Async & Abort[HubFailure]) =
              context.readUpload(stream, Codec.int).map {
                case Some(number) => read(sum + number)
                case None => sum
              }
            read(start)
      }
      b18 <- b17.on(refuseUpload.method)((_, _) =>
        probe.hold.andThen(Abort.fail(HubFailure.HubError("no uploads here")))
      )
      built <- b18
        .onConnected { context =>
          probe.sawConnect(context).andThen(probe.greeting).map {
            case Some(message) => context.clients.caller.send(receiveMessage, message)
            case None => ()
          }
        }
        .onDisconnected((context, cause) => probe.sawDisconnect(context, cause))
        .build
    yield built
  )
end ChatSample
