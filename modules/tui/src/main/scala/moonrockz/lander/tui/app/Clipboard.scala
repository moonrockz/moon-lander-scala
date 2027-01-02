package moonrockz.lander.tui.app

import java.nio.charset.StandardCharsets
import moonrockz.lander.tui.*

/** Sanitized, UTF-8 byte-bounded multiline text safe for terminal clipboard transfers (OSC 52). */
final class ClipboardText private (
    val lines: Vector[PrintableCells],
    val utf8Bytes: Int
):
  def text: String = lines.map(_.value).mkString("\n")
  def isEmpty: Boolean = utf8Bytes == 0
  def nonEmpty: Boolean = utf8Bytes > 0

  /** Convert back into a sanitized `PasteText` for in-app paste or headless testing. */
  def toPaste: PasteText = PasteText.fromRaw(text)

  override def equals(other: Any): Boolean = other match
    case that: ClipboardText => lines == that.lines && utf8Bytes == that.utf8Bytes
    case _ => false

  override def hashCode(): Int = 31 * lines.hashCode() + utf8Bytes
  override def toString: String = s"ClipboardText(${lines.size} lines, $utf8Bytes bytes)"
end ClipboardText

object ClipboardText:
  /** Safe UTF-8 byte ceiling (64 KiB -> 87,384 Base64 chars, inside xterm/tmux 100 KB limit). */
  val maxBytes: Int = 65536

  val empty: ClipboardText = new ClipboardText(Vector.empty, 0)

  /** Sanitize every line via `PrintableCells` and truncate cleanly on a grapheme boundary so
    * `text.getBytes(UTF_8).length == utf8Bytes <= maxBytes` (counting `'\n'` separator bytes).
    */
  def fromRaw(raw: String): ClipboardText =
    if raw == null || raw.isEmpty then empty
    else
      val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
      val rawLines = normalized.split("\n", -1).toVector
      buildBounded(rawLines.map(PrintableCells.sanitize))

  /** Convert sanitized `PasteText` into a byte-bounded `ClipboardText`. */
  def fromPaste(paste: PasteText): ClipboardText =
    if paste.lines.isEmpty || (paste.lines.size == 1 && paste.lines.head.value.isEmpty) then empty
    else buildBounded(paste.lines)

  private def buildBounded(sanitizedLines: Vector[PrintableCells]): ClipboardText =
    if sanitizedLines.isEmpty then empty
    else if sanitizedLines.size == 1 && sanitizedLines.head.value.isEmpty then empty
    else
      val outLines = Vector.newBuilder[PrintableCells]
      var usedBytes = 0
      var full = false
      var lineIdx = 0
      while lineIdx < sanitizedLines.size && !full do
        if lineIdx > 0 then
          if usedBytes + 1 <= maxBytes then usedBytes += 1
          else full = true
        if !full then
          val clusters = sanitizedLines(lineIdx).clusters
          val kept = Vector.newBuilder[Grapheme]
          var i = 0
          while i < clusters.size && !full do
            val g = clusters(i)
            val bLen = g.value.getBytes(StandardCharsets.UTF_8).length
            if usedBytes + bLen <= maxBytes then
              kept += g
              usedBytes += bLen
            else full = true
            i += 1
          outLines += PrintableCells.fromClusters(kept.result())
        lineIdx += 1
      end while
      val built = outLines.result()
      if usedBytes == 0 then empty else new ClipboardText(built, usedBytes)
  end buildBounded
end ClipboardText

/** Target clipboard selection buffer for OSC 52 transfers. */
enum ClipboardTarget(val selector: Char):
  case System extends ClipboardTarget('c')
  case Primary extends ClipboardTarget('p')

/** A single clipboard copy request with sanitized payload and target buffer. */
final case class ClipboardWrite(
    text: ClipboardText,
    target: ClipboardTarget = ClipboardTarget.System
)

/** Single-owner immutable ledger tracking the latest clipboard write and un-flushed pending writes.
  * Invariants: `pending.size <= maxPending` and `pending.nonEmpty => last == pending.lastOption`.
  */
final class ClipboardLedger private (
    val last: Option[ClipboardWrite],
    val pending: Vector[ClipboardWrite]
):
  def record(write: ClipboardWrite): ClipboardLedger =
    val nextPending =
      if pending.size < ClipboardLedger.maxPending then pending :+ write
      else pending.drop(1) :+ write
    new ClipboardLedger(Some(write), nextPending)

  def drain: (ClipboardLedger, Vector[ClipboardWrite]) =
    if pending.isEmpty then (this, Vector.empty)
    else (new ClipboardLedger(last, Vector.empty), pending)

  override def equals(other: Any): Boolean = other match
    case that: ClipboardLedger => last == that.last && pending == that.pending
    case _ => false

  override def hashCode(): Int = 31 * last.hashCode() + pending.hashCode()
  override def toString: String = s"ClipboardLedger(last=$last, pending=${pending.size})"
