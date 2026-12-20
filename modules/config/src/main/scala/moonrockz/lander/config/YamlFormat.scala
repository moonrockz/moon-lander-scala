package moonrockz.lander.config

import kyo.Result

/** Pure portable YAML 1.2 parser (`Default` and `Strict` profiles) across JVM, JS, and Native.
  *
  * Implements the YAML 1.2 core schema, block and flow mappings/sequences, quoted and block
  * (`|`/`>`) scalars, bounded `&anchor`/`*alias` expansion, core tags, and strict-profile
  * rejections with 1-based `ParsePosition` and value-free error messages.
  */
final class YamlFormat private (val profile: YamlProfile) extends ConfigFormat:
  val name: String = "YAML"
  val extensions: Vector[FormatExtension] = YamlFormat.exts

  private[config] def parseRaw(
      text: String,
      path: String
  ): Result[ConfigError, Map[String, ParsedValue]] =
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    new YamlFormat.Parser(normalized, path, profile).parseDocument()

object YamlFormat:
  private val yamlExt = FormatExtension.parse("yaml").getOrElse(sys.error("ext"))
  private val ymlExt = FormatExtension.parse("yml").getOrElse(sys.error("ext"))
  private val exts: Vector[FormatExtension] = Vector(yamlExt, ymlExt)

  private val MaxDepth = 64
  private val MaxNodes = 100_000
  private val MaxAliasExpansions = 10_000

  private val defaultInstance = new YamlFormat(YamlProfile.Default)
  private val strictInstance = new YamlFormat(YamlProfile.Strict)

  def apply(profile: YamlProfile = YamlProfile.Default): YamlFormat = profile match
    case YamlProfile.Default => defaultInstance
    case YamlProfile.Strict => strictInstance

  final private case class Line(number: Int, raw: String, indent: Int, trimmed: String)

  final private class Parser(src: String, path: String, profile: YamlProfile):
    private val lines: Vector[Line] =
      if src.isEmpty then Vector.empty
      else
        val rawLines = src.split("\n", -1)
        val trimmedTail =
          if rawLines.nonEmpty && rawLines.last.isEmpty then rawLines.dropRight(1) else rawLines
        trimmedTail.zipWithIndex.iterator.map { case (s, i) =>
          var ind = 0
          while ind < s.length && s.charAt(ind) == ' ' do ind += 1
          Line(i + 1, s, ind, s.substring(ind))
        }.toVector

    private var idx = 0
    private var nodeCount = 0
    private var aliasExpansions = 0
    private val anchors = scala.collection.mutable.Map.empty[String, ParsedValue]
    private val activeAnchors = scala.collection.mutable.Set.empty[String]

    private def failParse(rule: String, line: Int, col: Int): Result[ConfigError, Nothing] =
      Result.fail(ConfigError.Parse("YAML", path, rule, Some(ParsePosition.unsafe(line, col))))

    private def failUnsupported(
        feature: String,
        line: Int,
        col: Int
    ): Result[ConfigError, Nothing] =
      Result.fail(ConfigError.UnsupportedYaml(path, feature, Some(ParsePosition.unsafe(line, col))))

    private def chargeNode(count: Int, limitPath: String, max: Int): Result[ConfigError, Unit] =
      nodeCount += count
      if nodeCount > max then Result.fail(ConfigError.Limit(path, limitPath, max, nodeCount))
      else Result.succeed(())

    private def treeWeight(v: ParsedValue): Int = v match
      case ParsedValue.Table(m) =>
        var acc = 1
        m.valuesIterator.foreach { child =>
          acc = math.min(MaxNodes + 1, acc + treeWeight(child))
        }
        acc
      case ParsedValue.Elements(xs) =>
        var acc = 1
        xs.foreach { child =>
          acc = math.min(MaxNodes + 1, acc + treeWeight(child))
        }
        acc
      case _ => 1

    private def isBlankOrComment(line: Line): Boolean =
      line.trimmed.isEmpty || line.trimmed.startsWith("#")

    private def isDocStart(line: Line): Boolean =
      line.indent == 0 && (line.trimmed == "---" || line.trimmed.startsWith("--- ") || line.trimmed
        .startsWith("---\t"))

    private def isDocEnd(line: Line): Boolean =
      line.indent == 0 && (line.trimmed == "..." || line.trimmed.startsWith("... ") || line.trimmed
        .startsWith("...\t"))

    private def skipTrivia(): Unit =
      while idx < lines.size && isBlankOrComment(lines(idx)) do idx += 1

    private def checkNoTabs(line: Line): Result[ConfigError, Unit] =
      val prefix = line.raw.takeWhile(c => c == ' ' || c == '\t')
      val tab = prefix.indexOf('\t')
      if tab >= 0 then failParse("tab character in indentation", line.number, tab + 1)
      else Result.succeed(())

    def parseDocument(): Result[ConfigError, Map[String, ParsedValue]] =
      skipTrivia()
      if idx >= lines.size then return Result.succeed(Map.empty)
      // Optional single document start marker
      if isDocStart(lines(idx)) then
        val rest = lines(idx).trimmed.drop(3).trim
        if rest.nonEmpty && !rest.startsWith("#") then
          val lineNo = lines(idx).number
          idx += 1
          return parseInlineRoot(rest, lineNo, 5)
        idx += 1
        skipTrivia()
        if idx >= lines.size then return Result.succeed(Map.empty)
        if isDocEnd(lines(idx)) then
          idx += 1
          return checkTrailingDocuments().map(_ => Map.empty)

      val firstLine = lines(idx)
      checkNoTabs(firstLine).flatMap { _ =>
        if isDocStart(firstLine) then
          failParse("expected exactly one YAML document", firstLine.number, 1)
        else if isDocEnd(firstLine) then
          idx += 1
          checkTrailingDocuments().map(_ => Map.empty)
        else
          val parsedRoot: Result[ConfigError, ParsedValue] =
            if firstLine.trimmed.startsWith("{") || firstLine.trimmed.startsWith("[") then
              parseFlowBlock(firstLine.indent, 0, None)
            else if isSequenceEntry(firstLine.trimmed) then parseBlockSequence(firstLine.indent, 0)
            else if findMappingColon(firstLine.trimmed) >= 0 then
              parseBlockMapping(firstLine.indent, 0)
            else
              parseInlineValue(firstLine.trimmed, firstLine.number, firstLine.indent + 1, 0, None)
                .map { v =>
                  idx += 1
                  v
                }
          parsedRoot.flatMap { root =>
            checkTrailingDocuments().flatMap { _ =>
              root match
                case ParsedValue.Table(fields) => Result.succeed(fields)
                case other =>
                  if profile == YamlProfile.Strict then
                    failUnsupported("non-mapping root", firstLine.number, firstLine.indent + 1)
                  else Result.fail(ConfigError.InvalidRoot("YAML", path, kindName(other)))
            }
          }
      }
    end parseDocument

    private def parseInlineRoot(
        text: String,
        lineNo: Int,
        col: Int
    ): Result[ConfigError, Map[String, ParsedValue]] =
      parseInlineValue(text, lineNo, col, 0, None).flatMap { root =>
        checkTrailingDocuments().flatMap { _ =>
          root match
            case ParsedValue.Table(fields) => Result.succeed(fields)
            case other =>
              if profile == YamlProfile.Strict then failUnsupported("non-mapping root", lineNo, col)
              else Result.fail(ConfigError.InvalidRoot("YAML", path, kindName(other)))
        }
      }

    private def checkTrailingDocuments(): Result[ConfigError, Unit] =
      skipTrivia()
      if idx < lines.size && isDocEnd(lines(idx)) then
        idx += 1
        skipTrivia()
      if idx < lines.size then
        val line = lines(idx)
        if isDocStart(line) then failParse("expected exactly one YAML document", line.number, 1)
        else failParse("unexpected trailing content", line.number, line.indent + 1)
      else Result.succeed(())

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

    private def isSequenceEntry(trimmed: String): Boolean =
      trimmed == "-" || trimmed.startsWith("- ") || trimmed.startsWith("-\t")

    private def parseBlockMapping(
        baseIndent: Int,
        depth: Int
    ): Result[ConfigError, ParsedValue] =
      if depth > MaxDepth then return Result.fail(ConfigError.Limit(path, "depth", MaxDepth, depth))
      val entries = scala.collection.mutable.LinkedHashMap.empty[String, ParsedValue]
      var done = false
      var error: Option[ConfigError] = None
      while !done && error.isEmpty do
        skipTrivia()
        if idx >= lines.size then done = true
        else
          val line = lines(idx)
          if isDocStart(line) || isDocEnd(line) then done = true
          else
            checkNoTabs(line) match
              case Result.Failure(e) => error = Some(e)
              case Result.Panic(e) => throw e
              case Result.Success(_) =>
                if line.indent < baseIndent then done = true
                else if line.indent > baseIndent then
                  error = Some(
                    ConfigError.Parse(
                      "YAML",
                      path,
                      "unexpected indentation",
                      Some(ParsePosition.unsafe(line.number, line.indent + 1))
                    )
                  )
                else if isSequenceEntry(line.trimmed) then done = true
                else
                  parseMappingEntry(line, baseIndent, depth) match
                    case Result.Failure(e) => error = Some(e)
                    case Result.Panic(e) => throw e
                    case Result.Success((key, value)) =>
                      if entries.contains(key) then
                        error = Some(
                          ConfigError.Parse(
                            "YAML",
                            path,
                            s"duplicate key $key",
                            Some(ParsePosition.unsafe(line.number, line.indent + 1))
                          )
                        )
                      else
                        chargeNode(1, "yaml.nodes", MaxNodes) match
                          case Result.Failure(e) => error = Some(e)
                          case Result.Panic(e) => throw e
                          case Result.Success(_) => entries.update(key, value)
          end if
        end if
      end while
      error match
        case Some(e) => Result.fail(e)
        case None => Result.succeed(ParsedValue.Table(entries.toMap))
    end parseBlockMapping

    private def parseMappingEntry(
        line: Line,
        baseIndent: Int,
        depth: Int
    ): Result[ConfigError, (String, ParsedValue)] =
      val trimmed = line.trimmed
      val keyCol = line.indent + 1
      if trimmed.startsWith("[") || trimmed.startsWith("{") || trimmed.startsWith("?") then
        return failParse("non-string mapping key", line.number, keyCol)
      val colon = findMappingColon(trimmed)
      if colon < 0 then return failParse("expected mapping entry", line.number, keyCol)
      val rawKey = trimmed.substring(0, colon).trim
      val rawRest = trimmed.substring(colon + 1)
      val afterColonOffset =
        val ws = rawRest.takeWhile(c => c == ' ' || c == '\t').length
        colon + 1 + ws
      val rest = stripCommentOutsideQuotes(rawRest).trim
      val valCol = line.indent + afterColonOffset + 1

      parseKeyString(rawKey, line.number, keyCol).flatMap { key =>
        if key == "<<" then failUnsupported("merge key", line.number, keyCol)
        else
          idx += 1
          parseMappingValue(rest, line.number, valCol, baseIndent, depth, key).map(key -> _)
      }
    end parseMappingEntry

    private def parseMappingValue(
        rest: String,
        lineNo: Int,
        valCol: Int,
        parentIndent: Int,
        depth: Int,
        keyName: String
    ): Result[ConfigError, ParsedValue] =
      if rest.isEmpty then
        skipTrivia()
        if idx >= lines.size || isDocStart(lines(idx)) || isDocEnd(lines(idx)) then
          if profile == YamlProfile.Strict then failUnsupported(keyName, lineNo, valCol)
          else Result.succeed(ParsedValue.Null)
        else
          val next = lines(idx)
          checkNoTabs(next).flatMap { _ =>
            if next.indent > parentIndent then parseBlockNode(next.indent, depth + 1, Some(keyName))
            else if next.indent == parentIndent && isSequenceEntry(next.trimmed) then
              parseBlockSequence(next.indent, depth + 1)
            else if profile == YamlProfile.Strict then failUnsupported(keyName, lineNo, valCol)
            else Result.succeed(ParsedValue.Null)
          }
      else if rest.startsWith("|") || rest.startsWith(">") then
        parseBlockScalar(rest, parentIndent, lineNo, valCol)
      else
        extractProps(rest, lineNo, valCol).flatMap { case (anchorOpt, tagOpt, body, bodyCol) =>
          if body.isEmpty then
            skipTrivia()
            if idx >= lines.size || isDocStart(lines(idx)) || isDocEnd(lines(idx)) then
              applyProps(anchorOpt, tagOpt, ParsedValue.Null, lineNo, bodyCol, Some(keyName))
            else
              val next = lines(idx)
              checkNoTabs(next).flatMap { _ =>
                if next.indent > parentIndent || (next.indent == parentIndent && isSequenceEntry(
                    next.trimmed
                  ))
                then
                  withActiveAnchor(anchorOpt, lineNo, valCol) {
                    parseBlockNode(next.indent, depth + 1, Some(keyName))
                      .flatMap(v =>
                        applyProps(anchorOpt, tagOpt, v, lineNo, bodyCol, Some(keyName))
                      )
                  }
                else applyProps(anchorOpt, tagOpt, ParsedValue.Null, lineNo, bodyCol, Some(keyName))
              }
            end if
          else if body.startsWith("|") || body.startsWith(">") then
            withActiveAnchor(anchorOpt, lineNo, valCol) {
              parseBlockScalar(body, parentIndent, lineNo, bodyCol)
                .flatMap(v => applyProps(anchorOpt, tagOpt, v, lineNo, bodyCol, Some(keyName)))
            }
          else if body.startsWith("{") || body.startsWith("[") then
            // Possibly multi-line flow collection starting on this line
            val combined = collectMultilineFlow(body, lineNo, bodyCol)
            combined.flatMap { flowText =>
              withActiveAnchor(anchorOpt, lineNo, valCol) {
                parseFlowExpression(flowText, lineNo, bodyCol, depth + 1, Some(keyName))
                  .flatMap(v => applyProps(anchorOpt, tagOpt, v, lineNo, bodyCol, Some(keyName)))
              }
            }
          else
            withActiveAnchor(anchorOpt, lineNo, valCol) {
              parseScalarOrAlias(body, tagOpt, lineNo, bodyCol, Some(keyName))
                .flatMap(v => registerAnchor(anchorOpt, v))
            }
        }
    end parseMappingValue

    private def parseBlockNode(
        indent: Int,
        depth: Int,
        keyContext: Option[String]
    ): Result[ConfigError, ParsedValue] =
      if depth > MaxDepth then return Result.fail(ConfigError.Limit(path, "depth", MaxDepth, depth))
      val line = lines(idx)
      if line.trimmed.startsWith("{") || line.trimmed.startsWith("[") then
        parseFlowBlock(indent, depth, keyContext)
      else if isSequenceEntry(line.trimmed) then parseBlockSequence(indent, depth)
      else if findMappingColon(line.trimmed) >= 0 then parseBlockMapping(indent, depth)
      else
        idx += 1
        parseInlineValue(line.trimmed, line.number, line.indent + 1, depth, keyContext)

    private def parseBlockSequence(
        baseIndent: Int,
        depth: Int
    ): Result[ConfigError, ParsedValue] =
      if depth > MaxDepth then return Result.fail(ConfigError.Limit(path, "depth", MaxDepth, depth))
      val items = Vector.newBuilder[ParsedValue]
      var done = false
      var error: Option[ConfigError] = None
      while !done && error.isEmpty do
        skipTrivia()
        if idx >= lines.size then done = true
        else
          val line = lines(idx)
          if isDocStart(line) || isDocEnd(line) then done = true
          else
            checkNoTabs(line) match
              case Result.Failure(e) => error = Some(e)
              case Result.Panic(e) => throw e
              case Result.Success(_) =>
                if line.indent < baseIndent then done = true
                else if line.indent > baseIndent then
                  error = Some(
                    ConfigError.Parse(
                      "YAML",
                      path,
                      "unexpected indentation in sequence",
                      Some(ParsePosition.unsafe(line.number, line.indent + 1))
                    )
                  )
                else if !isSequenceEntry(line.trimmed) then done = true
                else
                  val afterDash =
                    if line.trimmed.length == 1 then "" else line.trimmed.substring(1)
                  val wsAfterDash = afterDash.takeWhile(c => c == ' ' || c == '\t').length
                  val itemIndent = line.indent + 1 + wsAfterDash
                  val itemContent = afterDash.substring(wsAfterDash)
                  val itemRes: Result[ConfigError, ParsedValue] =
                    if itemContent.isEmpty || itemContent.startsWith("#") then
                      idx += 1
                      skipTrivia()
                      if idx >= lines.size || lines(idx).indent <= baseIndent then
                        if profile == YamlProfile.Strict then
                          failUnsupported("null", line.number, line.indent + 1)
                        else Result.succeed(ParsedValue.Null)
                      else parseBlockNode(lines(idx).indent, depth + 1, None)
                    else if isSequenceEntry(itemContent) then
                      // Nested sequence on the same line: `- - x`
                      val synthetic = Line(
                        line.number,
                        (" " * itemIndent) + itemContent,
                        itemIndent,
                        itemContent
                      )
                      parseSyntheticSequence(synthetic, itemIndent, depth + 1)
                    else if !itemContent.startsWith("{") && !itemContent.startsWith("[") &&
                      findMappingColon(itemContent) >= 0
                    then
                      // Inline mapping inside sequence item: `- name: eu\n  port: 80`
                      val synthetic = Line(
                        line.number,
                        (" " * itemIndent) + itemContent,
                        itemIndent,
                        itemContent
                      )
                      parseSyntheticMapping(synthetic, itemIndent, depth + 1)
                    else
                      idx += 1
                      val stripped = stripCommentOutsideQuotes(itemContent).trim
                      if stripped.startsWith("|") || stripped.startsWith(">") then
                        parseBlockScalar(stripped, baseIndent, line.number, itemIndent + 1)
                      else if stripped.startsWith("{") || stripped.startsWith("[") then
                        collectMultilineFlow(stripped, line.number, itemIndent + 1).flatMap(
                          parseFlowExpression(_, line.number, itemIndent + 1, depth + 1, None)
                        )
                      else parseInlineValue(stripped, line.number, itemIndent + 1, depth + 1, None)
                  itemRes match
                    case Result.Failure(e) => error = Some(e)
                    case Result.Panic(e) => throw e
                    case Result.Success(v) =>
                      chargeNode(1, "yaml.nodes", MaxNodes) match
                        case Result.Failure(e) => error = Some(e)
                        case Result.Panic(e) => throw e
                        case Result.Success(_) => items += v
          end if
        end if
      end while
      error match
        case Some(e) => Result.fail(e)
        case None => Result.succeed(ParsedValue.Elements(items.result()))
    end parseBlockSequence

    private def parseSyntheticMapping(
        first: Line,
        indent: Int,
        depth: Int
    ): Result[ConfigError, ParsedValue] =
      parseMappingEntry(first, indent, depth).flatMap { case (k, v) =>
        val entries = scala.collection.mutable.LinkedHashMap(k -> v)
        var done = false
        var error: Option[ConfigError] = None
        while !done && error.isEmpty do
          skipTrivia()
          if idx >= lines.size || isDocStart(lines(idx)) || isDocEnd(lines(idx)) then done = true
          else
            val line = lines(idx)
            if line.indent < indent then done = true
            else if line.indent > indent then
              error = Some(
                ConfigError.Parse(
                  "YAML",
                  path,
                  "unexpected indentation",
                  Some(ParsePosition.unsafe(line.number, line.indent + 1))
                )
              )
            else if isSequenceEntry(line.trimmed) then done = true
            else
              parseMappingEntry(line, indent, depth) match
                case Result.Failure(e) => error = Some(e)
                case Result.Panic(e) => throw e
                case Result.Success((k2, v2)) =>
                  if entries.contains(k2) then
                    error = Some(
                      ConfigError.Parse(
                        "YAML",
                        path,
                        s"duplicate key $k2",
                        Some(ParsePosition.unsafe(line.number, line.indent + 1))
                      )
                    )
                  else
                    chargeNode(1, "yaml.nodes", MaxNodes) match
                      case Result.Failure(e) => error = Some(e)
                      case Result.Panic(e) => throw e
                      case Result.Success(_) => entries.update(k2, v2)
            end if
          end if
        end while
        error match
          case Some(e) => Result.fail(e)
          case None => Result.succeed(ParsedValue.Table(entries.toMap))
      }

    private def parseSyntheticSequence(
        first: Line,
        indent: Int,
        depth: Int
    ): Result[ConfigError, ParsedValue] =
      val innerRest =
        if first.trimmed.length == 1 then "" else first.trimmed.substring(1).trim
      idx += 1
      parseInlineValue(innerRest, first.number, indent + 2, depth + 1, None).flatMap { firstItem =>
        val items = Vector.newBuilder[ParsedValue]
        items += firstItem
        var done = false
        var error: Option[ConfigError] = None
        while !done && error.isEmpty do
          skipTrivia()
          if idx >= lines.size || lines(idx).indent < indent || !isSequenceEntry(lines(idx).trimmed)
          then done = true
          else
            val line = lines(idx)
            val rest = if line.trimmed.length == 1 then "" else line.trimmed.substring(1).trim
            idx += 1
            parseInlineValue(rest, line.number, line.indent + 2, depth + 1, None) match
              case Result.Success(v) =>
                chargeNode(1, "yaml.nodes", MaxNodes) match
                  case Result.Failure(e) => error = Some(e)
                  case Result.Panic(e) => throw e
                  case Result.Success(_) => items += v
              case Result.Failure(e) => error = Some(e)
              case Result.Panic(e) => throw e
        end while
        error match
          case Some(e) => Result.fail(e)
          case None => Result.succeed(ParsedValue.Elements(items.result()))
      }
    end parseSyntheticSequence

    private def parseFlowBlock(
        indent: Int,
        depth: Int,
        keyContext: Option[String]
    ): Result[ConfigError, ParsedValue] =
      val startLine = lines(idx)
      val firstText = stripCommentOutsideQuotes(startLine.trimmed).trim
      idx += 1
      collectMultilineFlow(firstText, startLine.number, indent + 1).flatMap(
        parseFlowExpression(_, startLine.number, indent + 1, depth, keyContext)
      )

    private def collectMultilineFlow(
        initial: String,
        startLine: Int,
        startCol: Int
    ): Result[ConfigError, String] =
      val sb = new StringBuilder(initial)
      def balanced(s: String): Int =
        var depth = 0
        var inSingle = false
        var inDouble = false
        var escaped = false
        var i = 0
        while i < s.length do
          val c = s.charAt(i)
          if inDouble then
            if escaped then escaped = false
            else if c == '\\' then escaped = true
            else if c == '"' then inDouble = false
          else if inSingle then
            if c == '\'' then
              if i + 1 < s.length && s.charAt(i + 1) == '\'' then i += 1
              else inSingle = false
          else if c == '"' then inDouble = true
          else if c == '\'' then inSingle = true
          else if c == '{' || c == '[' then depth += 1
          else if c == '}' || c == ']' then depth -= 1
          i += 1
        end while
        depth
      end balanced
      while balanced(sb.toString) > 0 && idx < lines.size do
        val next = lines(idx)
        if isDocStart(next) || isDocEnd(next) then
          return failParse("unterminated flow collection", startLine, startCol)
        idx += 1
        val part = stripCommentOutsideQuotes(next.trimmed).trim
        if part.nonEmpty then
          val _ = sb.append(' ').append(part)
      if balanced(sb.toString) != 0 then
        failParse("unterminated flow collection", startLine, startCol)
      else Result.succeed(sb.toString)
    end collectMultilineFlow

    private def parseBlockScalar(
        header: String,
        parentIndent: Int,
        lineNo: Int,
        col: Int
    ): Result[ConfigError, ParsedValue] =
      val style = header.charAt(0) // '|' or '>'
      val rest = header.substring(1).trim
      var chomp = 'c' // 'c' clip, '-' strip, '+' keep
      var explicitIndent = 0
      var i = 0
      while i < rest.length do
        val c = rest.charAt(i)
        if c == '-' || c == '+' then chomp = c
        else if c >= '1' && c <= '9' then explicitIndent = c - '0'
        else return failParse("invalid block scalar header", lineNo, col)
        i += 1
      val rawCollected = Vector.newBuilder[String]
      var contentIndent = if explicitIndent > 0 then parentIndent + explicitIndent else -1
      var done = false
      while !done && idx < lines.size do
        val line = lines(idx)
        if line.trimmed.isEmpty then
          rawCollected += ""
          idx += 1
        else if contentIndent < 0 then
          if line.indent <= parentIndent then done = true
          else
            contentIndent = line.indent
            rawCollected += line.raw.substring(contentIndent)
            idx += 1
        else if line.indent < contentIndent then done = true
        else
          rawCollected += line.raw.substring(contentIndent)
          idx += 1
      end while
      val collected = rawCollected.result()
      val trailingBlanks = collected.reverseIterator.takeWhile(_.isEmpty).size
      val core = collected.dropRight(trailingBlanks)
      val body =
        if core.isEmpty then ""
        else if style == '|' then core.mkString("\n")
        else foldBlockLines(core)
      val result = chomp match
        case '-' => body
        case '+' =>
          val suffix = "\n" * (if core.isEmpty then trailingBlanks else trailingBlanks + 1)
          body + suffix
        case _ => if core.isEmpty then "" else body + "\n"
      Result.succeed(ParsedValue.Text(result))
    end parseBlockScalar

    private def foldBlockLines(core: Vector[String]): String =
      def isMoreIndented(line: String): Boolean =
        line.nonEmpty && (line.charAt(0) == ' ' || line.charAt(0) == '\t')

      val sb = new StringBuilder
      var j = 0
      while j < core.size && core(j).isEmpty do
        val _ = sb.append('\n')
        j += 1
      var hasPrev = false
      var prevMore = false
      while j < core.size do
        var emptyCount = 0
        while j < core.size && core(j).isEmpty do
          emptyCount += 1
          j += 1
        if j < core.size then
          val cur = core(j)
          val curMore = isMoreIndented(cur)
          if hasPrev then
            if prevMore || curMore then
              var k = 0
              while k <= emptyCount do
                val _ = sb.append('\n')
                k += 1
            else if emptyCount == 0 then
              val _ = sb.append(' ')
            else
              var k = 0
              while k < emptyCount do
                val _ = sb.append('\n')
                k += 1
          val _ = sb.append(cur)
          hasPrev = true
          prevMore = curMore
          j += 1
        end if
      end while
      sb.toString
    end foldBlockLines

    private def withActiveAnchor[A](
        anchorOpt: Option[String],
        lineNo: Int,
        col: Int
    )(body: => Result[ConfigError, A]): Result[ConfigError, A] =
      anchorOpt match
        case None => body
        case Some(name) =>
          if activeAnchors.contains(name) then failParse("cyclic YAML alias", lineNo, col)
          else
            activeAnchors += name
            try body
            finally activeAnchors -= name

    private def registerAnchor(
        anchorOpt: Option[String],
        value: ParsedValue
    ): Result[ConfigError, ParsedValue] =
      anchorOpt.foreach(name => anchors.update(name, value))
      Result.succeed(value)

    private def extractProps(
        input: String,
        lineNo: Int,
        startCol: Int
    ): Result[ConfigError, (Option[String], Option[String], String, Int)] =
      var cur = input
      var col = startCol
      var anchorOpt: Option[String] = None
      var tagOpt: Option[String] = None
      var loop = true
      while loop do
        val trimmed = cur.dropWhile(c => c == ' ' || c == '\t')
        col += cur.length - trimmed.length
        cur = trimmed
        if cur.startsWith("&") then
          if profile == YamlProfile.Strict then return failUnsupported("anchor", lineNo, col)
          val end = cur.indexWhere(c => c == ' ' || c == '\t', 1)
          val name = if end < 0 then cur.substring(1) else cur.substring(1, end)
          if name.isEmpty then return failParse("empty anchor name", lineNo, col)
          anchorOpt = Some(name)
          cur = if end < 0 then "" else cur.substring(end)
          col += name.length + 1
        else if cur.startsWith("!") then
          val end = cur.indexWhere(c => c == ' ' || c == '\t', 1)
          val tag = if end < 0 then cur else cur.substring(0, end)
          if profile == YamlProfile.Strict && !isCoreTag(tag) then
            return failUnsupported(s"tag $tag", lineNo, col)
          tagOpt = Some(tag)
          cur = if end < 0 then "" else cur.substring(end)
          col += tag.length
        else loop = false
        end if
      end while
      Result.succeed((anchorOpt, tagOpt, cur, col))
    end extractProps

    private def isCoreTag(tag: String): Boolean =
      tag == "!!str" || tag == "!!int" || tag == "!!float" || tag == "!!bool" ||
        tag == "!!null" || tag == "!!seq" || tag == "!!map"

    private def applyProps(
        anchorOpt: Option[String],
        tagOpt: Option[String],
        value: ParsedValue,
        lineNo: Int,
        col: Int,
        keyContext: Option[String]
    ): Result[ConfigError, ParsedValue] =
      val checked =
        if value == ParsedValue.Null && profile == YamlProfile.Strict then
          failUnsupported(keyContext.getOrElse("null"), lineNo, col)
        else
          tagOpt match
            case Some("!!null") if profile == YamlProfile.Strict =>
              failUnsupported(keyContext.getOrElse("null"), lineNo, col)
            case _ => Result.succeed(value)
      checked.flatMap(registerAnchor(anchorOpt, _))
    end applyProps

    private def parseInlineValue(
        raw: String,
        lineNo: Int,
        col: Int,
        depth: Int,
        keyContext: Option[String]
    ): Result[ConfigError, ParsedValue] =
      val cleaned = stripCommentOutsideQuotes(raw).trim
      extractProps(cleaned, lineNo, col).flatMap { case (anchorOpt, tagOpt, body, bodyCol) =>
        if body.startsWith("{") || body.startsWith("[") then
          withActiveAnchor(anchorOpt, lineNo, col) {
            parseFlowExpression(body, lineNo, bodyCol, depth + 1, keyContext)
              .flatMap(v => applyProps(anchorOpt, tagOpt, v, lineNo, bodyCol, keyContext))
          }
        else
          withActiveAnchor(anchorOpt, lineNo, col) {
            parseScalarOrAlias(body, tagOpt, lineNo, bodyCol, keyContext)
              .flatMap(v => registerAnchor(anchorOpt, v))
          }
      }
    end parseInlineValue

    private def parseScalarOrAlias(
        body: String,
        tagOpt: Option[String],
        lineNo: Int,
        col: Int,
        keyContext: Option[String]
    ): Result[ConfigError, ParsedValue] =
      if body.startsWith("*") then
        if profile == YamlProfile.Strict then failUnsupported("alias", lineNo, col)
        else
          val name = body.substring(1).trim
          if activeAnchors.contains(name) then failParse("cyclic YAML alias", lineNo, col)
          else
            anchors.get(name) match
              case None => failParse("undefined YAML alias", lineNo, col)
              case Some(target) =>
                aliasExpansions += 1
                if aliasExpansions > MaxAliasExpansions then
                  Result.fail(
                    ConfigError.Limit(path, "yaml.aliases", MaxAliasExpansions, aliasExpansions)
                  )
                else chargeNode(treeWeight(target), "yaml.nodes", MaxNodes).map(_ => target)
      else if body.startsWith("\"") then
        parseDoubleQuoted(body, lineNo, col).flatMap(s =>
          applyScalarTag(s, quoted = true, tagOpt, lineNo, col, keyContext)
        )
      else if body.startsWith("'") then
        parseSingleQuoted(body, lineNo, col).flatMap(s =>
          applyScalarTag(s, quoted = true, tagOpt, lineNo, col, keyContext)
        )
      else applyScalarTag(body, quoted = false, tagOpt, lineNo, col, keyContext)

    private def applyScalarTag(
        raw: String,
        quoted: Boolean,
        tagOpt: Option[String],
        lineNo: Int,
        col: Int,
        keyContext: Option[String]
    ): Result[ConfigError, ParsedValue] =
      tagOpt match
        case Some("!!str") => Result.succeed(ParsedValue.Text(raw))
        case Some("!!null") =>
          if profile == YamlProfile.Strict then
            failUnsupported(keyContext.getOrElse("null"), lineNo, col)
          else Result.succeed(ParsedValue.Null)
        case Some("!!bool") =>
          raw match
            case "true" | "True" | "TRUE" => Result.succeed(ParsedValue.Flag(true))
            case "false" | "False" | "FALSE" => Result.succeed(ParsedValue.Flag(false))
            case _ => failParse("invalid !!bool scalar", lineNo, col)
        case Some("!!int") => parseExplicitInt(raw, lineNo, col)
        case Some("!!float") => parseExplicitFloat(raw, lineNo, col)
        case Some(other) if !isCoreTag(other) =>
          if profile == YamlProfile.Strict then failUnsupported(s"tag $other", lineNo, col)
          else if quoted then Result.succeed(ParsedValue.Text(raw))
          else resolveCoreScalar(raw, lineNo, col, keyContext)
        case _ =>
          if quoted then Result.succeed(ParsedValue.Text(raw))
          else resolveCoreScalar(raw, lineNo, col, keyContext)

    private def parseExplicitInt(
        raw: String,
        lineNo: Int,
        col: Int
    ): Result[ConfigError, ParsedValue] =
      val neg = raw.startsWith("-")
      val body = if raw.startsWith("+") || raw.startsWith("-") then raw.drop(1) else raw
      if body.startsWith("0x") || body.startsWith("0X") then
        val hex = body.drop(2)
        if hex.isEmpty || !hex.forall(c => Character.digit(c, 16) >= 0) then
          failParse("invalid !!int scalar", lineNo, col)
        else
          val signed = if neg then "-" + hex else hex
          try Result.succeed(ParsedValue.Whole(java.lang.Long.parseLong(signed, 16)))
          catch
            case _: NumberFormatException => failParse("integer out of 64-bit range", lineNo, col)
      else if body.startsWith("0o") || body.startsWith("0O") then
        val oct = body.drop(2)
        if oct.isEmpty || !oct.forall(c => c >= '0' && c <= '7') then
          failParse("invalid !!int scalar", lineNo, col)
        else
          val signed = if neg then "-" + oct else oct
          try Result.succeed(ParsedValue.Whole(java.lang.Long.parseLong(signed, 8)))
          catch
            case _: NumberFormatException => failParse("integer out of 64-bit range", lineNo, col)
      else if body.nonEmpty && body.forall(_.isDigit) then
        val signed = if neg then "-" + body else body
        signed.toLongOption match
          case Some(n) => Result.succeed(ParsedValue.Whole(n))
          case None => failParse("integer out of 64-bit range", lineNo, col)
      else failParse("invalid !!int scalar", lineNo, col)
      end if
    end parseExplicitInt

    private def parseExplicitFloat(
        raw: String,
        lineNo: Int,
        col: Int
    ): Result[ConfigError, ParsedValue] =
      raw match
        case ".inf" | "+.inf" | ".Inf" | "+.Inf" | ".INF" | "+.INF" =>
          Result.succeed(ParsedValue.Decimal(Double.PositiveInfinity))
        case "-.inf" | "-.Inf" | "-.INF" =>
          Result.succeed(ParsedValue.Decimal(Double.NegativeInfinity))
        case ".nan" | ".NaN" | ".NAN" =>
          Result.succeed(ParsedValue.Decimal(Double.NaN))
        case _ =>
          if isSignedDecimalInt(raw) || isCoreFloat(raw) then
            try
              val d = raw.toDouble
              if d.isInfinite then failParse("float out of range", lineNo, col)
              else Result.succeed(ParsedValue.Decimal(d))
            catch case _: NumberFormatException => failParse("invalid !!float scalar", lineNo, col)
          else failParse("invalid !!float scalar", lineNo, col)

    private def resolveCoreScalar(
        raw: String,
        lineNo: Int,
        col: Int,
        keyContext: Option[String]
    ): Result[ConfigError, ParsedValue] =
      raw match
        case "" | "~" | "null" | "Null" | "NULL" =>
          if profile == YamlProfile.Strict then
            failUnsupported(keyContext.getOrElse("null"), lineNo, col)
          else Result.succeed(ParsedValue.Null)
        case "true" | "True" | "TRUE" => Result.succeed(ParsedValue.Flag(true))
        case "false" | "False" | "FALSE" => Result.succeed(ParsedValue.Flag(false))
        case ".inf" | "+.inf" | ".Inf" | "+.Inf" | ".INF" | "+.INF" =>
          Result.succeed(ParsedValue.Decimal(Double.PositiveInfinity))
        case "-.inf" | "-.Inf" | "-.INF" =>
          Result.succeed(ParsedValue.Decimal(Double.NegativeInfinity))
        case ".nan" | ".NaN" | ".NAN" =>
          Result.succeed(ParsedValue.Decimal(Double.NaN))
        case s
            if s.startsWith("0x") && s.length > 2 && s
              .drop(2)
              .forall(c => Character.digit(c, 16) >= 0) =>
          try Result.succeed(ParsedValue.Whole(java.lang.Long.parseLong(s.drop(2), 16)))
          catch
            case _: NumberFormatException => failParse("integer out of 64-bit range", lineNo, col)
        case s
            if s.startsWith("0o") && s.length > 2 && s.drop(2).forall(c => c >= '0' && c <= '7') =>
          try Result.succeed(ParsedValue.Whole(java.lang.Long.parseLong(s.drop(2), 8)))
          catch
            case _: NumberFormatException => failParse("integer out of 64-bit range", lineNo, col)
        case s if isSignedDecimalInt(s) =>
          val normalized = if s.startsWith("+") then s.drop(1) else s
          normalized.toLongOption match
            case Some(n) => Result.succeed(ParsedValue.Whole(n))
            case None => failParse("integer out of 64-bit range", lineNo, col)
        case s if isCoreFloat(s) =>
          try
            val d = s.toDouble
            if d.isInfinite then failParse("float out of range", lineNo, col)
            else Result.succeed(ParsedValue.Decimal(d))
          catch case _: NumberFormatException => Result.succeed(ParsedValue.Text(s))
        case s => Result.succeed(ParsedValue.Text(s))

    private def isSignedDecimalInt(s: String): Boolean =
      val body = if s.startsWith("+") || s.startsWith("-") then s.drop(1) else s
      body.nonEmpty && body.forall(c => c >= '0' && c <= '9')

    private def isCoreFloat(s: String): Boolean =
      val body = if s.startsWith("+") || s.startsWith("-") then s.drop(1) else s
      if body.isEmpty || (!body.contains('.') && !body.contains('e') && !body.contains('E')) then
        false
      else
        val eIdx =
          val lo = body.indexOf('e')
          val hi = body.indexOf('E')
          if lo >= 0 then lo else hi
        val (mantissa, expPart) =
          if eIdx >= 0 then (body.substring(0, eIdx), Some(body.substring(eIdx + 1)))
          else (body, None)
        val dot = mantissa.indexOf('.')
        val validMantissa =
          if dot < 0 then mantissa.nonEmpty && mantissa.forall(_.isDigit)
          else
            val before = mantissa.substring(0, dot)
            val after = mantissa.substring(dot + 1)
            !after.contains('.') && (before.nonEmpty || after.nonEmpty) &&
            before.forall(_.isDigit) && after.forall(_.isDigit)
        val validExp = expPart match
          case None => true
          case Some(e) =>
            val digits = if e.startsWith("+") || e.startsWith("-") then e.drop(1) else e
            digits.nonEmpty && digits.forall(_.isDigit)
        validMantissa && validExp
      end if
    end isCoreFloat

    // --- Flow collection parser ---
    private def parseFlowExpression(
        text: String,
        lineNo: Int,
        startCol: Int,
        depth: Int,
        keyContext: Option[String]
    ): Result[ConfigError, ParsedValue] =
      if depth > MaxDepth then Result.fail(ConfigError.Limit(path, "depth", MaxDepth, depth))
      else new FlowCursor(text, lineNo, startCol).parseAll(depth, keyContext)

    final private class FlowCursor(s: String, lineNo: Int, baseCol: Int):
      private var p = 0
      private def col: Int = baseCol + p
      private def eof: Boolean = p >= s.length
      private def peek: Char = s.charAt(p)
      private def skipWs(): Unit =
        while !eof && (peek == ' ' || peek == '\t') do p += 1

      def parseAll(depth: Int, keyContext: Option[String]): Result[ConfigError, ParsedValue] =
        skipWs()
        parseItem(depth, keyContext).flatMap { v =>
          skipWs()
          if !eof then failParse("unexpected trailing token in flow collection", lineNo, col)
          else Result.succeed(v)
        }

      private def parseItem(
          depth: Int,
          keyContext: Option[String]
      ): Result[ConfigError, ParsedValue] =
        if depth > MaxDepth then
          return Result.fail(ConfigError.Limit(path, "depth", MaxDepth, depth))
        skipWs()
        if eof then failParse("unexpected end of flow value", lineNo, col)
        else
          peek match
            case '{' => parseFlowMap(depth + 1)
            case '[' => parseFlowSeq(depth + 1)
            case _ =>
              val itemCol = col
              val start = p
              var inSingle = false
              var inDouble = false
              var escaped = false
              var nest = 0
              var done = false
              while !eof && !done do
                val c = peek
                if inDouble then
                  if escaped then escaped = false
                  else if c == '\\' then escaped = true
                  else if c == '"' then inDouble = false
                  p += 1
                else if inSingle then
                  if c == '\'' then
                    if p + 1 < s.length && s.charAt(p + 1) == '\'' then p += 2
                    else
                      inSingle = false
                      p += 1
                  else p += 1
                else if c == '"' then
                  inDouble = true
                  p += 1
                else if c == '\'' then
                  inSingle = true
                  p += 1
                else if c == '{' || c == '[' then
                  nest += 1
                  p += 1
                else if (c == '}' || c == ']') && nest > 0 then
                  nest -= 1
                  p += 1
                else if nest == 0 && (c == ',' || c == ']' || c == '}') then done = true
                else p += 1
                end if
              end while
              val token = s.substring(start, p).trim
              parseInlineValue(token, lineNo, itemCol, depth, keyContext)
        end if
      end parseItem

      private def parseFlowSeq(depth: Int): Result[ConfigError, ParsedValue] =
        p += 1 // '['
        val items = Vector.newBuilder[ParsedValue]
        var done = false
        var error: Option[ConfigError] = None
        while !done && error.isEmpty do
          skipWs()
          if eof then
            error = Some(
              ConfigError.Parse(
                "YAML",
                path,
                "unterminated flow sequence",
                Some(ParsePosition.unsafe(lineNo, col))
              )
            )
          else if peek == ']' then
            p += 1
            done = true
          else
            parseItem(depth, None) match
              case Result.Failure(e) => error = Some(e)
              case Result.Panic(e) => throw e
              case Result.Success(v) =>
                chargeNode(1, "yaml.nodes", MaxNodes) match
                  case Result.Failure(e) => error = Some(e)
                  case Result.Panic(e) => throw e
                  case Result.Success(_) =>
                    items += v
                    skipWs()
                    if eof then
                      error = Some(
                        ConfigError.Parse(
                          "YAML",
                          path,
                          "unterminated flow sequence",
                          Some(ParsePosition.unsafe(lineNo, col))
                        )
                      )
                    else if peek == ',' then p += 1
                    else if peek == ']' then
                      p += 1
                      done = true
                    else
                      error = Some(
                        ConfigError.Parse(
                          "YAML",
                          path,
                          "expected ',' or ']'",
                          Some(ParsePosition.unsafe(lineNo, col))
                        )
                      )
                    end if
          end if
        end while
        error match
          case Some(e) => Result.fail(e)
          case None => Result.succeed(ParsedValue.Elements(items.result()))
      end parseFlowSeq

      private def parseFlowMap(depth: Int): Result[ConfigError, ParsedValue] =
        p += 1 // '{'
        val entries = scala.collection.mutable.LinkedHashMap.empty[String, ParsedValue]
        var done = false
        var error: Option[ConfigError] = None
        while !done && error.isEmpty do
          skipWs()
          if eof then
            error = Some(
              ConfigError.Parse(
                "YAML",
                path,
                "unterminated flow mapping",
                Some(ParsePosition.unsafe(lineNo, col))
              )
            )
          else if peek == '}' then
            p += 1
            done = true
          else if peek == '[' || peek == '{' then
            error = Some(
              ConfigError.Parse(
                "YAML",
                path,
                "non-string mapping key",
                Some(ParsePosition.unsafe(lineNo, col))
              )
            )
          else
            val keyCol = col
            readFlowKey() match
              case Result.Failure(e) => error = Some(e)
              case Result.Panic(e) => throw e
              case Result.Success(key) =>
                if key == "<<" then
                  error = Some(
                    ConfigError.UnsupportedYaml(
                      path,
                      "merge key",
                      Some(ParsePosition.unsafe(lineNo, keyCol))
                    )
                  )
                else if entries.contains(key) then
                  error = Some(
                    ConfigError.Parse(
                      "YAML",
                      path,
                      s"duplicate key $key",
                      Some(ParsePosition.unsafe(lineNo, keyCol))
                    )
                  )
                else
                  skipWs()
                  if eof || peek != ':' then
                    error = Some(
                      ConfigError.Parse(
                        "YAML",
                        path,
                        "expected ':' in flow mapping",
                        Some(ParsePosition.unsafe(lineNo, col))
                      )
                    )
                  else
                    p += 1
                    skipWs()
                    val valRes =
                      if eof || peek == ',' || peek == '}' then
                        if profile == YamlProfile.Strict then failUnsupported(key, lineNo, col)
                        else Result.succeed(ParsedValue.Null)
                      else parseItem(depth, Some(key))
                    valRes match
                      case Result.Failure(e) => error = Some(e)
                      case Result.Panic(e) => throw e
                      case Result.Success(v) =>
                        chargeNode(1, "yaml.nodes", MaxNodes) match
                          case Result.Failure(e) => error = Some(e)
                          case Result.Panic(e) => throw e
                          case Result.Success(_) =>
                            entries.update(key, v)
                            skipWs()
                            if eof then
                              error = Some(
                                ConfigError.Parse(
                                  "YAML",
                                  path,
                                  "unterminated flow mapping",
                                  Some(ParsePosition.unsafe(lineNo, col))
                                )
                              )
                            else if peek == ',' then p += 1
                            else if peek == '}' then
                              p += 1
                              done = true
                            else
                              error = Some(
                                ConfigError.Parse(
                                  "YAML",
                                  path,
                                  "expected ',' or '}'",
                                  Some(ParsePosition.unsafe(lineNo, col))
                                )
                              )
                            end if
                    end match
                  end if
            end match
          end if
        end while
        error match
          case Some(e) => Result.fail(e)
          case None => Result.succeed(ParsedValue.Table(entries.toMap))
      end parseFlowMap

      private def readFlowKey(): Result[ConfigError, String] =
        val keyCol = col
        if peek == '"' || peek == '\'' then
          val start = p
          val quote = peek
          p += 1
          var escaped = false
          var closed = false
          while !eof && !closed do
            val c = peek
            if quote == '"' then
              if escaped then
                escaped = false
                p += 1
              else if c == '\\' then
                escaped = true
                p += 1
              else if c == '"' then
                closed = true
                p += 1
              else p += 1
            else if c == '\'' then
              if p + 1 < s.length && s.charAt(p + 1) == '\'' then p += 2
              else
                closed = true
                p += 1
            else p += 1
            end if
          end while
          val raw = s.substring(start, p)
          if quote == '"' then parseDoubleQuoted(raw, lineNo, keyCol)
          else parseSingleQuoted(raw, lineNo, keyCol)
        else
          val start = p
          while !eof && peek != ':' && peek != ',' && peek != '}' do p += 1
          val raw = s.substring(start, p).trim
          parseKeyString(raw, lineNo, keyCol)
        end if
      end readFlowKey
    end FlowCursor

    private def isNonStringCoreKey(raw: String): Boolean = raw match
      case "~" | "null" | "Null" | "NULL" | "true" | "True" | "TRUE" | "false" | "False" | "FALSE" |
          ".inf" | "+.inf" | "-.inf" | ".Inf" | "+.Inf" | "-.Inf" | ".INF" | "+.INF" | "-.INF" |
          ".nan" | ".NaN" | ".NAN" =>
        true
      case s
          if s.startsWith("0x") && s.length > 2 && s
            .drop(2)
            .forall(c => Character.digit(c, 16) >= 0) =>
        true
      case s if s.startsWith("0o") && s.length > 2 && s.drop(2).forall(c => c >= '0' && c <= '7') =>
        true
      case s => isSignedDecimalInt(s) || isCoreFloat(s)

    private def parseKeyString(raw: String, lineNo: Int, col: Int): Result[ConfigError, String] =
      if raw.startsWith("\"") then parseDoubleQuoted(raw, lineNo, col)
      else if raw.startsWith("'") then parseSingleQuoted(raw, lineNo, col)
      else if raw.isEmpty then failParse("empty mapping key", lineNo, col)
      else if isNonStringCoreKey(raw) then failParse("non-string mapping key", lineNo, col)
      else Result.succeed(raw)

    private def parseDoubleQuoted(raw: String, lineNo: Int, col: Int): Result[ConfigError, String] =
      if raw.length < 2 || !raw.endsWith("\"") then
        failParse("unterminated double-quoted string", lineNo, col)
      else
        val sb = new StringBuilder
        var i = 1
        val end = raw.length - 1
        while i < end do
          val c = raw.charAt(i)
          if c == '\\' then
            i += 1
            if i >= end then return failParse("unterminated escape", lineNo, col + i)
            raw.charAt(i) match
              case 'n' => sb.append('\n')
              case 'r' => sb.append('\r')
              case 't' => sb.append('\t')
              case '"' => sb.append('"')
              case '\\' => sb.append('\\')
              case '/' => sb.append('/')
              case 'b' => sb.append('\b')
              case 'f' => sb.append('\f')
              case '0' => sb.append('\u0000')
              case 'x' if i + 2 < end =>
                val hex = raw.substring(i + 1, i + 3)
                try sb.append(Integer.parseInt(hex, 16).toChar)
                catch
                  case _: NumberFormatException =>
                    return failParse("invalid hex escape", lineNo, col + i)
                i += 2
              case 'u' if i + 4 < end =>
                val hex = raw.substring(i + 1, i + 5)
                try sb.append(Integer.parseInt(hex, 16).toChar)
                catch
                  case _: NumberFormatException =>
                    return failParse("invalid unicode escape", lineNo, col + i)
                i += 4
              case _ => return failParse("invalid escape sequence", lineNo, col + i)
            end match
          else sb.append(c)
          end if
          i += 1
        end while
        Result.succeed(sb.toString)

    private def parseSingleQuoted(raw: String, lineNo: Int, col: Int): Result[ConfigError, String] =
      if raw.length < 2 || !raw.endsWith("'") then
        failParse("unterminated single-quoted string", lineNo, col)
      else
        val sb = new StringBuilder
        var i = 1
        val end = raw.length - 1
        while i < end do
          val c = raw.charAt(i)
          if c == '\'' then
            if i + 1 < end && raw.charAt(i + 1) == '\'' then
              sb.append('\'')
              i += 2
            else return failParse("invalid single-quoted string", lineNo, col + i)
          else
            sb.append(c)
            i += 1
        Result.succeed(sb.toString)

    private def findMappingColon(text: String): Int =
      var inSingle = false
      var inDouble = false
      var escaped = false
      var flow = 0
      var i = 0
      while i < text.length do
        val c = text.charAt(i)
        if inDouble then
          if escaped then escaped = false
          else if c == '\\' then escaped = true
          else if c == '"' then inDouble = false
        else if inSingle then
          if c == '\'' then
            if i + 1 < text.length && text.charAt(i + 1) == '\'' then i += 1
            else inSingle = false
        else if c == '"' then inDouble = true
        else if c == '\'' then inSingle = true
        else if c == '{' || c == '[' then flow += 1
        else if c == '}' || c == ']' then flow = math.max(0, flow - 1)
        else if c == '#' && (i == 0 || text.charAt(i - 1) == ' ' || text.charAt(i - 1) == '\t') then
          return -1
        else if c == ':' && flow == 0 &&
          (i + 1 == text.length || text.charAt(i + 1) == ' ' || text.charAt(i + 1) == '\t')
        then return i
        end if
        i += 1
      end while
      -1
    end findMappingColon

    private def stripCommentOutsideQuotes(text: String): String =
      var inSingle = false
      var inDouble = false
      var escaped = false
      var i = 0
      while i < text.length do
        val c = text.charAt(i)
        if inDouble then
          if escaped then escaped = false
          else if c == '\\' then escaped = true
          else if c == '"' then inDouble = false
        else if inSingle then
          if c == '\'' then
            if i + 1 < text.length && text.charAt(i + 1) == '\'' then i += 1
            else inSingle = false
        else if c == '"' then inDouble = true
        else if c == '\'' then inSingle = true
        else if c == '#' && (i == 0 || text.charAt(i - 1) == ' ' || text.charAt(i - 1) == '\t') then
          return text.substring(0, i)
        i += 1
      end while
      text
    end stripCommentOutsideQuotes
  end Parser
end YamlFormat
