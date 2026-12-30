package moonrockz.lander.signalr

import kyo.Result

/** Ordered unique string-to-string headers attached to a SignalR hub message. */
final case class Headers private (entries: Vector[(String, String)]) derives CanEqual:
  /** Look up header `key`. */
  def get(key: String): Option[String] =
    entries.collectFirst { case (k, v) if k == key => v }

  /** True when there are no headers. */
  def isEmpty: Boolean = entries.isEmpty

object Headers:
  /** Empty headers map. */
  val Empty: Headers = Headers(Vector.empty)

  /** Construct `Headers` from ordered pairs, failing on duplicate keys. */
  def from(entries: Iterable[(String, String)]): Result[HubValueError, Headers] =
    val seen = scala.collection.mutable.HashSet.empty[String]
    val builder = Vector.newBuilder[(String, String)]
    val it = entries.iterator
    while it.hasNext do
      val pair = it.next()
      if !seen.add(pair._1) then return Result.fail(HubValueError.DuplicateKey(pair._1))
      builder += pair
    Result.succeed(Headers(builder.result()))

/** Outcome of a SignalR Completion (type 3): no result, a single result, or an error string.
  *
  * Making simultaneous `result` and `error` unrepresentable at the type level.
  */
enum Outcome derives CanEqual:
  case NoResult
  case Result(value: HubValue)
  case Error(message: String)

/** ASP.NET Core SignalR Hub Protocol v1 message ADT (types 1–7).
  *
  * Wire encoding follows the external ASP.NET Core SignalR JSON Hub Protocol specification
  * (`"type": 1..7` with `0x1E` record separator), rather than repository-internal union encoding.
  */
enum HubMessage derives CanEqual:
  case Invocation(
      invocationId: Option[InvocationId],
      target: MethodName,
      arguments: Vector[HubValue],
      streamIds: Vector[StreamId] = Vector.empty,
      headers: Headers = Headers.Empty
  )
  case StreamItem(
      invocationId: InvocationId,
      item: HubValue,
      headers: Headers = Headers.Empty
  )
  case Completion(
      invocationId: InvocationId,
      outcome: Outcome,
      headers: Headers = Headers.Empty
  )
  case StreamInvocation(
      invocationId: InvocationId,
      target: MethodName,
      arguments: Vector[HubValue],
      streamIds: Vector[StreamId] = Vector.empty,
      headers: Headers = Headers.Empty
  )
  case CancelInvocation(
      invocationId: InvocationId,
      headers: Headers = Headers.Empty
  )
  case Ping
  case Close(
      error: Option[String] = None,
      allowReconnect: Boolean = false,
      headers: Headers = Headers.Empty
  )

  /** SignalR Hub Protocol numeric message type (`1..7`). */
  def messageType: Int = this match
    case _: Invocation => 1
    case _: StreamItem => 2
    case _: Completion => 3
    case _: StreamInvocation => 4
    case _: CancelInvocation => 5
    case Ping => 6
    case _: Close => 7

  /** Compact JSON representation without the trailing `0x1E` record separator. */
  def toJsonText: String =
    val sb = new StringBuilder
    sb.append("{\"type\":")
    sb.append(messageType)

    def writeStringProp(name: String, value: String): Unit =
      sb.append(",\"")
      sb.append(name)
      sb.append("\":")
      JsonWire.writeJsonStringInto(value, sb)

    def writeArgs(args: Vector[HubValue]): Unit =
      sb.append(",\"arguments\":[")
      var i = 0
      while i < args.length do
        if i > 0 then sb.append(',')
        JsonWire.writeHubValueInto(args(i), sb)
        i += 1
      sb.append(']')

    def writeStreamIds(ids: Vector[StreamId]): Unit =
      if ids.nonEmpty then
        sb.append(",\"streamIds\":[")
        var i = 0
        while i < ids.length do
          if i > 0 then sb.append(',')
          JsonWire.writeJsonStringInto(ids(i).value, sb)
          i += 1
        sb.append(']')

    def writeHeaders(headers: Headers): Unit =
      if !headers.isEmpty then
        sb.append(",\"headers\":{")
        var i = 0
        while i < headers.entries.length do
          if i > 0 then sb.append(',')
          val (k, v) = headers.entries(i)
          JsonWire.writeJsonStringInto(k, sb)
          sb.append(':')
          JsonWire.writeJsonStringInto(v, sb)
          i += 1
        sb.append('}')

    this match
      case Invocation(idOpt, target, args, streamIds, headers) =>
        idOpt.foreach(id => writeStringProp("invocationId", id.value))
        writeStringProp("target", target.value)
        writeArgs(args)
        writeStreamIds(streamIds)
        writeHeaders(headers)
      case StreamItem(id, item, headers) =>
        writeStringProp("invocationId", id.value)
        sb.append(",\"item\":")
        JsonWire.writeHubValueInto(item, sb)
        writeHeaders(headers)
      case Completion(id, outcome, headers) =>
        writeStringProp("invocationId", id.value)
        outcome match
          case Outcome.NoResult => ()
          case Outcome.Result(value) =>
            sb.append(",\"result\":")
            JsonWire.writeHubValueInto(value, sb)
          case Outcome.Error(msg) =>
            writeStringProp("error", msg)
        writeHeaders(headers)
      case StreamInvocation(id, target, args, streamIds, headers) =>
        writeStringProp("invocationId", id.value)
        writeStringProp("target", target.value)
        writeArgs(args)
        writeStreamIds(streamIds)
        writeHeaders(headers)
      case CancelInvocation(id, headers) =>
        writeStringProp("invocationId", id.value)
        writeHeaders(headers)
      case Ping => ()
      case Close(errOpt, allowReconnect, headers) =>
        errOpt.foreach(writeStringProp("error", _))
        if allowReconnect then sb.append(",\"allowReconnect\":true")
        writeHeaders(headers)
    end match
    sb.append('}')
    sb.toString
  end toJsonText

  /** Framed wire text: `toJsonText` terminated by `0x1E`. */
  def toFrame: HubFrame = HubFrame.encoded(toJsonText)
