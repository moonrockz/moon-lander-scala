package moonrockz.lander.tui.treesitter

import kyo.*
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*
import org.treesitter.*
import scala.util.control.NonFatal

/** Typed failure reported when opening a Tree-sitter grammar or compiling its highlight query. */
enum TreeSitterError:
  case NativeUnavailable(detail: String)
  case LanguageRejected(language: LanguageId)
  case InvalidQuery(language: LanguageId, detail: String)

/** Checked non-blank Tree-sitter S-expression `highlights.scm` query text. */
opaque type HighlightsQuery = String

object HighlightsQuery:
  def parse(raw: String): Option[HighlightsQuery] =
    if raw == null || raw.trim.isEmpty then None
    else Some(raw)

  extension (query: HighlightsQuery) def raw: String = query

/** Tree-sitter grammar definition pairing a `TSLanguage` factory with a vetted `highlights.scm`
  * query and capture mapping.
  */
final case class TreeSitterLanguage(
    id: LanguageId,
    createLanguage: () => TSLanguage,
    highlightsQuery: HighlightsQuery,
    captures: CaptureMapping = CaptureMapping.default
)

object TreeSitterLanguage:
  private def builtinQuery(text: String): HighlightsQuery =
    HighlightsQuery.parse(text).getOrElse(sys.error("invalid built-in highlights query"))

  /** Built-in Scala 3 Tree-sitter grammar (`io.github.bonede:tree-sitter-scala:0.24.0`). */
  val scala: TreeSitterLanguage = TreeSitterLanguage(
    id = LanguageId.scala,
    createLanguage = () => new TreeSitterScala(),
    highlightsQuery = builtinQuery(
      """
        |(comment) @comment
        |(block_comment) @comment
        |
        |(string) @string
        |(interpolated_string) @string
        |(interpolation (identifier) @variable)
        |(character_literal) @string
        |(integer_literal) @number
        |(floating_point_literal) @number
        |(boolean_literal) @constant
        |(null_literal) @constant
        |
        |((identifier) @type (#match? @type "^[A-Z]"))
        |(type_identifier) @type
        |(annotation) @attribute
        |(class_definition name: (identifier) @type)
        |(trait_definition name: (identifier) @type)
        |(object_definition name: (identifier) @type)
        |(enum_definition name: (identifier) @type)
        |(function_definition name: (identifier) @function)
        |(function_declaration name: (identifier) @function)
        |(call_expression function: (identifier) @function)
        |(call_expression function: (field_expression field: (identifier) @function))
        |
        |[
        |  "abstract" "case" "catch" "class" "def" "derives" "do" "else" "end"
        |  "enum" "export" "extends" "extension" "final" "finally" "for" "given"
        |  "if" "implicit" "import" "infix" "inline" "lazy" "match" "new"
        |  "object" "opaque" "open" "override" "package" "private" "protected"
        |  "return" "sealed" "then" "this" "throw" "trait" "transparent"
        |  "try" "type" "using" "val" "var" "while" "with" "yield"
        |] @keyword
        |
        |(operator_identifier) @operator
        |["=" "=>" "<-" ":" "<:" ">:"] @operator
        |["(" ")" "[" "]" "{" "}" "," "." ";"] @punctuation
        |""".stripMargin
    )
  )

  /** Built-in JSON Tree-sitter grammar (`io.github.bonede:tree-sitter-json:0.24.8`). */
  val json: TreeSitterLanguage = TreeSitterLanguage(
    id = LanguageId.json,
    createLanguage = () => new TreeSitterJson(),
    highlightsQuery = builtinQuery(
      """
        |(string) @string
        |(pair key: (string) @property)
        |(escape_sequence) @string.escape
        |(number) @number
        |[(true) (false) (null)] @constant
        |(comment) @comment
        |["{" "}" "[" "]" "," ":"] @punctuation
        |""".stripMargin
    )
  )

  /** Construct a custom Tree-sitter language configuration for any `io.github.bonede:tree-sitter-*`
    * grammar.
    */
  def custom(
      id: LanguageId,
      createLanguage: () => TSLanguage,
      highlightsQuery: HighlightsQuery,
      captures: CaptureMapping = CaptureMapping.default
  ): TreeSitterLanguage =
    TreeSitterLanguage(id, createLanguage, highlightsQuery, captures)
end TreeSitterLanguage

/** JVM-only AST + `highlights.scm` syntax highlighter backed by Tree-sitter native grammars.
  *
  * Owns its native `TSLanguage`, `TSParser`, and `TSQuery` handles under a single `NativeLifecycle`
  * state. Always close via `close()` or manage automatically with `TreeSitterHighlighter.resource`.
  */
