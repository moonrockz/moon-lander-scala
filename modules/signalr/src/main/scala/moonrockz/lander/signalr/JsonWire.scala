package moonrockz.lander.signalr

import kyo.Result
import scala.collection.mutable.ArrayBuffer

/** Internal JSON AST preserving exact raw number lexemes and unique ordered object keys. */
private[signalr] enum JsonValue derives CanEqual:
  case Null
  case Bool(value: Boolean)
  case Num(raw: String, doubleVal: Double)
  case Str(value: String)
  case Arr(items: Vector[JsonValue])
  case Obj(entries: Vector[(String, JsonValue)])

  def get(key: String): Option[JsonValue] = this match
    case Obj(entries) => entries.collectFirst { case (k, v) if k == key => v }
    case _ => None

/** Pure iterative RFC 8259 JSON parser and serializer with depth enforcement, duplicate-key
  * rejection, exact number lexeme preservation, and secret-safe syntax errors.
  *
  * Uses explicit heap stacks for both parsing and serialization so arbitrarily deep structures
  * never overflow the call stack on JVM, Scala.js, or Scala Native.
  */
private[signalr] object JsonWire:

  /** Pre-scan JSON nesting depth outside strings so hostile nesting fails before AST allocation. */
  def checkDepth(text: String, maxDepth: DepthLimit): Result[ProtocolError, Unit] =
    val limit = maxDepth.toLevels
    var inString = false
    var escaped = false
    var depth = 0
    var i = 0
    val len = text.length
    while i < len do
      val c = text.charAt(i)
      if inString then
        if escaped then escaped = false
        else if c == '\\' then escaped = true
        else if c == '"' then inString = false
      else if c == '"' then inString = true
      else if c == '[' || c == '{' then
        depth += 1
        if depth > limit then return Result.fail(ProtocolError.MessageTooDeep(limit))
      else if c == ']' || c == '}' then if depth > 0 then depth -= 1
      i += 1
    Result.succeed(())
  end checkDepth

  private enum ParseFrame:
    case InArray(items: scala.collection.mutable.Builder[JsonValue, Vector[JsonValue]])
    case InObject(
        entries: scala.collection.mutable.Builder[(String, JsonValue), Vector[(String, JsonValue)]],
        seenKeys: scala.collection.mutable.HashSet[String],
        currentKey: String
    )

  /** Parse RFC 8259 JSON strictly, enforcing `maxDepth` and rejecting duplicate object keys. */
  def parse(
      text: String,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): Result[ProtocolError, JsonValue] =
    checkDepth(text, maxDepth).flatMap { _ =>
      val len = text.length
      var pos = 0

      def skipWs(): Unit =
        while pos < len do
          val c = text.charAt(pos)
          if c == ' ' || c == '\t' || c == '\n' || c == '\r' then pos += 1
          else return

      def err(reason: String): Result[ProtocolError, Nothing] =
        Result.fail(ProtocolError.InvalidJson(reason, pos))

      def readString(): Result[ProtocolError, String] =
        // assumes text.charAt(pos) == '"'
        pos += 1
        val sb = new StringBuilder
        while pos < len do
          val c = text.charAt(pos)
          if c == '"' then
            pos += 1
            return Result.succeed(sb.toString)
          else if c == '\\' then
            pos += 1
            if pos >= len then return err("unterminated escape sequence")
            val esc = text.charAt(pos)
            pos += 1
            esc match
              case '"' => sb.append('"')
              case '\\' => sb.append('\\')
              case '/' => sb.append('/')
              case 'b' => sb.append('\b')
              case 'f' => sb.append('\f')
              case 'n' => sb.append('\n')
              case 'r' => sb.append('\r')
              case 't' => sb.append('\t')
              case 'u' =>
                if pos + 4 > len then return err("truncated unicode escape")
                val code = parseHex4(text, pos)
                if code < 0 then return err("invalid hex digit in unicode escape")
                pos += 4
                sb.append(code.toChar)
              case _ => return err("invalid escape character")
            end match
          else if c < 0x20 then return err("unescaped control character in string")
          else
            sb.append(c)
            pos += 1
          end if
        end while
        err("unterminated string")
      end readString

      def readNumber(): Result[ProtocolError, JsonValue.Num] =
        val start = pos
        if pos < len && text.charAt(pos) == '-' then pos += 1
        if pos >= len then return err("expected digit in number")
        val first = text.charAt(pos)
        if first == '0' then pos += 1
        else if first >= '1' && first <= '9' then
          pos += 1
          while pos < len && Identifiers.isAsciiDigit(text.charAt(pos)) do pos += 1
        else return err("expected digit in number")

        if pos < len && text.charAt(pos) == '.' then
          pos += 1
          val fracStart = pos
          while pos < len && Identifiers.isAsciiDigit(text.charAt(pos)) do pos += 1
          if pos == fracStart then return err("expected digit after decimal point")

        if pos < len && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E') then
          pos += 1
          if pos < len && (text.charAt(pos) == '+' || text.charAt(pos) == '-') then pos += 1
          val expStart = pos
          while pos < len && Identifiers.isAsciiDigit(text.charAt(pos)) do pos += 1
          if pos == expStart then return err("expected digit in exponent")

        val raw = text.substring(start, pos)
        val d =
          try raw.toDouble
          catch case _: NumberFormatException => Double.PositiveInfinity
        Result.succeed(JsonValue.Num(raw, d))
      end readNumber

      val stack = new ArrayBuffer[ParseFrame](16)
      val limit = maxDepth.toLevels

      var expectingValue = true
      var rootValue: JsonValue | Null = null

      while true do
        if expectingValue then
          skipWs()
          if pos >= len then return err("unexpected end of JSON input")
          val c = text.charAt(pos)
          var completed: JsonValue | Null = null

          c match
            case '{' =>
              if stack.length + 1 > limit then
                return Result.fail(ProtocolError.MessageTooDeep(limit))
              pos += 1
              skipWs()
              if pos < len && text.charAt(pos) == '}' then
                pos += 1
                completed = JsonValue.Obj(Vector.empty)
              else if pos < len && text.charAt(pos) == '"' then
                readString() match
                  case Result.Failure(e) => return Result.fail(e)
                  case Result.Panic(ex) => return Result.panic(ex)
                  case Result.Success(key) =>
                    skipWs()
                    if pos >= len || text.charAt(pos) != ':' then
                      return err("expected ':' after object key")
                    pos += 1
                    val seen = scala.collection.mutable.HashSet(key)
                    stack += ParseFrame.InObject(Vector.newBuilder, seen, key)
                    expectingValue = true
              else return err("expected string key or '}'")
              end if
            case '[' =>
              if stack.length + 1 > limit then
                return Result.fail(ProtocolError.MessageTooDeep(limit))
              pos += 1
              skipWs()
              if pos < len && text.charAt(pos) == ']' then
                pos += 1
                completed = JsonValue.Arr(Vector.empty)
              else
                stack += ParseFrame.InArray(Vector.newBuilder)
                expectingValue = true
            case '"' =>
              readString() match
                case Result.Failure(e) => return Result.fail(e)
                case Result.Panic(ex) => return Result.panic(ex)
                case Result.Success(s) => completed = JsonValue.Str(s)
            case 't' =>
              if text.startsWith("true", pos) then
                pos += 4
                completed = JsonValue.Bool(true)
              else return err("invalid literal")
            case 'f' =>
              if text.startsWith("false", pos) then
                pos += 5
                completed = JsonValue.Bool(false)
              else return err("invalid literal")
            case 'n' =>
              if text.startsWith("null", pos) then
                pos += 4
                completed = JsonValue.Null
              else return err("invalid literal")
            case '-' | '0' | '1' | '2' | '3' | '4' | '5' | '6' | '7' | '8' | '9' =>
              readNumber() match
                case Result.Failure(e) => return Result.fail(e)
                case Result.Panic(ex) => return Result.panic(ex)
                case Result.Success(num) => completed = num
            case _ =>
              return err("unexpected token")
          end match

          if completed != null then
            rootValue = completed
            expectingValue = false
        else
          // Attach completed value to parent container, or finish root.
          val value = rootValue.asInstanceOf[JsonValue]
          if stack.isEmpty then
            skipWs()
            if pos != len then return err("trailing characters after JSON value")
            return Result.succeed(value)
          else
            val top = stack.remove(stack.length - 1)
            top match
              case ParseFrame.InArray(items) =>
                items += value
                skipWs()
                if pos >= len then return err("unterminated array")
                val next = text.charAt(pos)
                if next == ',' then
                  pos += 1
                  stack += ParseFrame.InArray(items)
                  expectingValue = true
                else if next == ']' then
                  pos += 1
                  rootValue = JsonValue.Arr(items.result())
                  expectingValue = false
                else return err("expected ',' or ']' in array")
              case ParseFrame.InObject(entries, seen, key) =>
                entries += (key -> value)
                skipWs()
                if pos >= len then return err("unterminated object")
                val next = text.charAt(pos)
                if next == ',' then
                  pos += 1
                  skipWs()
                  if pos >= len || text.charAt(pos) != '"' then
                    return err("expected string key after ','")
                  readString() match
                    case Result.Failure(e) => return Result.fail(e)
                    case Result.Panic(ex) => return Result.panic(ex)
                    case Result.Success(nextKey) =>
                      if !seen.add(nextKey) then return err("duplicate object key")
                      skipWs()
                      if pos >= len || text.charAt(pos) != ':' then
                        return err("expected ':' after object key")
                      pos += 1
                      stack += ParseFrame.InObject(entries, seen, nextKey)
                      expectingValue = true
                else if next == '}' then
                  pos += 1
                  rootValue = JsonValue.Obj(entries.result())
                  expectingValue = false
                else return err("expected ',' or '}' in object")
                end if
            end match
          end if
        end if
      end while
      err("unreachable")
    }
  end parse

  private def parseHex4(s: String, offset: Int): Int =
    var acc = 0
    var i = 0
    while i < 4 do
      val c = s.charAt(offset + i)
      val d =
        if c >= '0' && c <= '9' then c - '0'
        else if c >= 'a' && c <= 'f' then 10 + (c - 'a')
        else if c >= 'A' && c <= 'F' then 10 + (c - 'A')
        else return -1
      acc = (acc << 4) | d
      i += 1
    acc

  /** Parse an exact signed or unsigned 64-bit integer from a raw JSON number lexeme.
    *
    * Decides strictly from decimal digits and exponent (never from double rounding), so `1.5e1`
    * produces `Int64(15)`, `1e2` produces `Int64(100)`, and `1.0000000000000001` returns `None`.
    */
  def exactInteger(raw: String): Option[HubValue] =
    val negative = raw.startsWith("-")
    val digits = new ArrayBuffer[Char](raw.length)
    var scale = 0L
    var inFraction = false
    var inExponent = false
    var exponent = 0L
    var exponentNegative = false
    var i = 0
    val len = raw.length
    while i < len do
      val c = raw.charAt(i)
      c match
        case '.' => inFraction = true
        case 'e' | 'E' => inExponent = true
        case '-' if inExponent => exponentNegative = true
        case d if d >= '0' && d <= '9' && inExponent =>
          if exponent < 1_000_000_000_000L then exponent = exponent * 10L + (d - '0').toLong
        case d if d >= '0' && d <= '9' =>
          if inFraction then scale -= 1L
          if d != '0' || digits.nonEmpty then digits += d
        case _ => ()
      i += 1
    scale += (if exponentNegative then -exponent else exponent)
    while digits.nonEmpty && digits.last == '0' do
      val _ = digits.remove(digits.length - 1)
      scale += 1L
    if digits.isEmpty then Some(HubValue.Int64(0L))
    else if scale < 0L || digits.length.toLong + scale > 20L then None
    else
      var k = 0L
      while k < scale do
        digits += '0'
        k += 1L
      // Accumulate unsigned 64-bit magnitude using Java/JS/Native Long unsigned arithmetic.
      var mag = 0L
      val maxDiv10 = java.lang.Long.divideUnsigned(-1L, 10L)
      val maxMod10 = java.lang.Long.remainderUnsigned(-1L, 10L)
      var idx = 0
      while idx < digits.length do
        val d = (digits(idx) - '0').toLong
        val cmp = java.lang.Long.compareUnsigned(mag, maxDiv10)
        if cmp > 0 || (cmp == 0 && d > maxMod10) then return None
        mag = mag * 10L + d
        idx += 1
      if !negative then
        if java.lang.Long.compareUnsigned(mag, Long.MaxValue) > 0 then Some(HubValue.UInt64(mag))
        else Some(HubValue.Int64(mag))
      else
        // 2^63 in unsigned 64-bit is Long.MinValue (0x8000000000000000L)
        val minAbs = Long.MinValue
        val cmp = java.lang.Long.compareUnsigned(mag, minAbs)
        if cmp > 0 then None
        else if cmp == 0 then Some(HubValue.Int64(Long.MinValue))
        else Some(HubValue.Int64(-mag))
    end if
  end exactInteger

  private enum ConvertFrame:
    case FromArr(
        items: Vector[JsonValue],
        index: Int,
        out: scala.collection.mutable.Builder[HubValue, Vector[HubValue]]
    )
    case FromObj(
        entries: Vector[(String, JsonValue)],
        index: Int,
        out: scala.collection.mutable.Builder[(String, HubValue), Vector[(String, HubValue)]]
    )

  /** Iteratively convert a `JsonValue` into a `HubValue`, enforcing `maxDepth`. */
  def toHubValue(
      json: JsonValue,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): Result[ProtocolError, HubValue] =
    val limit = maxDepth.toLevels
    val stack = new ArrayBuffer[ConvertFrame](16)
    var current = json
    while true do
      val leaf: HubValue | Null = current match
        case JsonValue.Null => HubValue.Null
        case JsonValue.Bool(b) => HubValue.Bool(b)
        case JsonValue.Str(s) => HubValue.Str(s)
        case JsonValue.Num(raw, d) =>
          exactInteger(raw) match
            case Some(intVal) => intVal
            case None =>
              FiniteDouble.parse(d) match
                case Result.Success(fd) => HubValue.DoubleVal(fd)
                case Result.Failure(_) => return Result.fail(ProtocolError.NumberOutOfRange(raw))
                case Result.Panic(ex) => return Result.panic(ex)
        case JsonValue.Arr(items) =>
          if stack.length + 1 > limit then return Result.fail(ProtocolError.MessageTooDeep(limit))
          if items.isEmpty then HubValue.Arr(Vector.empty)
          else
            stack += ConvertFrame.FromArr(items, 1, Vector.newBuilder)
            current = items(0)
            null
        case JsonValue.Obj(entries) =>
          if stack.length + 1 > limit then return Result.fail(ProtocolError.MessageTooDeep(limit))
          if entries.isEmpty then HubValue.Obj(HubMap.Empty)
          else
            stack += ConvertFrame.FromObj(entries, 1, Vector.newBuilder)
            current = entries(0)._2
            null

      if leaf != null then
        var value = leaf.asInstanceOf[HubValue]
        var continueOuter = false
        while !continueOuter do
          if stack.isEmpty then return Result.succeed(value)
          val frame = stack.remove(stack.length - 1)
          frame match
            case ConvertFrame.FromArr(items, idx, out) =>
              out += value
              if idx < items.length then
                stack += ConvertFrame.FromArr(items, idx + 1, out)
                current = items(idx)
                continueOuter = true
              else value = HubValue.Arr(out.result())
            case ConvertFrame.FromObj(entries, idx, out) =>
              out += (entries(idx - 1)._1 -> value)
              if idx < entries.length then
                stack += ConvertFrame.FromObj(entries, idx + 1, out)
                current = entries(idx)._2
                continueOuter = true
              else
                HubMap.from(out.result()) match
                  case Result.Success(m) => value = HubValue.Obj(m)
                  case Result.Failure(_) =>
                    return Result.fail(ProtocolError.InvalidJson("duplicate object key", 0))
                  case Result.Panic(ex) => return Result.panic(ex)
          end match
        end while
      end if
    end while
    Result.fail(ProtocolError.InvalidJson("unreachable", 0))
  end toHubValue

  private enum WriteStep:
    case Val(v: HubValue)
    case Raw(s: String)
    case Key(k: String)

  /** Iteratively serialize a `HubValue` to compact RFC 8259 JSON without call-stack recursion. */
  def writeHubValue(value: HubValue): String =
    val sb = new StringBuilder
    writeHubValueInto(value, sb)
    sb.toString

  def writeHubValueInto(value: HubValue, sb: StringBuilder): Unit =
    val stack = new ArrayBuffer[WriteStep](32)
    stack += WriteStep.Val(value)
    while stack.nonEmpty do
      stack.remove(stack.length - 1) match
        case WriteStep.Raw(s) => sb.append(s)
        case WriteStep.Key(k) =>
          writeJsonStringInto(k, sb)
          sb.append(':')
        case WriteStep.Val(v) =>
          v match
            case HubValue.Null => sb.append("null")
            case HubValue.Bool(b) => sb.append(if b then "true" else "false")
            case HubValue.Int64(n) => sb.append(n.toString)
            case HubValue.UInt64(bits) => sb.append(java.lang.Long.toUnsignedString(bits))
            case HubValue.DoubleVal(fd) => writeDoubleInto(fd.value, sb)
            case HubValue.Str(s) => writeJsonStringInto(s, sb)
            case HubValue.Bytes(bytes) => writeJsonStringInto(Base64.encode(bytes), sb)
            case HubValue.TimestampVal(ts) => writeJsonStringInto(ts.toString, sb)
            case HubValue.Arr(items) =>
              if items.isEmpty then sb.append("[]")
              else
                sb.append('[')
                stack += WriteStep.Raw("]")
                var i = items.length - 1
                while i >= 0 do
                  stack += WriteStep.Val(items(i))
                  if i > 0 then stack += WriteStep.Raw(",")
                  i -= 1
            case HubValue.Obj(map) =>
              val entries = map.entries
              if entries.isEmpty then sb.append("{}")
              else
                sb.append('{')
                stack += WriteStep.Raw("}")
                var i = entries.length - 1
                while i >= 0 do
                  val (k, entryVal) = entries(i)
                  stack += WriteStep.Val(entryVal)
                  stack += WriteStep.Key(k)
                  if i > 0 then stack += WriteStep.Raw(",")
                  i -= 1
    end while
  end writeHubValueInto

  private def writeDoubleInto(d: Double, sb: StringBuilder): Unit =
    if d == 0.0 then
      // Avoid emitting -0.0 inconsistently; emit 0 for standard zero
      if java.lang.Double.doubleToRawLongBits(d) < 0L then sb.append("-0.0")
      else sb.append("0.0")
    else sb.append(d.toString)

  /** Write a JSON-escaped string including surrounding double quotes into `sb`. */
  def writeJsonStringInto(s: String, sb: StringBuilder): Unit =
    sb.append('"')
    var i = 0
    val len = s.length
    while i < len do
      val c = s.charAt(i)
      c match
        case '"' => sb.append("\\\"")
        case '\\' => sb.append("\\\\")
        case '\b' => sb.append("\\b")
        case '\f' => sb.append("\\f")
        case '\n' => sb.append("\\n")
        case '\r' => sb.append("\\r")
        case '\t' => sb.append("\\t")
        case ch if ch < 0x20 =>
          sb.append("\\u00")
          sb.append(hexChar((ch.toInt >>> 4) & 0xf))
          sb.append(hexChar(ch.toInt & 0xf))
        case ch => sb.append(ch)
      i += 1
    end while
    sb.append('"')
  end writeJsonStringInto

  private def hexChar(n: Int): Char =
    if n < 10 then ('0' + n).toChar else ('a' + (n - 10)).toChar
end JsonWire