end HubMessage

object HubMessage:
  /** Parse a single unframed SignalR JSON hub message strictly, enforcing `maxDepth`. */
  def parse(
      text: String,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): Result[ProtocolError, HubMessage] =
    JsonWire.parse(text, maxDepth).flatMap {
      case JsonValue.Obj(entries) =>
        val taken = scala.collection.mutable.HashSet.empty[String]
        def take(name: String): Option[JsonValue] =
          val _ = taken.add(name)
          entries.collectFirst { case (k, v) if k == name => v }
        def requireField(name: String): Result[ProtocolError, JsonValue] =
          take(name) match
            case Some(v) => Result.succeed(v)
            case None => Result.fail(ProtocolError.MissingField(name))
        def finish(): Result[ProtocolError, Unit] =
          entries.collectFirst { case (k, _) if !taken.contains(k) => k } match
            case Some(extra) => Result.fail(ProtocolError.UnknownField(extra))
            case None => Result.succeed(())

        requireField("type").flatMap { typeVal =>
          parseMessageType(typeVal).flatMap { msgType =>
            val parsed: Result[ProtocolError, HubMessage] = msgType match
              case 1 =>
                for
                  invId <- take("invocationId") match
                    case None => Result.succeed(None)
                    case Some(v) => parseInvocationId(v, "invocationId").map(Some(_))
                  targetVal <- requireField("target")
                  target <- parseMethodName(targetVal, "target")
                  argsVal <- requireField("arguments")
                  args <- parseArguments(argsVal, maxDepth)
                  streamIds <- parseStreamIds(take("streamIds"))
                  headers <- parseHeaders(take("headers"))
                yield Invocation(invId, target, args, streamIds, headers)
              case 2 =>
                for
                  idVal <- requireField("invocationId")
                  invId <- parseInvocationId(idVal, "invocationId")
                  itemVal <- requireField("item")
                  item <- JsonWire.toHubValue(itemVal, maxDepth)
                  headers <- parseHeaders(take("headers"))
                yield StreamItem(invId, item, headers)
              case 3 =>
                for
                  idVal <- requireField("invocationId")
                  invId <- parseInvocationId(idVal, "invocationId")
                  outcome <- (take("result"), take("error")) match
                    case (Some(_), Some(_)) =>
                      Result.fail(ProtocolError.ResultAndError(invId))
                    case (Some(v), None) =>
                      JsonWire.toHubValue(v, maxDepth).map(Outcome.Result(_))
                    case (None, Some(v)) =>
                      parseString(v, "error").map(Outcome.Error(_))
                    case (None, None) =>
                      Result.succeed(Outcome.NoResult)
                  headers <- parseHeaders(take("headers"))
                yield Completion(invId, outcome, headers)
              case 4 =>
                for
                  idVal <- requireField("invocationId")
                  invId <- parseInvocationId(idVal, "invocationId")
                  targetVal <- requireField("target")
                  target <- parseMethodName(targetVal, "target")
                  argsVal <- requireField("arguments")
                  args <- parseArguments(argsVal, maxDepth)
                  streamIds <- parseStreamIds(take("streamIds"))
                  headers <- parseHeaders(take("headers"))
                yield StreamInvocation(invId, target, args, streamIds, headers)
              case 5 =>
                for
                  idVal <- requireField("invocationId")
                  invId <- parseInvocationId(idVal, "invocationId")
                  headers <- parseHeaders(take("headers"))
                yield CancelInvocation(invId, headers)
              case 6 =>
                Result.succeed(Ping)
              case 7 =>
                for
                  errOpt <- take("error") match
                    case None | Some(JsonValue.Null) => Result.succeed(None)
                    case Some(v) => parseString(v, "error").map(Some(_))
                  allowReconnect <- take("allowReconnect") match
                    case None => Result.succeed(false)
                    case Some(JsonValue.Bool(b)) => Result.succeed(b)
                    case Some(_) =>
                      Result.fail(ProtocolError.WrongFieldType("allowReconnect", "a boolean"))
                  headers <- parseHeaders(take("headers"))
                yield Close(errOpt, allowReconnect, headers)
              case other =>
                Result.fail(ProtocolError.UnsupportedMessageType(other))

            parsed.flatMap(msg => finish().map(_ => msg))
          }
        }
      case _ => Result.fail(ProtocolError.NotAnObject)
    }
  end parse

  private[signalr] def parseString(
      value: JsonValue,
      field: String
  ): Result[ProtocolError, String] =
    value match
      case JsonValue.Str(s) => Result.succeed(s)
      case _ => Result.fail(ProtocolError.WrongFieldType(field, "a string"))

  private def parseMessageType(value: JsonValue): Result[ProtocolError, Int] =
    value match
      case JsonValue.Num(raw, _) =>
        JsonWire.exactInteger(raw) match
          case Some(HubValue.Int64(n)) if n >= 1L && n <= 255L => Result.succeed(n.toInt)
          case Some(HubValue.Int64(n)) if n >= Int.MinValue.toLong && n <= Int.MaxValue.toLong =>
            Result.fail(ProtocolError.UnsupportedMessageType(n.toInt))
          case _ => Result.fail(ProtocolError.WrongFieldType("type", "an integer"))
      case _ => Result.fail(ProtocolError.WrongFieldType("type", "an integer"))

  private[signalr] def mapIdError[A](
      field: String,
      res: Result[IdentifierError, A]
  ): Result[ProtocolError, A] =
    res match
      case Result.Success(v) => Result.succeed(v)
      case Result.Failure(e) => Result.fail(ProtocolError.BadIdentifier(field, e))
      case Result.Panic(ex) => Result.panic(ex)

  private def parseInvocationId(
      value: JsonValue,
      field: String
  ): Result[ProtocolError, InvocationId] =
    parseString(value, field).flatMap(s => mapIdError(field, InvocationId.parse(s)))

  private def parseMethodName(
      value: JsonValue,
      field: String
  ): Result[ProtocolError, MethodName] =
    parseString(value, field).flatMap(s => mapIdError(field, MethodName.parse(s)))

  private def parseArguments(
      value: JsonValue,
      maxDepth: DepthLimit
  ): Result[ProtocolError, Vector[HubValue]] =
    value match
      case JsonValue.Arr(items) =>
        val out = Vector.newBuilder[HubValue]
        var i = 0
        while i < items.length do
          JsonWire.toHubValue(items(i), maxDepth) match
            case Result.Success(hv) => out += hv
            case Result.Failure(e) => return Result.fail(e)
            case Result.Panic(ex) => return Result.panic(ex)
          i += 1
        Result.succeed(out.result())
      case _ => Result.fail(ProtocolError.WrongFieldType("arguments", "an array"))

  private def parseStreamIds(opt: Option[JsonValue]): Result[ProtocolError, Vector[StreamId]] =
    opt match
      case None => Result.succeed(Vector.empty)
      case Some(JsonValue.Arr(items)) =>
        val out = Vector.newBuilder[StreamId]
        var i = 0
        while i < items.length do
          parseString(items(i), "streamIds") match
            case Result.Success(s) =>
              StreamId.parse(s) match
                case Result.Success(id) => out += id
                case Result.Failure(e) =>
                  return Result.fail(ProtocolError.BadIdentifier("streamIds", e))
                case Result.Panic(ex) => return Result.panic(ex)
            case Result.Failure(e) => return Result.fail(e)
            case Result.Panic(ex) => return Result.panic(ex)
          i += 1
        Result.succeed(out.result())
      case Some(_) => Result.fail(ProtocolError.WrongFieldType("streamIds", "an array of strings"))

  private def parseHeaders(opt: Option[JsonValue]): Result[ProtocolError, Headers] =
    opt match
      case None => Result.succeed(Headers.Empty)
      case Some(JsonValue.Obj(entries)) =>
        val out = Vector.newBuilder[(String, String)]
        var i = 0
        while i < entries.length do
          val (k, v) = entries(i)
          v match
            case JsonValue.Str(s) => out += (k -> s)
            case _ =>
              return Result.fail(ProtocolError.WrongFieldType("headers", "an object of strings"))
          i += 1
        Headers.from(out.result()) match
          case Result.Success(h) => Result.succeed(h)
          case Result.Failure(_) =>
            Result.fail(ProtocolError.WrongFieldType("headers", "an object of strings"))
          case Result.Panic(ex) => Result.panic(ex)
      case Some(_) => Result.fail(ProtocolError.WrongFieldType("headers", "an object of strings"))
