package moonrockz.lander.hubs

import kyo.*
import moonrockz.lander.signalr.*

/** Failure raised by a hub handler or dispatch boundary.
  *
  * `HubError` carries an intentional client-safe message delivered even when `detailedErrors` is
  * disabled; `Unexpected` carries internal details redacted to a generic message by default.
  */
enum HubFailure derives CanEqual:
  case HubError(clientMessage: String)
  case Unexpected(detail: String)

/** Error raised when a hub invokes a client method expecting a result and fails.
  *
  * A text that the client sent holds `[REDACTED]` in place of each secret of its connection: the
  * message of `ClientFailed`, and the text of the value in the codec error of `DecodeFailed`. The
  * `cause` of a `CodecError.Rejected` is dropped when its text holds a secret. A result codec that
  * throws gives `ClientFailed` with the text of its error.
  */
enum ClientCallError derives CanEqual:
  case Disconnected(connectionId: ConnectionId)
  case ClientFailed(errorMessage: String)
  case DecodeFailed(error: CodecError)

/** Effectful operations backing a `HubContext`, supplied by `HubRuntime` or `Recorder`. */
trait Backend:
  /** Send a non-blocking client method invocation to `target`. */
  def send(target: Target, method: MethodName, arguments: Vector[HubValue]): Unit < Async

  /** Invoke a client method on one connection, await its `Outcome`, and read it with `read`.
    *
    * The backend runs `read`, because only the backend can hold secrets of that connection. A
    * backend that holds them replaces each one in a `DecodeFailed` or a `ClientFailed` that `read`
    * gives, so a value that does not decode cannot carry a token into the error of a handler.
    */
  def invoke[R](
      connectionId: ConnectionId,
      method: MethodName,
      arguments: Vector[HubValue]
  )(read: Outcome => R < Abort[ClientCallError]): R < (Async & Abort[ClientCallError])

  /** Add `connectionId` to `group`. */
  def join(connectionId: ConnectionId, group: GroupName): Unit < Async

  /** Remove `connectionId` from `group`. */
  def leave(connectionId: ConnectionId, group: GroupName): Unit < Async

  /** Read the next uploaded item from `streamId` with `read`, or give `None` at clean stream end.
    *
    * The backend runs `read` for the same reason as in `invoke`: a backend that holds secrets of
    * the connection replaces each one in a failure that `read` gives.
    */
  def readUpload[A](streamId: StreamId)(
      read: HubValue => A < Abort[HubFailure]
  ): Option[A] < (Async & Abort[HubFailure])
end Backend

private[hubs] object Decoding:
  /** Decode `value`, and give a codec that throws as a panic result, so each caller turns it into a
    * typed failure whose text the backend can redact.
    */
  def run[A](codec: Codec[A], value: HubValue, path: ValuePath): Result[CodecError, A] =
    try codec.decode(value, path)
    catch case scala.util.control.NonFatal(error) => Result.panic(error)

  /** The text of an error of a codec: its message, or its type when it has none. */
  def describe(error: Throwable): String =
    Option(error.getMessage).getOrElse(error.getClass.getName)

/** Target paired with a `Backend` for sending typed client method calls. */
final class ClientProxy(val target: Target, private val backend: Backend):
  /** Send a typed client method invocation to every connection in `target`. */
  def send[A](method: ClientMethod[A], arguments: A): Unit < (Async & Abort[HubFailure]) =
    method.arguments.encode(arguments) match
      case Result.Success(encoded) => backend.send(target, method.name, encoded)
      case Result.Failure(err) => Abort.fail(HubFailure.Unexpected(err.message))
      case Result.Panic(ex) =>
        Abort.fail(HubFailure.Unexpected(Option(ex.getMessage).getOrElse("encode panic")))

/** Single-connection client proxy supporting both fire-and-forget sends and typed result calls. */
final class SingleClient(
    val connectionId: ConnectionId,
    private val proxy: ClientProxy,
    private val backend: Backend
):
  /** Underlying `Target` value for inspection in tests. */
  def target: Target = proxy.target

  /** Send a non-blocking client method invocation to this connection. */
  def send[A](method: ClientMethod[A], arguments: A): Unit < (Async & Abort[HubFailure]) =
    proxy.send(method, arguments)

  /** Invoke a client method on this connection and await its typed result. */
  def invoke[A, R](call: ClientCall[A, R], arguments: A): R < (Async & Abort[ClientCallError]) =
    call.arguments.encode(arguments) match
      case Result.Failure(err) => Abort.fail(ClientCallError.DecodeFailed(err))
      case Result.Panic(ex) =>
        Abort.fail(ClientCallError.ClientFailed(Option(ex.getMessage).getOrElse("encode panic")))
      case Result.Success(encoded) =>
        backend.invoke(connectionId, call.name, encoded) {
          case Outcome.Error(msg) => Abort.fail(ClientCallError.ClientFailed(msg))
          case Outcome.NoResult => decodeResult(call.result, HubValue.Null)
          case Outcome.Result(v) => decodeResult(call.result, v)
        }

  private def decodeResult[R](codec: Codec[R], hv: HubValue): R < Abort[ClientCallError] =
    Decoding.run(codec, hv, ValuePath.named("result")) match
      case Result.Success(r) => r
      case Result.Failure(err) => Abort.fail(ClientCallError.DecodeFailed(err))
      case Result.Panic(ex) => Abort.fail(ClientCallError.ClientFailed(Decoding.describe(ex)))
