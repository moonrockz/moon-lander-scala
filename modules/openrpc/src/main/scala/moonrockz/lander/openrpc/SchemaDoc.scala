package moonrockz.lander.openrpc

import kyo.Result
import scala.collection.mutable

/** Draft-07 schema document retaining every keyword, annotation, unknown keyword, and exact JSON
  * value losslessly.
  */
enum SchemaDoc derives CanEqual:
  case BoolSchema(value: Boolean)
  case ObjectSchema(raw: JsonValue.Obj)

  def toJson: JsonValue = this match
    case BoolSchema(b) => JsonValue.Bool(b)
    case ObjectSchema(obj) => obj

object SchemaDoc:
  val Draft07Uris: Set[String] = Set(
    "http://json-schema.org/draft-07/schema",
    "http://json-schema.org/draft-07/schema#",
    "https://json-schema.org/draft-07/schema",
    "https://json-schema.org/draft-07/schema#"
  )

  val SimpleTypes: Set[String] =
    Set("array", "boolean", "integer", "null", "number", "object", "string")

  def isDraft07Dialect(uri: String): Boolean =
    Draft07Uris.contains(uri)

  def fromJson(
      value: JsonValue,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, SchemaDoc] =
    value match
      case JsonValue.Bool(b) => Result.succeed(BoolSchema(b))
      case o: JsonValue.Obj =>
        val stack = mutable.Stack[(JsonValue, Int)]()
        stack.push((o, 0))
        var count = 0
        while stack.nonEmpty do
          val (cur, d) = stack.pop()
          count += 1
          if count > limits.maxNodes then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Schema exceeds maxNodes (${limits.maxNodes})"
              )
            )
          if d > limits.maxDepth then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Schema exceeds maxDepth (${limits.maxDepth})"
              )
            )
          cur match
            case JsonValue.Arr(items) =>
              var i = items.length - 1
              while i >= 0 do
                stack.push((items(i), d + 1))
                i -= 1
            case obj: JsonValue.Obj =>
              var i = obj.fields.length - 1
              while i >= 0 do
                stack.push((obj.fields(i)._2, d + 1))
                i -= 1
            case _ => ()
        end while
        Result.succeed(ObjectSchema(o))
      case _ =>
        Result.fail(
          JsonDiagnostic(DiagnosticCode.WrongType, "Schema must be a JSON boolean or object")
        )

  private def stripLeadingZeros(s: String): String =
    var i = 0
    val len = s.length
    while i < len - 1 && s.charAt(i) == '0' do i += 1
    if i == 0 then s else s.substring(i)

  private def compareUnsignedDecimal(a: String, b: String): Int =
    val sa = stripLeadingZeros(a)
    val sb = stripLeadingZeros(b)
    if sa.length != sb.length then Integer.compare(sa.length, sb.length)
    else sa.compareTo(sb)

  /** Pure cross-platform ECMA-262 regular expression syntax checker (no `java.util.regex` quirks).
    *
    * Validates balanced parentheses/brackets/braces, character classes (including reversed ranges
    * and `[\b]`), quantifier targets (rejecting assertion quantifiers such as `(?<=a)+`) and
    * `{m,n}` bounds in O(n) without `BigInt`, group prefixes (`(?:`, `(?=`, `(?!`, `(?<=`, `(?<!`,
    * `(?<name>`), and escape sequences (`\xHH`, `\uHHHH`, `\u{...}`, `\cA`, `\p{...}` / `\P{...}`).
    */
  def validateEcma262Pattern(pattern: String): Result[String, Unit] =
    if pattern == null then return Result.fail("Pattern must not be null")
    val len = pattern.length
    var pos = 0

    def isHex(c: Char): Boolean =
      (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')

    def checkQuantifier(): Result[String, Unit] =
      if pos >= len then return Result.unit
      val c = pattern.charAt(pos)
      if c == '*' || c == '+' || c == '?' then
        pos += 1
        if pos < len && pattern.charAt(pos) == '?' then pos += 1
        Result.unit
      else if c == '{' then
        val save = pos
        pos += 1
        val minStart = pos
        while pos < len && pattern.charAt(pos) >= '0' && pattern.charAt(pos) <= '9' do pos += 1
        if pos == minStart then
          pos = save
          Result.unit
        else
          val minStr = pattern.substring(minStart, pos)
          var maxStr: Option[String] = None
          if pos < len && pattern.charAt(pos) == ',' then
            pos += 1
            val maxStart = pos
            while pos < len && pattern.charAt(pos) >= '0' && pattern.charAt(pos) <= '9' do pos += 1
            if pos > maxStart then maxStr = Some(pattern.substring(maxStart, pos))
          if pos < len && pattern.charAt(pos) == '}' then
            pos += 1
            maxStr match
              case Some(mx) if compareUnsignedDecimal(mx, minStr) < 0 =>
                return Result.fail(s"Invalid quantifier range {$minStr,$mx}")
              case _ => ()
            if pos < len && pattern.charAt(pos) == '?' then pos += 1
            Result.unit
          else
            pos = save
            Result.unit
        end if
      else Result.unit
      end if
    end checkQuantifier

    def parseEscape(inClass: Boolean): Result[String, Option[Int]] =
      pos += 1 // consume '\\'
      if pos >= len then return Result.fail("Trailing backslash in regex")
      val c = pattern.charAt(pos)
      c match
        case 'x' =>
          if pos + 2 < len && isHex(pattern.charAt(pos + 1)) && isHex(pattern.charAt(pos + 2)) then
            val v = Integer.parseInt(pattern.substring(pos + 1, pos + 3), 16)
            pos += 3
            Result.succeed(Some(v))
          else Result.fail("Invalid \\x hex escape in regex")
        case 'u' =>
          if pos + 1 < len && pattern.charAt(pos + 1) == '{' then
            val end = pattern.indexOf('}', pos + 2)
            if end < 0 || end == pos + 2 then Result.fail("Malformed \\u{...} escape in regex")
            else
              val hex = pattern.substring(pos + 2, end)
              if !hex.forall(isHex) then Result.fail("Invalid hex digit in \\u{...} escape")
              else
                val trimmed = stripLeadingZeros(hex)
                if trimmed.length > 6 then
                  Result.fail("Unicode code point out of range in \\u{...}")
                else
                  val cp = Integer.parseInt(trimmed, 16)
                  if cp > 0x10ffff then Result.fail("Unicode code point out of range in \\u{...}")
                  else
                    pos = end + 1
                    Result.succeed(Some(cp))
          else if pos + 4 < len && (1 to 4).forall(k => isHex(pattern.charAt(pos + k))) then
            val v = Integer.parseInt(pattern.substring(pos + 1, pos + 5), 16)
            pos += 5
            Result.succeed(Some(v))
          else Result.fail("Invalid \\u escape in regex")
        case 'c' =>
          if pos + 1 < len then
            val ch = pattern.charAt(pos + 1)
            if (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') then
              pos += 2
              Result.succeed(Some(ch.toInt & 0x1f))
            else Result.fail(s"Invalid control escape '\\c$ch' in regex")
          else Result.fail("Incomplete \\c control escape in regex")
        case 'p' | 'P' =>
          if pos + 1 < len && pattern.charAt(pos + 1) == '{' then
            val end = pattern.indexOf('}', pos + 2)
            if end < 0 || end == pos + 2 then Result.fail("Malformed \\p{...} property escape")
            else
              val body = pattern.substring(pos + 2, end)
              if !body.forall(ch =>
                  (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '='
                )
              then Result.fail(s"Invalid Unicode property name '$body'")
              else
                pos = end + 1
                Result.succeed(None)
          else
            pos += 1
            Result.succeed(None)
        case 'd' | 'D' | 's' | 'S' | 'w' | 'W' =>
          pos += 1
          Result.succeed(None)
        case 'b' =>
          pos += 1
          if inClass then Result.succeed(Some(0x08)) else Result.succeed(None)
        case 'B' if !inClass =>
          pos += 1
          Result.succeed(None)
        case 't' => pos += 1; Result.succeed(Some('\t'.toInt))
        case 'n' => pos += 1; Result.succeed(Some('\n'.toInt))
        case 'r' => pos += 1; Result.succeed(Some('\r'.toInt))
        case 'f' => pos += 1; Result.succeed(Some('\f'.toInt))
        case 'v' => pos += 1; Result.succeed(Some(0x0b))
        case '0' => pos += 1; Result.succeed(Some(0))
        case ch =>
          pos += 1
          Result.succeed(Some(ch.toInt))
      end match
    end parseEscape

    def parseCharClass(): Result[String, Unit] =
      pos += 1 // consume '['
      if pos < len && pattern.charAt(pos) == '^' then pos += 1
      var prevAtom: Option[Int] = None
      var hasPrev = false
      while pos < len do
        val c = pattern.charAt(pos)
        if c == ']' then
          pos += 1
          return Result.unit
        else if c == '-' && hasPrev && pos + 1 < len && pattern.charAt(pos + 1) != ']' then
          pos += 1 // consume '-'
          val nextAtom =
            if pattern.charAt(pos) == '\\' then
              parseEscape(inClass = true) match
                case Result.Success(v) => v
                case Result.Failure(e) => return Result.fail(e)
                case Result.Panic(ex) => return Result.fail(ex.getMessage)
            else
              val ch = pattern.charAt(pos).toInt
              pos += 1
              Some(ch)
          (prevAtom, nextAtom) match
            case (Some(lo), Some(hi)) if lo > hi =>
              return Result.fail("Character class range out of order")
            case (None, _) | (_, None) =>
              return Result.fail("Invalid character class range with shorthand escape")
            case _ => ()
          prevAtom = None
          hasPrev = false
        else if c == '\\' then
          parseEscape(inClass = true) match
            case Result.Success(v) =>
              prevAtom = v
              hasPrev = true
            case Result.Failure(e) => return Result.fail(e)
            case Result.Panic(ex) => return Result.fail(ex.getMessage)
        else
          prevAtom = Some(c.toInt)
          hasPrev = true
          pos += 1
        end if
      end while
      Result.fail("Unterminated character class '[' in regex")
    end parseCharClass

    val groupIsAssertion = mutable.Stack[Boolean]()
    val seenGroupNames = mutable.HashSet.empty[String]
    var canQuantify = false
    while pos < len do
      val c = pattern.charAt(pos)
      c match
        case '\\' =>
          val before = pos
          parseEscape(inClass = false) match
            case Result.Success(_) =>
              val isAssertion =
                before + 1 < len && (pattern.charAt(before + 1) == 'b' || pattern.charAt(
                  before + 1
                ) == 'B')
              canQuantify = !isAssertion
            case Result.Failure(e) => return Result.fail(e)
            case Result.Panic(ex) => return Result.fail(ex.getMessage)
        case '[' =>
          parseCharClass() match
            case Result.Success(_) => canQuantify = true
            case Result.Failure(e) => return Result.fail(e)
            case Result.Panic(ex) => return Result.fail(ex.getMessage)
        case '(' =>
          pos += 1
          var isAssertion = false
          if pos < len && pattern.charAt(pos) == '?' then
            pos += 1
            if pos >= len then return Result.fail("Incomplete group prefix '(?' in regex")
            pattern.charAt(pos) match
              case ':' => pos += 1
              case '=' | '!' =>
                isAssertion = true
                pos += 1
              case '<' =>
                pos += 1
                if pos >= len then return Result.fail("Incomplete lookbehind or named group '(?<'")
                pattern.charAt(pos) match
                  case '=' | '!' =>
                    isAssertion = true
                    pos += 1
                  case _ =>
                    val end = pattern.indexOf('>', pos)
                    if end <= pos then
                      return Result.fail("Malformed named capture group '(?<name>'")
                    val name = pattern.substring(pos, end)
                    val c0 = name.charAt(0)
                    val firstOk = Character.isLetter(c0) || c0 == '_' || c0 == '$'
                    if !firstOk || !name.forall(ch =>
                        Character.isLetterOrDigit(ch) || ch == '_' || ch == '$'
                      )
                    then return Result.fail(s"Invalid named capture group '$name'")
                    if !seenGroupNames.add(name) then
                      return Result.fail(s"Duplicate capture group name '$name'")
                    pos = end + 1
                end match
              case other =>
                return Result.fail(s"Invalid group prefix '(?$other' in regex")
            end match
          end if
          groupIsAssertion.push(isAssertion)
          canQuantify = false
        case ')' =>
          if groupIsAssertion.isEmpty then return Result.fail("Unmatched ')' in regex")
          val wasAssertion = groupIsAssertion.pop()
          pos += 1
          canQuantify = !wasAssertion
        case '|' =>
          pos += 1
          canQuantify = false
        case '^' | '$' =>
          pos += 1
          canQuantify = false
        case '*' | '+' | '?' =>
          if !canQuantify then return Result.fail(s"Nothing to repeat before '$c'")
          checkQuantifier() match
            case Result.Success(_) => canQuantify = false
            case Result.Failure(e) => return Result.fail(e)
            case Result.Panic(ex) => return Result.fail(ex.getMessage)
        case '{' =>
          val before = pos
          checkQuantifier() match
            case Result.Success(_) =>
              if pos > before then
                if !canQuantify then
                  return Result.fail("Nothing to repeat before '{...}' quantifier")
                canQuantify = false
              else
                pos += 1
                canQuantify = true
            case Result.Failure(e) => return Result.fail(e)
            case Result.Panic(ex) => return Result.fail(ex.getMessage)
        case _ =>
          pos += 1
          canQuantify = true
      end match
    end while

    if groupIsAssertion.nonEmpty then Result.fail("Unclosed '(' group in regex")
    else Result.unit
  end validateEcma262Pattern
end SchemaDoc

/** Resolved location returned by `SchemaIndex.resolve`. */
final case class ResolvedLocation(
    resource: Option[UriReference],
    pointer: JsonPointer,
    target: JsonValue
) derives CanEqual:
  def identity: String =
    resource.map(_.identity).getOrElse("") + "#" + pointer.render

/** Pure iterative draft-07 `$id` / `$ref` scope index across explicit resources and input document.
  *
  * Walks ONLY declared draft-07 schema roots (and schemas reached via `$ref` from them), ignoring
  * literal keywords, unknown keywords, `$ref` siblings, and declared foreign dialects.
  */
final class SchemaIndex private[openrpc] (
    private val resources: ResourceSet,
    private val input: Option[JsonValue],
    private val inputBase: Option[UriReference],
    private val ids: Map[String, ResolvedLocation],
    private val plainNames: Map[String, ResolvedLocation],
    private val scopes: Map[String, Option[UriReference]],
    val diagnostics: Vector[(JsonDiagnostic, Option[UriReference])],
    val isComplete: Boolean
):
  def scopeAt(resource: Option[UriReference], path: Vector[String]): Option[UriReference] =
    val key = SchemaIndex.siteKey(resource, path)
    scopes.getOrElse(key, resource.orElse(inputBase))

  def resolve(
      ref: UriReference,
      base: Option[UriReference],
      limits: JsonLimits = JsonLimits.Default
  ): Either[Vector[JsonDiagnostic], ResolvedLocation] =
    val isSameDocument =
      ref.scheme.isEmpty && ref.authority.isEmpty && ref.path.isEmpty && ref.query.isEmpty

    // 1. Resolve target base location (physical resource root or embedded `$id` schema location).
    val targetLoc: ResolvedLocation =
      if isSameDocument then
        base match
          case None =>
            input match
              case Some(v) => ResolvedLocation(inputBase, JsonPointer.Root, v)
              case None =>
                return Left(
                  Vector(
                    JsonDiagnostic(
                      DiagnosticCode.UnavailableResource,
                      s"Target document unavailable for reference '${ref.raw}'"
                    )
                  )
                )
          case Some(b) =>
            val id = b.identity
            ids.get(id) match
              case Some(loc) => loc
              case None if !b.isAbsolute =>
                return Left(
                  Vector(
                    JsonDiagnostic(
                      DiagnosticCode.MissingBaseUri,
                      s"Relative scope '${b.raw}' requires an absolute base URI to resolve '${ref.raw}'"
                    )
                  )
                )
              case None =>
                resources.get(b) match
                  case Some(r) => ResolvedLocation(Some(r.uri), JsonPointer.Root, r.document)
                  case None =>
                    if input.isDefined && inputBase.exists(_.identity == id) then
                      ResolvedLocation(inputBase, JsonPointer.Root, input.get)
                    else
                      return Left(
                        Vector(
                          JsonDiagnostic(
                            DiagnosticCode.UnavailableResource,
                            s"Base resource '${b.raw}' is not present in ResourceSet"
                          )
                        )
                      )
            end match
      else
        val resolvedUri: UriReference =
          if ref.isAbsolute then ref.resolve(ref)
          else
            base match
              case Some(b) if b.isAbsolute => b.resolve(ref)
              case _ =>
                return Left(
                  Vector(
                    JsonDiagnostic(
                      DiagnosticCode.MissingBaseUri,
                      s"Relative reference '${ref.raw}' requires an absolute base URI"
                    )
                  )
                )
        val docUri = resolvedUri.withoutFragment
        val id = docUri.identity
        ids.get(id) match
          case Some(loc) => loc
          case None =>
            resources.get(docUri) match
              case Some(r) => ResolvedLocation(Some(r.uri), JsonPointer.Root, r.document)
              case None =>
                if input.isDefined && inputBase.exists(_.identity == id) then
                  ResolvedLocation(inputBase, JsonPointer.Root, input.get)
                else
                  return Left(
                    Vector(
                      JsonDiagnostic(
                        DiagnosticCode.UnavailableResource,
                        s"External resource '${docUri.raw}' is not present in ResourceSet"
                      )
                    )
                  )
        end match

    // 2. Apply fragment against targetLoc (works uniformly for document roots and embedded `$id` scopes).
    ref.decodeFragment(limits) match
      case Result.Failure(d) => Left(Vector(d))
      case Result.Panic(ex) =>
        Left(Vector(JsonDiagnostic(DiagnosticCode.InvalidReference, ex.getMessage)))
      case Result.Success(ReferenceFragment.WholeResource) =>
        Right(targetLoc)
      case Result.Success(ReferenceFragment.PointerFragment(ptr)) =>
        ptr.evaluate(targetLoc.target) match
          case Some(found) =>
            JsonPointer.fromTokens(targetLoc.pointer.tokens ++ ptr.tokens, limits) match
              case Result.Success(combined) =>
                Right(ResolvedLocation(targetLoc.resource, combined, found))
              case Result.Failure(d) => Left(Vector(d))
              case Result.Panic(ex) =>
                Left(Vector(JsonDiagnostic(DiagnosticCode.InvalidPointer, ex.getMessage)))
          case None =>
            Left(
              Vector(
                JsonDiagnostic(
                  DiagnosticCode.UnresolvedReference,
                  s"Pointer '${ptr.render}' does not exist in target resource for '${ref.raw}'"
                )
              )
            )
      case Result.Success(ReferenceFragment.IdentifierFragment(name)) =>
        plainNames.get(targetLoc.identity + "#" + name) match
          case Some(loc) => Right(loc)
          case None =>
            Left(
              Vector(
                JsonDiagnostic(
                  DiagnosticCode.UnresolvedReference,
                  s"Plain-name identifier '#$name' not found for '${ref.raw}'"
                )
              )
            )
    end match
  end resolve
end SchemaIndex

object SchemaIndex:
  private[openrpc] def siteKey(resource: Option[UriReference], path: Vector[String]): String =
    resource.map(_.identity).getOrElse("") + "#" + new JsonPointer(path).render

  final private case class WalkItem(
      value: JsonValue,
      owner: Option[UriReference],
      path: Vector[String],
      scope: Option[UriReference],
      scopeRoot: String,
      depth: Int
  )

  def build(
      resources: ResourceSet,
      input: Option[JsonValue] = None,
      inputBase: Option[UriReference] = None,
      inputRoots: Vector[JsonPointer] = Vector.empty,
      limits: JsonLimits = JsonLimits.Default
  ): SchemaIndex =
    val ids = mutable.HashMap.empty[String, ResolvedLocation]
    val plainNames = mutable.HashMap.empty[String, ResolvedLocation]
    val scopes = mutable.HashMap.empty[String, Option[UriReference]]
    val diags = mutable.ArrayBuffer.empty[(JsonDiagnostic, Option[UriReference])]
    val pendingRefs = mutable.ArrayBuffer.empty[(UriReference, Option[UriReference])]
    var complete = true

    def report(d: JsonDiagnostic, owner: Option[UriReference], keepComplete: Boolean = true): Unit =
      if !keepComplete then complete = false
      if diags.length < limits.maxFindings then diags += (d -> owner)
      else complete = false

    def bindId(scopeUri: UriReference, loc: ResolvedLocation): Boolean =
      val identity = scopeUri.identity
      val existingOpt = ids.get(identity).orElse {
        resources
          .get(scopeUri)
          .map(r => ResolvedLocation(Some(r.uri), JsonPointer.Root, r.document))
          .orElse {
            (input, inputBase) match
              case (Some(v), Some(b)) if b.identity == identity =>
                Some(ResolvedLocation(Some(b), JsonPointer.Root, v))
              case _ => None
          }
      }
      existingOpt match
        case Some(existing) if existing.identity != loc.identity =>
          report(
            JsonDiagnostic(
              DiagnosticCode.ConflictingIdentifier,
              s"Schema identifier '${scopeUri.raw}' already names '${existing.identity}'",
              path = loc.pointer.tokens :+ "$id"
            ),
            loc.resource
          )
          false
        case _ =>
          val _ = ids.put(identity, loc)
          true
    end bindId

    def bindName(scopeRoot: String, name: String, loc: ResolvedLocation): Unit =
      val key = scopeRoot + "#" + name
      plainNames.get(key) match
        case Some(existing) if existing.identity != loc.identity =>
          report(
            JsonDiagnostic(
              DiagnosticCode.ConflictingIdentifier,
              s"Schema identifier fragment '#$name' already names '${existing.identity}'",
              path = loc.pointer.tokens :+ "$id"
            ),
            loc.resource
          )
        case _ =>
          val _ = plainNames.put(key, loc)

    val stack = mutable.Stack[WalkItem]()
    var visited = 0

    def pushRoot(doc: JsonValue, owner: Option[UriReference], rootPtr: JsonPointer): Unit =
      rootPtr.evaluate(doc).foreach { target =>
        val rootKey = owner.map(_.identity).getOrElse("") + "#"
        stack.push(WalkItem(target, owner, rootPtr.tokens, owner, rootKey, 0))
      }

    // Sort roots ancestor-first (shallowest depth first) so parent scopes establish before descendants.
    resources.resources.foreach { res =>
      res.schemaRoots
        .sortBy(_.depth)
        .reverseIterator
        .foreach(ptr => pushRoot(res.document, Some(res.uri), ptr))
    }
    input.foreach { doc =>
      val effectiveBase = inputBase.filter(b => b.isAbsolute && b.fragment.isEmpty)
      inputRoots.sortBy(_.depth).reverseIterator.foreach(ptr => pushRoot(doc, effectiveBase, ptr))
    }

    def drainStack(): Unit =
      while stack.nonEmpty do
        val item = stack.pop()
        val sKey = siteKey(item.owner, item.path)
        if !scopes.contains(sKey) then
          visited += 1
          if visited > limits.maxNodes then
            report(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Schema index exceeded maxNodes (${limits.maxNodes})",
                path = item.path
              ),
              item.owner,
              keepComplete = false
            )
            stack.clear()
          else if item.depth > limits.maxDepth then
            report(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Schema index exceeded maxDepth (${limits.maxDepth})",
                path = item.path
              ),
              item.owner,
              keepComplete = false
            )
          else
            item.value match
              case obj: JsonValue.Obj =>
                val foreignDialect = obj.get("$schema") match
                  case Some(JsonValue.Str(s)) => !SchemaDoc.isDraft07Dialect(s)
                  case _ => false

                val hasRef = obj.contains("$ref")

                if !foreignDialect && !hasRef then
                  var curScope = item.scope
                  var curScopeRoot = item.scopeRoot

                  obj.get("$id") match
                    case Some(JsonValue.Str(rawId)) =>
                      UriReference.parse(rawId, limits) match
                        case Result.Success(idUri) =>
                          val loc = ResolvedLocation(item.owner, new JsonPointer(item.path), obj)
                          val isSameDoc =
                            idUri.scheme.isEmpty && idUri.authority.isEmpty && idUri.path.isEmpty && idUri.query.isEmpty
                          if !isSameDoc then
                            val resolved = curScope match
                              case Some(b) if b.isAbsolute => b.resolve(idUri)
                              case _ => if idUri.isAbsolute then idUri.resolve(idUri) else idUri
                            val free = resolved.withoutFragment
                            val bindable = free.isAbsolute || curScope.isEmpty
                            if !bindable || bindId(free, loc) then
                              curScope = Some(free)
                              curScopeRoot = loc.identity
                          idUri.fragment match
                            case None | Some("") => ()
                            case Some(frag) if UriReference.isPlainNameIdentifier(frag) =>
                              bindName(curScopeRoot, frag, loc)
                            case Some(frag) =>
                              report(
                                JsonDiagnostic(
                                  DiagnosticCode.UnsupportedCheck,
                                  s"Draft-07 does not define identifier fragment '#$frag'",
                                  path = item.path :+ "$id"
                                ),
                                item.owner,
                                keepComplete = false
                              )
                        case Result.Failure(d) =>
                          report(d.copy(path = item.path :+ "$id"), item.owner)
                        case Result.Panic(ex) =>
                          report(
                            JsonDiagnostic(
                              DiagnosticCode.InvalidReference,
                              ex.getMessage,
                              path = item.path :+ "$id"
                            ),
                            item.owner
                          )
                    case _ => ()
                  end match

                  val _ = scopes.put(sKey, curScope)

                  def pushChild(v: JsonValue, p: Vector[String]): Unit =
                    stack.push(WalkItem(v, item.owner, p, curScope, curScopeRoot, item.depth + 1))

                  val singleSubschemas = Vector(
                    "additionalItems",
                    "additionalProperties",
                    "contains",
                    "propertyNames",
                    "not",
                    "if",
                    "then",
                    "else"
                  )
                  singleSubschemas.foreach { kw =>
                    obj.get(kw).foreach(v => pushChild(v, item.path :+ kw))
                  }
                  obj.get("items").foreach {
                    case JsonValue.Arr(elems) =>
                      var i = elems.length - 1
                      while i >= 0 do
                        pushChild(elems(i), item.path :+ "items" :+ i.toString)
                        i -= 1
                    case other =>
                      pushChild(other, item.path :+ "items")
                  }
                  Vector("allOf", "anyOf", "oneOf").foreach { kw =>
                    obj.get(kw).foreach {
                      case JsonValue.Arr(elems) =>
                        var i = elems.length - 1
                        while i >= 0 do
                          pushChild(elems(i), item.path :+ kw :+ i.toString)
                          i -= 1
                      case _ => ()
                    }
                  }
                  Vector("properties", "patternProperties", "definitions").foreach { kw =>
                    obj.get(kw).foreach {
                      case mapObj: JsonValue.Obj =>
                        var i = mapObj.fields.length - 1
                        while i >= 0 do
                          val (k, v) = mapObj.fields(i)
                          pushChild(v, item.path :+ kw :+ k)
                          i -= 1
                      case _ => ()
                    }
                  }
                  obj.get("dependencies").foreach {
                    case depObj: JsonValue.Obj =>
                      var i = depObj.fields.length - 1
                      while i >= 0 do
                        val (k, v) = depObj.fields(i)
                        v match
                          case _: JsonValue.Arr => ()
                          case sub => pushChild(sub, item.path :+ "dependencies" :+ k)
                        i -= 1
                    case _ => ()
                  }
                else
                  val _ = scopes.put(sKey, item.scope)
                  if !foreignDialect && hasRef then
                    obj.get("$ref").foreach {
                      case JsonValue.Str(rawRef) =>
                        UriReference.parse(rawRef, limits) match
                          case Result.Success(uriRef) => pendingRefs += (uriRef -> item.scope)
                          case _ => ()
                      case _ => ()
                    }
                end if
              case _ =>
                val _ = scopes.put(sKey, item.scope)
          end if
        end if
      end while
    end drainStack

    // Iterative fixed-point: index declared roots, then follow `$ref`-reached schemas outside roots.
    drainStack()
    var refIdx = 0
    while refIdx < pendingRefs.length && visited <= limits.maxNodes do
      val (refUri, refBase) = pendingRefs(refIdx)
      refIdx += 1
      val snapshot = new SchemaIndex(
        resources,
        input,
        inputBase,
        ids.toMap,
        plainNames.toMap,
        scopes.toMap,
        diags.toVector,
        complete
      )
      snapshot.resolve(refUri, refBase, limits) match
        case Right(loc) =>
          val targetKey = siteKey(loc.resource, loc.pointer.tokens)
          if !scopes.contains(targetKey) then
            val rootKey = loc.resource.map(_.identity).getOrElse("") + "#"
            stack.push(
              WalkItem(loc.target, loc.resource, loc.pointer.tokens, loc.resource, rootKey, 0)
            )
            drainStack()
        case Left(_) => ()
    end while

    new SchemaIndex(
      resources = resources,
      input = input,
      inputBase = inputBase,
      ids = ids.toMap,
      plainNames = plainNames.toMap,
      scopes = scopes.toMap,
      diagnostics = diags.toVector,
      isComplete = complete
    )
  end build
end SchemaIndex