end HubMessage

/** First message sent by a SignalR client to negotiate the hub protocol (always JSON). */
final case class HandshakeRequest(protocol: String, version: Int) derives CanEqual:
  /** Framed JSON handshake request terminated by `0x1E`. */
  def toFrame: HubFrame =
    val sb = new StringBuilder
    sb.append("{\"protocol\":")
    JsonWire.writeJsonStringInto(protocol, sb)
    sb.append(",\"version\":")
    sb.append(version)
    sb.append('}')
    HubFrame.encoded(sb.toString)

object HandshakeRequest:
  /** Standard JSON protocol version 1 handshake request. */
  val JsonV1: HandshakeRequest = HandshakeRequest("json", 1)

  /** Parse a handshake request from unframed JSON text, ignoring unknown fields. */
  def parse(
      text: String,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): Result[ProtocolError, HandshakeRequest] =
    JsonWire.parse(text, maxDepth).flatMap {
      case obj: JsonValue.Obj =>
        for
          protoVal <- obj
            .get("protocol")
            .fold(Result.fail(ProtocolError.MissingField("protocol")))(Result.succeed)
          verVal <- obj
            .get("version")
            .fold(Result.fail(ProtocolError.MissingField("version")))(Result.succeed)
          proto <- HubMessage.parseString(protoVal, "protocol")
          ver <- parseNonNegativeInt(verVal, "version")
        yield HandshakeRequest(proto, ver)
      case _ => Result.fail(ProtocolError.NotAnObject)
    }

  private[signalr] def parseNonNegativeInt(
      value: JsonValue,
      field: String
  ): Result[ProtocolError, Int] =
    value match
      case JsonValue.Num(raw, _) =>
        JsonWire.exactInteger(raw) match
          case Some(HubValue.Int64(n)) if n >= 0L && n <= Int.MaxValue.toLong =>
            Result.succeed(n.toInt)
          case _ => Result.fail(ProtocolError.WrongFieldType(field, "an integer"))
      case _ => Result.fail(ProtocolError.WrongFieldType(field, "an integer"))
