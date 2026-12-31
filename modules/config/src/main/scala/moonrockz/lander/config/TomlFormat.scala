package moonrockz.lander.config

import kyo.Result

/** Pure portable TOML 1.0 parser across JVM, Scala.js, and Scala Native.
  *
  * Supports `[table]`, `[[array.of.tables]]`, dotted and quoted keys, basic/literal/multiline
  * strings, exact 64-bit signed integers (`_`, `0x`, `0o`, `0b`), floats, booleans, inline tables,
  * arrays, and datetime literals (mapped to `Other`, matching `TomlConfig`). Rejects duplicate
  * keys, table/scalar redefinitions, and integer overflow with 1-based `ParsePosition`.
  */
object TomlFormat extends ConfigFormat:
  private val MaxDepth = 64
  private val tomlExt = FormatExtension.parse("toml").getOrElse(sys.error("ext"))

  val name: String = "TOML"
  val extensions: Vector[FormatExtension] = Vector(tomlExt)

  private[config] def parseRaw(
      text: String,
      path: String
  ): Result[ConfigError, Map[String, ParsedValue]] =
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    new Parser(normalized, path).parseDocument()

  /** How the document made a table. It decides which later statement can add to the table. */
  private enum Origin derives CanEqual:
    /** Named only as a parent in a header. A later header can still define it. */
    case Parent

    /** Made by a dotted key. Other dotted keys can add to it, and no header can define it. */
    case DottedKey

    /** Defined by its own header, or the root. */
    case Header

    /** Written as an inline table, which is complete. */
    case Inline

  final private class MutableTable(var origin: Origin):
    val entries = scala.collection.mutable.LinkedHashMap.empty[String, Node]

  private enum Node:
    case Table(t: MutableTable)
    case TableArray(items: scala.collection.mutable.ArrayBuffer[MutableTable])
    case Leaf(value: ParsedValue)

  final private class Parser(src: String, path: String):
    private val len = src.length
    private var pos = 0
    private var line = 1
    private var col = 1

    private val root = new MutableTable(Origin.Header)
    private var current: MutableTable = root

    private def position: ParsePosition = ParsePosition.unsafe(line, col)
    private def failParse(
        rule: String,
        at: ParsePosition = position
    ): Result[ConfigError, Nothing] =
      Result.fail(ConfigError.Parse("TOML", path, rule, Some(at)))

    private def eof: Boolean = pos >= len
    private def peek: Char = src.charAt(pos)
    private def peekAt(offset: Int): Int =
      val idx = pos + offset
      if idx < len then src.charAt(idx).toInt else -1

    private def advance(): Char =
      val c = src.charAt(pos)
      pos += 1
      if c == '\n' then
        line += 1
        col = 1
      else col += 1
      c

    private def skipSpaces(): Unit =
      while !eof && (peek == ' ' || peek == '\t') do
        val _ = advance()

    private def skipComment(): Unit =
      if !eof && peek == '#' then
        while !eof && peek != '\n' do
          val _ = advance()

    private def skipWhitespaceAndComments(): Unit =
      var done = false
      while !done && !eof do
        val c = peek
        if c == ' ' || c == '\t' || c == '\n' then
          val _ = advance()
        else if c == '#' then skipComment()
        else done = true

    private def expectEndOfLine(): Result[ConfigError, Unit] =
      skipSpaces()
      skipComment()
      if eof then Result.succeed(())
      else if peek == '\n' then
        val _ = advance()
        Result.succeed(())
      else failParse("unexpected trailing token")

    def parseDocument(): Result[ConfigError, Map[String, ParsedValue]] =
      var error: Option[ConfigError] = None
      while !eof && error.isEmpty do
        skipWhitespaceAndComments()
        if !eof then
          val stmt =
            if peek == '[' then parseHeader()
            else parseAssignment(current, 0)
          stmt match
            case Result.Success(_) =>
              expectEndOfLine() match
                case Result.Failure(e) => error = Some(e)
                case Result.Panic(e) => throw e
                case Result.Success(_) => ()
            case Result.Failure(e) => error = Some(e)
            case Result.Panic(e) => throw e
      error match
        case Some(e) => Result.fail(e)
        case None => Result.succeed(freezeTable(root))
    end parseDocument

    private def freezeTable(table: MutableTable): Map[String, ParsedValue] =
      table.entries.iterator.map { case (k, v) =>
        val frozen = v match
          case Node.Table(child) => ParsedValue.Table(freezeTable(child))
          case Node.TableArray(items) =>
            ParsedValue.Elements(
              items.iterator.map(t => ParsedValue.Table(freezeTable(t))).toVector
            )
          case Node.Leaf(pv) => pv
        k -> frozen
      }.toMap

    private def parseHeader(): Result[ConfigError, Unit] =
      val start = position
      val isArray = peekAt(1) == '['
      val _ = advance()
      if isArray then
        val _ = advance()
      parseKeyPath().flatMap { keys =>
        skipSpaces()
        if isArray then
          if eof || peek != ']' || peekAt(1) != ']' then failParse("expected ']]'", position)
          else
            val _ = advance()
            val _ = advance()
            navigateHeader(keys, isArray = true, start).map(t => current = t)
        else if eof || peek != ']' then failParse("expected ']'", position)
        else
          val _ = advance()
          navigateHeader(keys, isArray = false, start).map(t => current = t)
      }
    end parseHeader

    private def navigateHeader(
        keys: Vector[String],
        isArray: Boolean,
        at: ParsePosition
    ): Result[ConfigError, MutableTable] =
      if keys.size > MaxDepth then
        Result.fail(ConfigError.Limit(path, "depth", MaxDepth, keys.size))
      else
        var table = root
        var i = 0
        while i < keys.size - 1 do
          val seg = keys(i)
          table.entries.get(seg) match
            case Some(Node.Table(child)) =>
              if child.origin == Origin.Inline then
                return failParse("cannot reopen inline table", at)
              table = child
            case Some(Node.TableArray(items)) =>
              table = items.last
            case Some(Node.Leaf(_)) =>
              return failParse("key already defined as value", at)
            case None =>
              val child = new MutableTable(Origin.Parent)
              table.entries.update(seg, Node.Table(child))
              table = child
          i += 1
        end while
        val last = keys.last
        if isArray then
          table.entries.get(last) match
            case Some(Node.TableArray(items)) =>
              val next = new MutableTable(Origin.Header)
              items += next
              Result.succeed(next)
            case Some(_) => failParse(s"duplicate key $last", at)
            case None =>
              val next = new MutableTable(Origin.Header)
              table.entries.update(
                last,
                Node.TableArray(scala.collection.mutable.ArrayBuffer(next))
              )
              Result.succeed(next)
        else
          table.entries.get(last) match
            case Some(Node.Table(existing)) =>
              existing.origin match
                case Origin.Parent =>
                  existing.origin = Origin.Header
                  Result.succeed(existing)
                case Origin.DottedKey | Origin.Header | Origin.Inline =>
                  failParse(s"duplicate table $last", at)
            case Some(_) => failParse(s"duplicate key $last", at)
            case None =>
              val created = new MutableTable(Origin.Header)
              table.entries.update(last, Node.Table(created))
              Result.succeed(created)
        end if
    end navigateHeader

    private def parseAssignment(target: MutableTable, depth: Int): Result[ConfigError, Unit] =
      val start = position
      parseKeyPath().flatMap { keys =>
        skipSpaces()
        if eof || peek != '=' then failParse("expected '='", position)
        else
          val _ = advance()
          skipSpaces()
          parseValue(depth).flatMap(value => assignDotted(target, keys, value, start))
      }

    private def assignDotted(
        target: MutableTable,
        keys: Vector[String],
        value: ParsedValue,
        at: ParsePosition
    ): Result[ConfigError, Unit] =
      if keys.size > MaxDepth then
        Result.fail(ConfigError.Limit(path, "depth", MaxDepth, keys.size))
      else
        var table = target
        var i = 0
        while i < keys.size - 1 do
          val seg = keys(i)
          table.entries.get(seg) match
            case Some(Node.Table(child)) =>
              child.origin match
                case Origin.Parent | Origin.DottedKey => table = child
                case Origin.Header | Origin.Inline =>
                  return failParse(s"cannot extend defined table $seg", at)
            case Some(_) => return failParse(s"duplicate key $seg", at)
            case None =>
              val child = new MutableTable(Origin.DottedKey)
              table.entries.update(seg, Node.Table(child))
              table = child
          i += 1
        val leafKey = keys.last
        if table.entries.contains(leafKey) then failParse(s"duplicate key $leafKey", at)
        else
          val node = value match
            case ParsedValue.Table(m) =>
              val frozen = new MutableTable(Origin.Inline)
              m.foreach((k, v) => frozen.entries.update(k, toMutableNode(v)))
              Node.Table(frozen)
            case other => Node.Leaf(other)
          table.entries.update(leafKey, node)
          Result.succeed(())

    private def toMutableNode(v: ParsedValue): Node = v match
      case ParsedValue.Table(m) =>
        val t = new MutableTable(Origin.Inline)
        m.foreach((k, child) => t.entries.update(k, toMutableNode(child)))
        Node.Table(t)
      case other => Node.Leaf(other)

    private def parseKeyPath(): Result[ConfigError, Vector[String]] =
      val parts = Vector.newBuilder[String]
      var more = true
      var error: Option[ConfigError] = None
      while more && error.isEmpty do
        skipSpaces()
        parseKeySegment() match
          case Result.Success(seg) =>
            parts += seg
            skipSpaces()
            if !eof && peek == '.' then
              val _ = advance()
            else more = false
          case Result.Failure(e) => error = Some(e)
          case Result.Panic(e) => throw e
      error match
        case Some(e) => Result.fail(e)
        case None => Result.succeed(parts.result())
    end parseKeyPath

    private def parseKeySegment(): Result[ConfigError, String] =
      if eof then failParse("expected key")
      else if peek == '"' then parseBasicString(multilineAllowed = false)
      else if peek == '\'' then parseLiteralString(multilineAllowed = false)
      else
        val start = position
        val idx = pos
        while !eof && isBareKeyChar(peek) do
          val _ = advance()
        if pos == idx then failParse("invalid key", start)
        else Result.succeed(src.substring(idx, pos))

    private def isBareKeyChar(c: Char): Boolean =
      (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-'

    private def parseValue(depth: Int): Result[ConfigError, ParsedValue] =
      if depth > MaxDepth then Result.fail(ConfigError.Limit(path, "depth", MaxDepth, depth))
      else if eof then failParse("expected value")
      else
        peek match
          case '"' => parseBasicString(multilineAllowed = true).map(ParsedValue.Text(_))
          case '\'' => parseLiteralString(multilineAllowed = true).map(ParsedValue.Text(_))
          case '[' => parseArray(depth + 1)
          case '{' => parseInlineTable(depth + 1)
          case 't' => expectWord("true", ParsedValue.Flag(true))
          case 'f' => expectWord("false", ParsedValue.Flag(false))
          case _ => parseNumberOrDate()

    private def expectWord(word: String, value: ParsedValue): Result[ConfigError, ParsedValue] =
      val start = position
      if src.startsWith(word, pos) then
        val after = pos + word.length
        if after < len && !isValueDelimiter(src.charAt(after)) then
          failParse("invalid token", start)
        else
          var i = 0
          while i < word.length do
            val _ = advance()
            i += 1
          Result.succeed(value)
      else failParse("invalid token", start)

    private def isValueDelimiter(c: Char): Boolean =
      c == ' ' || c == '\t' || c == '\n' || c == '#' || c == ',' || c == ']' || c == '}'

    private def parseArray(depth: Int): Result[ConfigError, ParsedValue] =
      val _ = advance() // '['
      val items = Vector.newBuilder[ParsedValue]
      var done = false
      var error: Option[ConfigError] = None
      while !done && error.isEmpty do
        skipWhitespaceAndComments()
        if eof then
          error = Some(ConfigError.Parse("TOML", path, "unterminated array", Some(position)))
        else if peek == ']' then
          val _ = advance()
          done = true
        else
          parseValue(depth) match
            case Result.Failure(e) => error = Some(e)
            case Result.Panic(e) => throw e
            case Result.Success(v) =>
              items += v
              skipWhitespaceAndComments()
              if eof then
                error = Some(ConfigError.Parse("TOML", path, "unterminated array", Some(position)))
              else if peek == ',' then
                val _ = advance()
              else if peek == ']' then
                val _ = advance()
                done = true
              else
                error = Some(ConfigError.Parse("TOML", path, "expected ',' or ']'", Some(position)))
        end if
      end while
      error match
        case Some(e) => Result.fail(e)
        case None => Result.succeed(ParsedValue.Elements(items.result()))
    end parseArray

    private def parseInlineTable(depth: Int): Result[ConfigError, ParsedValue] =
      val _ = advance() // '{'
      val table = new MutableTable(Origin.Inline)
      var done = false
      var error: Option[ConfigError] = None
      skipSpaces()
      if !eof && peek == '}' then
        val _ = advance()
        done = true
      while !done && error.isEmpty do
        skipSpaces()
        if eof || peek == '\n' then
          error = Some(ConfigError.Parse("TOML", path, "unterminated inline table", Some(position)))
        else
          parseAssignment(table, depth) match
            case Result.Failure(e) => error = Some(e)
            case Result.Panic(e) => throw e
            case Result.Success(_) =>
              skipSpaces()
              if eof then
                error = Some(
                  ConfigError.Parse("TOML", path, "unterminated inline table", Some(position))
                )
              else if peek == ',' then
                val _ = advance()
                skipSpaces()
                if !eof && peek == '}' then
                  error = Some(
                    ConfigError
                      .Parse("TOML", path, "trailing comma in inline table", Some(position))
                  )
              else if peek == '}' then
                val _ = advance()
                done = true
              else
                error = Some(ConfigError.Parse("TOML", path, "expected ',' or '}'", Some(position)))
              end if
        end if
      end while
      error match
        case Some(e) => Result.fail(e)
        case None => Result.succeed(ParsedValue.Table(freezeTable(table)))
    end parseInlineTable

    private def parseBasicString(multilineAllowed: Boolean): Result[ConfigError, String] =
      val start = position
      val multiline = multilineAllowed && peekAt(1) == '"' && peekAt(2) == '"'
      val _ = advance()
      if multiline then
        val _ = advance()
        val _ = advance()
        if !eof && peek == '\n' then
          val _ = advance()
      val sb = new StringBuilder
      var closed = false
      var error: Option[ConfigError] = None
      while !eof && !closed && error.isEmpty do
        if multiline && peek == '"' && peekAt(1) == '"' && peekAt(2) == '"' then
          val _ = advance()
          val _ = advance()
          val _ = advance()
          // TOML allows 1 or 2 extra quotes at the end of a multiline string
          var extra = 0
          while !eof && peek == '"' && extra < 2 do
            sb.append(advance())
            extra += 1
          closed = true
        else if !multiline && peek == '"' then
          val _ = advance()
          closed = true
        else if !multiline && peek == '\n' then
          error = Some(ConfigError.Parse("TOML", path, "unterminated string", Some(start)))
        else if peek == '\\' then
          val escPos = position
          val _ = advance()
          if eof then
            error = Some(ConfigError.Parse("TOML", path, "unterminated string", Some(start)))
          else if multiline && (peek == ' ' || peek == '\t' || peek == '\n') then
            while !eof && (peek == ' ' || peek == '\t') do
              val _ = advance()
            if !eof && peek == '\n' then
              while !eof && (peek == ' ' || peek == '\t' || peek == '\n') do
                val _ = advance()
            else error = Some(ConfigError.Parse("TOML", path, "invalid escape", Some(escPos)))
          else
            advance() match
              case 'b' => sb.append('\b')
              case 't' => sb.append('\t')
              case 'n' => sb.append('\n')
              case 'f' => sb.append('\f')
              case 'r' => sb.append('\r')
              case '"' => sb.append('"')
              case '\\' => sb.append('\\')
              case 'u' =>
                readHexCodePoint(4, escPos) match
                  case Result.Success(cp) =>
                    val _ = sb.appendAll(Character.toChars(cp))
                  case Result.Failure(e) => error = Some(e)
                  case Result.Panic(e) => throw e
              case 'U' =>
                readHexCodePoint(8, escPos) match
                  case Result.Success(cp) =>
                    val _ = sb.appendAll(Character.toChars(cp))
                  case Result.Failure(e) => error = Some(e)
                  case Result.Panic(e) => throw e
              case _ =>
                error = Some(ConfigError.Parse("TOML", path, "invalid escape", Some(escPos)))
          end if
        else
          val c = advance()
          if c < 0x20 && c != '\t' && !(multiline && c == '\n') then
            error = Some(
              ConfigError.Parse("TOML", path, "invalid control character", Some(position))
            )
          else sb.append(c)
      end while
      error match
        case Some(e) => Result.fail(e)
        case None if !closed => failParse("unterminated string", start)
        case None => Result.succeed(sb.toString)
    end parseBasicString

    private def readHexCodePoint(count: Int, at: ParsePosition): Result[ConfigError, Int] =
      if pos + count > len then failParse("incomplete unicode escape", at)
      else
        var acc = 0
        var i = 0
        var ok = true
        while i < count && ok do
          val d = Character.digit(advance(), 16)
          if d < 0 then ok = false
          else acc = (acc << 4) | d
          i += 1
        if ok && Character.isValidCodePoint(acc) && !(acc >= 0xd800 && acc <= 0xdfff) then
          Result.succeed(acc)
        else failParse("invalid unicode scalar", at)

    private def parseLiteralString(multilineAllowed: Boolean): Result[ConfigError, String] =
      val start = position
      val multiline = multilineAllowed && peekAt(1) == '\'' && peekAt(2) == '\''
      val _ = advance()
      if multiline then
        val _ = advance()
        val _ = advance()
        if !eof && peek == '\n' then
          val _ = advance()
      val sb = new StringBuilder
      var closed = false
      var error: Option[ConfigError] = None
      while !eof && !closed && error.isEmpty do
        if multiline && peek == '\'' && peekAt(1) == '\'' && peekAt(2) == '\'' then
          val _ = advance()
          val _ = advance()
          val _ = advance()
          var extra = 0
          while !eof && peek == '\'' && extra < 2 do
            sb.append(advance())
            extra += 1
          closed = true
        else if !multiline && peek == '\'' then
          val _ = advance()
          closed = true
        else if !multiline && peek == '\n' then
          error = Some(ConfigError.Parse("TOML", path, "unterminated literal string", Some(start)))
        else sb.append(advance())
      end while
      error match
        case Some(e) => Result.fail(e)
        case None if !closed => failParse("unterminated literal string", start)
        case None => Result.succeed(sb.toString)
    end parseLiteralString

    private def parseNumberOrDate(): Result[ConfigError, ParsedValue] =
      val start = position
      val idx = pos
      while !eof && !isValueDelimiter(peek) do
        val _ = advance()
      val raw = src.substring(idx, pos)
      if raw.isEmpty then failParse("expected value", start)
      else if looksLikeDateOrTime(raw) then
        // Consume optional space-separated time component in TOML local/offset datetimes (e.g. `2026-09-28 12:30:00Z`)
        if raw.length == 10 && raw(4) == '-' && raw(7) == '-' && !eof && peek == ' ' &&
          peekAt(1) >= '0' && peekAt(1) <= '9'
        then
          val _ = advance()
          while !eof && !isValueDelimiter(peek) do
            val _ = advance()
        Result.succeed(ParsedValue.Other)
      else parseNumericToken(raw, start)
    end parseNumberOrDate

    private def looksLikeDateOrTime(raw: String): Boolean =
      (raw.length >= 10 && raw(4) == '-' && raw(7) == '-' && raw.take(4).forall(_.isDigit)) ||
        (raw.length >= 8 && raw(2) == ':' && raw(5) == ':' && raw.take(2).forall(_.isDigit))

    private def parseNumericToken(
        raw: String,
        at: ParsePosition
    ): Result[ConfigError, ParsedValue] =
      raw match
        case "inf" | "+inf" => Result.succeed(ParsedValue.Decimal(Double.PositiveInfinity))
        case "-inf" => Result.succeed(ParsedValue.Decimal(Double.NegativeInfinity))
        case "nan" | "+nan" | "-nan" => Result.succeed(ParsedValue.Decimal(Double.NaN))
        case _ if raw.startsWith("0x") || raw.startsWith("0o") || raw.startsWith("0b") =>
          val radix = raw(1) match
            case 'x' => 16
            case 'o' => 8
            case _ => 2
          val body = raw.drop(2)
          if !validUnderscores(body, radix) then failParse("invalid integer", at)
          else
            try
              Result.succeed(
                ParsedValue.Whole(java.lang.Long.parseLong(body.replace("_", ""), radix))
              )
            catch case _: NumberFormatException => failParse("integer out of 64-bit range", at)
        case _ =>
          val isFloat = raw.contains('.') || raw.contains('e') || raw.contains('E')
          val unsigned = if raw.startsWith("+") || raw.startsWith("-") then raw.drop(1) else raw
          if unsigned.isEmpty || unsigned.startsWith("_") || unsigned.endsWith("_") || unsigned
              .contains("__")
          then failParse("invalid number", at)
          else if isFloat then
            val cleaned = raw.replace("_", "")
            val validChars =
              cleaned.forall(c =>
                (c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.' || c == 'e' || c == 'E'
              )
            if !validChars || raw.contains("._") || raw.contains("_.") || raw.contains("_e") ||
              raw.contains("e_") || raw.contains("_E") || raw.contains("E_") || raw.endsWith(".") ||
              unsigned.startsWith(".")
            then failParse("invalid float", at)
            else
              try
                val d = cleaned.toDouble
                if d.isInfinite then failParse("float out of range", at)
                else Result.succeed(ParsedValue.Decimal(d))
              catch case _: NumberFormatException => failParse("invalid float", at)
          else if !validUnderscores(unsigned, 10) then failParse("invalid integer", at)
          else
            val digits = unsigned.replace("_", "")
            if digits.length > 1 && digits.startsWith("0") then
              failParse("leading zero in integer", at)
            else
              val signed = if raw.startsWith("-") then "-" + digits else digits
              signed.toLongOption match
                case Some(n) => Result.succeed(ParsedValue.Whole(n))
                case None => failParse("integer out of 64-bit range", at)
          end if

    private def validUnderscores(s: String, radix: Int): Boolean =
      if s.isEmpty || s.head == '_' || s.last == '_' then false
      else
        var prevUnderscore = false
        var ok = true
        var i = 0
        while i < s.length && ok do
          val c = s.charAt(i)
          if c == '_' then
            if prevUnderscore then ok = false
            prevUnderscore = true
          else
            if Character.digit(c, radix) < 0 then ok = false
            prevUnderscore = false
          i += 1
        ok
  end Parser
end TomlFormat
