package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.*
import scala.compiletime.testing.typeChecks

class TerminalInputTest extends Test[Any]:
  /** Deterministic in-memory CharSource; optional `expireAt` yields `Read.Expired` before later
    * chars.
    */
  final private class ScriptSource(data: String, expireAt: Set[Int] = Set.empty) extends CharSource:
    private var pos = 0
    private var expiredOnce = Set.empty[Int]

    private def nextCodeUnit(consume: Boolean): Read =
      if expireAt(pos) && !expiredOnce(pos) then
        if consume then expiredOnce += pos
        Read.Expired
      else if pos >= data.length then Read.Eof
      else
        val c = data.charAt(pos)
        if consume then pos += 1
        Read.CodeUnit(c)

    def read(wait: ReadWait): Read = nextCodeUnit(consume = true)
    def peek(wait: ReadWait): Read = nextCodeUnit(consume = false)
  end ScriptSource

  private def decodeAll(raw: String, expireAt: Set[Int] = Set.empty): Vector[Event[Nothing]] =
    val src = new ScriptSource(raw, expireAt)
    val decoder = new TerminalInput.Decoder(src)
    val out = Vector.newBuilder[Event[Nothing]]
    var stop = false
    var guard = 0
    while !stop && guard < 1000 do
      guard += 1
      decoder.decodeOne() match
        case Some(Event.Press(Key.Eof)) => stop = true
        case Some(ev) => out += ev
        case None => ()
    out.result()

  "JInteract.keys R37 R42 decode modified CSI, SS3, Alt, CSI-u, Kitty release and unsupported sequences" in {
    val seq =
      "\u001bOP\u001bOQ\u001bOR\u001bOS" + // F1..F4 (SS3)
        "\u001b[15~\u001b[17~\u001b[18~\u001b[19~\u001b[20~\u001b[21~\u001b[23~\u001b[24~" + // F5..F12
        "\u001b[2~" + // Insert
        "\u001b[1;5C\u001b[20;2~\u001b[1;1A" + // Ctrl+Right, Shift+F9, bare Up (mod 1)
        "\u001bf\u001bF\u001b/" + // Alt+F, Alt+Shift+F, Alt+/
        "\u001b[97;1u\u001b[32;2u\u001b[97;1:3u\u001b[97;5:2u" + // CSI-u bare 'a', Shift+Space, ignored release, Ctrl+A repeat
        "\u001bO20~z\u001b[999~x" // unsupported SS3 and CSI drained cleanly before 'z' and 'x'
    val events = decodeAll(seq)
    val spaceSym = KeySymbol.parse(' ').getOrElse(fail("space"))
    val slashSym = KeySymbol.parse('/').getOrElse(fail("slash"))
    assert(
      events == Vector(
        Key.F1,
        Key.F2,
        Key.F3,
        Key.F4,
        Key.F5,
        Key.F6,
        Key.F7,
        Key.F8,
        Key.F9,
        Key.F10,
        Key.F11,
        Key.F12,
        Key.Insert,
        Key.ctrl(ChordKey.Right),
        Key.shift(ChordKey.F9),
        Key.Up,
        Key.alt(ChordKey.Alpha(Letter.F)),
        Key.chord(ChordKey.Alpha(Letter.F), ChordModifiers.ShiftAlt),
        Key.alt(ChordKey.Symbol(slashSym)),
        Key.Text('a'),
        Key.shift(ChordKey.Symbol(spaceSym)),
        Key.Ctrl(Control.A),
        Key.Text('z'),
        Key.Text('x')
      ).map(Event.Press.apply)
    )
  }

  "JInteract.keys R37 R42 peek-validated surrogates decode 🚀 and never swallow Ctrl+C after unpaired surrogate" in {
    val events = decodeAll("🚀\ud83d\u0003\ud83c\uddfaa")
    val rocket = Key.text("🚀").getOrElse(fail("rocket"))
    assert(
      events == Vector(
        Event.Press(rocket),
        Event.Press(Key.Interrupt),
        Event.Press(Key.Text('a'))
      )
    )
  }

  "JInteract.paste R38 R42 bracketed paste handles overlapping ESC, unclosed timeout and over-limit drain" in {
    // Normal paste followed by 'q'
    val normal = decodeAll("\u001b[200~hello\r\n🚀\u001b[201~q")
    assert(
      normal == Vector(Event.Paste(PasteText.fromRaw("hello\r\n🚀")), Event.Press(Key.Text('q')))
    )

    // Overlapping ESC right before closing ESC[201~
    val overlap = decodeAll("\u001b[200~abc\u001b\u001b[201~q")
    assert(
      overlap == Vector(Event.Paste(PasteText.fromRaw("abc\u001b")), Event.Press(Key.Text('q')))
    )

    // Unclosed paste hitting Read.Expired emits captured text without hanging and leaves Ctrl+C intact
    val unclosedRaw = "\u001b[200~hello\u0003"
    val unclosed = decodeAll(unclosedRaw, expireAt = Set(unclosedRaw.length - 1))
    assert(
      unclosed == Vector(
        Event.Paste(PasteText.fromRaw("hello")),
        Event.Press(Key.Interrupt)
      )
    )

    // Payload exceeding maxPasteChars captures cap, drains remainder until ESC[201~, and keeps 'z'
    val huge = "a" * (TerminalInput.maxPasteChars + 100)
    val bounded = decodeAll(s"\u001b[200~$huge\u001b[201~z")
    bounded match
      case Vector(Event.Paste(pt), Event.Press(Key.Text('z'))) =>
        assert(pt.singleLine.value.length == TerminalInput.maxPasteChars)
      case other => fail(s"unexpected bounded paste result: ${other.size}")

    // Payload exceeding maxPasteDrainChars retains paste framing across batches so trailing 'q' stays discarded
    val overDrain = "a" * TerminalInput.maxPasteDrainChars
    val overEvents = decodeAll(s"\u001b[200~${overDrain}q\u001b[201~z")
    overEvents match
      case Vector(Event.Paste(pt), Event.Press(Key.Text('z'))) =>
        assert(pt.singleLine.value.length == TerminalInput.maxPasteChars)
      case other => fail(s"oversized paste leaked keystrokes: $other")

    // Closing marker split right across the maxPasteDrainChars boundary is still matched cleanly
    val splitPrefix = "a" * (TerminalInput.maxPasteDrainChars - 3)
    val splitEvents = decodeAll(s"\u001b[200~$splitPrefix\u001b[201~k")
    splitEvents match
      case Vector(Event.Paste(pt), Event.Press(Key.Text('k'))) =>
        assert(pt.singleLine.value.length == TerminalInput.maxPasteChars)
      case other => fail(s"split closing marker failed: $other")

    // Multi-slice overflow paste (> 2 * maxPasteDrainChars) discards all interior commands until ESC[201~
    val multiSlice = "a" * (TerminalInput.maxPasteDrainChars * 2 + 17)
    val multiEvents = decodeAll(s"\u001b[200~${multiSlice}qqq\u001b[201~x")
    multiEvents match
      case Vector(Event.Paste(pt), Event.Press(Key.Text('x'))) =>
        assert(pt.singleLine.value.length == TerminalInput.maxPasteChars)
      case other => fail(s"multi-slice paste leaked keystrokes: $other")

    // Unclosed overflow paste exits DrainingPaste on Read.Expired and leaves subsequent Ctrl+C intact
    val unclosedOverRaw = s"\u001b[200~${overDrain}q\u0003"
    val unclosedOver = decodeAll(unclosedOverRaw, expireAt = Set(unclosedOverRaw.length - 1))
    unclosedOver match
      case Vector(Event.Paste(pt), Event.Press(Key.Interrupt)) =>
        assert(pt.singleLine.value.length == TerminalInput.maxPasteChars)
      case other => fail(s"unclosed overflow paste failed: $other")

    // ReadWait exposes only strictly positive bounded waits (0L blocks indefinitely in JLine)
    assert(ReadWait.values.forall(_.millis > 0L))
  }

  "JInteract.mouse R39 R42 SGR 1006 decodes buttons, modifiers, drag, move, wheel and rejects malformed inputs" in {
    val seq =
      "\u001b[<0;1;1M" + // Left press (0,0)
        "\u001b[<0;1;1m" + // Left release (0,0)
        "\u001b[<32;5;3M" + // Left drag (4,2)
        "\u001b[<35;10;4M" + // Move (9,3)
        "\u001b[<68;8;6M" + // Shift + Wheel Up (7,5)
        "\u001b[<0;0;0M" + // invalid Cx=0, Cy=0 -> dropped
        "\u001b[<0;999999999999;1M" + // overflow -> dropped
        "\u001b[<128;5;5M" + // extra button 8 (bit 7) -> dropped
        "\u001b[<256;1;1M" + // cb >= 128 with bit 7 clear -> dropped
        "\u001b[<96;1;1M" + // impossible wheel + motion mask -> dropped
        "\u001b[<64;5;5m" + // wheel with 'm' -> dropped
        "\u001b[<35;5;5m" + // move with 'm' -> dropped
        "k"
    val events = decodeAll(seq)
    assert(!typeChecks("""val raw: Int = -1; moonrockz.lander.tui.Read.CodeUnit(raw)"""))
    assert(!typeChecks("""moonrockz.lander.tui.Read.CodeUnit(-1)"""))
    assert(!typeChecks("""moonrockz.lander.tui.app.ChordModifiers.fromSgr(0)"""))
    assert(
      events == Vector(
        Event.Mouse(MouseEvent(MouseAction.Press(MouseButton.Left), Point(Columns(0), Rows(0)))),
        Event.Mouse(MouseEvent(MouseAction.Release(MouseButton.Left), Point(Columns(0), Rows(0)))),
        Event.Mouse(MouseEvent(MouseAction.Drag(MouseButton.Left), Point(Columns(4), Rows(2)))),
        Event.Mouse(MouseEvent(MouseAction.Move, Point(Columns(9), Rows(3)))),
        Event.Mouse(
          MouseEvent(
            MouseAction.Wheel(WheelDirection.Up),
            Point(Columns(7), Rows(5)),
            Some(ChordModifiers.Shift)
          )
        ),
        Event.Press(Key.Text('k'))
      )
    )
  }

  "JInteract.workspace R42 decodeBatch coalesces 100 motion events and delivers Ctrl+C immediately" in {
    val moves = (1 to 100).map(i => s"\u001b[<35;$i;4M").mkString
    val src = new ScriptSource(moves + "\u0003")
    val batch = TerminalInput.decodeBatch(src)
    assert(
      batch == Vector(
        Event.Mouse(MouseEvent(MouseAction.Move, Point(Columns(99), Rows(3)))),
        Event.Press(Key.Interrupt)
      )
    )
  }

  "JEdit.clipboard R48 R51 decodeTilde decodes xterm modifyOtherKeys sequences for Ctrl+Shift+C, Ctrl+Shift+Z and Alt+C" in {
    val src = new ScriptSource("\u001b[27;6;99~\u001b[27;6;122~\u001b[27;3;99~")
    val k1 = TerminalInput.decodeOne(src)
    val k2 = TerminalInput.decodeOne(src)
    val k3 = TerminalInput.decodeOne(src)
    assert(k1.contains(Event.Press(Key.chord(ChordKey.Alpha(Letter.C), ChordModifiers.ShiftCtrl))))
    assert(k2.contains(Event.Press(Key.chord(ChordKey.Alpha(Letter.Z), ChordModifiers.ShiftCtrl))))
    assert(k3.contains(Event.Press(Key.alt(ChordKey.Alpha(Letter.C)))))
  }
