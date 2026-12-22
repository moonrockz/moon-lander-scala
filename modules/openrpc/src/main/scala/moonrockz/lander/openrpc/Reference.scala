package moonrockz.lander.openrpc

import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, CodingErrorAction, StandardCharsets}
import kyo.Result
import scala.collection.mutable

/** Strict RFC 6901 JSON Pointer (`""` or `/`-prefixed tokens with `~1` -> `/` and `~0` -> `~`). */
final class JsonPointer private[openrpc] (val tokens: Vector[String]):
  def isEmpty: Boolean = tokens.isEmpty
  def depth: Int = tokens.length

  def append(token: String): JsonPointer =
    new JsonPointer(tokens :+ token)

  /** Format as an RFC 6901 string (`""` for root, otherwise `/token/...`). */
  def render: String =
    if tokens.isEmpty then ""
    else
      val sb = new java.lang.StringBuilder()
      var i = 0
      while i < tokens.length do
        sb.append('/')
        val tok = tokens(i)
        var j = 0
        while j < tok.length do
          tok.charAt(j) match
            case '~' => sb.append("~0")
            case '/' => sb.append("~1")
            case c => sb.append(c)
          j += 1
        i += 1
      sb.toString

  /** Resolve this pointer against an exact `JsonValue`, returning `None` if any step is missing. */
  def evaluate(root: JsonValue): Option[JsonValue] =
    var cur: JsonValue = root
    var i = 0
    while i < tokens.length do
      val tok = tokens(i)
      cur match
        case obj: JsonValue.Obj =>
          obj.get(tok) match
            case Some(next) => cur = next
            case None => return None
        case JsonValue.Arr(items) =>
          JsonPointer.parseArrayIndex(tok) match
            case Some(idx) if idx < items.length => cur = items(idx)
            case _ => return None
        case _ => return None
      i += 1
    Some(cur)
  end evaluate

  override def equals(that: Any): Boolean =
    that match
      case other: JsonPointer => this.tokens == other.tokens
      case _ => false

  override def hashCode: Int = tokens.hashCode
  override def toString: String = render
end JsonPointer

object JsonPointer:
  given CanEqual[JsonPointer, JsonPointer] = CanEqual.derived

  val Root: JsonPointer = new JsonPointer(Vector.empty)

  private[openrpc] def parseArrayIndex(token: String): Option[Int] =
    if token.isEmpty then None
    else if token == "0" then Some(0)
    else if token.charAt(0) == '0' then None
    else
      var acc = 0L
      var i = 0
      while i < token.length do
        val c = token.charAt(i)
        if c < '0' || c > '9' then return None
        acc = acc * 10L + (c - '0')
        if acc > Int.MaxValue then return None
        i += 1
      Some(acc.toInt)

  def fromTokens(
      tokens: Vector[String],
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, JsonPointer] =
    if tokens.length > limits.maxDepth then
      Result.fail(
        JsonDiagnostic(
          DiagnosticCode.LimitExceeded,
          s"JSON Pointer depth ${tokens.length} exceeds maxDepth (${limits.maxDepth})"
        )
      )
    else Result.succeed(new JsonPointer(tokens))

  def parse(
      text: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, JsonPointer] =
    if text == null then
      Result.fail(JsonDiagnostic(DiagnosticCode.InvalidPointer, "JSON Pointer must not be null"))
    else if text.isEmpty then Result.succeed(Root)
    else if text.charAt(0) != '/' then
      Result.fail(
        JsonDiagnostic(
          DiagnosticCode.InvalidPointer,
          s"Non-empty JSON Pointer must start with '/': '$text'"
        )
      )
    else
      val out = Vector.newBuilder[String]
      var count = 0
      val len = text.length
      var pos = 1
      var done = false
      while !done do
        count += 1
        if count > limits.maxDepth then
          return Result.fail(
            JsonDiagnostic(
              DiagnosticCode.LimitExceeded,
              s"JSON Pointer depth exceeds maxDepth (${limits.maxDepth})"
            )
          )
        val sb = new java.lang.StringBuilder()
        var segEnd = false
        while pos < len && !segEnd do
          val c = text.charAt(pos)
          if c == '/' then
            pos += 1
            segEnd = true
          else if c == '~' then
            if pos + 1 >= len then
              return Result.fail(
                JsonDiagnostic(
                  DiagnosticCode.InvalidPointer,
                  s"Trailing '~' escape in JSON Pointer '$text'"
                )
              )
            text.charAt(pos + 1) match
              case '0' => sb.append('~'); pos += 2
              case '1' => sb.append('/'); pos += 2
              case bad =>
                return Result.fail(
                  JsonDiagnostic(
                    DiagnosticCode.InvalidPointer,
                    s"Invalid '~${bad}' escape in JSON Pointer '$text'"
                  )
                )
          else
            sb.append(c)
            pos += 1
          end if
        end while
        out += sb.toString
        if !segEnd then done = true
      end while
      Result.succeed(new JsonPointer(out.result()))
