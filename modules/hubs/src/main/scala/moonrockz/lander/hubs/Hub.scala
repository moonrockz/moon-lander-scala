package moonrockz.lander.hubs

import kyo.{Hub as _, *}
import moonrockz.lander.signalr.*

/** Error raised when binding handlers to a `HubContract`. */
enum BindError derives CanEqual:
  case MissingHandlers(methods: Vector[MethodName])
  case NotInContract(method: MethodName)
  case DuplicateHandler(method: MethodName)

  /** The contract and the method that is bound take another number of upload streams. */
  case OtherUploads(method: MethodName, contract: UploadStreams, bound: UploadStreams)

  /** Human-readable error message naming the affected method(s). */
  def message: String = this match
    case MissingHandlers(methods) =>
      s"These hub methods have no handler: ${methods.map(_.value).mkString(", ")}"
    case NotInContract(method) =>
      s"The contract has no hub method '${method.value}' of this kind."
    case DuplicateHandler(method) =>
      s"The hub method '${method.value}' already has a handler."
    case OtherUploads(method, contract, bound) =>
      s"The hub method '${method.value}' takes ${contract.count} upload stream(s) in the " +
        s"contract and ${bound.count} where it is bound."
end BindError

private[hubs] enum BoundHandler:
  case Single(run: (HubContext, Call) => Option[HubValue] < (Async & Abort[HubFailure]))
  case Stream(
      run: (
          HubContext,
          Call,
          HubValue => Unit < (Async & Abort[HubFailure])
      ) => Unit < (Async & Abort[HubFailure])
  )

final private[hubs] case class MethodBinding(
    policy: Identity => Boolean,
    handler: BoundHandler
)

/** Immutable builder that binds typed Kyo handlers to every hub method declared in a `HubContract`.
  */
final class HubBuilder private[hubs] (
    private val contract: HubContract,
    private val bindings: Map[MethodName, MethodBinding],
    private val connectedHandler: HubContext => Unit < (Async & Abort[HubFailure]),
    private val disconnectedHandler: (HubContext, DisconnectCause) => Unit < Async
):
  private def addBinding(
      name: MethodName,
      kind: CallKind,
      uploads: UploadStreams,
      binding: MethodBinding
  ): Result[BindError, HubBuilder] =
    contract.hubMethods.find(m => m.name == name && m.kind == kind) match
      case None => Result.fail(BindError.NotInContract(name))
      // The runtime goes by the contract. A handler bound for another number would be refused
      // on each call, or would start with no stream to read.
      case Some(declared) if declared.uploads != uploads =>
        Result.fail(BindError.OtherUploads(name, declared.uploads, uploads))
      case Some(_) if bindings.contains(name) => Result.fail(BindError.DuplicateHandler(name))
      case Some(_) =>
        Result.succeed(
          new HubBuilder(
            contract,
            bindings.updated(name, binding),
            connectedHandler,
            disconnectedHandler
          )
        )

  /** Bind a single-result hub method with optional authorization `policy`. */
  def on[A, R](
      method: HubMethod[A, R],
      policy: Identity => Boolean = _ => true
  )(handler: (HubContext, A) => R < (Async & Abort[HubFailure])): Result[BindError, HubBuilder] =
    addBinding(
      method.name,
      CallKind.Single,
      method.uploads,
      MethodBinding(
        policy,
        BoundHandler.Single { (ctx, call) =>
          Hub.decodeArguments(method.arguments, call).flatMap { args =>
            handler(ctx, args).map { result =>
              if method.result.hasNoResult then None
              else
                method.result.encode(result) match
                  case Result.Success(hv) => Some(hv)
                  case Result.Failure(err) => Abort.fail(HubFailure.Unexpected(err.message))
                  case Result.Panic(ex) =>
                    Abort.fail(
                      HubFailure.Unexpected(Option(ex.getMessage).getOrElse("encode panic"))
                    )
            }
          }
        }
      )
    )

  /** Bind a server-streaming hub method with optional authorization `policy`. */
  def onStream[A, R](
      method: HubMethod[A, R],
      policy: Identity => Boolean = _ => true
  )(
      handler: (
          HubContext,
          A,
          R => Unit < (Async & Abort[HubFailure])
      ) => Unit < (Async & Abort[HubFailure])
  ): Result[BindError, HubBuilder] =
    addBinding(
      method.name,
      CallKind.Stream,
      method.uploads,
      MethodBinding(
        policy,
        BoundHandler.Stream { (ctx, call, emitWire) =>
          Hub.decodeArguments(method.arguments, call).flatMap { args =>
            handler(
              ctx,
              args,
              item =>
                method.result.encode(item) match
                  case Result.Success(hv) => emitWire(hv)
                  case Result.Failure(err) => Abort.fail(HubFailure.Unexpected(err.message))
                  case Result.Panic(ex) =>
                    Abort.fail(
                      HubFailure.Unexpected(Option(ex.getMessage).getOrElse("encode panic"))
                    )
            )
          }
        }
      )
    )

  /** Register the connect handler run after handshake and before any hub method. */
  def onConnected(handler: HubContext => Unit < (Async & Abort[HubFailure])): HubBuilder =
    new HubBuilder(contract, bindings, handler, disconnectedHandler)

  /** Register the disconnect handler run once after a connected session ends. */
  def onDisconnected(handler: (HubContext, DisconnectCause) => Unit < Async): HubBuilder =
    new HubBuilder(contract, bindings, connectedHandler, handler)

  /** Finalize the `Hub`, failing with `BindError.MissingHandlers` if any hub method is unbound. */
  def build: Result[BindError, Hub] =
    val missing = contract.hubMethods.filterNot(m => bindings.contains(m.name)).map(_.name)
    if missing.nonEmpty then Result.fail(BindError.MissingHandlers(missing))
    else Result.succeed(new Hub(contract, bindings, connectedHandler, disconnectedHandler))
