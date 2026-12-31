package moonrockz.lander.actors

import kyo.{Admission as _, *}

/** Internal polymorphic operations backing `Destination[-M]`. Preserves actor request identity and
  * termination observation across `ActorRef`, forwarding references, and `contramap`.
  */
private[actors] trait DestinationOps[-M]:
  def send(message: M): Unit < (Async & Abort[ActorError | Throwable])
  def trySend(message: M): Admission < Sync
  def ask[A](
      build: Reply[A] => M,
      wait: WaitPolicy
  ): A < (Async & Abort[ActorError | Throwable])

/** Contravariant send-only destination unifying `ActorRef`, `Reply`, Kyo `Channel`, and custom
  * send/trySend functions. `contramap` transforms messages before admission without allocating an
  * intermediate queue or fiber.
  */
final class Destination[-M] private (private val ops: DestinationOps[M]):
  /** Admit `message` to this destination, waiting for capacity where applicable. */
  def send(message: M): Unit < (Async & Abort[ActorError | Throwable]) = ops.send(message)

  /** Attempt non-waiting admission of `message` to this destination. */
  def trySend(message: M): Admission < Sync = ops.trySend(message)

  /** Adapt incoming `N` messages synchronously before admission without an intermediate queue. */
  def contramap[N](f: N => M): Destination[N] =
    new Destination[N](new DestinationOps[N]:
      def send(message: N): Unit < (Async & Abort[ActorError | Throwable]) = ops.send(f(message))
      def trySend(message: N): Admission < Sync = ops.trySend(f(message))
      def ask[A](
          build: Reply[A] => N,
          wait: WaitPolicy
      ): A < (Async & Abort[ActorError | Throwable]) =
        ops.ask[A](reply => f(build(reply)), wait))

  /** Send a request carrying a single-use `Reply[A]` and await its answer within `wait`. */
  def ask[A](
      build: Reply[A] => M,
      wait: WaitPolicy = WaitPolicy.default
  ): A < (Async & Abort[ActorError | Throwable]) =
    ops.ask(build, wait)

  /** Absence means the deadline expired. Closure, failure, and custom errors stay typed. */
  final def tryAsk[A](
      build: Reply[A] => M,
      wait: WaitPolicy = WaitPolicy.default
  ): Maybe[A] < (Async & Abort[ActorError | Throwable]) =
    Abort.run[ActorError | Throwable](ask(build, wait)).map {
      case Result.Failure(ActorError.TimedOut(_)) => Absent
      case result => Abort.get(result).map(Present(_))
    }
end Destination

