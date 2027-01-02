package moonrockz.lander.tui

import moonrockz.lander.tui.app.*

/** Strictly positive bounded wait policy for JLine `NonBlockingReader` (`0L` blocks forever). */
private[tui] enum ReadWait(val millis: Long):
  case Poll extends ReadWait(1L)
  case Escape extends ReadWait(30L)
  case Idle extends ReadWait(50L)
  case Paste extends ReadWait(200L)

/** Typed result of reading or peeking one UTF-16 code unit from a terminal stream. */
private[tui] enum Read:
  case CodeUnit(value: Char)
  case Expired
  case Incomplete
  case Eof

/** Minimal character-stream abstraction shared by JLine `NonBlockingReader` and headless tests. */
private[tui] trait CharSource:
  def read(wait: ReadWait): Read
  def peek(wait: ReadWait): Read

/** Pure, bounded ANSI/CSI/SS3/Alt/CSI-u/SGR-1006/bracketed-paste terminal input decoder. */
private[tui] object TerminalInput:
  val maxCsiBytes: Int = 64
  val maxPasteChars: Int = 65536
  val maxPasteDrainChars: Int = 262144
  val maxRawReadsPerBatch: Int = 512

  private val pasteEndMarker: String = "\u001b[201~"

  private enum ModResult:
    case Bare
    case Modified(modifiers: ChordModifiers)
    case Release
    case Invalid

  private enum SequenceBody:
    case Complete(params: String, finalChar: Char)
    case Interrupt
    case Eof
    case Incomplete
    case Invalid

  private[tui] enum DecodeStep:
    case Emitted(event: Event[Nothing])
    case Ignored
    case Incomplete

  private enum SgrTerminator:
    case Action, Release

  private[tui] enum PasteMatch:
    case M0, M1, M2, M3, M4, M5
    def count: Int = ordinal
    def expectedChar: Char = pasteEndMarker.charAt(ordinal)

  /** Single-owner framing mode retained across bounded batches so oversized pastes never leak keys.
    */
  private[tui] enum DecodeMode:
    case Normal
    case DrainingPaste(matched: PasteMatch)

  /** Stateful bounded decoder retaining bracketed-paste framing across ticks. */
  final private[tui] class Decoder(source: CharSource):
    private var mode: DecodeMode = DecodeMode.Normal

    def state: DecodeMode = mode
    def isDrainingPaste: Boolean = mode != DecodeMode.Normal

    /** Drain buffered motion/drag bursts in one tick, stopping after at most one non-motion event
      * so every discrete key press, click or paste renders its resulting frame.
      */
    def decodeBatch(firstWait: ReadWait = ReadWait.Poll): Vector[Event[Nothing]] =
      val out = Vector.newBuilder[Event[Nothing]]
      var pendingMotion: Option[Event[Nothing]] = None
      var rawReads = 0
      var done = false

      def flushMotion(): Unit =
        pendingMotion.foreach { m =>
          out += m
          pendingMotion = None
        }

      def push(event: Event[Nothing]): Unit = event match
        case Event.Mouse(MouseEvent(MouseAction.Move, _, _)) =>
          pendingMotion match
            case Some(Event.Mouse(MouseEvent(MouseAction.Move, _, _))) =>
              pendingMotion = Some(event)
            case _ =>
              flushMotion()
              pendingMotion = Some(event)
        case Event.Mouse(MouseEvent(MouseAction.Drag(btn), _, _)) =>
          pendingMotion match
            case Some(Event.Mouse(MouseEvent(MouseAction.Drag(prev), _, _))) if prev == btn =>
              pendingMotion = Some(event)
            case _ =>
              flushMotion()
              pendingMotion = Some(event)
        case other =>
          flushMotion()
          out += other
          done = true

      decodeOne(firstWait) match
        case None => Vector.empty
        case Some(first) =>
          rawReads += 1
          push(first)
          while !done && rawReads < maxRawReadsPerBatch &&
            source.peek(ReadWait.Poll).isInstanceOf[Read.CodeUnit]
          do
            rawReads += 1
            decodeOne(ReadWait.Poll).foreach(push)
          flushMotion()
          out.result()
    end decodeBatch

    /** Decode at most one logical event (or discard one bounded slice of an oversized paste). */
    def decodeOne(firstWait: ReadWait = ReadWait.Poll): Option[Event[Nothing]] =
      decodeOneStep(firstWait) match
        case DecodeStep.Emitted(ev) => Some(ev)
        case DecodeStep.Ignored | DecodeStep.Incomplete => None

    /** Decode one step while preserving `DecodeStep.Incomplete` for chunked raw-stream drivers. */
    private[tui] def decodeOneStep(firstWait: ReadWait = ReadWait.Poll): DecodeStep =
      mode match
        case DecodeMode.DrainingPaste(matched) =>
          drainPasteRemainder(matched)
        case DecodeMode.Normal =>
          source.read(firstWait) match
            case Read.Expired => DecodeStep.Ignored
            case Read.Incomplete => DecodeStep.Incomplete
            case Read.Eof => DecodeStep.Emitted(Event.Press(Key.Eof))
            case Read.CodeUnit('\u0004') => DecodeStep.Emitted(Event.Press(Key.Eof))
            case Read.CodeUnit('\u0003') => DecodeStep.Emitted(Event.Press(Key.Interrupt))
            case Read.CodeUnit('\n' | '\r') => DecodeStep.Emitted(Event.Press(Key.Enter))
            case Read.CodeUnit('\t') => DecodeStep.Emitted(Event.Press(Key.Tab))
            case Read.CodeUnit('\u0008' | '\u007f') =>
              DecodeStep.Emitted(Event.Press(Key.Backspace))
            case Read.CodeUnit(c) if c >= 1 && c <= 26 =>
              Control.values
                .find(_.toString.head == 'A' + c.toInt - 1)
                .fold(DecodeStep.Ignored)(k => DecodeStep.Emitted(Event.Press(Key.Ctrl(k))))
            case Read.CodeUnit('\u001b') => decodeEscape()
            case Read.CodeUnit(high) if Character.isHighSurrogate(high) =>
              // Peek before consuming so an unpaired high surrogate never swallows a following Ctrl+C.
              source.peek(ReadWait.Escape) match
                case Read.Incomplete => DecodeStep.Incomplete
                case Read.CodeUnit(low) if Character.isLowSurrogate(low) =>
                  val _ = source.read(ReadWait.Poll)
                  val cp = Character.toCodePoint(high, low)
                  if Unicode.isKeyCodePoint(cp) then
                    Key
                      .text(new String(Character.toChars(cp)))
                      .fold(DecodeStep.Ignored)(k => DecodeStep.Emitted(Event.Press(k)))
                  else DecodeStep.Ignored
                case _ => DecodeStep.Ignored
            case Read.CodeUnit(low) if Character.isLowSurrogate(low) => DecodeStep.Ignored
            case Read.CodeUnit(c) if Unicode.isKeyChar(c) =>
              DecodeStep.Emitted(Event.Press(Key.Text(c)))
            case _ => DecodeStep.Ignored

    private def decodeEscape(): DecodeStep =
      source.peek(ReadWait.Escape) match
        case Read.Incomplete => DecodeStep.Incomplete
        case Read.Expired | Read.Eof => DecodeStep.Emitted(Event.Press(Key.Escape))
        case Read.CodeUnit('[') =>
          val _ = source.read(ReadWait.Poll)
          decodeCsi()
        case Read.CodeUnit('O') =>
          val _ = source.read(ReadWait.Poll)
          decodeSs3(source)
        case Read.CodeUnit(c) =>
          val _ = source.read(ReadWait.Poll)
          val emitted = c match
            case '\u0003' => Some(Event.Press(Key.Interrupt))
            case '\u0004' => Some(Event.Press(Key.Eof))
            case '\u001b' => Some(Event.Press(Key.alt(ChordKey.Escape)))
            case '\n' | '\r' => Some(Event.Press(Key.alt(ChordKey.Enter)))
            case '\t' => Some(Event.Press(Key.alt(ChordKey.Tab)))
            case '\u0008' | '\u007f' => Some(Event.Press(Key.alt(ChordKey.Backspace)))
            case n if n >= 1 && n <= 26 =>
              Letter
                .fromChar(('a' + n.toInt - 1).toChar)
                .map(l => Event.Press(Key.chord(ChordKey.Alpha(l), ChordModifiers.AltCtrl)))
            case ch if ch >= 'a' && ch <= 'z' =>
              Letter.fromChar(ch).map(l => Event.Press(Key.alt(ChordKey.Alpha(l))))
            case ch if ch >= 'A' && ch <= 'Z' =>
              Letter
                .fromChar(ch)
                .map(l => Event.Press(Key.chord(ChordKey.Alpha(l), ChordModifiers.ShiftAlt)))
            case ch =>
              KeySymbol.parse(ch).map(s => Event.Press(Key.alt(ChordKey.Symbol(s))))
          emitted.fold(DecodeStep.Ignored)(DecodeStep.Emitted.apply)
    end decodeEscape

    private def decodeCsi(): DecodeStep =
      readSequenceBody(source) match
        case SequenceBody.Incomplete => DecodeStep.Incomplete
        case SequenceBody.Eof => DecodeStep.Emitted(Event.Press(Key.Eof))
        case SequenceBody.Interrupt => DecodeStep.Emitted(Event.Press(Key.Interrupt))
        case SequenceBody.Invalid => DecodeStep.Ignored
        case SequenceBody.Complete(params, finalChar) =>
          if params.startsWith("<") && (finalChar == 'M' || finalChar == 'm') then
            val terminator =
              if finalChar == 'm' then SgrTerminator.Release else SgrTerminator.Action
            decodeSgrMouse(params.substring(1), terminator).fold(DecodeStep.Ignored)(
              DecodeStep.Emitted.apply
            )
          else if params == "200" && finalChar == '~' then decodePaste()
          else if finalChar == '~' then
            decodeTilde(params).fold(DecodeStep.Ignored)(DecodeStep.Emitted.apply)
          else if finalChar == 'u' then
            decodeCsiU(params).fold(DecodeStep.Ignored)(DecodeStep.Emitted.apply)
          else decodeCsiLetter(params, finalChar).fold(DecodeStep.Ignored)(DecodeStep.Emitted.apply)

    private def decodePaste(): DecodeStep =
      val captured = new StringBuilder()
      var matched = PasteMatch.M0
      var drained = 0
      var done = false
      var incomplete = false

      def appendChar(c: Char): Unit =
        if captured.length < maxPasteChars then
          val _ = captured.append(c)

      def flushPrefix(current: PasteMatch): Unit =
        var k = 0
        val count = current.count
        while k < count do
          appendChar(pasteEndMarker.charAt(k))
          k += 1

      while !done && !incomplete && drained < maxPasteDrainChars do
        source.read(ReadWait.Paste) match
          case Read.Incomplete =>
            incomplete = true
          case Read.Expired | Read.Eof =>
            flushPrefix(matched)
            matched = PasteMatch.M0
            mode = DecodeMode.Normal
            done = true
          case Read.CodeUnit(c) =>
            drained += 1
            if c == matched.expectedChar then
              matched match
                case PasteMatch.M5 =>
                  matched = PasteMatch.M0
                  mode = DecodeMode.Normal
                  done = true
                case other =>
                  matched = PasteMatch.fromOrdinal(other.ordinal + 1)
            else if c == '\u001b' then
              flushPrefix(matched)
              matched = PasteMatch.M1
            else
              flushPrefix(matched)
              appendChar(c)
              matched = PasteMatch.M0
            end if
      end while
      if incomplete then DecodeStep.Incomplete
      else
        if !done then mode = DecodeMode.DrainingPaste(matched)
        DecodeStep.Emitted(Event.Paste(PasteText.fromRaw(captured.toString)))
    end decodePaste

    private def drainPasteRemainder(initial: PasteMatch): DecodeStep =
      var matched = initial
      var drained = 0
      var exited: Option[DecodeStep] = None
      while exited.isEmpty && drained < maxPasteDrainChars do
        source.read(ReadWait.Paste) match
          case Read.Incomplete =>
            mode = DecodeMode.DrainingPaste(matched)
            exited = Some(DecodeStep.Incomplete)
          case Read.Eof =>
            mode = DecodeMode.Normal
            exited = Some(DecodeStep.Emitted(Event.Press(Key.Eof)))
          case Read.Expired =>
            mode = DecodeMode.Normal
            exited = Some(DecodeStep.Ignored)
          case Read.CodeUnit(c) =>
            drained += 1
            if c == matched.expectedChar then
              matched match
                case PasteMatch.M5 =>
                  mode = DecodeMode.Normal
                  exited = Some(DecodeStep.Ignored)
                case other =>
                  matched = PasteMatch.fromOrdinal(other.ordinal + 1)
            else if c == '\u001b' then matched = PasteMatch.M1
            else matched = PasteMatch.M0
      end while
      exited match
        case Some(step) => step
        case None =>
          mode = DecodeMode.DrainingPaste(matched)
          DecodeStep.Ignored
    end drainPasteRemainder
  end Decoder

  /** Convenience single-batch decode for stateless callers and tests. */
  def decodeBatch(source: CharSource): Vector[Event[Nothing]] =
    new Decoder(source).decodeBatch()

  /** Convenience single-event decode for stateless callers and tests. */
  def decodeOne(source: CharSource, firstWait: ReadWait = ReadWait.Poll): Option[Event[Nothing]] =
    new Decoder(source).decodeOne(firstWait)

  private def readSequenceBody(source: CharSource): SequenceBody =
    val params = new StringBuilder()
    var count = 0
    var overflow = false
    var result: Option[SequenceBody] = None
    while result.isEmpty do
      source.read(ReadWait.Escape) match
        case Read.CodeUnit(c) if c >= 0x20 && c <= 0x3f =>
          count += 1
          if count <= maxCsiBytes then
            val _ = params.append(c)
          else
            overflow = true
            if count >= maxCsiBytes * 4 then result = Some(SequenceBody.Invalid)
        case Read.CodeUnit('\u0003') =>
          result = Some(SequenceBody.Interrupt)
        case Read.CodeUnit('\u0004') | Read.Eof =>
          result = Some(SequenceBody.Eof)
        case Read.Incomplete =>
          result = Some(SequenceBody.Incomplete)
        case Read.CodeUnit(fin) if fin >= 0x40 && fin <= 0x7e && !overflow =>
          result = Some(SequenceBody.Complete(params.toString, fin))
        case Read.CodeUnit(_) | Read.Expired =>
          result = Some(SequenceBody.Invalid)
    end while
    result.getOrElse(SequenceBody.Invalid)
  end readSequenceBody

  private def decodeSs3(source: CharSource): DecodeStep =
    readSequenceBody(source) match
      case SequenceBody.Incomplete => DecodeStep.Incomplete
      case SequenceBody.Eof => DecodeStep.Emitted(Event.Press(Key.Eof))
      case SequenceBody.Interrupt => DecodeStep.Emitted(Event.Press(Key.Interrupt))
      case SequenceBody.Invalid => DecodeStep.Ignored
      case SequenceBody.Complete(params, fin) =>
        val modResult =
          if params.isEmpty || params == "1" then ModResult.Bare
          else if params.startsWith("1;") then parseModSpec(params.substring(2))
          else ModResult.Invalid
        val emitted = letterKey(fin).flatMap { (bare, chord) =>
          modResult match
            case ModResult.Bare => Some(Event.Press(bare))
            case ModResult.Modified(mods) => Some(Event.Press(Key.chord(chord, mods)))
            case ModResult.Release | ModResult.Invalid => None
        }
        emitted.fold(DecodeStep.Ignored)(DecodeStep.Emitted.apply)
  end decodeSs3

  private def parseNonNegInt(raw: String): Option[Int] =
    if raw.isEmpty || raw.length > 10 then None
    else
      var acc = 0L
      var i = 0
      while i < raw.length do
        val c = raw.charAt(i)
        if c < '0' || c > '9' then return None
        acc = acc * 10L + (c - '0')
        if acc > Int.MaxValue.toLong then return None
        i += 1
      Some(acc.toInt)

  private def parseModSpec(raw: String): ModResult =
    if raw.isEmpty then ModResult.Bare
    else
      val colon = raw.indexOf(':')
      val modPart = if colon < 0 then raw else raw.substring(0, colon)
      val eventTypeOpt =
        if colon < 0 then Some(1)
        else parseNonNegInt(raw.substring(colon + 1))
      eventTypeOpt match
        case Some(3) => ModResult.Release
        case Some(1 | 2) =>
          parseNonNegInt(modPart) match
            case Some(1) => ModResult.Bare
            case Some(m) =>
              ChordModifiers.fromXterm(m).fold(ModResult.Invalid)(ModResult.Modified.apply)
            case None => ModResult.Invalid
        case _ => ModResult.Invalid
  end parseModSpec

  private def letterKey(finalChar: Char): Option[(Key, ChordKey)] = finalChar match
    case 'A' => Some((Key.Up, ChordKey.Up))
    case 'B' => Some((Key.Down, ChordKey.Down))
    case 'C' => Some((Key.Right, ChordKey.Right))
    case 'D' => Some((Key.Left, ChordKey.Left))
    case 'H' => Some((Key.Home, ChordKey.Home))
    case 'F' => Some((Key.End, ChordKey.End))
    case 'P' => Some((Key.F1, ChordKey.F1))
    case 'Q' => Some((Key.F2, ChordKey.F2))
    case 'R' => Some((Key.F3, ChordKey.F3))
    case 'S' => Some((Key.F4, ChordKey.F4))
    case _ => None

  private def tildeKey(code: Int): Option[(Key, ChordKey)] = code match
    case 1 | 7 => Some((Key.Home, ChordKey.Home))
    case 2 => Some((Key.Insert, ChordKey.Insert))
    case 3 => Some((Key.Delete, ChordKey.Delete))
    case 4 | 8 => Some((Key.End, ChordKey.End))
    case 5 => Some((Key.PageUp, ChordKey.PageUp))
    case 6 => Some((Key.PageDown, ChordKey.PageDown))
    case 11 => Some((Key.F1, ChordKey.F1))
    case 12 => Some((Key.F2, ChordKey.F2))
    case 13 => Some((Key.F3, ChordKey.F3))
    case 14 => Some((Key.F4, ChordKey.F4))
    case 15 => Some((Key.F5, ChordKey.F5))
    case 17 => Some((Key.F6, ChordKey.F6))
    case 18 => Some((Key.F7, ChordKey.F7))
    case 19 => Some((Key.F8, ChordKey.F8))
    case 20 => Some((Key.F9, ChordKey.F9))
    case 21 => Some((Key.F10, ChordKey.F10))
    case 23 => Some((Key.F11, ChordKey.F11))
    case 24 => Some((Key.F12, ChordKey.F12))
    case _ => None

  private def decodeTilde(params: String): Option[Event[Nothing]] =
    val parts = params.split(";", -1)
    if parts.length == 1 then
      parseNonNegInt(parts(0)).flatMap(tildeKey).map((bare, _) => Event.Press(bare))
    else if parts.length == 2 then
      for
        code <- parseNonNegInt(parts(0))
        (bare, chord) <- tildeKey(code)
        key <- parseModSpec(parts(1)) match
          case ModResult.Bare => Some(bare)
          case ModResult.Modified(mods) => Some(Key.chord(chord, mods))
          case ModResult.Release | ModResult.Invalid => None
      yield Event.Press(key)
    else if parts.length == 3 && parts(0) == "27" then
      // xterm modifyOtherKeys format 2: CSI 27 ; <modifier> ; <codepoint> ~
      for
        cp <- parseNonNegInt(parts(2))
        key <- decodeCodePoint(cp, parseModSpec(parts(1)))
      yield Event.Press(key)
    else None
    end if
  end decodeTilde

  private def decodeCsiLetter(params: String, finalChar: Char): Option[Event[Nothing]] =
    if finalChar == 'Z' then
      if params.isEmpty || params == "1" then Some(Event.Press(Key.BackTab))
      else
        val parts = params.split(";", -1)
        if parts.length == 2 && (parts(0).isEmpty || parts(0) == "1") then
          parseModSpec(parts(1)) match
            case ModResult.Bare => Some(Event.Press(Key.BackTab))
            case ModResult.Modified(mods) => Some(Event.Press(Key.chord(ChordKey.Tab, mods)))
            case ModResult.Release | ModResult.Invalid => None
        else None
    else
      letterKey(finalChar).flatMap { (bare, chord) =>
        if params.isEmpty || params == "1" then Some(Event.Press(bare))
        else
          val parts = params.split(";", -1)
          if parts.length == 2 && (parts(0).isEmpty || parts(0) == "1") then
            parseModSpec(parts(1)) match
              case ModResult.Bare => Some(Event.Press(bare))
              case ModResult.Modified(mods) => Some(Event.Press(Key.chord(chord, mods)))
              case ModResult.Release | ModResult.Invalid => None
          else None
      }

  private def decodeCodePoint(cp: Int, modResult: ModResult): Option[Key] =
    modResult match
      case ModResult.Release | ModResult.Invalid => None
      case ModResult.Bare =>
        cp match
          case 9 => Some(Key.Tab)
          case 13 => Some(Key.Enter)
          case 27 => Some(Key.Escape)
          case 127 | 8 => Some(Key.Backspace)
          case c if c >= 32 && c <= 0xffff && Unicode.isKeyChar(c.toChar) =>
            Some(Key.Text(c.toChar))
          case c if c > 0xffff && c <= 0x10ffff && Unicode.isKeyCodePoint(c) =>
            Key.text(new String(Character.toChars(c)))
          case _ => None
      case ModResult.Modified(mods) =>
        val base: Option[ChordKey] = cp match
          case 9 => Some(ChordKey.Tab)
          case 13 => Some(ChordKey.Enter)
          case 27 => Some(ChordKey.Escape)
          case 127 | 8 => Some(ChordKey.Backspace)
          case c if c >= 32 && c <= 0xffff => ChordKey.fromChar(c.toChar)
          case _ => None
        base.map(Key.chord(_, mods))

  private def decodeCsiU(params: String): Option[Event[Nothing]] =
    val parts = params.split(";", -1)
    if parts.isEmpty || parts.length > 2 then None
    else
      val cpPart = parts(0).takeWhile(_ != ':')
      val modResult = if parts.length == 1 then ModResult.Bare else parseModSpec(parts(1))
      for
        cp <- parseNonNegInt(cpPart)
        key <- decodeCodePoint(cp, modResult)
      yield Event.Press(key)

  private def decodeSgrMouse(body: String, terminator: SgrTerminator): Option[Event[Nothing]] =
    val parts = body.split(";", -1)
    if parts.length != 3 then None
    else
      for
        rawCb <- parseNonNegInt(parts(0))
        code <- ChordModifiers.SgrCode.parse(rawCb)
        cx <- parseNonNegInt(parts(1))
        cy <- parseNonNegInt(parts(2))
        if cx >= 1 && cy >= 1
        action <-
          val cb = code.value
          val low = cb & 3
          val wheel = (cb & 64) != 0
          val motion = (cb & 32) != 0
          if wheel then
            terminator match
              case SgrTerminator.Release => None
              case SgrTerminator.Action =>
                low match
                  case 0 => Some(MouseAction.Wheel(WheelDirection.Up))
                  case 1 => Some(MouseAction.Wheel(WheelDirection.Down))
                  case 2 => Some(MouseAction.Wheel(WheelDirection.Left))
                  case _ => Some(MouseAction.Wheel(WheelDirection.Right))
          else if motion then
            terminator match
              case SgrTerminator.Release => None
              case SgrTerminator.Action =>
                low match
                  case 0 => Some(MouseAction.Drag(MouseButton.Left))
                  case 1 => Some(MouseAction.Drag(MouseButton.Middle))
                  case 2 => Some(MouseAction.Drag(MouseButton.Right))
                  case _ => Some(MouseAction.Move)
          else
            val buttonOpt = low match
              case 0 => Some(MouseButton.Left)
              case 1 => Some(MouseButton.Middle)
              case 2 => Some(MouseButton.Right)
              case _ => None
            buttonOpt.map { b =>
              terminator match
                case SgrTerminator.Release => MouseAction.Release(b)
                case SgrTerminator.Action => MouseAction.Press(b)
            }
          end if
      yield Event.Mouse(
        MouseEvent(action, Point(Columns(cx - 1), Rows(cy - 1)), ChordModifiers.fromSgr(code))
      )
    end if
  end decodeSgrMouse
end TerminalInput
