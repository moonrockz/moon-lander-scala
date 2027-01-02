package moonrockz.lander.tui.app

import java.util.Locale
import moonrockz.lander.tui.{View as Block, *}

/** Sanitized, pre-folded fuzzy search query distinct from candidate labels. */
final class FuzzyQuery private (
    val raw: String,
    private[app] val clusters: Vector[Grapheme],
    private[app] val folded: Vector[String]
):
  def isEmpty: Boolean = clusters.isEmpty
  def nonEmpty: Boolean = clusters.nonEmpty
  def size: Int = clusters.size

  override def equals(other: Any): Boolean = other match
    case that: FuzzyQuery => raw == that.raw && clusters == that.clusters
    case _ => false

  override def hashCode(): Int = 31 * raw.hashCode() + clusters.hashCode()
  override def toString: String = s"FuzzyQuery($raw)"
end FuzzyQuery

object FuzzyQuery:
  val empty: FuzzyQuery = new FuzzyQuery("", Vector.empty, Vector.empty)

  def fromRaw(raw: String): FuzzyQuery =
    if raw == null || raw.isEmpty then empty
    else
      val clean = PrintableCells.sanitize(raw)
      if clean.clusters.isEmpty then empty
      else
        new FuzzyQuery(
          clean.value,
          clean.clusters,
          clean.clusters.map(Fuzzy.foldCluster)
        )

/** Signed relevance score produced by `Fuzzy.matchText` (higher is better). */
opaque type FuzzyScore = Int

object FuzzyScore:
  val zero: FuzzyScore = 0
  private[app] def apply(score: Int): FuzzyScore = score
  given Ordering[FuzzyScore] = Ordering.Int
  extension (score: FuzzyScore) def value: Int = score

/** Checked fuzzy match carrying strictly increasing, in-bounds matched `ClusterOffset`s. Only
  * `Fuzzy.search` can construct a `FuzzyMatch`.
  */
type FuzzyMatch[+A] = Fuzzy.Match[A]

object FuzzyMatch:
  def unapply[A](m: FuzzyMatch[A]): (A, FuzzyScore, Vector[ClusterOffset]) =
    (m.item, m.score, m.positions)