final class TreeSitterHighlighter private (
    val config: TreeSitterLanguage,
    initial: TreeSitterHighlighter.NativeLifecycle
) extends SyntaxHighlighter
    with AutoCloseable:
  import TreeSitterHighlighter.{NativeLifecycle, maxInputBytes}

  val id: HighlighterId =
    HighlighterId
      .parse(s"treesitter:${config.id.value}")
      .getOrElse(HighlighterId.parse("treesitter").get)

  val language: LanguageId = config.id

  private val lock = new AnyRef
  private var lifecycle: NativeLifecycle = initial

  /** True while native handles are open; becomes false after idempotent `close()`. */
  def isOpen: Boolean = lock.synchronized {
    lifecycle match
      case NativeLifecycle.Open(_, _, _) => true
      case NativeLifecycle.Closed => false
  }

  private def withinInputLimit(lines: Vector[PrintableCells]): Boolean =
    var total = 0L
    var i = 0
    val n = lines.size
    while i < n do
      if i > 0 then total += 1L // '\n'
      val s = lines(i).value
      // Fast ASCII UTF-8 byte count without allocating intermediate byte arrays
      var j = 0
      val len = s.length
      while j < len do
        val ch = s.charAt(j)
        if ch < 0x80 then total += 1L
        else if ch < 0x800 then total += 2L
        else if Character.isHighSurrogate(ch) && j + 1 < len && Character.isLowSurrogate(
            s.charAt(j + 1)
          )
        then
          total += 4L
          j += 1
        else total += 3L
        if total > maxInputBytes.toLong then return false
        j += 1
      if total > maxInputBytes.toLong then return false
      i += 1
    end while
    total <= maxInputBytes.toLong
  end withinInputLimit

  /** Execute viewport-scoped Tree-sitter parsing and query matching (`setPointRange` + 3-arg
    * `exec`). Returns `None` once closed or when the buffer exceeds `maxInputBytes`, allowing
    * `SyntaxHighlighter.withFallback` to degrade seamlessly.
    */
  def highlightActive(
      lines: Vector[PrintableCells],
      visible: LineRange
  ): Option[Vector[HighlightedLine]] =
    val clamped = LineRange.clamp(visible.start, visible.end, LineCount.of(lines))
    if clamped.isEmpty then Some(Vector.empty)
    else if !isOpen || !withinInputLimit(lines) then None
    else
      val source = lines.iterator.map(_.value).mkString("\n")
      lock.synchronized {
        lifecycle match
          case NativeLifecycle.Closed => None
          case NativeLifecycle.Open(_, parser, query) =>
            val buckets = Array.fill(clamped.size)(Vector.newBuilder[(TokenSpan, Int)])
            val tree = parser.parseString(null, source)
            if tree == null then None
            else
              try
                val cursor = new TSQueryCursor()
                try
                  cursor.setPointRange(
                    new TSPoint(clamped.start.index, 0),
                    new TSPoint(clamped.end.index, 0)
                  )
                  cursor.exec(query, tree.getRootNode, source)
                  val m = new TSQueryMatch()
                  while cursor.nextMatch(m) do
                    val patternOrder = m.getPatternIndex
                    val captures = m.getCaptures
                    var ci = 0
                    while ci < captures.length do
                      val cap = captures(ci)
                      val nameOpt = CaptureName.parse(query.getCaptureNameForId(cap.getIndex))
                      val tokOpt = nameOpt.flatMap(config.captures.resolve)
                      tokOpt.foreach { tok =>
                        val node = cap.getNode
                        val sp = node.getStartPoint
                        val ep = node.getEndPoint
                        for
                          sl <- LineIndex.parse(sp.getRow)
                          sb <- Utf8ByteOffset.parse(sp.getColumn)
                          el <- LineIndex.parse(ep.getRow)
                          eb <- Utf8ByteOffset.parse(ep.getColumn)
                          range <- Utf8Range.parse(Utf8Point(sl, sb), Utf8Point(el, eb))
                        do
                          Utf8SpanMapper.mapRange(lines, clamped, range, tok).foreach {
                            case (lineIdx, span) =>
                              val rel = lineIdx.index - clamped.start.index
                              if rel >= 0 && rel < buckets.length then
                                buckets(rel) += ((span, patternOrder))
                          }
                      }
                      ci += 1
                    end while
                  end while
                finally cursor.close()
                end try
              finally tree.close()
              end try

              val built = Vector.tabulate(clamped.size) { rel =>
                val lineIdx = clamped.start.index + rel
                val len =
                  ClusterOffset.parse(lines(lineIdx).clusters.size).getOrElse(ClusterOffset.zero)
                // Sort by query pattern index so later/more-specific rules in highlights.scm win
                // over earlier general rules regardless of AST traversal visit order.
                val ordered = buckets(rel).result().sortBy(_._2).map(_._1)
                HighlightedLine.fromSpans(ordered, len)
              }
              Some(built)
            end if
      }
    end if
  end highlightActive

  /** Release native `TSQuery`, `TSParser`, and `TSLanguage` in LIFO order. Idempotent. */
  override def close(): Unit =
    val toClose = lock.synchronized {
      lifecycle match
        case NativeLifecycle.Closed => None
        case open @ NativeLifecycle.Open(_, _, _) =>
          lifecycle = NativeLifecycle.Closed
          Some(open)
    }
    toClose.foreach(TreeSitterHighlighter.releaseLifo)