end TerminalInputTest

class TerminalInputLaws extends PropertyTest[Any]:
  override def numSamples = 160
  override def nonRandomSeed = 9103L

  final private class StringSource(data: String) extends CharSource:
    private var pos = 0
    def read(wait: ReadWait): Read =
      if pos >= data.length then Read.Eof
      else
        val c = data.charAt(pos)
        pos += 1
        Read.CodeUnit(c)
    def peek(wait: ReadWait): Read =
      if pos >= data.length then Read.Eof else Read.CodeUnit(data.charAt(pos))

  "JInteract.mouse R42 SGR 1006 round-trips valid coordinates and actions without loss" -
    forAll(Gen.int) { seed =>
      val cx = 1 + Math.floorMod(seed, 500)
      val cy = 1 + Math.floorMod(seed >>> 9, 200)
      val btnIdx = Math.floorMod(seed >>> 17, 3)
      val isRel = ((seed >>> 19) & 1) == 1
      val modBits = ((seed >>> 20) & 7) << 2
      val cb = btnIdx | modBits
      val term = if isRel then 'm' else 'M'
      val raw = s"\u001b[<$cb;$cx;$cy$term"
      val decoded = TerminalInput.decodeOne(new StringSource(raw))
      val expectedBtn = MouseButton.fromOrdinal(btnIdx)
      val expectedAct =
        if isRel then MouseAction.Release(expectedBtn) else MouseAction.Press(expectedBtn)
      val code = ChordModifiers.SgrCode.parse(cb).getOrElse(fail(s"invalid SGR code: $cb"))
      assert(
        decoded.contains(
          Event.Mouse(
            MouseEvent(
              expectedAct,
              Point(Columns(cx - 1), Rows(cy - 1)),
              ChordModifiers.fromSgr(code)
            )
          )
        )
      )
    }

  "JInteract.paste R38 R42 arbitrary hostile terminal streams always terminate and never emit raw ESC in paste" -
    forAll(Gen.int) { seed =>
      val fragments = Vector(
        "\u001b[200~",
        "\u001b[201~",
        "\u001b[<0;1;1M",
        "\u001b[<0;0;0M",
        "\u001b[1;5C",
        "\u001b[999~",
        "\u001bO20~",
        "\u001b",
        "\ud83d",
        "\ude80",
        "a",
        "東",
        "\u001b[31m"
      )
      val count = 1 + Math.floorMod(seed, 12)
      val sb = new StringBuilder()
      var s = seed
      var i = 0
      while i < count do
        s = s * 1664525 + 1013904223
        val _ = sb.append(fragments(Math.floorMod(s, fragments.size)))
        i += 1
      val src = new StringSource(sb.toString)
      var guard = 0
      var done = false
      while !done && guard < 200 do
        guard += 1
        TerminalInput.decodeOne(src) match
          case Some(Event.Press(Key.Eof)) => done = true
          case Some(Event.Paste(pt)) =>
            assert(!pt.text.contains('\u001b'))
          case _ => ()
      assert(done)
    }
end TerminalInputLaws