end HubBuilder

/** Compiled immutable SignalR hub pairing a `HubContract` with complete typed Kyo handlers. */
final class Hub private[hubs] (
    val contract: HubContract,
    private val bindings: Map[MethodName, MethodBinding],
    private val connectedHandler: HubContext => Unit < (Async & Abort[HubFailure]),
    private val disconnectedHandler: (HubContext, DisconnectCause) => Unit < Async
):
  private def resolveHandler(
      ctx: HubContext,
      call: Call
  ): BoundHandler < Abort[HubFailure] =
    contract.checkCall(call) match
      case Result.Failure(msg) => Abort.fail(HubFailure.HubError(msg))
      case Result.Panic(ex) =>
        Abort.fail(HubFailure.Unexpected(Option(ex.getMessage).getOrElse("contract check panic")))
      case Result.Success(_) =>
        bindings.get(call.target) match
          case None => Abort.fail(HubFailure.HubError(s"Unknown hub method '${call.target.value}'"))
          case Some(binding) =>
            if !binding.policy(ctx.identity) then
              Abort.fail(
                HubFailure.HubError(
                  s"Failed to invoke '${call.target.value}' because the call is not authorized"
                )
              )
            else binding.handler

  /** Dispatch a single-result hub invocation, returning `None` for void (`Codec.unit`) methods. */
  def invoke(ctx: HubContext, call: Call): Option[HubValue] < (Async & Abort[HubFailure]) =
    resolveHandler(ctx, call).map {
      case BoundHandler.Single(run) => run(ctx, call)
      case BoundHandler.Stream(_) => None
    }

  /** Dispatch a server-streaming hub invocation, pushing each encoded item to `emit`. */
  def stream(
      ctx: HubContext,
      call: Call,
      emit: HubValue => Unit < (Async & Abort[HubFailure])
  ): Unit < (Async & Abort[HubFailure]) =
    resolveHandler(ctx, call).map {
      case BoundHandler.Stream(run) => run(ctx, call, emit)
      case BoundHandler.Single(_) => ()
    }

  /** Run the connect lifecycle handler. */
  def connected(ctx: HubContext): Unit < (Async & Abort[HubFailure]) =
    connectedHandler(ctx)

  /** Run the disconnect lifecycle handler. */
  def disconnected(ctx: HubContext, cause: DisconnectCause): Unit < Async =
    disconnectedHandler(ctx, cause)
end Hub

object Hub:
  /** Begin binding handlers for `contract`. */
  def bind(contract: HubContract): HubBuilder =
    new HubBuilder(
      contract = contract,
      bindings = Map.empty,
      connectedHandler = _ => (),
      disconnectedHandler = (_, _) => ()
    )

  /** Format a `HubFailure` into client-facing SignalR `Completion` error text, respecting
    * `detailedErrors`.
    */
  def formatError(method: MethodName, failure: HubFailure, detailedErrors: Boolean): String =
    failure match
      case HubFailure.HubError(msg) => msg
      case HubFailure.Unexpected(detail) =>
        if detailedErrors then detail
        else s"An unexpected error occurred invoking '${method.value}' on the server."

  private[hubs] def decodeArguments[A](
      arguments: Arguments[A],
      call: Call
  ): A < Abort[HubFailure] =
    arguments.decode(call.arguments) match
      case Result.Success(v) => v
      case Result.Failure(err) =>
        val reason = err match
          case CodecError.Rejected(path, _, _) => s"$path: the value is not valid"
          case other => other.message
        Abort.fail(HubFailure.HubError(s"Failed to invoke '${call.target.value}': $reason"))
      case Result.Panic(ex) =>
        Abort.fail(HubFailure.Unexpected(Option(ex.getMessage).getOrElse("argument decode panic")))
end Hub