end HandshakeRequest

/** Server reply to a client handshake request. */
enum HandshakeResponse derives CanEqual:
  case Accepted
  case Refused(error: String)

  /** Framed JSON handshake response terminated by `0x1E`. */
  def toFrame: HubFrame = this match
    case Accepted => HubFrame.encoded("{}")
    case Refused(error) =>
      val sb = new StringBuilder
      sb.append("{\"error\":")
      JsonWire.writeJsonStringInto(error, sb)
      sb.append('}')
      HubFrame.encoded(sb.toString)

object HandshakeResponse:
  /** Compute the server handshake response for a server supporting only JSON v1. */
  def forRequest(request: HandshakeRequest): HandshakeResponse =
    if request.protocol != "json" then
      Refused(s"The protocol '${request.protocol}' is not supported.")
    else if request.version != 1 then
      Refused(
        s"The server does not support version ${request.version} of the '${request.protocol}' protocol."
      )
    else Accepted

  /** Parse a handshake response from unframed JSON text, ignoring unknown fields. */
  def parse(
      text: String,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): Result[ProtocolError, HandshakeResponse] =
    JsonWire.parse(text, maxDepth).flatMap {
      case obj: JsonValue.Obj =>
        obj.get("error") match
          case None | Some(JsonValue.Null) => Result.succeed(Accepted)
          case Some(v) => HubMessage.parseString(v, "error").map(Refused(_))
      case _ => Result.fail(ProtocolError.NotAnObject)
    }
