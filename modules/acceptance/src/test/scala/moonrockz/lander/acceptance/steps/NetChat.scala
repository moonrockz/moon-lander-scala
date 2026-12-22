package moonrockz.lander.acceptance.steps

import kyo.{Codec as _, Hub as _, *}
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*

/** What the chat hub of the J3.2 journey records, and the gate that holds its `hold` and `ticks`
  * handlers.
  */
final private[steps] class ChatState(
    logRef: AtomicRef[Vector[String]],
    heldRef: AtomicRef[Int],
    cancelledRef: AtomicRef[Int],
    gate: Fiber.Promise[Unit, Any]
):
  /** Texts the hub got through `log`, oldest first. */
  def logged: Vector[String] < Sync = logRef.get

  /** Number of handlers that started to wait for the release. */
  def held: Int < Sync = heldRef.get

  /** Number of waiting handlers that were interrupted before the release. */
  def cancelled: Int < Sync = cancelledRef.get

  /** Let every waiting handler finish. */
  def release: Unit < Sync = gate.completeUnitDiscard

  def log(text: String): Unit < Sync = logRef.updateAndGet(_ :+ text).unit

  /** Wait for the release. An interrupt before it is counted, and it leaves the gate closed for the
    * other handlers.
    */
  def hold: Unit < Async =
    for
      released <- AtomicBoolean.init(false)
      _ <- heldRef.updateAndGet(_ + 1)
      _ <- Sync.ensure(released.get.map {
        case true => ()
        case false => cancelledRef.updateAndGet(_ + 1).unit
      })(gate.uninterruptible.map(_.get).andThen(released.set(true)))
    yield ()
end ChatState

private[steps] object ChatState:
  def init: ChatState < Sync =
    for
      log <- AtomicRef.init(Vector.empty[String])
      held <- AtomicRef.init(0)
      cancelled <- AtomicRef.init(0)
      gate <- Fiber.Promise.init[Unit, Any]
    yield new ChatState(log, held, cancelled, gate)

/** The chat hub of the J3.2 journey. */
private[steps] object NetChat:
  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The journey value is not valid: $result"))

  private def method(text: String): MethodName = must(MethodName.parse(text))

  val add: HubMethod[(Int, Int), Int] =
    HubMethod.call(method("add"), Arguments.args2(Codec.int, Codec.int), Codec.int)

  val echo: HubMethod[String, String] =
    HubMethod.call(method("echo"), Arguments.args1(Codec.string), Codec.string)

  /** `log(text)` records the text. */
  val log: HubMethod[String, Unit] =
    HubMethod.call(method("log"), Arguments.args1(Codec.string), Codec.unit)

  /** `refuse(text)` fails with the text as its hub error. */
  val refuse: HubMethod[String, Unit] =
    HubMethod.call(method("refuse"), Arguments.args1(Codec.string), Codec.unit)

  /** `whoAmI()` gives the user ID of the caller, or `anonymous`. */
  val whoAmI: HubMethod[Unit, String] =
    HubMethod.call(method("whoAmI"), Arguments.args0, Codec.string)

  /** `whisper(user, text)` sends `receiveMessage(caller, text)` to each connection of the user. */
  val whisper: HubMethod[(String, String), Unit] =
    HubMethod.call(method("whisper"), Arguments.args2(Codec.string, Codec.string), Codec.unit)

  /** `shout(text)` sends `receiveMessage(caller, text)` to every client. */
  val shout: HubMethod[String, Unit] =
    HubMethod.call(method("shout"), Arguments.args1(Codec.string), Codec.unit)

  /** `hold(text)` waits for the release and then gives the text back. */
  val hold: HubMethod[String, String] =
    HubMethod.call(method("hold"), Arguments.args1(Codec.string), Codec.string)

  /** `ask(text)` invokes the client call `confirm(text)` on the caller and gives its answer. */
  val ask: HubMethod[String, Boolean] =
    HubMethod.call(method("ask"), Arguments.args1(Codec.string), Codec.bool)

  /** `countTo(n)` streams 1 to n. */
  val countTo: HubMethod[Int, Int] =
    HubMethod.stream(method("countTo"), Arguments.args1(Codec.int), Codec.int)

  /** `ticks(n)` streams 1 to n and then waits for the release. */
  val ticks: HubMethod[Int, Int] =
    HubMethod.stream(method("ticks"), Arguments.args1(Codec.int), Codec.int)

  val receiveMessage: ClientMethod[(String, String)] =
    ClientMethod(method("receiveMessage"), Arguments.args2(Codec.string, Codec.string))

  val confirm: ClientCall[String, Boolean] =
    ClientCall(method("confirm"), Arguments.args1(Codec.string), Codec.bool)

  private val contract: HubContract = must(
    for
      c1 <- HubContract.create(must(HubName.parse("chat"))).server(add)
      c2 <- c1.server(echo)
      c3 <- c2.server(log)
      c4 <- c3.server(refuse)
      c5 <- c4.server(whoAmI)
      c6 <- c5.server(whisper)
      c7 <- c6.server(shout)
      c8 <- c7.server(hold)
      c9 <- c8.server(ask)
      c10 <- c9.server(countTo)
      c11 <- c10.server(ticks)
      c12 <- c11.client(receiveMessage)
      c13 <- c12.clientCall(confirm)
    yield c13
  )

  private def userName(context: HubContext): String = context.userId.fold("anonymous")(_.value)

  private def emitUpTo(
      limit: Int,
      emit: Int => Unit < (Async & Abort[HubFailure])
  ): Unit < (Async & Abort[HubFailure]) =
    def loop(next: Int): Unit < (Async & Abort[HubFailure]) =
      if next > limit then () else emit(next).andThen(loop(next + 1))
    loop(1)

  /** The hub, with its handlers bound to `state`. */
  def hub(state: ChatState): Hub = must(
    for
      b1 <- Hub.bind(contract).on(add)((_, numbers) => numbers._1 + numbers._2)
      b2 <- b1.on(echo)((_, text) => text)
      b3 <- b2.on(log)((_, text) => state.log(text))
      b4 <- b3.on(refuse)((_, text) => Abort.fail(HubFailure.HubError(text)))
      b5 <- b4.on(whoAmI)((context, _) => userName(context))
      b6 <- b5.on(whisper) { (context, pair) =>
        UserId.parse(pair._1) match
          case Result.Success(user) =>
            context.clients.user(user).send(receiveMessage, (userName(context), pair._2))
          case _ => Abort.fail(HubFailure.HubError("The user ID is not valid."))
      }
      b7 <- b6.on(shout) { (context, text) =>
        context.clients.all.send(receiveMessage, (userName(context), text))
      }
      b8 <- b7.on(hold)((_, text) => state.hold.andThen(text))
      b9 <- b8.on(ask) { (context, text) =>
        Abort.run[ClientCallError](context.clients.caller.invoke(confirm, text)).map {
          case Result.Success(answer) => answer
          case Result.Failure(error) => Abort.fail(HubFailure.HubError(s"confirm failed: $error"))
          case Result.Panic(error) => Abort.fail(HubFailure.Unexpected(String.valueOf(error)))
        }
      }
      b10 <- b9.onStream(countTo)((_, limit, emit) => emitUpTo(limit, emit))
      b11 <- b10.onStream(ticks)((_, limit, emit) => emitUpTo(limit, emit).andThen(state.hold))
      built <- b11.build
    yield built
  )
end NetChat
