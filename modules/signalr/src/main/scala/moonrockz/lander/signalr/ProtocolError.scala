package moonrockz.lander.signalr

/** Typed protocol error raised when incoming SignalR text violates JSON, framing, field, depth,
  * size, or endpoint state rules.
  *
  * `InvalidJson` reports only structural reason and character offset — never raw input slices — so
  * truncated token-bearing negotiate payloads cannot leak secrets through error messages.
  */
enum ProtocolError derives CanEqual:
  case InvalidJson(reason: String, offset: Int)
  case NotAnObject
  case MissingField(field: String)
  case WrongFieldType(field: String, expected: String)
  case UnknownField(field: String)
  case UnsupportedMessageType(messageType: Int)
  case UnsupportedNegotiateVersion(version: Int)
  case BadIdentifier(field: String, error: IdentifierError)
  case NumberOutOfRange(text: String)
  case ResultAndError(invocationId: InvocationId)
  case InvocationIdInUse(invocationId: InvocationId)
  case StreamIdInUse(streamId: StreamId)
  case UnknownInvocation(invocationId: InvocationId)
  case StreamItemForInvocation(invocationId: InvocationId)
  case ResultAfterStreamItems(invocationId: InvocationId)
  case MessageBeforeHandshake
  case UnexpectedMessage(messageType: Int)
  case MessageTooLarge(limit: Int, size: Int)
  case MessageTooDeep(limit: Int)

  /** Human-readable error message naming the violated protocol rule or limit. */
  def message: String = this match
    case InvalidJson(reason, offset) =>
      s"Invalid JSON at offset $offset: $reason"
    case NotAnObject =>
      "Expected a JSON object"
    case MissingField(field) =>
      s"Missing required field '$field'"
    case WrongFieldType(field, expected) =>
      s"Field '$field' must be $expected"
    case UnknownField(field) =>
      s"Unknown field '$field'"
    case UnsupportedMessageType(messageType) =>
      s"Unsupported SignalR message type $messageType"
    case UnsupportedNegotiateVersion(version) =>
      s"Unsupported SignalR negotiate version $version"
    case BadIdentifier(field, error) =>
      s"Invalid field '$field': ${error.message}"
    case NumberOutOfRange(text) =>
      s"JSON number '$text' is out of finite range"
    case ResultAndError(id) =>
      s"Completion for invocation '${id.value}' cannot hold both result and error"
    case InvocationIdInUse(id) =>
      s"Invocation ID '${id.value}' is already in use"
    case StreamIdInUse(id) =>
      s"Stream ID '${id.value}' is already in use"
    case UnknownInvocation(id) =>
      s"Unknown or already completed invocation ID '${id.value}'"
    case StreamItemForInvocation(id) =>
      s"Received StreamItem for non-streaming invocation '${id.value}'"
    case ResultAfterStreamItems(id) =>
      s"Streaming invocation '${id.value}' cannot complete with a result"
    case MessageBeforeHandshake =>
      "Received a hub message before completing the handshake"
    case UnexpectedMessage(messageType) =>
      s"Unexpected message type $messageType for this endpoint role"
    case MessageTooLarge(limit, size) =>
      s"Message size $size bytes exceeds maximum limit of $limit bytes"
    case MessageTooDeep(limit) =>
      s"JSON nesting depth exceeds maximum limit of $limit levels"
  end message
end ProtocolError

/** Local API misuse error when calling `ProtocolState` out of phase or with an unknown ID. */
enum UsageError derives CanEqual:
  case NotOpen
  case UnknownCall(invocationId: InvocationId)
  case NotAStream(invocationId: InvocationId)
  case ResultForStream(invocationId: InvocationId)
  case UnknownInvocation(invocationId: InvocationId)
  case UnknownStream(streamId: StreamId)
  case StreamFromServer

  /** Human-readable description of the misuse. */
  def message: String = this match
    case NotOpen => "Protocol connection is not open"
    case UnknownCall(id) => s"No open incoming call has invocation ID '${id.value}'"
    case NotAStream(id) => s"Incoming call '${id.value}' is not a streaming invocation"
    case ResultForStream(id) => s"Streaming call '${id.value}' cannot complete with a result"
    case UnknownInvocation(id) => s"No open outgoing invocation has ID '${id.value}'"
    case UnknownStream(id) => s"No open outgoing upload stream has ID '${id.value}'"
    case StreamFromServer => "A server cannot start a StreamInvocation"
end UsageError