end HandshakeResponse

/** SignalR transport kind advertised in negotiate responses. */
enum TransportKind derives CanEqual:
  case WebSockets
  case ServerSentEvents
  case LongPolling
  case Other(customName: String)

  /** Wire name in negotiate JSON. */
  def wireName: String = this match
    case WebSockets => "WebSockets"
    case ServerSentEvents => "ServerSentEvents"
    case LongPolling => "LongPolling"
    case Other(name) => name

object TransportKind:
  /** Parse a wire transport name, preserving unknown future transports in `Other`. */
  def fromWireName(name: String): TransportKind = name match
    case "WebSockets" => WebSockets
    case "ServerSentEvents" => ServerSentEvents
    case "LongPolling" => LongPolling
    case other => Other(other)

/** Transfer format supported by an advertised transport. */
enum TransferFormat derives CanEqual:
  case Text
  case Binary
  case Other(customName: String)

  /** Wire name in negotiate JSON. */
  def wireName: String = this match
    case Text => "Text"
    case Binary => "Binary"
    case Other(name) => name

object TransferFormat:
  /** Parse a wire transfer format name. */
  def fromWireName(name: String): TransferFormat = name match
    case "Text" => Text
    case "Binary" => Binary
    case other => Other(other)

/** Transport entry advertised in a negotiate response. */
final case class AvailableTransport(
    transport: TransportKind,
    formats: Vector[TransferFormat]
) derives CanEqual

