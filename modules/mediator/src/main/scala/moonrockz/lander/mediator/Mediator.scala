package moonrockz.lander.mediator

import kyo.*

/** Immediate values, suspended work and typed application or mediator errors share one API. */
type Dispatch[E, A] = A < (Async & Abort[E | MediatorError])

/** A contextual request handler. Provide a given instance to bind a sender by signature. */
trait Handler[C, Q, R, E]:
  /** Process one request using the context supplied to send. */
  def handle(context: C, request: Q): Dispatch[E, R]

/** One handler selected at construction. */
trait Sender[C, Q, R, E]:
  /** Attach an inner step without changing this sender. */
  def use(step: Middleware[C, Q, R, E]): Sender[C, Q, R, E]

  /** Run the pipeline with this call's context. */
  def send(context: C, request: Q): Dispatch[E, R]

/** An immutable nonempty group of subscribers. Middleware surrounds the entire publish. */
trait Topic[C, A, E]:
  /** Append a handler in registration order. */
  def add(handler: (C, A) => Dispatch[E, Unit]): Topic[C, A, E]

  /** Attach an inner step without changing this topic. */
  def use(step: Middleware[C, A, Unit, E]): Topic[C, A, E]

  /** Await each subscriber in registration order, collecting all failures. */
  def publish(context: C, event: A): Dispatch[E, Unit]

  /** Allow every subscriber to overlap and await all outcomes in registration order. */
  def publishConcurrent(context: C, event: A): Dispatch[E, Unit]

/** Public construction boundary for implementations of the typed mediator contract. */
trait Mediator:
  /** Bind a single request handler without a runtime registry. */
  def sender[C, Q, R, E](handler: (C, Q) => Dispatch[E, R]): Sender[C, Q, R, E]

  /** Resolve one handler at compile time. Missing or ambiguous handlers are compile errors. */
  inline def bind[C, Q, R, E](using handler: Handler[C, Q, R, E]): Sender[C, Q, R, E] =
    sender[C, Q, R, E](handler.handle)

  /** Start a fresh outer pipeline around an existing sender, including all its middleware. */
  final def wrapSender[C, Q, R, E](original: Sender[C, Q, R, E]): Sender[C, Q, R, E] =
    sender[C, Q, R, E](original.send)

  /** Enclose an existing sequential publication. Both modes pass its error through until add makes
    * the entire publication the first subscriber of a new group.
    */
  final def wrapTopic[C, A, E](original: Topic[C, A, E])(using
      ConcreteTag[E | MediatorError]
  ): Topic[C, A, E] = Mediator.Wrapped(this, original, Vector.empty)

  /** Bind the first subscriber. Type evidence identifies application aborts during fan-out. */
  def topic[C, A, E](handler: (C, A) => Dispatch[E, Unit])(using
      ConcreteTag[E | MediatorError]
  ): Topic[C, A, E]
end Mediator

/** In-process implementation for the Kyo runtime. */
object Mediator extends Mediator:
  def sender[C, Q, R, E](handler: (C, Q) => Dispatch[E, R]): Sender[C, Q, R, E] =
    Direct(handler, Vector.empty)

  def topic[C, A, E](handler: (C, A) => Dispatch[E, Unit])(using
      ConcreteTag[E | MediatorError]
  ): Topic[C, A, E] =
    Subscribers(Vector(handler), Vector.empty)

  private def run[C, Q, R, E](steps: Vector[Middleware[C, Q, R, E]], ctx: C, input: Q)(
      handler: (C, Q) => Dispatch[E, R]
  ): Dispatch[E, R] =
    def loop(index: Int, value: Q): Dispatch[E, R] = Sync.defer {
      if index == steps.size then handler(ctx, value)
      else steps(index)(ctx, value, next => loop(index + 1, next))
    }
    loop(0, input)

  final private case class Direct[C, Q, R, E](
      handler: (C, Q) => Dispatch[E, R],
      steps: Vector[Middleware[C, Q, R, E]]
  ) extends Sender[C, Q, R, E]:
    def use(step: Middleware[C, Q, R, E]) = copy(steps = steps :+ step)
    def send(context: C, request: Q) = run(steps, context, request)(handler)

  // A wrapper has no independent subscribers. First add transfers the outer layers to an
  // ordinary topic so a handler can never be stored here and silently ignored.
  final private case class Wrapped[C, A, E](
      owner: Mediator,
      original: Topic[C, A, E],
      steps: Vector[Middleware[C, A, Unit, E]]
  )(using ConcreteTag[E | MediatorError])
      extends Topic[C, A, E]:
    def use(step: Middleware[C, A, Unit, E]) = copy(steps = steps :+ step)
    def publish(context: C, event: A) = run(steps, context, event)(original.publish)
    def publishConcurrent(context: C, event: A) = publish(context, event)
    def add(handler: (C, A) => Dispatch[E, Unit]) =
      val group = owner.topic[C, A, E](original.publish).add(handler)
      steps.foldLeft(group)(_.use(_))

  final private case class Subscribers[C, A, E](
      handlers: Vector[(C, A) => Dispatch[E, Unit]],
      steps: Vector[Middleware[C, A, Unit, E]]
  )(using ConcreteTag[E | MediatorError])
      extends Topic[C, A, E]:
    def add(handler: (C, A) => Dispatch[E, Unit]) = copy(handlers = handlers :+ handler)
    def use(step: Middleware[C, A, Unit, E]) = copy(steps = steps :+ step)
    def publish(context: C, event: A) = deliver(context, event, 1)
    def publishConcurrent(context: C, event: A) = deliver(context, event, handlers.size)

    private def deliver(context: C, event: A, concurrency: Int): Dispatch[E, Unit] =
      run(steps, context, event) { (ctx, value) =>
        // Kyo uses a sequential traversal at concurrency 1. Capture within each slot so
        // an abort or defect cannot short-circuit its siblings.
        Async
          .foreach(handlers, concurrency) { handle =>
            Abort.run[E | MediatorError](Sync.defer(handle(ctx, value)))
          }
          .map { outcomes =>
            PublishReport.from(outcomes) match
              case Absent => ()
              case Present(report) => Abort.fail(MediatorError.PublishFailed(report))
          }
      }
  end Subscribers
end Mediator
