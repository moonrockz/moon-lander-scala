package moonrockz.lander.config

import kyo.Result

/** Pure portable JSON and JSON5 parser across JVM, Scala.js, and Scala Native.
  *
  * Supports `//` and block comments, trailing commas, single-quoted strings, line continuations,
  * unquoted identifier keys, leading `+`, hex integers, and leading/trailing decimal points.
  * Classifies integer lexemes (no `.`, `e`, `E`) as exact signed 64-bit `Whole` (rejecting
  * overflow) and float/exponent lexemes as `Decimal`, matching TOML and YAML identically.
  */
object Json5Format extends ConfigFormat:
  private val MaxDepth = 64
  private val jsonExt = FormatExtension.parse("json").getOrElse(sys.error("ext"))
  private val json5Ext = FormatExtension.parse("json5").getOrElse(sys.error("ext"))

  val name: String = "JSON5"
  val extensions: Vector[FormatExtension] = Vector(jsonExt, json5Ext)

  private[config] def parseRaw(
      text: String,
      path: String
  ): Result[ConfigError, Map[String, ParsedValue]] =
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val parser = new Cursor(normalized, path)
    parser.parseDocument()

  final private class Cursor(src: String, path: String):
    private val len = src.length
    private var pos = 0
    private var line = 1
    private var col = 1

    private def position: ParsePosition = ParsePosition.unsafe(line, col)
    private def failParse(
        rule: String,
        at: ParsePosition = position
    ): Result[ConfigError, Nothing] =
      Result.fail(ConfigError.Parse("JSON5", path, rule, Some(at)))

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

    private def skipTrivia(): Result[ConfigError, Unit] =
      var done = false
      var error: Option[ConfigError] = None
      while !done && !eof && error.isEmpty do
        val c = peek
        if c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\u000c' || c == '\u00a0' || c == '\ufeff'
        then
          val _ = advance()
        else if c == '/' && peekAt(1) == '/' then
          val _ = advance()
          val _ = advance()
          while !eof && peek != '\n' do
            val _ = advance()
        else if c == '/' && peekAt(1) == '*' then
          val start = position
          val _ = advance()
          val _ = advance()
          var closed = false
          while !eof && !closed do
            if peek == '*' && peekAt(1) == '/' then
              val _ = advance()
              val _ = advance()
              closed = true
            else
              val _ = advance()
          if !closed then
            error = Some(
              ConfigError.Parse("JSON5", path, "unterminated block comment", Some(start))
            )
        else done = true
        end if
      end while
      error match
        case Some(err) => Result.fail(err)
        case None => Result.succeed(())
    end skipTrivia

    def parseDocument(): Result[ConfigError, Map[String, ParsedValue]] =
      skipTrivia().flatMap { _ =>
        if eof then failParse("unexpected end of input")
        else
          parseValue(0).flatMap { root =>
            skipTrivia().flatMap { _ =>
              if !eof then failParse("unexpected trailing token")
              else
                root match
                  case ParsedValue.Table(fields) => Result.succeed(fields)
                  case other => Result.fail(ConfigError.InvalidRoot("JSON5", path, kindName(other)))
            }
          }
      }

    private def kindName(v: ParsedValue): String = v match
      case ParsedValue.Null => "null"
      case ParsedValue.Text(_) => "string"
      case ParsedValue.Whole(_) => "integer"
      case ParsedValue.Decimal(_) => "float"
      case ParsedValue.Flag(_) => "boolean"
      case ParsedValue.Elements(_) => "list"
      case ParsedValue.Table(_) => "mapping"
      case ParsedValue.Secret(_) => "secret"
      case ParsedValue.Other => "other"

    private def parseValue(depth: Int): Result[ConfigError, ParsedValue] =
      if depth > MaxDepth then Result.fail(ConfigError.Limit(path, "depth", MaxDepth, depth))
      else
        skipTrivia().flatMap { _ =>
          if eof then failParse("unexpected end of input")
          else
            peek match
              case '{' => parseObject(depth + 1)
              case '[' => parseArray(depth + 1)
              case '"' | '\'' => parseString().map(ParsedValue.Text(_))
              case c if c == '-' || c == '+' || c == '.' || (c >= '0' && c <= '9') => parseNumber()
              case 't' => expectKeyword("true", ParsedValue.Flag(true))
              case 'f' => expectKeyword("false", ParsedValue.Flag(false))
              case 'n' => expectKeyword("null", ParsedValue.Null)
              case 'I' => expectKeyword("Infinity", ParsedValue.Decimal(Double.PositiveInfinity))
              case 'N' => expectKeyword("NaN", ParsedValue.Decimal(Double.NaN))
              case _ => failParse("unexpected character")
        }

    private def expectKeyword(word: String, value: ParsedValue): Result[ConfigError, ParsedValue] =
      val start = position
      if src.startsWith(word, pos) then
        val after = pos + word.length
        if after < len && isIdentPart(src.charAt(after)) then failParse("invalid token", start)
        else
          var i = 0
          while i < word.length do
            val _ = advance()
            i += 1
          Result.succeed(value)
      else failParse("invalid token", start)

    private def parseObject(depth: Int): Result[ConfigError, ParsedValue] =
      val _ = advance() // '{'
      val fields = scala.collection.mutable.Map.empty[String, ParsedValue]
      var done = false
      var error: Option[ConfigError] = None
      while !done && error.isEmpty do
        skipTrivia() match
          case Result.Failure(e) => error = Some(e)
          case Result.Panic(e) => throw e
          case Result.Success(_) =>
            if eof then
              error = Some(ConfigError.Parse("JSON5", path, "unterminated object", Some(position)))
            else if peek == '}' then
              val _ = advance()
              done = true
            else
              val keyStart = position
              parseKey() match
                case Result.Failure(e) => error = Some(e)
                case Result.Panic(e) => throw e
                case Result.Success(key) =>
                  if fields.contains(key) then
                    error = Some(
                      ConfigError.Parse("JSON5", path, s"duplicate key $key", Some(keyStart))
                    )
                  else
                    skipTrivia() match
                      case Result.Failure(e) => error = Some(e)
                      case Result.Panic(e) => throw e
                      case Result.Success(_) =>
                        if eof || peek != ':' then
                          error = Some(
                            ConfigError.Parse("JSON5", path, "expected ':'", Some(position))
                          )
                        else
                          val _ = advance()
                          parseValue(depth) match
                            case Result.Failure(e) => error = Some(e)
                            case Result.Panic(e) => throw e
                            case Result.Success(v) =>
                              fields.update(key, v)
                              skipTrivia() match
                                case Result.Failure(e) => error = Some(e)
                                case Result.Panic(e) => throw e
                                case Result.Success(_) =>
                                  if eof then
                                    error = Some(
                                      ConfigError
                                        .Parse("JSON5", path, "unterminated object", Some(position))
                                    )
                                  else if peek == ',' then
                                    val _ = advance()
                                  else if peek == '}' then
                                    val _ = advance()
                                    done = true
                                  else
                                    error = Some(
                                      ConfigError.Parse(
                                        "JSON5",
                                        path,
                                        "expected ',' or '}'",
                                        Some(position)
                                      )
                                    )
                              end match
                          end match
              end match
      end while
      error match
        case Some(err) => Result.fail(err)
        case None => Result.succeed(ParsedValue.Table(fields.toMap))
    end parseObject

    private def parseArray(depth: Int): Result[ConfigError, ParsedValue] =
      val _ = advance() // '['
      val items = Vector.newBuilder[ParsedValue]
      var done = false
      var error: Option[ConfigError] = None
      while !done && error.isEmpty do
        skipTrivia() match
          case Result.Failure(e) => error = Some(e)
          case Result.Panic(e) => throw e
          case Result.Success(_) =>
            if eof then
              error = Some(ConfigError.Parse("JSON5", path, "unterminated array", Some(position)))
            else if peek == ']' then
              val _ = advance()
              done = true
            else
              parseValue(depth) match
                case Result.Failure(e) => error = Some(e)
                case Result.Panic(e) => throw e
                case Result.Success(v) =>
                  items += v
                  skipTrivia() match
                    case Result.Failure(e) => error = Some(e)
                    case Result.Panic(e) => throw e
                    case Result.Success(_) =>
                      if eof then
                        error = Some(
                          ConfigError.Parse("JSON5", path, "unterminated array", Some(position))
                        )
                      else if peek == ',' then
                        val _ = advance()
                      else if peek == ']' then
                        val _ = advance()
                        done = true
                      else
                        error = Some(
                          ConfigError.Parse("JSON5", path, "expected ',' or ']'", Some(position))
                        )
                  end match
      end while
      error match
        case Some(err) => Result.fail(err)
        case None => Result.succeed(ParsedValue.Elements(items.result()))
    end parseArray

    private def parseKey(): Result[ConfigError, String] =
      if peek == '"' || peek == '\'' then parseString()
      else parseIdentifier()

    private def isIdentStart(c: Char): Boolean =
      c == '_' || c == '$' || Character.isLetter(c)

    private def isIdentPart(c: Char): Boolean =
      isIdentStart(c) || Character.isDigit(c)

    private def parseIdentifier(): Result[ConfigError, String] =
      val start = position
      if eof || (!isIdentStart(peek) && peek != '\\') then failParse("expected object key", start)
      else
        val sb = new StringBuilder
        var error: Option[ConfigError] = None
        var first = true
        while !eof && error.isEmpty && (if first then isIdentStart(peek) || peek == '\\'
                                        else isIdentPart(peek) || peek == '\\')
        do
          if peek == '\\' then
            val escPos = position
            val _ = advance()
            if !eof && peek == 'u' then
              val _ = advance()
              readHex(4, escPos) match
                case Result.Success(code) =>
                  val ch = code.toChar
                  if (first && !isIdentStart(ch)) || (!first && !isIdentPart(ch)) then
                    error = Some(
                      ConfigError.Parse("JSON5", path, "invalid identifier escape", Some(escPos))
                    )
                  else sb.append(ch)
                case Result.Failure(e) => error = Some(e)
                case Result.Panic(e) => throw e
            else
              error = Some(
                ConfigError.Parse("JSON5", path, "invalid identifier escape", Some(escPos))
              )
            end if
          else sb.append(advance())
          end if
          first = false
        end while
        error match
          case Some(e) => Result.fail(e)
          case None => Result.succeed(sb.toString)
      end if
    end parseIdentifier

    private def parseString(): Result[ConfigError, String] =
      val start = position
      val quote = advance()
      val sb = new StringBuilder
      var closed = false
      var error: Option[ConfigError] = None
      while !eof && !closed && error.isEmpty do
        val c = advance()
        if c == quote then closed = true
        else if c == '\n' then
          error = Some(ConfigError.Parse("JSON5", path, "unterminated string", Some(start)))
        else if c == '\\' then
          if eof then
            error = Some(ConfigError.Parse("JSON5", path, "unterminated string", Some(start)))
          else
            val escPos = position
            advance() match
              case '\n' => () // JSON5 line continuation
              case '"' => sb.append('"')
              case '\'' => sb.append('\'')
              case '\\' => sb.append('\\')
              case '/' => sb.append('/')
              case 'b' => sb.append('\b')
              case 'f' => sb.append('\f')
              case 'n' => sb.append('\n')
              case 'r' => sb.append('\r')
              case 't' => sb.append('\t')
              case 'v' => sb.append('\u000b')
              case '0' =>
                if !eof && peek >= '0' && peek <= '9' then
                  error = Some(ConfigError.Parse("JSON5", path, "invalid escape", Some(escPos)))
                else sb.append('\u0000')
              case 'x' =>
                readHex(2, escPos) match
                  case Result.Success(n) => sb.append(n.toChar)
                  case Result.Failure(e) => error = Some(e)
                  case Result.Panic(e) => throw e
              case 'u' =>
                readHex(4, escPos) match
                  case Result.Success(n) => sb.append(n.toChar)
                  case Result.Failure(e) => error = Some(e)
                  case Result.Panic(e) => throw e
              case other if other >= '1' && other <= '9' =>
                error = Some(ConfigError.Parse("JSON5", path, "invalid escape", Some(escPos)))
              case other => sb.append(other)
            end match
        else sb.append(c)
        end if
      end while
      error match
        case Some(e) => Result.fail(e)
        case None if !closed => failParse("unterminated string", start)
        case None => Result.succeed(sb.toString)
    end parseString

    private def readHex(count: Int, at: ParsePosition): Result[ConfigError, Int] =
      if pos + count > len then failParse("incomplete hex escape", at)
      else
        var acc = 0
        var i = 0
        var ok = true
        while i < count && ok do
          val d = Character.digit(advance(), 16)
          if d < 0 then ok = false
          else acc = (acc << 4) | d
          i += 1
        if ok then Result.succeed(acc)
        else failParse("invalid hex escape", at)

    private def parseNumber(): Result[ConfigError, ParsedValue] =
      val start = position
      val startIdx = pos
      if peek == '+' || peek == '-' then
        val _ = advance()
      if !eof && src.startsWith("Infinity", pos) then
        val sign = if src.charAt(startIdx) == '-' then -1.0 else 1.0
        expectKeyword("Infinity", ParsedValue.Decimal(sign * Double.PositiveInfinity))
      else if !eof && src.startsWith("NaN", pos) then
        expectKeyword("NaN", ParsedValue.Decimal(Double.NaN))
      else if !eof && peek == '0' && (peekAt(1) == 'x' || peekAt(1) == 'X') then
        val neg = src.charAt(startIdx) == '-'
        val _ = advance()
        val _ = advance()
        val hexStart = pos
        while !eof && Character.digit(peek, 16) >= 0 do
          val _ = advance()
        if pos == hexStart then failParse("invalid hex integer", start)
        else
          val digits = src.substring(hexStart, pos)
          val signed = if neg then "-" + digits else digits
          try Result.succeed(ParsedValue.Whole(java.lang.Long.parseLong(signed, 16)))
          catch case _: NumberFormatException => failParse("integer out of 64-bit range", start)
      else
        var hasDigits = false
        var isFloat = false
        while !eof && peek >= '0' && peek <= '9' do
          hasDigits = true
          val _ = advance()
        if !eof && peek == '.' then
          isFloat = true
          val _ = advance()
          while !eof && peek >= '0' && peek <= '9' do
            hasDigits = true
            val _ = advance()
        if !hasDigits then failParse("invalid number", start)
        else
          if !eof && (peek == 'e' || peek == 'E') then
            isFloat = true
            val _ = advance()
            if !eof && (peek == '+' || peek == '-') then
              val _ = advance()
            val expStart = pos
            while !eof && peek >= '0' && peek <= '9' do
              val _ = advance()
            if pos == expStart then return failParse("invalid exponent", start)
          val token = src.substring(startIdx, pos)
          if isFloat then
            try
              val d = token.toDouble
              if d.isInfinite then failParse("float out of range", start)
              else Result.succeed(ParsedValue.Decimal(d))
            catch case _: NumberFormatException => failParse("invalid float", start)
          else
            val normalizedInt = if token.startsWith("+") then token.drop(1) else token
            normalizedInt.toLongOption match
              case Some(n) => Result.succeed(ParsedValue.Whole(n))
              case None => failParse("integer out of 64-bit range", start)
        end if
      end if
    end parseNumber
  end Cursor
end Json5Format