end JsonPointer

/** Classified fragment of a `$ref` URI reference. */
enum ReferenceFragment derives CanEqual:
  case WholeResource
  case PointerFragment(pointer: JsonPointer)
  case IdentifierFragment(name: String)

/** Pure RFC 3986 URI reference with §5.2 resolution and single-pass UTF-8 fragment decoding. */
final class UriReference private[openrpc] (
    val raw: String,
    val scheme: Option[String],
    val authority: Option[String],
    val path: String,
    val query: Option[String],
    val fragment: Option[String]
):
  def isAbsolute: Boolean = scheme.isDefined

  /** Canonical fragment-free identity used to key resources and scopes. */
  def withoutFragment: UriReference =
    if fragment.isEmpty then this
    else
      new UriReference(
        UriReference.compose(scheme, authority, path, query, None),
        scheme,
        authority,
        path,
        query,
        None
      )

  /** Normalized identity string (lowercase scheme and authority host, fragment removed). */
  def identity: String =
    UriReference.compose(
      scheme.map(_.toLowerCase(java.util.Locale.ROOT)),
      authority.map(UriReference.normalizeAuthority),
      path,
      query,
      None
    )

  /** Resolve `ref` against this base URI using RFC 3986 §5.2.2 (with dot-segment removal). */
  def resolve(ref: UriReference): UriReference =
    if ref.scheme.isDefined then
      val p = UriReference.removeDotSegments(ref.path)
      val rendered = UriReference.compose(ref.scheme, ref.authority, p, ref.query, ref.fragment)
      new UriReference(rendered, ref.scheme, ref.authority, p, ref.query, ref.fragment)
    else
      val (tAuth, tPath, tQuery) =
        if ref.authority.isDefined then
          (ref.authority, UriReference.removeDotSegments(ref.path), ref.query)
        else if ref.path.isEmpty then (this.authority, this.path, ref.query.orElse(this.query))
        else
          val merged =
            if ref.path.startsWith("/") then UriReference.removeDotSegments(ref.path)
            else
              UriReference.removeDotSegments(
                UriReference.mergePath(this.authority.isDefined, this.path, ref.path)
              )
          (this.authority, merged, ref.query)
      val rendered = UriReference.compose(this.scheme, tAuth, tPath, tQuery, ref.fragment)
      new UriReference(rendered, this.scheme, tAuth, tPath, tQuery, ref.fragment)

  /** Classify and decode this URI's fragment per RFC 6901 §6 and draft-07 plain-name `$id`.
    *
    * Single-pass UTF-8 percent-decoding runs BEFORE splitting on `/` and unescaping `~1`/`~0`.
    */
  def decodeFragment(
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, ReferenceFragment] =
    fragment match
      case None => Result.succeed(ReferenceFragment.WholeResource)
      case Some("") => Result.succeed(ReferenceFragment.WholeResource)
      case Some(frag) =>
        UriReference.percentDecodeUtf8(frag).flatMap { decoded =>
          if decoded.isEmpty then Result.succeed(ReferenceFragment.WholeResource)
          else if decoded.charAt(0) == '/' then
            JsonPointer.parse(decoded, limits) match
              case Result.Success(ptr) => Result.succeed(ReferenceFragment.PointerFragment(ptr))
              case Result.Failure(d) =>
                Result.fail(
                  if d.code == DiagnosticCode.LimitExceeded then d
                  else d.copy(code = DiagnosticCode.InvalidReference)
                )
              case Result.Panic(ex) =>
                Result.fail(JsonDiagnostic(DiagnosticCode.InvalidReference, ex.getMessage))
          else if UriReference.isPlainNameIdentifier(decoded) then
            Result.succeed(ReferenceFragment.IdentifierFragment(decoded))
          else
            Result.fail(
              JsonDiagnostic(
                DiagnosticCode.InvalidReference,
                s"Invalid reference fragment '#$frag'"
              )
            )
        }

  override def equals(that: Any): Boolean =
    that match
      case other: UriReference => this.raw == other.raw
      case _ => false

  override def hashCode: Int = raw.hashCode
  override def toString: String = raw
