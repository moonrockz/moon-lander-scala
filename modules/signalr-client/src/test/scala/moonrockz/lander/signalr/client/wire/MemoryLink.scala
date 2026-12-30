package moonrockz.lander.signalr.client.wire

import kyo.*
import moonrockz.lander.signalr.client.Mailbox

/** A connection that a test holds the server side of: it gives the bytes the server sends, reads
  * what the client wrote, and can stop reading, as a server that takes no more bytes does.
  */
final class MemoryLink private (
    inbox: Mailbox[Maybe[Chunk[Byte]]],
    writes: AtomicRef[Vector[Chunk[Byte]]],
    state: AtomicRef[MemoryLink.Flow],
    unblocked: Fiber.Promise[Unit, Any],
    takes: AtomicInt
) extends ClientLink:
  import MemoryLink.Flow

  def take: Maybe[Chunk[Byte]] < Async =
    takes.incrementAndGet.andThen(inbox.take).map {
      // The end of the input stays, so each later take sees it too.
      case Absent => inbox.offer(Absent).andThen(Absent)
      case bytes => bytes
    }

  def put(bytes: Chunk[Byte]): Boolean < Async =
    state.get.map {
      case Flow.Reading => writes.updateAndGet(_ :+ bytes).andThen(true)
      // A write to a server that does not read waits until the link closes, and then fails.
      case Flow.Stalled => unblocked.uninterruptible.map(_.get).andThen(false)
      case Flow.Closed => false
    }

  def flushed: Boolean < Async =
    state.get.map {
      case Flow.Reading => true
      case Flow.Stalled => unblocked.uninterruptible.map(_.get).andThen(false)
      case Flow.Closed => false
    }

  def close: Unit < Sync =
    state.set(Flow.Closed).andThen(unblocked.completeUnitDiscard).andThen(inbox.offer(Absent))

  /** Give the client bytes from the server. */
  def serverSends(bytes: Chunk[Byte]): Unit < Sync = inbox.offer(Present(bytes))

  /** End the connection from the side of the server, with no Close frame. */
  def serverDrops: Unit < Sync = inbox.offer(Absent)

  /** Make each later write wait, as a server that stopped reading does. */
  def stall: Unit < Sync = state.set(Flow.Stalled)

  /** True once the client closed the link. */
  def isClosed: Boolean < Sync = state.get.map(_ == Flow.Closed)

  /** Number of reads that the client started. */
  def takeCount: Int < Sync = takes.get

  /** Each write of the client, oldest first. */
  def written: Vector[Chunk[Byte]] < Sync = writes.get
end MemoryLink

object MemoryLink:
  enum Flow derives CanEqual:
    case Reading, Stalled, Closed

  def init: MemoryLink < Sync =
    for
      inbox <- Mailbox.init[Maybe[Chunk[Byte]]]
      writes <- AtomicRef.init(Vector.empty[Chunk[Byte]])
      state <- AtomicRef.init[Flow](Flow.Reading)
      unblocked <- Fiber.Promise.init[Unit, Any]
      takes <- AtomicInt.init(0)
    yield new MemoryLink(inbox, writes, state, unblocked, takes)