/** Pure cross-compiled Unicode fuzzy subsequence matcher with bounded `O(m·n)` DP scoring. */
object Fuzzy:
  final class Match[+A] private[Fuzzy] (
      val item: A,
      val score: FuzzyScore,
      val positions: Vector[ClusterOffset]
  ):
    override def equals(other: Any): Boolean = other match
      case that: Match[?] =>
        item == that.item && score == that.score && positions == that.positions
      case _ => false

    override def hashCode(): Int =
      31 * (31 * item.hashCode() + score.hashCode()) + positions.hashCode()

    override def toString: String = s"FuzzyMatch($item, score=${score.value}, positions=$positions)"
  val maxDpQueryClusters: Int = 64
  val maxDpCandidateClusters: Int = 256

  private val exactBonus = 64
  private val prefixBonus = 24
  private val startBonus = 24
  private val consecutiveBonus = 20
  private val separatorBonus = 14
  private val camelBonus = 12
  private val exactCaseBonus = 2

  /** Pure cross-platform Latin NFC → canonical NFD fold table so `"café"` matches `"Cafe\u0301"`
    * without JVM-only `java.text.Normalizer`.
    */
  private val nfcToFoldedNfd: Map[Char, String] = Map(
    'á' -> "a\u0301",
    'à' -> "a\u0300",
    'â' -> "a\u0302",
    'ä' -> "a\u0308",
    'ã' -> "a\u0303",
    'å' -> "a\u030a",
    'ç' -> "c\u0327",
    'é' -> "e\u0301",
    'è' -> "e\u0300",
    'ê' -> "e\u0302",
    'ë' -> "e\u0308",
    'í' -> "i\u0301",
    'ì' -> "i\u0300",
    'î' -> "i\u0302",
    'ï' -> "i\u0308",
    'ñ' -> "n\u0303",
    'ó' -> "o\u0301",
    'ò' -> "o\u0300",
    'ô' -> "o\u0302",
    'ö' -> "o\u0308",
    'õ' -> "o\u0303",
    'ú' -> "u\u0301",
    'ù' -> "u\u0300",
    'û' -> "u\u0302",
    'ü' -> "u\u0308",
    'ý' -> "y\u0301",
    'ÿ' -> "y\u0308"
  )

  private[app] def foldCluster(g: Grapheme): String =
    val lower = g.value.toLowerCase(Locale.ROOT).replace('ς', 'σ')
    if lower.length == 1 then nfcToFoldedNfd.getOrElse(lower.charAt(0), lower)
    else lower

  private def isSeparator(g: Grapheme): Boolean =
    if g.value.isEmpty then false
    else
      val cp = Character.codePointAt(g.value, 0)
      cp == ' ' || cp == '/' || cp == '-' || cp == '_' || cp == '.' || cp == ':'

  private def isCamelBoundary(prev: Grapheme, cur: Grapheme): Boolean =
    if prev.value.isEmpty || cur.value.isEmpty then false
    else
      val p = Character.codePointAt(prev.value, 0)
      val c = Character.codePointAt(cur.value, 0)
      Character.isLowerCase(p) && Character.isUpperCase(c)

  private def boundaryBonus(clusters: Vector[Grapheme], at: ClusterOffset): Int =
    val c = at.index
    if c >= clusters.size then 0
    else if c == 0 then startBonus
    else if isSeparator(clusters(c - 1)) then separatorBonus
    else if isCamelBoundary(clusters(c - 1), clusters(c)) then camelBonus
    else 0

  private def scorePositions(
      query: FuzzyQuery,
      cClusters: Vector[Grapheme],
      pos: Array[Int]
  ): Int =
    val m = pos.length
    val n = cClusters.size
    if m == 0 then 0
    else
      var total = 0
      var i = 0
      while i < m do
        val c = pos(i)
        val cOff = ClusterOffset.parse(c).getOrElse(ClusterOffset.zero)
        val caseBonus = if query.clusters(i).value == cClusters(c).value then exactCaseBonus else 0
        if i == 0 then total += boundaryBonus(cClusters, cOff) - 2 * c + caseBonus
        else
          val prev = pos(i - 1)
          if prev + 1 == c then
            val b = boundaryBonus(cClusters, cOff)
            total += consecutiveBonus.max(b) + caseBonus
          else
            val gap = c - prev - 1
            total += boundaryBonus(cClusters, cOff) - gap + caseBonus
        i += 1
      val isPrefix = pos(0) == 0 && pos(m - 1) == m - 1
      if isPrefix then total += prefixBonus
      if isPrefix && m == n then total += exactBonus
      total
    end if
  end scorePositions

  /** Match `query` against `candidate`, returning its relevance score and strictly increasing
    * matched `ClusterOffset`s when `query` is a subsequence of `candidate`.
    */
  def matchText(query: FuzzyQuery, candidate: String): Option[(FuzzyScore, Vector[ClusterOffset])] =
    if query.isEmpty then Some((FuzzyScore.zero, Vector.empty))
    else if candidate == null || candidate.isEmpty then None
    else
      val cClusters = PrintableCells.sanitize(candidate).clusters
      val m = query.size
      val n = cClusters.size
      if m > n then None
      else
        val cFolded = cClusters.map(foldCluster)
        // Fast O(n) forward subsequence check + fallback positions
        val greedy = new Array[Int](m)
        var qi = 0
        var ci = 0
        while qi < m && ci < n do
          if query.folded(qi) == cFolded(ci) then
            greedy(qi) = ci
            qi += 1
          ci += 1
        if qi < m then None
        else if m > maxDpQueryClusters || n > maxDpCandidateClusters then
          val sc = scorePositions(query, cClusters, greedy)
          val offsets = greedy.iterator.map(i => ClusterOffset.parse(i).get).toVector
          Some((FuzzyScore(sc), offsets))
        else
          // Exact O(m * n) 2-row DP finding maximum-scoring subsequence alignment
          val negInf = Int.MinValue / 4
          val parents = Array.fill(m * n)(-1)
          var prevRow = Array.fill(n)(negInf)
          var curRow = Array.fill(n)(negInf)
          val qFolded = query.folded
          val qClusters = query.clusters

          // Row 0
          var c = 0
          while c < n do
            if qFolded(0) == cFolded(c) then
              val cb = if qClusters(0).value == cClusters(c).value then exactCaseBonus else 0
              val cOff = ClusterOffset.parse(c).getOrElse(ClusterOffset.zero)
              prevRow(c) = boundaryBonus(cClusters, cOff) - 2 * c + cb
            c += 1

          // Rows 1 .. m - 1
          var r = 1
          while r < m do
            java.util.Arrays.fill(curRow, negInf)
            // Running best non-consecutive predecessor score adjusted by gap (-1 per step)
            var bestNonConsec = negInf
            var bestNonConsecIdx = -1
            var col = r
            while col < n do
              // Incorporate (col - 2) into non-consecutive candidates (gap >= 1 at col)
              if col >= 2 then
                val prevCandidate = prevRow(col - 2)
                if prevCandidate > negInf / 2 then
                  val withGap = prevCandidate - 1
                  if bestNonConsec == negInf || withGap > bestNonConsec - 1 then
                    bestNonConsec = withGap
                    bestNonConsecIdx = col - 2
                  else bestNonConsec -= 1
                else if bestNonConsec > negInf / 2 then bestNonConsec -= 1
              if qFolded(r) == cFolded(col) then
                val colOff = ClusterOffset.parse(col).getOrElse(ClusterOffset.zero)
                val b = boundaryBonus(cClusters, colOff)
                val cb = if qClusters(r).value == cClusters(col).value then exactCaseBonus else 0
                val consecPrev = prevRow(col - 1)
                val consecScore =
                  if consecPrev > negInf / 2 then consecPrev + consecutiveBonus.max(b) + cb
                  else negInf
                val gapScore =
                  if bestNonConsec > negInf / 2 then bestNonConsec + b + cb
                  else negInf
                if consecScore >= gapScore && consecScore > negInf / 2 then
                  curRow(col) = consecScore
                  parents(r * n + col) = col - 1
                else if gapScore > negInf / 2 then
                  curRow(col) = gapScore
                  parents(r * n + col) = bestNonConsecIdx
              end if
              col += 1
            end while
            val tmp = prevRow
            prevRow = curRow
            curRow = tmp
            r += 1
          end while

          // Pick best ending column (including prefix bonus when ending at m - 1)
          var bestEnd = -1
          var bestScore = negInf
          var endCol = m - 1
          while endCol < n do
            val raw = prevRow(endCol)
            if raw > negInf / 2 then
              val pBonus = if endCol == m - 1 then prefixBonus else 0
              val eBonus = if endCol == m - 1 && m == n then exactBonus else 0
              val total = raw + pBonus + eBonus
              if total > bestScore then
                bestScore = total
                bestEnd = endCol
            endCol += 1

          if bestEnd < 0 then None
          else
            val chosen = new Array[Int](m)
            var idx = bestEnd
            var row = m - 1
            while row >= 0 do
              chosen(row) = idx
              idx = if row > 0 then parents(row * n + idx) else -1
              row -= 1
            val finalScore = scorePositions(query, cClusters, chosen)
            val offsets = chosen.iterator.map(i => ClusterOffset.parse(i).get).toVector
            Some((FuzzyScore(finalScore), offsets))
        end if
      end if
  end matchText

  /** Filter and rank `items` by `(score DESC, candidateClusterCount ASC, originalIndex ASC)`. */
  def search[A](query: FuzzyQuery, items: Vector[A])(label: A => String): Vector[FuzzyMatch[A]] =
    if query.isEmpty then items.map(item => new Match(item, FuzzyScore.zero, Vector.empty))
    else
      val scored = Vector.newBuilder[(FuzzyMatch[A], Int, Int)]
      var idx = 0
      while idx < items.size do
        val item = items(idx)
        val lbl = label(item)
        matchText(query, lbl).foreach { (score, positions) =>
          val candLen = PrintableCells.sanitize(lbl).clusters.size
          scored += ((new Match(item, score, positions), candLen, idx))
        }
        idx += 1
      scored
        .result()
        .sortWith { case ((m1, len1, i1), (m2, len2, i2)) =>
          if m1.score.value != m2.score.value then m1.score.value > m2.score.value
          else if len1 != len2 then len1 < len2
          else i1 < i2
        }
        .map(_._1)
