package moonrockz.lander.signalr

import kyo.Result

/** Typed descriptor of a server-side hub method callable by clients. */
final case class HubMethod[A, R] private (
    name: MethodName,
    kind: CallKind,
    arguments: Arguments[A],
    result: Codec[R]
)

object HubMethod:
  /** Declare a single-result hub method (use `Codec.unit` for void methods). */
  def call[A, R](name: MethodName, arguments: Arguments[A], result: Codec[R]): HubMethod[A, R] =
    HubMethod(name, CallKind.Single, arguments, result)

  /** Declare a server-to-client streaming hub method yielding items of type `R`. */
  def stream[A, R](name: MethodName, arguments: Arguments[A], item: Codec[R]): HubMethod[A, R] =
    HubMethod(name, CallKind.Stream, arguments, item)

/** A single-result hub method that also takes one upload stream of `U` from the client. `method` is
  * the method as a hub binds it; its handler reads the items of the stream. Only
  * `UploadMethod.call` makes one, so `method` is never a method that answers with a stream.
  */
final class UploadMethod[A, U, R] private (val method: HubMethod[A, R], val item: Codec[U]):
  def name: MethodName = method.name

object UploadMethod:
  /** Declare a single-result hub method with one upload stream of `U`. */
  def call[A, U, R](
      name: MethodName,
      arguments: Arguments[A],
      item: Codec[U],
      result: Codec[R]
  ): UploadMethod[A, U, R] =
    new UploadMethod(HubMethod.call(name, arguments, result), item)

/** Typed descriptor of a fire-and-forget client method invoked by the hub. */
final case class ClientMethod[A](
    name: MethodName,
    arguments: Arguments[A]
)

/** Typed descriptor of a client method invoked by the hub that returns a typed result `R`. */
final case class ClientCall[A, R](
    name: MethodName,
    arguments: Arguments[A],
    result: Codec[R]
)

/** Metadata of a declared method in a `HubContract`. */
final case class MethodInfo(
    name: MethodName,
    kind: CallKind,
    parameters: Int
) derives CanEqual

/** Error raised when declaring duplicate method names in a `HubContract`. */
enum ContractError derives CanEqual:
  case DuplicateHubMethod(name: MethodName)
  case DuplicateClientMethod(name: MethodName)

  /** Human-readable error text. */
  def message: String = this match
    case DuplicateHubMethod(name) => s"The contract already has the hub method '${name.value}'."
    case DuplicateClientMethod(name) =>
      s"The contract already has the client method '${name.value}'."

/** Immutable typed hub contract declaring hub methods and client methods.
  *
  * Method names are unique per direction and case-sensitive (`send` and `Send` are distinct).
  */
final case class HubContract private (
    name: HubName,
    hubMethods: Vector[MethodInfo],
    clientMethods: Vector[MethodInfo]
) derives CanEqual:
  /** Register a hub method, failing with `DuplicateHubMethod` if its exact name already exists. */
  def server[A, R](method: HubMethod[A, R]): Result[ContractError, HubContract] =
    if hubMethods.exists(_.name == method.name) then
      Result.fail(ContractError.DuplicateHubMethod(method.name))
    else
      Result.succeed(
        copy(hubMethods =
          hubMethods :+ MethodInfo(method.name, method.kind, method.arguments.count)
        )
      )

  /** Register a fire-and-forget client method. */
  def client[A](method: ClientMethod[A]): Result[ContractError, HubContract] =
    if clientMethods.exists(_.name == method.name) then
      Result.fail(ContractError.DuplicateClientMethod(method.name))
    else
      Result.succeed(
        copy(clientMethods =
          clientMethods :+ MethodInfo(method.name, CallKind.Single, method.arguments.count)
        )
      )

  /** Register a client method returning a result (shares the client-method namespace). */
  def clientCall[A, R](call: ClientCall[A, R]): Result[ContractError, HubContract] =
    client(ClientMethod(call.name, call.arguments))

  /** Verify an incoming `Call` against this contract, returning ASP.NET Core-compatible error text
    * for unknown methods or mismatched streaming/non-streaming invocation kinds.
    */
  def checkCall(call: Call): Result[String, MethodInfo] =
    hubMethods.find(_.name == call.target) match
      case None => Result.fail(s"Unknown hub method '${call.target.value}'")
      case Some(info) =>
        (info.kind, call.kind) match
          case (CallKind.Stream, CallKind.Single) =>
            Result.fail(
              s"The client attempted to invoke the streaming '${info.name.value}' method with a non-streaming invocation."
            )
          case (CallKind.Single, CallKind.Stream) =>
            Result.fail(
              s"The client attempted to invoke the non-streaming '${info.name.value}' method with a streaming invocation."
            )
          case _ => Result.succeed(info)
end HubContract

object HubContract:
  /** Create an empty `HubContract` for `name`. */
  def create(name: HubName): HubContract =
    HubContract(name, Vector.empty, Vector.empty)