end UriReference

object UriReference:
  given CanEqual[UriReference, UriReference] = CanEqual.derived

  private def hexVal(c: Char): Int =
    if c >= '0' && c <= '9' then c - '0'
    else if c >= 'a' && c <= 'f' then c - 'a' + 10
    else if c >= 'A' && c <= 'F' then c - 'A' + 10
    else -1

  private[openrpc] def isPlainNameIdentifier(text: String): Boolean =
    if text.isEmpty then false
    else
      val c0 = text.charAt(0)
      val firstOk = (c0 >= 'A' && c0 <= 'Z') || (c0 >= 'a' && c0 <= 'z')
      firstOk && text.forall { c =>
        (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ||
        c == '.' || c == '_' || c == ':' || c == '-'
      }

  /** Strict single-pass RFC 3986 `%XX` -> UTF-8 bytes -> strict UTF-8 string decoding. */
  private[openrpc] def percentDecodeUtf8(text: String): Result[JsonDiagnostic, String] =
    val len = text.length
    val bytes = mutable.ArrayBuffer.empty[Byte]
    var i = 0
    while i < len do
      val c = text.charAt(i)
      if c == '%' then
        if i + 2 >= len then
          return Result.fail(
            JsonDiagnostic(
              DiagnosticCode.InvalidReference,
              s"Incomplete percent-encoding in '$text'"
            )
          )
        val hi = hexVal(text.charAt(i + 1))
        val lo = hexVal(text.charAt(i + 2))
        if hi < 0 || lo < 0 then
          return Result.fail(
            JsonDiagnostic(DiagnosticCode.InvalidReference, s"Invalid percent-encoding in '$text'")
          )
        bytes += ((hi << 4) | lo).toByte
        i += 3
      else if Character.isHighSurrogate(c) then
        if i + 1 >= len || !Character.isLowSurrogate(text.charAt(i + 1)) then
          return Result.fail(
            JsonDiagnostic(DiagnosticCode.InvalidReference, s"Unpaired surrogate in '$text'")
          )
        val utf8 = text.substring(i, i + 2).getBytes(StandardCharsets.UTF_8)
        bytes ++= utf8
        i += 2
      else if Character.isLowSurrogate(c) then
        return Result.fail(
          JsonDiagnostic(DiagnosticCode.InvalidReference, s"Unpaired surrogate in '$text'")
        )
      else
        val utf8 = c.toString.getBytes(StandardCharsets.UTF_8)
        bytes ++= utf8
        i += 1
      end if
    end while

    val decoder = StandardCharsets.UTF_8
      .newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
    try Result.succeed(decoder.decode(ByteBuffer.wrap(bytes.toArray)).toString)
    catch
      case _: CharacterCodingException =>
        Result.fail(
          JsonDiagnostic(
            DiagnosticCode.InvalidReference,
            s"Percent-decoded fragment is not valid UTF-8: '$text'"
          )
        )
  end percentDecodeUtf8

  private def isSchemeChar(c: Char, first: Boolean): Boolean =
    if first then (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
    else
      (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.'

  private[openrpc] def compose(
      scheme: Option[String],
      authority: Option[String],
      path: String,
      query: Option[String],
      fragment: Option[String]
  ): String =
    val sb = new java.lang.StringBuilder()
    scheme.foreach { s => sb.append(s); sb.append(':') }
    authority.foreach { a => sb.append("//"); sb.append(a) }
    sb.append(path)
    query.foreach { q => sb.append('?'); sb.append(q) }
    fragment.foreach { f => sb.append('#'); sb.append(f) }
    sb.toString

  private[openrpc] def mergePath(
      hasBaseAuthority: Boolean,
      basePath: String,
      relPath: String
  ): String =
    if hasBaseAuthority && basePath.isEmpty then "/" + relPath
    else
      val slash = basePath.lastIndexOf('/')
      if slash < 0 then relPath
      else basePath.substring(0, slash + 1) + relPath

  private[openrpc] def normalizeAuthority(auth: String): String =
    val atIdx = auth.indexOf('@')
    val (userInfo, hostPort) =
      if atIdx >= 0 then (auth.substring(0, atIdx + 1), auth.substring(atIdx + 1))
      else ("", auth)
    val loweredHostPort =
      if hostPort.startsWith("[") then
        val close = hostPort.indexOf(']')
        if close >= 0 then
          hostPort.substring(0, close + 1).toLowerCase(java.util.Locale.ROOT) + hostPort.substring(
            close + 1
          )
        else hostPort.toLowerCase(java.util.Locale.ROOT)
      else
        val colon = hostPort.lastIndexOf(':')
        if colon >= 0 then
          hostPort.substring(0, colon).toLowerCase(java.util.Locale.ROOT) + hostPort.substring(
            colon
          )
        else hostPort.toLowerCase(java.util.Locale.ROOT)
    userInfo + loweredHostPort
  end normalizeAuthority

  private[openrpc] def removeDotSegments(path: String): String =
    val len = path.length
    var pos = 0
    val out = mutable.ArrayBuffer.empty[String]
    while pos < len do
      val rem = len - pos
      if path.startsWith("../", pos) then pos += 3
      else if path.startsWith("./", pos) then pos += 2
      else if path.startsWith("/./", pos) then pos += 2 // leaves leading '/' at pos
      else if rem == 2 && path.charAt(pos) == '/' && path.charAt(pos + 1) == '.' then
        out += "/"
        pos = len
      else if path.startsWith("/../", pos) then
        pos += 3 // leaves leading '/' at pos
        if out.nonEmpty then
          val _ = out.remove(out.length - 1)
      else if rem == 3 && path.startsWith("/..", pos) then
        if out.nonEmpty then
          val _ = out.remove(out.length - 1)
        out += "/"
        pos = len
      else if (rem == 1 && path.charAt(pos) == '.') || (rem == 2 && path.startsWith("..", pos)) then
        pos = len
      else
        val start = if path.charAt(pos) == '/' then pos + 1 else pos
        val nextSlash = path.indexOf('/', start)
        if nextSlash < 0 then
          out += path.substring(pos)
          pos = len
        else
          out += path.substring(pos, nextSlash)
          pos = nextSlash
      end if
    end while
    out.mkString
  end removeDotSegments

  def parse(
      text: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, UriReference] =
    if text == null then
      return Result.fail(
        JsonDiagnostic(DiagnosticCode.InvalidReference, "URI reference must not be null")
      )
    if text.length > limits.maxSource then
      return Result.fail(
        JsonDiagnostic(
          DiagnosticCode.LimitExceeded,
          s"URI reference exceeds maxSource (${limits.maxSource})"
        )
      )
    if ExactJson.hasUnpairedSurrogate(text) then
      return Result.fail(
        JsonDiagnostic(
          DiagnosticCode.InvalidReference,
          "URI reference contains an unpaired UTF-16 surrogate"
        )
      )
    val len = text.length
    var i = 0
    while i < len do
      val c = text.charAt(i)
      if c <= 0x20 || c == 0x7f || c == '<' || c == '>' || c == '"' || c == '{' || c == '}' || c == '|' || c == '\\' || c == '^' || c == '`'
      then
        return Result.fail(
          JsonDiagnostic(
            DiagnosticCode.InvalidReference,
            s"Illegal character '$c' in URI reference '$text'"
          )
        )
      if c == '%' then
        if i + 2 >= len || hexVal(text.charAt(i + 1)) < 0 || hexVal(text.charAt(i + 2)) < 0 then
          return Result.fail(
            JsonDiagnostic(
              DiagnosticCode.InvalidReference,
              s"Malformed percent-encoding in URI reference '$text'"
            )
          )
      i += 1
    end while

    // Split fragment at first '#'
    val hashIdx = text.indexOf('#')
    val (beforeFrag, frag) =
      if hashIdx >= 0 then (text.substring(0, hashIdx), Some(text.substring(hashIdx + 1)))
      else (text, None)
    if frag.exists(_.contains('#')) then
      return Result.fail(
        JsonDiagnostic(DiagnosticCode.InvalidReference, s"Multiple '#' in URI reference '$text'")
      )

    // Split query at first '?'
    val qIdx = beforeFrag.indexOf('?')
    val (beforeQuery, query) =
      if qIdx >= 0 then (beforeFrag.substring(0, qIdx), Some(beforeFrag.substring(qIdx + 1)))
      else (beforeFrag, None)

    // Parse optional scheme before ':' (only if no '/', '?', '#' precedes ':')
    val colonIdx = beforeQuery.indexOf(':')
    val slashIdx = beforeQuery.indexOf('/')
    val (scheme, rest) =
      if colonIdx > 0 && (slashIdx < 0 || colonIdx < slashIdx) then
        val candidate = beforeQuery.substring(0, colonIdx)
        var ok = isSchemeChar(candidate.charAt(0), first = true)
        var k = 1
        while ok && k < candidate.length do
          ok = isSchemeChar(candidate.charAt(k), first = false)
          k += 1
        if !ok then
          return Result.fail(
            JsonDiagnostic(
              DiagnosticCode.InvalidReference,
              s"Invalid URI scheme '$candidate' in '$text'"
            )
          )
        (Some(candidate), beforeQuery.substring(colonIdx + 1))
      else if colonIdx == 0 then
        return Result.fail(
          JsonDiagnostic(DiagnosticCode.InvalidReference, s"Empty URI scheme in '$text'")
        )
      else (None, beforeQuery)

    // Parse optional authority starting with "//"
    val (authority, path) =
      if rest.startsWith("//") then
        val afterSlashes = rest.substring(2)
        val pathStart = afterSlashes.indexOf('/')
        if pathStart < 0 then (Some(afterSlashes), "")
        else (Some(afterSlashes.substring(0, pathStart)), afterSlashes.substring(pathStart))
      else (None, rest)

    Result.succeed(new UriReference(text, scheme, authority, path, query, frag))
  end parse
end UriReference

/** OpenRPC `$ref` object retaining its full raw `JsonValue.Obj` so siblings/extensions round-trip
  * losslessly and remain visible to `Artifact` validation.
  */
final case class ReferenceObject(
    ref: UriReference,
    raw: JsonValue.Obj
) derives CanEqual:
  def hasSiblings: Boolean = raw.size > 1

object ReferenceObject:
  def apply(ref: UriReference): ReferenceObject =
    ReferenceObject(ref, JsonValue.objUnsafe(Vector("$ref" -> JsonValue.Str(ref.raw))))

  def parse(
      refText: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, ReferenceObject] =
    UriReference.parse(refText, limits).map(apply)

/** Polymorphic OpenRPC site holding either an inline typed object or a `$ref` `ReferenceObject`. */
enum InlineOrRef[+A] derives CanEqual:
  case Inline(value: A)
  case Ref(reference: ReferenceObject)

/** One explicit immutable external document supplied to zero-I/O reference resolution. */
final case class Resource private[openrpc] (
    uri: UriReference,
    document: JsonValue,
    aliases: Vector[UriReference],
    schemaRoots: Vector[JsonPointer]
) derives CanEqual

object Resource:
  def create(
      uri: UriReference,
      document: JsonValue,
      aliases: Vector[UriReference] = Vector.empty,
      schemaRoots: Vector[JsonPointer] = Vector.empty,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, Resource] =
    if !uri.isAbsolute || uri.fragment.isDefined then
      return Result.fail(
        JsonDiagnostic(
          DiagnosticCode.InvalidReference,
          s"Resource URI must be absolute and fragment-free: '${uri.raw}'"
        )
      )
    var i = 0
    while i < aliases.length do
      val a = aliases(i)
      if !a.isAbsolute || a.fragment.isDefined then
        return Result.fail(
          JsonDiagnostic(
            DiagnosticCode.InvalidReference,
            s"Resource alias URI must be absolute and fragment-free: '${a.raw}'"
          )
        )
      i += 1
    // Count nodes iteratively to enforce limits.maxNodes / maxDepth on supplied resources.
    val stack = mutable.Stack[(JsonValue, Int)]()
    stack.push((document, 0))
    var count = 0
    while stack.nonEmpty do
      val (v, d) = stack.pop()
      count += 1
      if count > limits.maxNodes then
        return Result.fail(
          JsonDiagnostic(
            DiagnosticCode.LimitExceeded,
            s"Resource node count exceeds maxNodes (${limits.maxNodes})"
          )
        )
      if d > limits.maxDepth then
        return Result.fail(
          JsonDiagnostic(
            DiagnosticCode.LimitExceeded,
            s"Resource nesting depth exceeds maxDepth (${limits.maxDepth})"
          )
        )
      v match
        case JsonValue.Arr(items) =>
          var j = items.length - 1
          while j >= 0 do
            stack.push((items(j), d + 1))
            j -= 1
        case o: JsonValue.Obj =>
          var j = o.fields.length - 1
          while j >= 0 do
            stack.push((o.fields(j)._2, d + 1))
            j -= 1
        case _ => ()
    end while
    var rIdx = 0
    while rIdx < schemaRoots.length do
      val ptr = schemaRoots(rIdx)
      if ptr.evaluate(document).isEmpty then
        return Result.fail(
          JsonDiagnostic(
            DiagnosticCode.UnresolvedReference,
            s"Declared schema root '${ptr.render}' does not exist in resource '${uri.raw}'"
          )
        )
      rIdx += 1
    Result.succeed(new Resource(uri, document, aliases, schemaRoots))
  end create

  /** Convenience factory for a standalone JSON Schema resource whose document root is a schema. */
  def schema(
      uri: UriReference,
      document: JsonValue,
      aliases: Vector[UriReference] = Vector.empty,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, Resource] =
    create(uri, document, aliases, Vector(JsonPointer.Root), limits)
end Resource

/** Explicit immutable set of external resources; zero I/O or network lookup is ever performed. */
final class ResourceSet private[openrpc] (
    val resources: Vector[Resource],
    private val byIdentity: Map[String, Resource]
):
  def isEmpty: Boolean = resources.isEmpty
  def get(uri: UriReference): Option[Resource] = byIdentity.get(uri.identity)
  def contains(uri: UriReference): Boolean = byIdentity.contains(uri.identity)

  override def equals(that: Any): Boolean =
    that match
      case other: ResourceSet => this.resources == other.resources
      case _ => false

  override def hashCode: Int = resources.hashCode

object ResourceSet:
  given CanEqual[ResourceSet, ResourceSet] = CanEqual.derived

  val empty: ResourceSet = new ResourceSet(Vector.empty, Map.empty)

  def create(
      resources: Vector[Resource],
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, ResourceSet] =
    val map = mutable.HashMap.empty[String, Resource]
    var i = 0
    while i < resources.length do
      val r = resources(i)
      val uris = r.uri +: r.aliases
      var j = 0
      while j < uris.length do
        val id = uris(j).identity
        map.get(id) match
          case Some(existing) =>
            existing.document.deepEquals(r.document, numeric = false, limits = limits) match
              case Result.Success(true) => ()
              case Result.Success(false) =>
                return Result.fail(
                  JsonDiagnostic(
                    DiagnosticCode.ConflictingIdentifier,
                    s"Conflicting resources registered for URI '${uris(j).raw}'"
                  )
                )
              case Result.Failure(d) => return Result.fail(d)
              case Result.Panic(ex) =>
                return Result.fail(JsonDiagnostic(DiagnosticCode.InvalidValue, ex.getMessage))
          case None =>
            map.put(id, r)
        end match
        j += 1
      end while
      i += 1
    end while
    Result.succeed(new ResourceSet(resources, map.toMap))
  end create
end ResourceSet