object AvailableTransport:
  /** Standard WebSockets transport offering Text and Binary formats. */
  val WebSocketsDefault: AvailableTransport =
    AvailableTransport(TransportKind.WebSockets, Vector(TransferFormat.Text, TransferFormat.Binary))

/** Negotiate protocol version. */
enum NegotiateVersion derives CanEqual:
  case Version0
  case Version1

/** Token representation carried by a negotiated connection. */
enum NegotiatedToken derives CanEqual:
  case Version0
  case Version1(token: ConnectionToken)

/** Negotiated SignalR connection details.
  *
  * `toString` never prints the raw `ConnectionToken` because `ConnectionToken.toString` always
  * returns `"[REDACTED]"`.
  */
final case class NegotiatedConnection(
    connectionId: ConnectionId,
    token: NegotiatedToken,
    transports: Vector[AvailableTransport]
) derives CanEqual:
  /** Negotiate version of this connection. */
  def negotiateVersion: NegotiateVersion = token match
    case NegotiatedToken.Version0 => NegotiateVersion.Version0
    case _: NegotiatedToken.Version1 => NegotiateVersion.Version1

  /** Value to supply as `?id=...` when opening the transport. */
  def transportId: String = token match
    case NegotiatedToken.Version0 => connectionId.value
    case NegotiatedToken.Version1(tok) => tok.expose

/** Parsed response from a SignalR `/negotiate` endpoint. */
enum NegotiateResponse derives CanEqual:
  case Connection(connection: NegotiatedConnection)
  case Redirect(url: String, accessToken: Option[AccessToken])
  case Refused(error: String)

  /** Serialize to JSON text as returned by a SignalR negotiate endpoint. */
  def toJsonText: String =
    val sb = new StringBuilder
    sb.append('{')
    this match
      case Connection(conn) =>
        val ver = conn.token match
          case NegotiatedToken.Version0 => 0
          case _: NegotiatedToken.Version1 => 1
        sb.append("\"negotiateVersion\":")
        sb.append(ver)
        sb.append(",\"connectionId\":")
        JsonWire.writeJsonStringInto(conn.connectionId.value, sb)
        conn.token match
          case NegotiatedToken.Version1(tok) =>
            sb.append(",\"connectionToken\":")
            JsonWire.writeJsonStringInto(tok.expose, sb)
          case NegotiatedToken.Version0 => ()
        sb.append(",\"availableTransports\":[")
        var i = 0
        while i < conn.transports.length do
          if i > 0 then sb.append(',')
          val t = conn.transports(i)
          sb.append("{\"transport\":")
          JsonWire.writeJsonStringInto(t.transport.wireName, sb)
          sb.append(",\"transferFormats\":[")
          var j = 0
          while j < t.formats.length do
            if j > 0 then sb.append(',')
            JsonWire.writeJsonStringInto(t.formats(j).wireName, sb)
            j += 1
          sb.append("]}")
          i += 1
        sb.append(']')
      case Redirect(url, tokenOpt) =>
        sb.append("\"url\":")
        JsonWire.writeJsonStringInto(url, sb)
        tokenOpt.foreach { tok =>
          sb.append(",\"accessToken\":")
          JsonWire.writeJsonStringInto(tok.expose, sb)
        }
      case Refused(error) =>
        sb.append("\"error\":")
        JsonWire.writeJsonStringInto(error, sb)
    end match
    sb.append('}')
    sb.toString
  end toJsonText
end NegotiateResponse

