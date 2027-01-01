package moonrockz.lander.tui

import java.util.Arrays

/** Display width of a single sanitized grapheme cluster in terminal columns. */
enum CellWidth(val columns: Columns):
  case Narrow extends CellWidth(Columns(1))
  case Wide extends CellWidth(Columns(2))

/** Pure cross-platform Unicode 18.0.0 grapheme segmentation and terminal cell width. */
object Unicode:
  private val Zwj = 0x200d
  private val Zwnj = 0x200c
  private val Vs15 = 0xfe0e
  private val Vs16 = 0xfe0f
  private val Keycap = 0x20e3
  private val BlackFlag = 0x1f3f4
  private val TagStart = 0xe0020
  private val TagEnd = 0xe007e
  private val CancelTag = 0xe007f
  private val RiStart = 0x1f1e6
  private val RiEnd = 0x1f1ff
  private val HangulBase = 0xac00
  private val HangulEnd = 0xd7a3

  final private[tui] case class Segmented[+G](
      text: PrintableCells,
      clusters: Vector[G],
      width: Columns
  )

  final private case class CodePointSlice private (start: Int, end: Int)
  private object CodePointSlice:
    def apply(from: Int, until: Int, length: Int): CodePointSlice =
      val lo = from.max(0).min(length)
      val hi = until.max(lo).min(length)
      new CodePointSlice(lo, hi)

  private enum ZwjState:
    case Plain, Joined

  private def numbers(s: String): Array[Int] =
    s.split("[ \\n]").map(Integer.parseInt(_, 16))

  private lazy val unsafeBounds = numbers(UnicodeData.unsafe)
  private lazy val extendBounds = numbers(UnicodeData.extend)
  private lazy val spacingMarkBounds = numbers(UnicodeData.spacingMark)
  private lazy val hangulLBounds = numbers(UnicodeData.hangulL)
  private lazy val hangulVBounds = numbers(UnicodeData.hangulV)
  private lazy val hangulTBounds = numbers(UnicodeData.hangulT)
  private lazy val wideBounds = numbers(UnicodeData.wide)
  private lazy val emojiBounds = numbers(UnicodeData.emoji)
  private lazy val extPicBounds = numbers(UnicodeData.extendedPictographic)

  // Sorted half-open interval boundaries. An odd insertion point is inside a range.
  private def contains(bounds: Array[Int], cp: Int): Boolean =
    val i = Arrays.binarySearch(bounds, cp)
    val after = if i < 0 then -i - 1 else i + 1
    (after & 1) == 1

  private def isUnsafe(cp: Int): Boolean = contains(unsafeBounds, cp)
  private def isExtend(cp: Int): Boolean = contains(extendBounds, cp)
  private def isSpacingMark(cp: Int): Boolean = contains(spacingMarkBounds, cp)
  private def isHangulL(cp: Int): Boolean = contains(hangulLBounds, cp)
  private def isHangulV(cp: Int): Boolean = contains(hangulVBounds, cp)
  private def isHangulT(cp: Int): Boolean = contains(hangulTBounds, cp)
  private def isHangulLV(cp: Int): Boolean =
    cp >= HangulBase && cp <= HangulEnd && (cp - HangulBase) % 28 == 0
  private def isHangulLVT(cp: Int): Boolean =
    cp >= HangulBase && cp <= HangulEnd && (cp - HangulBase) % 28 != 0
  private def isWide(cp: Int): Boolean = contains(wideBounds, cp)
  private def isEmoji(cp: Int): Boolean = contains(emojiBounds, cp)
  private def isExtendedPictographic(cp: Int): Boolean = contains(extPicBounds, cp)
  private def isRegionalIndicator(cp: Int): Boolean = cp >= RiStart && cp <= RiEnd
  private def isTag(cp: Int): Boolean = cp >= TagStart && cp <= CancelTag

  private def isKeycapBase(cp: Int): Boolean =
    (cp >= '0' && cp <= '9') || cp == '#' || cp == '*'

  /** True iff `cp` is a standalone printable Unicode scalar value safe for single-key editing. */
  def isKeyCodePoint(cp: Int): Boolean =
    if cp >= 0x20 && cp <= 0x7e then true
    else if cp < 0x20 || cp > 0x10ffff || (cp >= 0xd800 && cp <= 0xdfff) then false
    else if cp == Zwj || cp == Zwnj then false
    else
      !isUnsafe(cp) && !isExtend(cp) && !isSpacingMark(cp) &&
      !isRegionalIndicator(cp) && !isTag(cp) &&
      !isHangulL(cp) && !isHangulV(cp) && !isHangulT(cp)

  /** True iff `c` is a standalone printable BMP base character safe for single-key editing. */
  def isKeyChar(c: Char): Boolean = isKeyCodePoint(c.toInt)

  private[tui] def isAsciiPrintable(s: String): Boolean =
    var i = 0
    val len = s.length
    while i < len do
      val c = s.charAt(i)
      if c < ' ' || c > '~' then return false
      i += 1
    true

  private def decodeSafeCodePoints(raw: String): Array[Int] =
    val len = raw.length
    val buf = new Array[Int](len)
    var out = 0
    var i = 0
    while i < len do
      val c = raw.charAt(i)
      val cp =
        if Character.isHighSurrogate(c) then
          if i + 1 < len && Character.isLowSurrogate(raw.charAt(i + 1)) then
            val combined = Character.toCodePoint(c, raw.charAt(i + 1))
            i += 2
            combined
          else
            i += 1
            '?'.toInt
        else if Character.isLowSurrogate(c) then
          i += 1
          '?'.toInt
        else
          i += 1
          c.toInt
      buf(out) = if isUnsafe(cp) then '?'.toInt else cp
      out += 1
    end while
    if out == len then buf else Arrays.copyOf(buf, out)
  end decodeSafeCodePoints

  private def appendCodePoints(sb: StringBuilder, cps: Array[Int], slice: CodePointSlice): String =
    val local = new StringBuilder((slice.end - slice.start) * 2)
    var k = slice.start
    while k < slice.end do
      val cp = cps(k)
      if cp <= 0xffff then local.append(cp.toChar)
      else
        local.append(Character.highSurrogate(cp))
        local.append(Character.lowSurrogate(cp))
      k += 1
    val s = local.toString
    val _ = sb.append(s)
    s

  private[tui] def segmentAndSanitize[G](raw: String)(
      make: (String, CellWidth) => G,
      wrapCells: String => PrintableCells
  ): Segmented[G] =
    if raw.isEmpty then Segmented(wrapCells(""), Vector.empty, Columns(0))
    else if isAsciiPrintable(raw) then
      val clusters =
        Vector.tabulate(raw.length)(i => make(raw.substring(i, i + 1), CellWidth.Narrow))
      Segmented(wrapCells(raw), clusters, Columns(raw.length))
    else
      val cps = decodeSafeCodePoints(raw)
      val n = cps.length
      val sb = new StringBuilder(raw.length)
      val out = Vector.newBuilder[G]
      var totalWidth = 0
      var i = 0

      def emitQuestion(): Unit =
        val _ = sb.append('?')
        out += make("?", CellWidth.Narrow)
        totalWidth += 1

      def consumeExtends(from: Int): Int =
        var j = from
        while j < n && (isExtend(cps(j)) || isSpacingMark(cps(j))) do j += 1
        j

      while i < n do
        val cp = cps(i)
        if isExtend(cp) || isSpacingMark(cp) || cp == Zwj || isTag(cp) ||
          isHangulV(cp) || isHangulT(cp)
        then
          emitQuestion()
          i += 1
        else if isRegionalIndicator(cp) then
          if i + 1 < n && isRegionalIndicator(cps(i + 1)) then
            val end = consumeExtends(i + 2)
            val text = appendCodePoints(sb, cps, CodePointSlice(i, end, n))
            out += make(text, CellWidth.Wide)
            totalWidth += 2
            i = end
          else
            emitQuestion()
            i += 1
        else if isHangulL(cp) then
          var j = i + 1
          while j < n && isHangulL(cps(j)) do j += 1
          if j < n && (isHangulV(cps(j)) || isHangulLV(cps(j)) || isHangulLVT(cps(j))) then
            if isHangulV(cps(j)) then while j < n && isHangulV(cps(j)) do j += 1
            else if isHangulLV(cps(j)) then
              j += 1
              while j < n && isHangulV(cps(j)) do j += 1
            else j += 1
            while j < n && isHangulT(cps(j)) do j += 1
            val end = consumeExtends(j)
            val text = appendCodePoints(sb, cps, CodePointSlice(i, end, n))
            out += make(text, CellWidth.Wide)
            totalWidth += 2
            i = end
          else
            // Uncomposed Hangul L cannot appear at span end without risking GB6 merge.
            emitQuestion()
            i += 1
          end if
        else if isHangulLV(cp) then
          var j = i + 1
          while j < n && isHangulV(cps(j)) do j += 1
          while j < n && isHangulT(cps(j)) do j += 1
          val end = consumeExtends(j)
          val text = appendCodePoints(sb, cps, CodePointSlice(i, end, n))
          out += make(text, CellWidth.Wide)
          totalWidth += 2
          i = end
        else if isHangulLVT(cp) then
          var j = i + 1
          while j < n && isHangulT(cps(j)) do j += 1
          val end = consumeExtends(j)
          val text = appendCodePoints(sb, cps, CodePointSlice(i, end, n))
          out += make(text, CellWidth.Wide)
          totalWidth += 2
          i = end
        else if cp == BlackFlag && i + 1 < n && cps(i + 1) >= TagStart && cps(i + 1) <= TagEnd then
          var j = i + 1
          while j < n && cps(j) >= TagStart && cps(j) <= TagEnd do j += 1
          if j < n && cps(j) == CancelTag then
            val end = consumeExtends(j + 1)
            val text = appendCodePoints(sb, cps, CodePointSlice(i, end, n))
            out += make(text, CellWidth.Wide)
            totalWidth += 2
            i = end
          else
            val end = consumeExtends(i + 1)
            val text = appendCodePoints(sb, cps, CodePointSlice(i, end, n))
            out += make(text, CellWidth.Wide)
            totalWidth += 2
            i = end
        else
          val extPic = isExtendedPictographic(cp)
          var j = i + 1
          var zwjState = ZwjState.Plain
          var continueCluster = true
          while continueCluster do
            j = consumeExtends(j)
            if extPic && j < n && cps(j) == Zwj && j + 1 < n && isExtendedPictographic(cps(j + 1))
            then
              zwjState = ZwjState.Joined
              j += 2
            else continueCluster = false
          val slice = CodePointSlice(i, j, n)
          val width = clusterWidth(cps, slice, zwjState)
          val text = appendCodePoints(sb, cps, slice)
          out += make(text, width)
          totalWidth += width.columns.count
          i = j
        end if
      end while
      Segmented(wrapCells(sb.toString), out.result(), Columns(totalWidth))
  end segmentAndSanitize

  private def clusterWidth(cps: Array[Int], slice: CodePointSlice, zwj: ZwjState): CellWidth =
    if zwj == ZwjState.Joined || slice.start >= slice.end then CellWidth.Wide
    else
      val base = cps(slice.start)
      var lastVs = 0
      var hasKeycap = false
      var k = slice.start + 1
      while k < slice.end do
        val c = cps(k)
        if c == Vs15 || c == Vs16 then lastVs = c
        else if c == Keycap then hasKeycap = true
        k += 1
      if hasKeycap && isKeycapBase(base) then CellWidth.Wide
      else if lastVs == Vs16 && isEmoji(base) then CellWidth.Wide
      else if lastVs == Vs15 && isEmoji(base) && !isWide(base) then CellWidth.Narrow
      else if isWide(base) then CellWidth.Wide
      else CellWidth.Narrow
end Unicode
