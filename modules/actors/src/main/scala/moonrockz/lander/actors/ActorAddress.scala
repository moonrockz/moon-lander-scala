package moonrockz.lander.actors

import java.util.concurrent.atomic.AtomicLong

private[actors] opaque type AddressSequence = Long
private[actors] object AddressSequence:
  private val counter = new AtomicLong(0L)
  def next(): AddressSequence = counter.incrementAndGet()
  extension (seq: AddressSequence)
    def value: Long = seq
    def compareTo(other: AddressSequence): Int = java.lang.Long.compare(seq, other)

/** Opaque, immutable, process-unique identity for one actor lifetime. Holding an address grants no
  * send or lifecycle authority, and its string representation is diagnostic only.
  */
final class ActorAddress private (
    private[actors] val id: AddressSequence,
    val name: Option[ActorName]
) derives CanEqual:
  override def equals(other: Any): Boolean = other match
    case that: ActorAddress => this.id.value == that.id.value
    case _ => false

  override def hashCode(): Int = java.lang.Long.hashCode(id.value)

  override def toString: String =
    name.fold(s"actor#${id.value}")(n => s"actor#${id.value}(${n.value})")

object ActorAddress:
  private[actors] given Ordering[ActorAddress] = (a, b) => a.id.compareTo(b.id)

  private[actors] def next(name: Option[ActorName] = None): ActorAddress =
    new ActorAddress(AddressSequence.next(), name)