object NegotiateResponse:
  /** Parse a negotiate JSON payload, ignoring unknown properties and enforcing `maxDepth`. */
  def parse(
      text: String,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): Result[ProtocolError, NegotiateResponse] =
    JsonWire.parse(text, maxDepth).flatMap {
      case obj: JsonValue.Obj =>
        obj.get("error") match
          case Some(v) if v != JsonValue.Null =>
            HubMessage.parseString(v, "error").map(Refused(_))
          case _ =>
            obj.get("url") match
              case Some(urlVal) if urlVal != JsonValue.Null =>
                for
                  url <- HubMessage.parseString(urlVal, "url")
                  tokenOpt <- obj.get("accessToken") match
                    case None | Some(JsonValue.Null) => Result.succeed(None)
                    case Some(v) =>
                      HubMessage
                        .parseString(v, "accessToken")
                        .flatMap(s => HubMessage.mapIdError("accessToken", AccessToken.parse(s)))
                        .map(Some(_))
                yield Redirect(url, tokenOpt)
              case _ =>
                for
                  version <- obj.get("negotiateVersion") match
                    case None => Result.succeed(0)
                    case Some(v) => HandshakeRequest.parseNonNegativeInt(v, "negotiateVersion")
                  connIdVal <- obj
                    .get("connectionId")
                    .fold(Result.fail(ProtocolError.MissingField("connectionId")))(Result.succeed)
                  connIdStr <- HubMessage.parseString(connIdVal, "connectionId")
                  connId <- HubMessage.mapIdError("connectionId", ConnectionId.parse(connIdStr))
                  token <-
                    if version == 0 then Result.succeed(NegotiatedToken.Version0)
                    else if version == 1 then
                      for
                        tokVal <- obj
                          .get("connectionToken")
                          .fold(Result.fail(ProtocolError.MissingField("connectionToken")))(
                            Result.succeed
                          )
                        tokStr <- HubMessage.parseString(tokVal, "connectionToken")
                        tok <- HubMessage.mapIdError(
                          "connectionToken",
                          ConnectionToken.parse(tokStr)
                        )
                      yield NegotiatedToken.Version1(tok)
                    else Result.fail(ProtocolError.UnsupportedNegotiateVersion(version))
                  transports <- parseTransports(obj.get("availableTransports"))
                yield Connection(NegotiatedConnection(connId, token, transports))
      case _ => Result.fail(ProtocolError.NotAnObject)
    }

  private def parseTransports(
      opt: Option[JsonValue]
  ): Result[ProtocolError, Vector[AvailableTransport]] =
    val expected = "an array of transports"
    opt match
      case None => Result.succeed(Vector.empty)
      case Some(JsonValue.Arr(items)) =>
        val out = Vector.newBuilder[AvailableTransport]
        var i = 0
        while i < items.length do
          items(i) match
            case entry: JsonValue.Obj =>
              entry.get("transport") match
                case Some(JsonValue.Str(name)) =>
                  val formatsRes: Result[ProtocolError, Vector[TransferFormat]] =
                    entry.get("transferFormats") match
                      case None => Result.succeed(Vector.empty)
                      case Some(JsonValue.Arr(fItems)) =>
                        val fb = Vector.newBuilder[TransferFormat]
                        var j = 0
                        while j < fItems.length do
                          fItems(j) match
                            case JsonValue.Str(fName) => fb += TransferFormat.fromWireName(fName)
                            case _ =>
                              return Result.fail(
                                ProtocolError.WrongFieldType(
                                  "transferFormats",
                                  "an array of strings"
                                )
                              )
                          j += 1
                        Result.succeed(fb.result())
                      case Some(_) =>
                        Result.fail(
                          ProtocolError.WrongFieldType("transferFormats", "an array of strings")
                        )
                  formatsRes match
                    case Result.Success(fmts) =>
                      out += AvailableTransport(TransportKind.fromWireName(name), fmts)
                    case Result.Failure(e) => return Result.fail(e)
                    case Result.Panic(ex) => return Result.panic(ex)
                case _ =>
                  return Result.fail(ProtocolError.WrongFieldType("availableTransports", expected))
            case _ =>
              return Result.fail(ProtocolError.WrongFieldType("availableTransports", expected))
          end match
          i += 1
        end while
        Result.succeed(out.result())
      case Some(_) => Result.fail(ProtocolError.WrongFieldType("availableTransports", expected))
    end match
  end parseTransports
end NegotiateResponse