end ClipboardLedger

object ClipboardLedger:
  val maxPending: Int = 64
  val empty: ClipboardLedger = new ClipboardLedger(None, Vector.empty)

/** Validated OSC 52 wire frame (`ESC ] 52 ; <c|p> ; <base64> ESC \`). Only `Osc52.encodeCopy` and
  * `Osc52.parseFrame` can construct an `Osc52Frame`.
  */
type Osc52Frame = Osc52.Frame

/** Pure cross-compiled RFC 4648 Base64 OSC 52 encoder and strict wire-frame validator. */
object Osc52:
  opaque type Frame = String

  extension (frame: Frame) def raw: String = frame

  /** Base64 length ceiling matching `ClipboardText.maxBytes` (`ceil(65536 / 3) * 4`). */
  val maxBase64Chars: Int = 87384

  private val prefix = "\u001b]52;"
  private val stSuffix = "\u001b\\"
  private val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

  private val decodeTable: Array[Int] =
    val arr = Array.fill(128)(-1)
    var i = 0
    while i < alphabet.length do
      arr(alphabet.charAt(i).toInt) = i
      i += 1
    arr

  final private class Base64Slice private (val src: String, val start: Int, val end: Int):
    def length: Int = end - start

  private object Base64Slice:
    def fromWire(raw: String): Option[(ClipboardTarget, Base64Slice)] =
      if raw == null || !raw.startsWith(prefix) || !raw.endsWith(stSuffix) then None
      else
        val minLen = prefix.length + 2 + stSuffix.length // "c;" minimum
        if raw.length < minLen then None
        else
          val selChar = raw.charAt(prefix.length)
          val sepChar = raw.charAt(prefix.length + 1)
          val targetOpt =
            if sepChar != ';' then None
            else if selChar == ClipboardTarget.System.selector then Some(ClipboardTarget.System)
            else if selChar == ClipboardTarget.Primary.selector then Some(ClipboardTarget.Primary)
            else None
          targetOpt.flatMap { target =>
            val b64Start = prefix.length + 2
            val b64End = raw.length - stSuffix.length
            val b64Len = b64End - b64Start
            Option.when(b64Len <= maxBase64Chars && (b64Len & 3) == 0)(
              (target, new Base64Slice(raw, b64Start, b64End))
            )
          }
        end if
  end Base64Slice

  /** Encode a sanitized `ClipboardWrite` into a validated OSC 52 frame terminated by ST. */
  def encodeCopy(write: ClipboardWrite): Osc52Frame =
    val bytes = write.text.text.getBytes(StandardCharsets.UTF_8)
    val b64 = encodeBase64(bytes)
    s"$prefix${write.target.selector};$b64$stSuffix"

  /** Validate an untrusted OSC 52 wire string against length, Base64, UTF-8, sanitization and ST
    * rules. Rejects raw escape/control/CR payloads so every accepted frame is strictly canonical.
    */
  def decodeWire(raw: String): Option[ClipboardWrite] =
    Base64Slice.fromWire(raw).flatMap { (target, slice) =>
      decodeBase64Strict(slice).flatMap { bytes =>
        if bytes.length > ClipboardText.maxBytes || !isValidUtf8(bytes) then None
        else
          val str = new String(bytes, StandardCharsets.UTF_8)
          val clip = ClipboardText.fromRaw(str)
          Option.when(clip.text == str)(ClipboardWrite(clip, target))
      }
    }

  /** Parse and wrap a valid canonical OSC 52 wire string into an opaque `Osc52Frame`. */
  def parseFrame(raw: String): Option[Osc52Frame] =
    decodeWire(raw).map(_ => raw)

  /** Decode a validated `Osc52Frame` back into its `ClipboardWrite`. */
  def decodeCopy(frame: Osc52Frame): Option[ClipboardWrite] =
    decodeWire(frame.raw)

  private def encodeBase64(bytes: Array[Byte]): String =
    val len = bytes.length
    if len == 0 then ""
    else
      val sb = new java.lang.StringBuilder(((len + 2) / 3) * 4)
      var i = 0
      while i < len do
        val b0 = bytes(i) & 0xff
        val has1 = i + 1 < len
        val has2 = i + 2 < len
        val b1 = if has1 then bytes(i + 1) & 0xff else 0
        val b2 = if has2 then bytes(i + 2) & 0xff else 0
        val triple = (b0 << 16) | (b1 << 8) | b2
        sb.append(alphabet.charAt((triple >>> 18) & 0x3f))
        sb.append(alphabet.charAt((triple >>> 12) & 0x3f))
        sb.append(if has1 then alphabet.charAt((triple >>> 6) & 0x3f) else '=')
        sb.append(if has2 then alphabet.charAt(triple & 0x3f) else '=')
        i += 3
      sb.toString
    end if
  end encodeBase64

  private def decodeBase64Strict(slice: Base64Slice): Option[Array[Byte]] =
    val src = slice.src
    val start = slice.start
    val end = slice.end
    val len = slice.length
    if len == 0 then Some(Array.emptyByteArray)
    else
      val pad =
        if src.charAt(end - 1) == '=' then if src.charAt(end - 2) == '=' then 2 else 1
        else 0
      val outLen = (len / 4) * 3 - pad
      val out = new Array[Byte](outLen)
      var i = start
      var outPos = 0
      var valid = true
      while i < end && valid do
        val lastGroup = i + 4 == end
        val c0 = src.charAt(i)
        val c1 = src.charAt(i + 1)
        val c2 = src.charAt(i + 2)
        val c3 = src.charAt(i + 3)
        val v0 = if c0 < 128 then decodeTable(c0.toInt) else -1
        val v1 = if c1 < 128 then decodeTable(c1.toInt) else -1
        if v0 < 0 || v1 < 0 then valid = false
        else if lastGroup && pad == 2 then
          if c2 != '=' || c3 != '=' || (v1 & 0x0f) != 0 then valid = false
          else
            out(outPos) = ((v0 << 2) | (v1 >>> 4)).toByte
            outPos += 1
        else if lastGroup && pad == 1 then
          val v2 = if c2 < 128 then decodeTable(c2.toInt) else -1
          if v2 < 0 || c3 != '=' || (v2 & 0x03) != 0 then valid = false
          else
            out(outPos) = ((v0 << 2) | (v1 >>> 4)).toByte
            out(outPos + 1) = (((v1 & 0x0f) << 4) | (v2 >>> 2)).toByte
            outPos += 2
        else
          val v2 = if c2 < 128 then decodeTable(c2.toInt) else -1
          val v3 = if c3 < 128 then decodeTable(c3.toInt) else -1
          if v2 < 0 || v3 < 0 then valid = false
          else
            out(outPos) = ((v0 << 2) | (v1 >>> 4)).toByte
            out(outPos + 1) = (((v1 & 0x0f) << 4) | (v2 >>> 2)).toByte
            out(outPos + 2) = (((v2 & 0x03) << 6) | v3).toByte
            outPos += 3
        end if
        i += 4
      end while
      if valid then Some(out) else None
    end if
  end decodeBase64Strict

  /** Strict RFC 3629 UTF-8 validator (rejects overlong forms, surrogates, and > U+10FFFF). */
  private def isValidUtf8(bytes: Array[Byte]): Boolean =
    val len = bytes.length
    var i = 0
    while i < len do
      val b0 = bytes(i) & 0xff
      if b0 <= 0x7f then i += 1
      else if b0 >= 0xc2 && b0 <= 0xdf then
        if i + 1 >= len || (bytes(i + 1) & 0xc0) != 0x80 then return false
        i += 2
      else if b0 >= 0xe0 && b0 <= 0xef then
        if i + 2 >= len then return false
        val b1 = bytes(i + 1) & 0xff
        val b2 = bytes(i + 2) & 0xff
        if (b1 & 0xc0) != 0x80 || (b2 & 0xc0) != 0x80 then return false
        if b0 == 0xe0 && b1 < 0xa0 then return false // overlong
        if b0 == 0xed && b1 >= 0xa0 then return false // UTF-16 surrogates
        i += 3
      else if b0 >= 0xf0 && b0 <= 0xf4 then
        if i + 3 >= len then return false
        val b1 = bytes(i + 1) & 0xff
        val b2 = bytes(i + 2) & 0xff
        val b3 = bytes(i + 3) & 0xff
        if (b1 & 0xc0) != 0x80 || (b2 & 0xc0) != 0x80 || (b3 & 0xc0) != 0x80 then return false
        if b0 == 0xf0 && b1 < 0x90 then return false // overlong
        if b0 == 0xf4 && b1 >= 0x90 then return false // > U+10FFFF
        i += 4
      else return false
      end if
    end while
    true
  end isValidUtf8
end Osc52