end Fuzzy

private[app] object FuzzyPaletteView:
  def draw[M](
      id: Id,
      items: Vector[Kit.PaletteItem[M]],
      search: Kit.Search
  )(edit: Kit.Search => M, dismiss: M): View[M] =
    val query = FuzzyQuery.fromRaw(search.query)
    val matches = Fuzzy.search(query, items)(_.label)
    val cursor = Rows(search.choice.count.min((matches.size - 1).max(0)))

    def moveToRow(target: Rows): Option[M] =
      if matches.isEmpty then None
      else
        val clamped = target.count.min(matches.size - 1)
        Option.when(clamped != cursor.count)(edit(search.copy(choice = Rows(clamped))))

    def moveBy(delta: RowDelta): Option[M] =
      if matches.isEmpty then None
      else
        val next =
          (cursor.count.toLong + delta.steps.toLong).max(0L).min((matches.size - 1).toLong).toInt
        moveToRow(Rows(next))

    def renderLabel(
        label: String,
        positions: Vector[ClusterOffset],
        rowStyle: Style,
        matchStyle: Style
    ): Line =
      val clusters = PrintableCells.sanitize(label).clusters
      if clusters.isEmpty then Line.plain("")
      else if positions.isEmpty then
        Line.styled(PrintableCells.fromClusters(clusters).value, rowStyle)
      else
        val posSet = positions.iterator.map(_.index).toSet
        val out = Vector.newBuilder[Line]
        var i = 0
        while i < clusters.size do
          val isMatch = posSet(i)
          val start = i
          while i < clusters.size && posSet(i) == isMatch do i += 1
          val text = PrintableCells.fromClusters(clusters.slice(start, i)).value
          out += Line.styled(text, if isMatch then matchStyle else rowStyle)
        out.result().reduce(_ ++ _)
    end renderLabel

    View
      .responsive { area =>
        val optionRows = (if area.rows.count <= 1 then 1 else area.rows.count - 1).max(1)
        View.themed { theme =>
          View.interactiveControl(id)(
            handle = {
              case Key.Escape => Some(dismiss)
              case Key.Enter => matches.lift(cursor.count).map(_.item.message)
              case Key.Up | Key.Ctrl(Control.P) => moveBy(RowDelta(-1))
              case Key.Down | Key.Ctrl(Control.N) => moveBy(RowDelta(1))
              case Key.Home => moveToRow(Rows(0))
              case Key.End => moveToRow(Rows((matches.size - 1).max(0)))
              case Key.PageUp => moveBy(RowDelta(-optionRows))
              case Key.PageDown => moveBy(RowDelta(optionRows))
              case Key.Backspace =>
                val kept = PrintableCells.sanitize(search.query).clusters.dropRight(1)
                Some(edit(Kit.Search(PrintableCells.fromClusters(kept).value)))
              case Key.Ctrl(Control.W) |
                  Key.Chord(KeyChord(ChordKey.Backspace, ChordModifiers.Alt)) =>
                val clusters = PrintableCells.sanitize(search.query).clusters
                val endOff = ClusterOffset.parse(clusters.size).getOrElse(ClusterOffset.zero)
                val cut = WordMotion.previousBoundary(clusters, endOff)
                Some(edit(Kit.Search(PrintableCells.fromClusters(clusters.take(cut.index)).value)))
              case Key.Ctrl(Control.U) =>
                Some(edit(Kit.Search("")))
              case Key.Text(c) if Unicode.isKeyChar(c) =>
                Some(edit(Kit.Search(search.query + c)))
              case Key.Cluster(kc) =>
                Some(edit(Kit.Search(search.query + kc.value)))
              case _ => None
            },
            onPaste = paste =>
              val inserted = paste.singleLine.value
              Option.when(inserted.nonEmpty)(edit(Kit.Search(search.query + inserted)))
            ,
            onMouse = (size, ev, localPt, _, _) =>
              val bodyTop = if size.rows.count <= 1 then 0 else 1
              val bodyRows = (size.rows.count - bodyTop).max(1)
              val start =
                (cursor.count - bodyRows / 2).min((matches.size - bodyRows).max(0)).max(0)
              ev.action match
                case MouseAction.Press(MouseButton.Left) =>
                  val idx = start + (localPt.row.count - bodyTop)
                  Option
                    .when(localPt.row.count >= bodyTop)(matches.lift(idx).map(_.item.message))
                    .flatten
                case MouseAction.Wheel(WheelDirection.Up) => moveBy(RowDelta(-1))
                case MouseAction.Wheel(WheelDirection.Down) => moveBy(RowDelta(1))
                case _ => None
            ,
            backdrop = Some(dismiss)
          ) { (size, focus) =>
            val shown =
              PrintableCells
                .sanitize(search.query)
                .takeRight(Columns((size.columns.count - 2).max(0)))
            val prompt = Block.line("/ " + shown.value, Tone.Heading)
            val bodyRows = (if size.rows.count <= 1 then 1 else size.rows.count - 1).max(1)
            val options =
              if matches.isEmpty then Block.line("No matches", Tone.Hint)
              else
                val start =
                  (cursor.count - bodyRows / 2).min((matches.size - bodyRows).max(0)).max(0)
                val rows = matches.slice(start, start + bodyRows).zipWithIndex.map { (m, i) =>
                  val selected = i + start == cursor.count
                  val marker =
                    if !selected then "  " else if focus == Focus.Active then "> " else "* "
                  val rowStyle =
                    if selected then
                      theme.roles
                        .get(Role.Cursor)
                        .fold(theme(Tone.Active))(c => theme.normal ++ c)
                    else theme.normal
                  val matchStyle = theme.roles
                    .get(Role.Match)
                    .fold(
                      if selected && rowStyle.background.isDefined then rowStyle.bold.underline
                      else rowStyle ++ theme.active.bold.underline
                    )(rowStyle ++ _)
                  val labelLine = renderLabel(m.item.label, m.positions, rowStyle, matchStyle)
                  val prefixLine = Line.styled(marker, rowStyle)
                  val contentLine = m.item.detail.filter(_.nonEmpty) match
                    case None =>
                      (prefixLine ++ labelLine).pad(size.columns).clip(size.columns)
                    case Some(det) =>
                      val detailStyle = rowStyle ++ theme(Tone.Hint).copy(background = None)
                      val detLine = Line.styled(PrintableCells.sanitize(det).value, detailStyle)
                      val leftW = prefixLine.width.count + labelLine.width.count
                      val detW = detLine.width.count
                      if leftW + 2 + detW <= size.columns.count then
                        val padW = size.columns.count - leftW - detW
                        prefixLine ++ labelLine ++ Line.styled(" " * padW, rowStyle) ++ detLine
                      else (prefixLine ++ labelLine).pad(size.columns).clip(size.columns)
                  contentLine
                    .pad(size.columns)
                    .resolve(theme.copy(normal = rowStyle))
                }
                Block(rows)
            if size.rows.count <= 1 then options else prompt ++ options
          }
        }
      }
      .border("Commands")
      .modal
  end draw
end FuzzyPaletteView
