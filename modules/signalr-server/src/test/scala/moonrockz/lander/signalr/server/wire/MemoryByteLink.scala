package moonrockz.lander.signalr.server.wire

import kyo.*

/** A connection that a test holds the client side of: it sends bytes, reads what the listener
  * wrote, and can stop taking output, as a client that does not read does.
  */
final class MemoryByteLink private (
    private val inbox: AtomicRef[MemoryByteLink.Inbox],
    private val taken: AtomicRef[Vector[Chunk[Byte]]],
    private val gate: AtomicRef[Fiber.Promise[Boolean, Any]],
    private val closedFlag: AtomicBoolean,
    private val readWaits: AtomicInt,
    private val writeWaits: AtomicInt
) extends ByteLink:
  private def offer(item: Maybe[Chunk[Byte]]): Unit < Sync =
    inbox.get.map { state =>
      inbox.compareAndSet(state, state.copy(items = state.items.enqueue(item))).map {
        case true => state.wake.completeUnitDiscard
        case false => offer(item)
      }
    }

  def take: Maybe[Chunk[Byte]] < Async =
    inbox.get.map { state =>
      state.items.dequeueOption match
        // The end of the input stays in the queue, so each later take sees it too.
        case Some((Absent, _)) => Absent
        case Some((head, rest)) =>
          inbox.compareAndSet(state, state.copy(items = rest)).map {
            case true => head
            case false => take
          }
        case None =>
          Fiber.Promise.init[Unit, Any].map { fresh =>
            inbox.compareAndSet(state, state.copy(wake = fresh)).map {
              case true => readWaits.incrementAndGet.andThen(fresh.get).andThen(take)
              case false => take
            }
          }
    }

  /** Wait while the client does not read. Gives `false` once the link is closed. */
  private def writable: Boolean < Async =
    gate.get
      .map { current =>
        // The gate is shared, and a write that waits can be interrupted at its time limit: the
        // masked wait keeps that interrupt from completing the gate itself.
        current.done.map {
          case true => current.uninterruptible.map(_.get)
          case false => writeWaits.incrementAndGet.andThen(current.uninterruptible.map(_.get))
        }
      }
      .map {
        case false => false
        case true => closedFlag.get.map(!_)
      }

  def put(bytes: Chunk[Byte]): Boolean < Async =
    writable.map {
      case true => taken.updateAndGet(_ :+ bytes).andThen(true)
      case false => false
    }

  def flushed: Boolean < Async = writable

  def close: Unit < Async =
    closedFlag.compareAndSet(false, true).map {
      case true => gate.get.map(_.completeDiscard(Result.succeed(false))).andThen(offer(Absent))
      case false => ()
    }

  /** Send bytes to the listener. */
  def send(bytes: Chunk[Byte]): Unit < Sync = offer(Present(bytes))

  /** Send text to the listener as ISO-8859-1 bytes. */
  def send(text: String): Unit < Sync = send(Chunk.from(text.map(_.toByte).toArray))

  /** End the input of the listener, as a client that closes its side does. */
  def endInput: Unit < Sync = offer(Absent)

  /** Stop reading: each later write of the listener waits. */
  def stall: Unit < Sync = Fiber.Promise.init[Boolean, Any].map(gate.set)

  /** Read again: each waiting write goes on. */
  def resume: Unit < Sync = gate.get.map(_.completeDiscard(Result.succeed(true)))

  /** Every byte the listener wrote so far. */
  def output: Chunk[Byte] < Sync = taken.get.map(_.foldLeft(Chunk.empty[Byte])(_.concat(_)))

  /** Number of bytes the listener wrote so far. */
  def outputLength: Long < Sync = taken.get.map(_.foldLeft(0L)(_ + _.length))

  /** True once the listener closed the connection. */
  def isClosed: Boolean < Sync = closedFlag.get

  /** Number of times the listener started to wait for input. A time bound on a read is armed before
    * its read starts, so a test that sees the wait knows that the bound is set.
    */
  def waitsForInput: Int < Sync = readWaits.get

  /** Number of times the listener started to wait for a client that does not read. */
  def waitsForOutput: Int < Sync = writeWaits.get
end MemoryByteLink

object MemoryByteLink:
  final private case class Inbox(
      items: scala.collection.immutable.Queue[Maybe[Chunk[Byte]]],
      wake: Fiber.Promise[Unit, Any]
  )

  /** An open link whose client reads everything. */
  def init: MemoryByteLink < Sync =
    for
      wake <- Fiber.Promise.init[Unit, Any]
      inbox <- AtomicRef.init(Inbox(scala.collection.immutable.Queue.empty, wake))
      taken <- AtomicRef.init(Vector.empty[Chunk[Byte]])
      open <- Fiber.Promise.init[Boolean, Any]
      _ <- open.completeDiscard(Result.succeed(true))
      gate <- AtomicRef.init(open)
      closed <- AtomicBoolean.init(false)
      readWaits <- AtomicInt.init(0)
      writeWaits <- AtomicInt.init(0)
    yield new MemoryByteLink(inbox, taken, gate, closed, readWaits, writeWaits)
end MemoryByteLink