end SingleClient

/** Hub-wide client addressing entry point (usable inside or outside hub handlers). */
final class Clients(private val backend: Backend):
  /** Proxy for an arbitrary explicit `Target`. */
  def target(t: Target): ClientProxy = new ClientProxy(t, backend)

  /** Every open connection. */
  def all: ClientProxy = target(Target.All)

  /** Every open connection except `excluded`. */
  def allExcept(excluded: Vector[ConnectionId]): ClientProxy = target(Target.AllExcept(excluded))

  /** A single connection supporting typed result calls. */
  def client(id: ConnectionId): SingleClient =
    new SingleClient(id, target(Target.Connections(Vector(id))), backend)

  /** Multiple explicit connections. */
  def clients(ids: Vector[ConnectionId]): ClientProxy = target(Target.Connections(ids))

  /** Every connection in `group`. */
  def group(group: GroupName): ClientProxy = target(Target.Groups(Vector(group)))

  /** Every connection in any of `groups` (deduplicated). */
  def groups(groups: Vector[GroupName]): ClientProxy = target(Target.Groups(groups))

  /** Every connection in `group` except `excluded`. */
  def groupExcept(group: GroupName, excluded: Vector[ConnectionId]): ClientProxy =
    target(Target.GroupExcept(group, excluded))

  /** Every open connection belonging to `user`. */
  def user(user: UserId): ClientProxy = target(Target.Users(Vector(user)))

  /** Every open connection belonging to any of `users` (deduplicated). */
  def users(users: Vector[UserId]): ClientProxy = target(Target.Users(users))
end Clients

/** Caller-aware client addressing inside a hub handler. */
final class CallerClients(
    private val callerId: ConnectionId,
    val any: Clients,
    private val backend: Backend
):
  /** Every open connection. */
  def all: ClientProxy = any.all

  /** The connection that initiated the current call. */
  def caller: SingleClient =
    new SingleClient(callerId, any.target(Target.Caller(callerId)), backend)

  /** Every open connection except the caller. */
  def others: ClientProxy = any.target(Target.Others(callerId))

  /** Every connection in `group` except the caller. */
  def othersInGroup(group: GroupName): ClientProxy =
    any.target(Target.OthersInGroup(group, callerId))

  /** A single connection by ID. */
  def client(id: ConnectionId): SingleClient = any.client(id)

  /** Every connection in `group`. */
  def group(group: GroupName): ClientProxy = any.group(group)

  /** Every connection belonging to `user`. */
  def user(user: UserId): ClientProxy = any.user(user)
end CallerClients

/** Group membership manager for adding and removing connections. */
final class GroupManager(private val backend: Backend):
  /** Add `connectionId` to `group`. */
  def add(connectionId: ConnectionId, group: GroupName): Unit < Async =
    backend.join(connectionId, group)

  /** Remove `connectionId` from `group` (no-op if not a member). */
  def remove(connectionId: ConnectionId, group: GroupName): Unit < Async =
    backend.leave(connectionId, group)

/** Context supplied to hub lifecycle and method handlers for one connection call. */
final class HubContext(
    val connectionId: ConnectionId,
    val identity: Identity,
    private val backend: Backend,
    val uploads: Vector[StreamId] = Vector.empty
):
  /** Authenticated user ID of the caller, if present. */
  def userId: Option[UserId] = identity.userId

  /** Caller-aware client addressing proxy. */
  def clients: CallerClients =
    new CallerClients(connectionId, new Clients(backend), backend)

  /** Hub group manager. */
  def groups: GroupManager = new GroupManager(backend)

  /** Read and decode the next item from an upload stream, or `None` when the stream ends. */
  def readUpload[T](
      streamId: StreamId,
      itemCodec: Codec[T]
  ): Option[T] < (Async & Abort[HubFailure]) =
    backend.readUpload(streamId) { hv =>
      Decoding.run(itemCodec, hv, ValuePath.named("item")) match
        case Result.Success(v) => v
        case Result.Failure(err) => Abort.fail(HubFailure.HubError(err.message))
        case Result.Panic(ex) => Abort.fail(HubFailure.Unexpected(Decoding.describe(ex)))
    }
