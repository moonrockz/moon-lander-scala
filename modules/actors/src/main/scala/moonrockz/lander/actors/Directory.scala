package moonrockz.lander.actors

/** Two or more distinct actor references sharing one `ActorName`. Constructible only via checked
  * derivation in `NameConflict.fromMatches` (used by `Directory.lookup`).
  */
final class NameConflict[M] private (
    val name: ActorName,
    val refs: Vector[ActorRef[M]]
):
  override def equals(other: Any): Boolean = other match
    case that: NameConflict[?] =>
      this.name == that.name && this.refs.map(_.address).toSet == that.refs.map(_.address).toSet
    case _ => false

  override def hashCode(): Int =
    31 * name.hashCode + refs.map(_.address).toSet.hashCode

  override def toString: String =
    s"NameConflict(${name.value}, ${refs.map(_.address.toString).mkString("[", ", ", "]")})"

object NameConflict:
  private[actors] def fromMatches[M](
      name: ActorName,
      candidates: Vector[ActorRef[M]]
  ): Option[NameConflict[M]] =
    val valid = candidates
      .filter(_.address.name.contains(name))
      .distinctBy(_.address)
      .sortBy(_.address)
    if valid.size >= 2 then Some(new NameConflict(name, valid)) else None

/** Result of looking up an `ActorName` in a typed `Directory[M]`. */
enum Lookup[M]:
  case Missing[M]() extends Lookup[M]
  case Found(ref: ActorRef[M])
  case Ambiguous(conflict: NameConflict[M])

/** Immutable finite set of typed send references keyed by exact `ActorAddress`. Operations produce
  * new values without mutating inputs and never start, stop, cancel, drain, rename, or own actors.
  */
final class Directory[M] private (
    private val members: Map[ActorAddress, ActorRef[M]]
):
  def size: ActorCount = ActorCount.sizeOf(members)
  def isEmpty: Boolean = members.isEmpty
  def nonEmpty: Boolean = members.nonEmpty

  /** Distinct addresses in this directory. Order is not part of the contract. */
  def addresses: Set[ActorAddress] = members.keySet

  /** Resolve the exact member for `address`, including a closed actor, or `None` if absent. */
  def resolve(address: ActorAddress): Option[ActorRef[M]] = members.get(address)

  /** Look up members by exact case-sensitive `ActorName` using only this directory's membership. */
  def lookup(name: ActorName): Lookup[M] =
    val matching = members.valuesIterator
      .filter(_.address.name.contains(name))
      .toVector
    matching match
      case Vector() => Lookup.Missing[M]()
      case Vector(only) => Lookup.Found(only)
      case many =>
        NameConflict.fromMatches(name, many) match
          case Some(conflict) => Lookup.Ambiguous(conflict)
          case None => Lookup.Missing[M]()

  /** Return a new directory containing `ref` under its exact address. */
  def add(ref: ActorRef[M]): Directory[M] =
    new Directory(members.updated(ref.address, ref))

  /** Return a new directory excluding only `ref.address`. Other actors with the same name remain.
    */
  def remove(ref: ActorRef[M]): Directory[M] =
    if members.contains(ref.address) then new Directory(members - ref.address) else this

  /** Return the exact-address union of this directory and `other`. */
  def union(other: Directory[M]): Directory[M] =
    if other.isEmpty then this
    else if this.isEmpty then other
    else new Directory(this.members ++ other.members)

  /** Return this directory without any address present in `other`. */
  def difference(other: Directory[M]): Directory[M] =
    if other.isEmpty || this.isEmpty then this
    else new Directory(this.members -- other.members.keySet)

  /** Same-type directory union operator (`a + b == a.union(b)`). */
  inline def +(other: Directory[M]): Directory[M] = union(other)

  /** Same-type directory difference operator (`a - b == a.difference(b)`). */
  inline def -(other: Directory[M]): Directory[M] = difference(other)

  override def equals(other: Any): Boolean = other match
    case that: Directory[?] => this.members.keySet == that.members.keySet
    case _ => false

  override def hashCode(): Int = members.keySet.hashCode

  override def toString: String =
    s"Directory(${members.keysIterator.map(_.toString).mkString(", ")})"
end Directory

object Directory:
  def empty[M]: Directory[M] = new Directory(Map.empty)
  def of[M](ref: ActorRef[M]): Directory[M] = new Directory(Map(ref.address -> ref))

  given [M]: CanEqual[Directory[M], Directory[M]] = CanEqual.derived