object Destination:
  /** Single-use reply port whose authoritative completion state is `answer` itself (matching
    * `Mailbox.Port`, closing J214-C8).
    */
  final private class ExternalReply[A](answer: Fiber.Promise[Result[ActorError, A], Any])
      extends Reply[A]:
    def send(value: A): ReplyOutcome < Sync =
      answer.complete(Result.succeed(Result.succeed(value))).map {
        case true => ReplyOutcome.Delivered
        case false => ReplyOutcome.Expired
      }

    def expire(): Unit =
      import kyo.AllowUnsafe.embrace.danger
      val _ =
        answer.unsafe.completeDiscard(Result.succeed(Result.fail(ActorError.DestinationClosed)))

  private def askExternal[M, A](
      admit: M => Unit < (Async & Abort[ActorError | Throwable]),
      build: Reply[A] => M,
      wait: WaitPolicy
  ): A < (Async & Abort[ActorError | Throwable]) =
    Fiber.Promise.init[Result[ActorError, A], Any].map { answer =>
      val port = new ExternalReply[A](answer)
      def runOnce: A < (Async & Abort[ActorError | Throwable]) =
        admit(build(port)).andThen(answer.get).map(Abort.get)

      Sync.ensure[A, ActorError | Throwable, Async](_ => Sync.defer(port.expire())) {
        wait match
          case WaitPolicy.UntilStopped => runOnce
          case WaitPolicy.Within(limit) =>
            ActorClock.current.map(
              _.within[ActorError | Throwable, A](limit, ActorError.TimedOut(limit))(runOnce)
            )
      }
    }

  /** Adapt an `ActorRef[M]`. Delegates `ask` directly so actor request identity, discard on close,
    * and actor termination/failure observation are preserved through `contramap` and forwarding
    * references.
    */
  def fromActor[M](ref: ActorRef[M]): Destination[M] =
    new Destination[M](new DestinationOps[M]:
      def send(message: M): Unit < (Async & Abort[ActorError | Throwable]) = ref.send(message)
      def trySend(message: M): Admission < Sync = ref.trySend(message)
      def ask[A](
          build: Reply[A] => M,
          wait: WaitPolicy
      ): A < (Async & Abort[ActorError | Throwable]) =
        ref.ask(build, wait))

  /** Adapt a one-shot `Reply[M]`. Delivers once; later sends report `Closed` / `DestinationClosed`.
    */
  def fromReply[M](reply: Reply[M]): Destination[M] =
    def admit(message: M): Unit < (Async & Abort[ActorError | Throwable]) =
      reply.send(message).map {
        case ReplyOutcome.Delivered => ()
        case ReplyOutcome.Expired => Abort.fail(ActorError.DestinationClosed)
      }
    new Destination[M](new DestinationOps[M]:
      def send(message: M): Unit < (Async & Abort[ActorError | Throwable]) = admit(message)
      def trySend(message: M): Admission < Sync =
        reply.send(message).map {
          case ReplyOutcome.Delivered => Admission.Accepted
          case ReplyOutcome.Expired => Admission.Closed
        }
      def ask[A](
          build: Reply[A] => M,
          wait: WaitPolicy
      ): A < (Async & Abort[ActorError | Throwable]) =
        askExternal(admit, build, wait))
  end fromReply

  /** Adapt a Kyo `Channel[M]`. Maps channel closure to `Admission.Closed` / `DestinationClosed`. */
  def fromChannel[M](channel: Channel[M]): Destination[M] =
    def admit(message: M): Unit < (Async & Abort[ActorError | Throwable]) =
      Abort.run[Closed](channel.put(message)).map {
        case Result.Success(()) => ()
        case Result.Failure(_) => Abort.fail(ActorError.DestinationClosed)
        case Result.Panic(err) => throw err
      }
    new Destination[M](new DestinationOps[M]:
      def send(message: M): Unit < (Async & Abort[ActorError | Throwable]) = admit(message)
      def trySend(message: M): Admission < Sync =
        Abort.run[Closed](channel.offer(message)).map {
          case Result.Success(true) => Admission.Accepted
          case Result.Success(false) => Admission.Full
          case Result.Failure(_) => Admission.Closed
          case Result.Panic(err) => throw err
        }
      def ask[A](
          build: Reply[A] => M,
          wait: WaitPolicy
      ): A < (Async & Abort[ActorError | Throwable]) =
        askExternal(admit, build, wait))
  end fromChannel

  /** Adapt caller-supplied waiting `send` (`SendOutcome`) and non-waiting `trySend` functions. */
  def from[M](
      send: M => SendOutcome < (Async & Abort[Throwable]),
      trySend: M => Admission < Sync
  ): Destination[M] =
    def admit(message: M): Unit < (Async & Abort[ActorError | Throwable]) =
      send(message).map {
        case SendOutcome.Admitted => ()
        case SendOutcome.Rejected => Abort.fail(ActorError.DestinationClosed)
      }
    val offerFn = trySend
    new Destination[M](new DestinationOps[M]:
      def send(message: M): Unit < (Async & Abort[ActorError | Throwable]) = admit(message)
      def trySend(message: M): Admission < Sync = offerFn(message)
      def ask[A](
          build: Reply[A] => M,
          wait: WaitPolicy
      ): A < (Async & Abort[ActorError | Throwable]) =
        askExternal(admit, build, wait))
  end from
end Destination