end HubContext

/** Recorded hub-to-client message captured by `Recorder`. */
final case class Sent(
    target: Target,
    method: MethodName,
    arguments: Vector[HubValue]
) derives CanEqual

/** Recorded group membership change captured by `Recorder`. */
enum GroupChange derives CanEqual:
  case Added(connectionId: ConnectionId, group: GroupName)
  case Removed(connectionId: ConnectionId, group: GroupName)

/** Zero-network unit-test harness capturing targets, sends, and group mutations while replaying
  * canned client call outcomes and upload streams.
  */
final class Recorder private (
    private val sentRef: AtomicRef[Vector[Sent]],
    private val groupsRef: AtomicRef[Vector[GroupChange]],
    private val invokeRef: AtomicRef[List[Either[ClientCallError, Outcome]]],
    private val uploadsRef: AtomicRef[Map[StreamId, (List[HubValue], Option[String])]]
):
  private val backend: Backend = new Backend:
    def send(target: Target, method: MethodName, arguments: Vector[HubValue]): Unit < Async =
      KeepAliveLoop.updateRef(sentRef)(_ :+ Sent(target, method, arguments))

    // A recorder holds no secret, so `read` runs on the canned outcome as it is.
    def invoke[R](
        connectionId: ConnectionId,
        method: MethodName,
        arguments: Vector[HubValue]
    )(read: Outcome => R < Abort[ClientCallError]): R < (Async & Abort[ClientCallError]) =
      KeepAliveLoop
        .updateRef(sentRef)(_ :+ Sent(Target.Connections(Vector(connectionId)), method, arguments))
        .andThen {
          KeepAliveLoop.modifyRef(invokeRef) {
            case head :: tail => (tail, head)
            case Nil => (Nil, Left(ClientCallError.Disconnected(connectionId)))
          }
        }
        .map {
          case Right(outcome) => read(outcome)
          case Left(err) => Abort.fail(err)
        }

    def join(connectionId: ConnectionId, group: GroupName): Unit < Async =
      KeepAliveLoop.updateRef(groupsRef)(_ :+ GroupChange.Added(connectionId, group))

    def leave(connectionId: ConnectionId, group: GroupName): Unit < Async =
      KeepAliveLoop.updateRef(groupsRef)(_ :+ GroupChange.Removed(connectionId, group))

    def readUpload[A](streamId: StreamId)(
        read: HubValue => A < Abort[HubFailure]
    ): Option[A] < (Async & Abort[HubFailure]) =
      KeepAliveLoop
        .modifyRef(uploadsRef) { map =>
          map.get(streamId) match
            case Some((head :: tail, errOpt)) =>
              (map.updated(streamId, (tail, errOpt)), Right(Some(head)))
            // The end stays, so a second read does not look like a read of another stream.
            case Some((Nil, Some(errMsg))) =>
              (map, Left(HubFailure.HubError(errMsg)))
            case Some((Nil, None)) =>
              (map, Right(None))
            // As in the runtime: a clean end here would pass for a whole upload.
            case None =>
              (map, Left(HubFailure.HubError(HubRuntime.noUploadStream(streamId))))
        }
        .map {
          // A recorder holds no secret, so `read` runs on the canned item as it is.
          case Right(Some(item)) => read(item).map(Some(_))
          case Right(None) => None
          case Left(err) => Abort.fail(err)
        }

  /** Build a `HubContext` wired to this recorder with no open network connections. */
  def context(
      connectionId: ConnectionId,
      identity: Identity = Identity.Anonymous,
      uploads: Vector[StreamId] = Vector.empty
  ): HubContext =
    new HubContext(connectionId, identity, backend, uploads)

  /** Snapshot of all recorded outgoing client calls in send order. */
  def sent: Vector[Sent] < Sync = sentRef.get

  /** Snapshot of all recorded group additions and removals in order. */
  def groupChanges: Vector[GroupChange] < Sync = groupsRef.get
end Recorder

object Recorder:
  /** Initialize a fresh `Recorder` with optional canned `SingleClient.invoke` results and upload
    * streams.
    */
  def init(
      invokeResults: Vector[Either[ClientCallError, Outcome]] = Vector.empty,
      uploads: Map[StreamId, (Vector[HubValue], Option[String])] = Map.empty
  ): Recorder < Sync =
    for
      sentRef <- AtomicRef.init(Vector.empty[Sent])
      groupsRef <- AtomicRef.init(Vector.empty[GroupChange])
      invokeRef <- AtomicRef.init(invokeResults.toList)
      uploadsRef <- AtomicRef.init(uploads.map { case (k, (vs, err)) => k -> (vs.toList, err) })
    yield new Recorder(sentRef, groupsRef, invokeRef, uploadsRef)
