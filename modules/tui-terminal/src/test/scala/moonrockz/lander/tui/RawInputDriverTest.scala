package moonrockz.lander.tui

import java.nio.charset.StandardCharsets
import kyo.test.*
import moonrockz.lander.tui.app.{View as Ui, *}

class RawInputDriverTest extends Test[Any]:
  private val idInput = Id("draft")
  private val idBtn = Id("click-me")

  private def draftApp(): TestApp[(Input, Int), Either[Input, Int]] =
    TestApp(
      App[(Input, Int), Either[Input, Int]](
        (Input(""), 0),
        (state, msg) =>
          msg match
            case Left(nextDraft) => Action.Continue((nextDraft, state._2))
            case Right(delta) => Action.Continue((state._1, state._2 + delta))
        ,
        state =>
          Ui.column(
            Kit.textField(idInput, state._1)(d => Left(d)),
            Kit.button(idBtn, s"Clicks=${state._2}", Right(1))
          ),
        _ => false,
        _ => View.empty
      ),
      Viewport(Columns(40), Rows(6))
    )

  "JDev.harness R61 RawInputDriver preserves split CSI escape, SGR-1006 mouse, UTF-16 surrogate, UTF-8 multi-byte, and normal bracketed paste across chunks" in {
    val driver = RawInputDriver.create
    var app = draftApp()

    // 1. Split CSI arrow: "\u001b" then "[A" MUST NOT emit bare Key.Escape!
    val r1 = driver.feed("\u001b", app)
    assert(r1.events.isEmpty && r1.status == RawDecoderStatus.Ready)
    val r2 = driver.feed("[A", r1.app)
    assert(r2.events == Vector(Event.Press(Key.Up)))
    app = r2.app

    // 2. Split SGR-1006 left-click press + release on the button at (btnX, btnY)
    val btnRect = app.regionOf(idBtn).get
    val cx = btnRect.x.count + 1
    val cy = btnRect.y.count + 1
    val sgr = s"\u001b[<0;$cx;${cy}M\u001b[<0;$cx;${cy}m"
    val splitAt = 5
    val m1 = driver.feed(sgr.substring(0, splitAt), app)
    assert(m1.events.isEmpty)
    val m2 = driver.feed(sgr.substring(splitAt), m1.app)
    assert(m2.events.size == 2)
    assert(m2.app.state._2 == 1, s"expected button click count 1, got ${m2.app.state._2}")
    app = m2.app

    // Move focus back to textField via Shift+Tab split across chunks
    val bt1 = driver.feed("\u001b[", app)
    assert(bt1.events.isEmpty)
    val bt2 = driver.feed("Z", bt1.app)
    assert(bt2.events == Vector(Event.Press(Key.BackTab)))
    app = bt2.app

    // 3. Split UTF-16 surrogate pair for 🚀 ("\uD83D" then "\uDE80")
    val rocket = "🚀"
    assert(rocket.length == 2)
    val u1 = driver.feed(rocket.substring(0, 1), app)
    assert(u1.events.isEmpty)
    val u2 = driver.feed(rocket.substring(1, 2), u1.app)
    assert(u2.events.size == 1)
    assert(u2.app.state._1.text == "🚀")
    app = u2.app

    // 4. Split UTF-8 3-byte CJK char '東' across 3 single-byte IArray[Byte] feeds
    val cjkBytes = "東".getBytes(StandardCharsets.UTF_8)
    assert(cjkBytes.length == 3)
    val b1 = driver.feedUtf8(IArray(cjkBytes(0)), app)
    val b2 = driver.feedUtf8(IArray(cjkBytes(1)), b1.app)
    val b3 = driver.feedUtf8(IArray(cjkBytes(2)), b2.app)
    assert(b1.events.isEmpty && b2.events.isEmpty && b3.events.size == 1)
    assert(b3.app.state._1.text == "🚀東")
    app = b3.app

    // 5. Split bracketed paste across 3 chunks including split end marker "\u001b[2" + "01~"
    val p1 = driver.feed("\u001b[200~hel", app)
    assert(p1.events.isEmpty)
    val p2 = driver.feed("lo\u001b[2", p1.app)
    assert(p2.events.isEmpty)
    val p3 = driver.feed("01~", p2.app)
    assert(p3.events == Vector(Event.Paste(PasteText.fromRaw("hello"))))
    assert(p3.app.state._1.text == "🚀東hello")
  }

  "JDev.harness R61 RawInputDriver preserves oversized (> maxPasteDrainChars) bracketed paste framing across chunks without leaking keys, and handles flushTimeout and finish lifecycle" in {
    val driver = RawInputDriver.create
    var app = draftApp()

    // Chunk 1: start paste + more than maxPasteDrainChars (262,144) bytes with NO closing marker
    val overChunk = "\u001b[200~" + ("x" * (TerminalInput.maxPasteDrainChars + 1000))
    val r1 = driver.feed(overChunk, app)
    assert(r1.events.size == 1)
    assert(r1.events.head match
      case Event.Paste(_) => true
      case _ => false)
    assert(r1.status == RawDecoderStatus.DrainingPaste)
    assert(driver.status == RawDecoderStatus.DrainingPaste)
    app = r1.app

    // Chunk 2: middle of drain containing 'q' and split end marker "\u001b[2" -> MUST NOT leak 'q'!
    val r2 = driver.feed("qqqq\u001b[2", app)
    assert(r2.events.isEmpty, s"must not leak drained chars as keys: ${r2.events}")
    assert(r2.status == RawDecoderStatus.DrainingPaste)

    // Chunk 3: remainder of end marker "01~" followed by literal "!" -> resumes normal decoding!
    val r3 = driver.feed("01~!", r2.app)
    assert(r3.events == Vector(Event.Press(Key.Text('!'))))
    assert(r3.status == RawDecoderStatus.Ready)
    app = r3.app

    // flushTimeout emits bare Escape from buffered "\u001b"
    val escHold = driver.feed("\u001b", app)
    assert(escHold.events.isEmpty)
    val escFlushed = driver.flushTimeout(escHold.app)
    assert(escFlushed.events == Vector(Event.Press(Key.Escape)))
    assert(escFlushed.status == RawDecoderStatus.Ready)

    // finish delivers Key.Eof and transitions permanently to Finished; subsequent calls are no-ops
    val fin = driver.finish(escFlushed.app)
    assert(fin.events == Vector(Event.Press(Key.Eof)))
    assert(fin.app.stopped)
    assert(fin.status == RawDecoderStatus.Finished)

    val afterFin = driver.feed("abc", fin.app)
    assert(afterFin.events.isEmpty && afterFin.status == RawDecoderStatus.Finished)
    val finAgain = driver.finish(fin.app)
    assert(finAgain.events.isEmpty && finAgain.status == RawDecoderStatus.Finished)
  }

  "JDev.harness R61 RawInputDriver preserves stream order across interleaved feedUtf8/feed, flushes unclosed paste and DrainingPaste on flushTimeout, and flushes trailing incomplete UTF-8 on finish" in {
    // 1. Interleaved partial UTF-8 ('東' = E6 9D B1) -> feed("X") -> feedUtf8(9D B1) MUST NOT reorder '東' after 'X'
    val d1 = RawInputDriver.create
    val a0 = draftApp()
    val cjkBytes = "東".getBytes(StandardCharsets.UTF_8)
    val f1 = d1.feedUtf8(IArray(cjkBytes(0)), a0)
    assert(f1.events.isEmpty)
    val f2 = d1.feed("X", f1.app)
    // Interrupted partial UTF-8 flushes replacement char BEFORE 'X' (never emits '東' later!)
    assert(f2.app.state._1.text.endsWith("X") && !f2.app.state._1.text.contains("東"))
    val f3 = d1.feedUtf8(IArray(cjkBytes(1), cjkBytes(2)), f2.app)
    assert(
      !f3.app.state._1.text.contains("東"),
      s"interleaved bytes must not reassemble '東': ${f3.app.state._1.text}"
    )

    // 2. flushTimeout flushes unclosed normal bracketed paste AND exits DrainingPaste cleanly
    val d2 = RawInputDriver.create
    val pHold = d2.feed("\u001b[200~unclosed", a0)
    assert(pHold.events.isEmpty)
    val pFlush = d2.flushTimeout(pHold.app)
    assert(pFlush.events == Vector(Event.Paste(PasteText.fromRaw("unclosed"))))
    assert(pFlush.status == RawDecoderStatus.Ready)

    val drainStart =
      d2.feed("\u001b[200~" + ("y" * (TerminalInput.maxPasteDrainChars + 16)), pFlush.app)
    assert(drainStart.status == RawDecoderStatus.DrainingPaste)
    val drainTimeout = d2.flushTimeout(drainStart.app)
    assert(drainTimeout.status == RawDecoderStatus.Ready)

    // 3. finish flushes trailing incomplete UTF-8 bytes as replacement before Key.Eof
    val d3 = RawInputDriver.create
    val partialTail = d3.feedUtf8(IArray(cjkBytes(0)), a0)
    assert(partialTail.events.isEmpty)
    val fin3 = d3.finish(partialTail.app)
    assert(fin3.events.contains(Event.Press(Key.Eof)))
    assert(fin3.events.exists {
      case Event.Press(Key.Text('\uFFFD')) => true
      case _ => false
    })
    assert(fin3.status == RawDecoderStatus.Finished && fin3.app.stopped)
  }
end RawInputDriverTest
