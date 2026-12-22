package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.eventing.*
import moonrockz.lander.mediator.*

/** Supply empty, isolated stores for each invocation. No implementation hooks are needed. */
abstract class EventingContract
    extends Test[Async]
    with StreamCases
    with ProjectionCases
    with HostingCases
    with MediatorCases:
  def newStore: EventStore < Async
  def newCheckpoints: CheckpointStore < Async

  private[tck] def check(body: Unit < (Async & Scope & Abort[Any]))(using
      AssertScope
  ): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))
  private[tck] def gate = Fiber.Promise.init[Unit, Any]
  private[tck] val stream = StreamId.parse("order-99").getOrElse(sys.error("stream"))
  private[tck] val projection = ProjectionName.parse("shipping").getOrElse(sys.error("projection"))
  private[tck] val kind = EventType.parse("placed").getOrElse(sys.error("type"))
  private val content =
    ContentType.parse("application/octet-stream").getOrElse(sys.error("content"))
  private[tck] given codec: EventCodec[Int] = EventCodec.instance(
    n => Result.succeed(EncodedEvent(kind, payload = Payload.Binary(Chunk(n.toByte), content))),
    (t, p) =>
      p match
        case Payload.Binary(bytes, _) if t == kind && bytes.size == 1 =>
          Result.succeed(bytes(0).toInt)
        case _ => Result.fail(CodecError.MalformedPayload(t, "bad order"))
  )
  private[tck] val decide = Decider[Int, Int, Int, String](
    0,
    (n, _) =>
      if n < 0 then Result.fail("negative") else Result.succeed(Chunk.from(Vector.fill(n)(1))),
    _ + _,
    _ >= 3
  )
  private[tck] def ids = AtomicRef.init(0).map { ref =>
    IdGenerator(
      ref.updateAndGet(_ + 1).map(n => EventId.parse(s"event-$n").getOrElse(sys.error("id")))
    )
  }
  private[tck] def runner(store: EventStore) = ids.map(gen => DeciderRunner(store, decide, gen))

  "J2.4.place R105 all rows are durable before notification two fails" in check {
    for
      store <- newStore
      run <- runner(store)
      seen <- AtomicRef.init(Vector.empty[Int])
      topic = Mediator.topic[Unit, StoredEvent[Int], EventStoreError] { (_, event) =>
        store.readStream(stream).map(rows => seen.updateAndGet(_ :+ rows.size)).map { _ =>
          if event.streamVersion.toLong == 2 then Abort.fail(EventStoreError.StorageError("secret"))
          else ()
        }
      }
      sender = EventBridge.sender[Unit, Int, Int, Int, String](
        run,
        publisher = EventPublisher.perEvent(topic)
      )
      result <- Abort.run[SendError | MediatorError](sender.send((), StreamCommand(stream, 3)))
      observed <- seen.get
      rows <- store.readStream(stream)
    yield
      assert(observed == Vector(3, 3))
      assert(rows.size == 3)
      result match
        case Result.Failure(f: PostCommitFailure) =>
          assert(f.streamId == stream && f.lastVersion.toLong == 3)
          assert(f.position.index == 1 && f.position.count == 3)
          assert(!f.toString.contains("secret"))
        case _ => fail("missing post-commit failure")
  }
end EventingContract