end TreeSitterHighlighter

object TreeSitterHighlighter:
  /** Upper UTF-8 byte ceiling (512 KiB) for synchronous per-frame Tree-sitter parsing. */
  val maxInputBytes: Int = 512 * 1024

  private[treesitter] enum NativeLifecycle:
    case Open(tsLanguage: TSLanguage, parser: TSParser, query: TSQuery)
    case Closed

  // Serialize native library loading because org.treesitter.utils.NativeUtils uses an unsynchronized HashSet.
  private val nativeLoadLock = new AnyRef

  private def closeQuietly(resource: AutoCloseable, primary: Option[Throwable]): Option[Throwable] =
    if resource == null then primary
    else
      try
        resource.close()
        primary
      catch
        case NonFatal(e) =>
          primary match
            case Some(p) =>
              p.addSuppressed(e)
              Some(p)
            case None => Some(e)

  private def releaseLifo(open: NativeLifecycle.Open): Unit =
    val err1 = closeQuietly(open.query, None)
    val err2 = closeQuietly(open.parser, err1)
    val err3 = closeQuietly(open.tsLanguage, err2)
    err3.foreach(throw _)

  /** Check whether the JVM grants native access so we never trigger JDK 25 restricted-method stderr
    * warnings when `--enable-native-access` is absent.
    */
  def isNativeAccessAvailable: Boolean =
    try classOf[TSParser].getModule.isNativeAccessEnabled
    catch case NonFatal(_) | _: LinkageError => false

  /** Acquire native Tree-sitter handles for `language`, releasing all partial handles in LIFO order
    * on failure.
    */
  def open(language: TreeSitterLanguage): Either[TreeSitterError, TreeSitterHighlighter] =
    if !isNativeAccessAvailable then
      Left(
        TreeSitterError.NativeUnavailable(
          "JVM native access is disabled (pass --enable-native-access=ALL-UNNAMED)"
        )
      )
    else
      nativeLoadLock.synchronized {
        var tsLang: TSLanguage = null
        var parser: TSParser = null
        var query: TSQuery = null
        try
          tsLang = language.createLanguage()
          if tsLang == null then Left(TreeSitterError.LanguageRejected(language.id))
          else
            parser = new TSParser()
            if !parser.setLanguage(tsLang) then
              val _ = closeQuietly(parser, None)
              val _ = closeQuietly(tsLang, None)
              Left(TreeSitterError.LanguageRejected(language.id))
            else
              try
                query = new TSQuery(tsLang, language.highlightsQuery.raw)
                Right(
                  new TreeSitterHighlighter(language, NativeLifecycle.Open(tsLang, parser, query))
                )
              catch
                case NonFatal(qe) =>
                  val _ = closeQuietly(query, None)
                  val _ = closeQuietly(parser, None)
                  val _ = closeQuietly(tsLang, None)
                  Left(
                    TreeSitterError.InvalidQuery(
                      language.id,
                      Option(qe.getMessage).getOrElse(qe.getClass.getSimpleName)
                    )
                  )
            end if
          end if
        catch
          case e @ (NonFatal(_) | _: LinkageError) =>
            val _ = closeQuietly(query, None)
            val _ = closeQuietly(parser, None)
            val _ = closeQuietly(tsLang, None)
            Left(
              TreeSitterError.NativeUnavailable(
                Option(e.getMessage).getOrElse(e.getClass.getSimpleName)
              )
            )
        end try
      }
  end open

  /** Acquire a Kyo `Scope`-managed `TreeSitterHighlighter` that releases native handles
    * deterministically on scope exit, interruption, or failure.
    */
  def resource(
      language: TreeSitterLanguage
  ): TreeSitterHighlighter < (Scope & Sync & Abort[TreeSitterError]) =
    Scope.acquireRelease(Sync.defer(Abort.get(open(language))))(h => Sync.defer(h.close()))
end TreeSitterHighlighter
