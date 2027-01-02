package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class TestHarnessTest extends Test[Any]:
  private val idBtn = Id("inc-btn")

  "JDev.harness R61 VirtualClock opaque types reject invalid values and raw primitives" in {
    assert(VirtualMillis.parse(-1L).isEmpty && VirtualMillis.parse(0L).contains(VirtualMillis.zero))
    assert(DelayMillis.parse(-1L).isEmpty && DelayMillis.parse(0L).contains(DelayMillis.zero))
    assert(IntervalMillis.parse(0L).isEmpty && IntervalMillis.parse(-5L).isEmpty)
    assert(IntervalMillis.parse(1L).contains(IntervalMillis.one))
    assert(TimerId.parse(0L).isEmpty && TimerId.parse(1L).isDefined)
    assert(MaxFirings.parse(0).isEmpty && MaxFirings.parse(100_001).isEmpty)
    assert(MaxFirings.parse(1).isDefined && MaxFirings.parse(100_000).isDefined)
    assert(StepIndex.parse(-1).isEmpty && StepIndex.parse(0).contains(StepIndex.zero))

    assert(!typeChecks("val v: moonrockz.lander.tui.app.VirtualMillis = 0L"))
    assert(!typeChecks("val d: moonrockz.lander.tui.app.DelayMillis = 10L"))
    assert(!typeChecks("val i: moonrockz.lander.tui.app.IntervalMillis = 10L"))
    assert(!typeChecks("val t: moonrockz.lander.tui.app.TimerId = 1L"))
    assert(!typeChecks("val m: moonrockz.lander.tui.app.MaxFirings = 10"))
    assert(!typeChecks("val s: moonrockz.lander.tui.app.StepIndex = 0"))
  }

  "JDev.harness R61 VirtualClock fires one-shot, repeating, cancelled, simultaneous, capped, and Long.MaxValue-safe timers deterministically" in {
    val c0 = VirtualClock.zero[String]
    val (c1, id1) = c0.scheduleOnce(DelayMillis.parse(100L).get, "first-100")
    val (c2, id2) = c1.scheduleOnce(DelayMillis.parse(100L).get, "second-100")
    val (c3, idCancel) = c2.scheduleOnce(DelayMillis.parse(50L).get, "cancelled")
    val (c4, idRep) = c3.scheduleEvery(IntervalMillis.parse(40L).get, "tick")
    val c5 = c4.cancel(idCancel)

    assert(id1.value < id2.value && id2.value < idCancel.value && idCancel.value < idRep.value)
    assert(c5.nextDue.contains(VirtualMillis.parse(40L).get))

    // Advance by 120ms -> tick@40, tick@80, first-100@100, second-100@100, tick@120
    val (c6, msgs, status) = c5.advanceBy(DelayMillis.parse(120L).get)
    assert(status == AdvanceStatus.Completed)
    assert(c6.now == VirtualMillis.parse(120L).get)
    assert(msgs == Vector("tick", "tick", "first-100", "second-100", "tick"))

    // MaxFirings cap stops cleanly at last fired timestamp with AdvanceStatus.Capped
    val (cCap, cappedMsgs, capStatus) =
      c6.advanceBy(DelayMillis.parse(1000L).get, MaxFirings.parse(2).get)
    assert(capStatus == AdvanceStatus.Capped)
    assert(cappedMsgs == Vector("tick", "tick"))
    assert(cCap.now == VirtualMillis.parse(200L).get)

    // advanceToNext delivers all simultaneous timers sharing earliest dueAt in FIFO TimerId order
    val (s1, _) = VirtualClock.zero[String].scheduleOnce(DelayMillis.parse(25L).get, "a")
    val (s2, _) = s1.scheduleOnce(DelayMillis.parse(25L).get, "b")
    val (s3, _) = s2.scheduleOnce(DelayMillis.parse(50L).get, "c")
    val (s4, batch1) = s3.advanceToNext
    assert(s4.now == VirtualMillis.parse(25L).get && batch1 == Vector("a", "b"))
    val (s5, batch2) = s4.advanceToNext
    assert(s5.now == VirtualMillis.parse(50L).get && batch2 == Vector("c"))
    val (s6, batch3) = s5.advanceToNext
    assert(s6 == s5 && batch3.isEmpty)

    // Repeating timer near Long.MaxValue fires once at Long.MaxValue and does NOT loop
    val (nearEnd, _, st0) =
      VirtualClock.zero[String].advanceBy(DelayMillis.parse(Long.MaxValue - 5L).get)
    assert(st0 == AdvanceStatus.Completed && nearEnd.now.value == Long.MaxValue - 5L)
    val (withRep, _) = nearEnd.scheduleEvery(IntervalMillis.parse(10L).get, "edge")
    val (afterEdge, edgeMsgs, edgeStatus) =
      withRep.advanceBy(DelayMillis.parse(100L).get, MaxFirings.parse(50).get)
    assert(edgeStatus == AdvanceStatus.Completed)
    assert(edgeMsgs == Vector("edge"))
    assert(afterEdge.pending.isEmpty)
  }

  "JDev.harness R61 TestHarness runs scripted keys, mouse, timers, and grow/shrink/1x1 resizes with clean audits and CellDiff equivalence" in {
    final case class Counter(value: Int, note: String)
    enum Msg:
      case Inc(by: Int)
      case SetNote(text: String)

    val app = App[Counter, Msg](
      Counter(0, "ready"),
      (s, m) =>
        m match
          case Msg.Inc(by) => Action.Continue(s.copy(value = s.value + by))
          case Msg.SetNote(t) => Action.Continue(s.copy(note = t))
      ,
      s =>
        Ui.column(
          Ui.text(s"Count: ${s.value} (${s.note})"),
          Kit.button(idBtn, "Add", Msg.Inc(1))
        ).panel("Harness"),
      _ => false,
      _ => View.empty
    )

    val h0 = TestHarness.start(app, Viewport(Columns(32), Rows(6)))
    val btnOrigin = h0.app.regionOf(idBtn).get.origin
    val h1 = h0.run(
      Vector(
        ScriptStep.Press(Key.Enter),
        ScriptStep.Click(btnOrigin),
        ScriptStep.ScheduleEvery(IntervalMillis.parse(50L).get, Msg.Inc(10)),
        ScriptStep.Advance(DelayMillis.parse(120L).get),
        ScriptStep.Resize(Viewport(Columns(16), Rows(4))),
        ScriptStep.TickNext,
        ScriptStep.Resize(Viewport(Columns(1), Rows(1))),
        ScriptStep.Resize(Viewport(Columns(44), Rows(8))),
        ScriptStep.Send(Msg.SetNote("東京🚀"))
      )
    )

    assert(h1.app.state == Counter(32, "東京🚀"))
    assert(h1.history.size == 9)
    assert(h1.history.zipWithIndex.forall { case (r, i) => r.index.value == i })
    assert(h1.history(3).advanceStatus.contains(AdvanceStatus.Completed))
    assert(h1.history(5).advanceStatus.contains(AdvanceStatus.Completed))
    assert(h1.allAuditsClean)
    assert(h1.verifyCellDiffEquivalence)

    val golden = h1.captureGolden(GoldenMode.Styled, ThemeTag.parse("dark"))
    assert(golden.viewport == Viewport(Columns(44), Rows(8)))
    assert(GoldenCodec.encode(golden).flatMap(GoldenCodec.decode) == Right(golden))

    // TestHarness.fromTestApp and remaining ScriptSteps: Paste, MoveTo, Wheel, Drag, CancelTimer
    final case class FullModel(draft: Input, scroll: ScrollState, ticks: Int)
    enum FMsg:
      case Edit(d: Input)
      case Scroll(s: ScrollState)
      case Tick
    val idField = Id("f-field")
    val idScroll = Id("f-scroll")
    val fullApp = TestApp(
      App[FullModel, FMsg](
        FullModel(Input(""), ScrollState(), 0),
        (st, m) =>
          m match
            case FMsg.Edit(d) => Action.Continue(st.copy(draft = d))
            case FMsg.Scroll(sc) => Action.Continue(st.copy(scroll = sc))
            case FMsg.Tick => Action.Continue(st.copy(ticks = st.ticks + 1))
        ,
        st =>
          Ui.column(
            Kit.textField(idField, st.draft)(FMsg.Edit.apply),
            Kit.scroll(idScroll, st.scroll)(
              Ui.column(Vector.tabulate(10)(i => Ui.text(s"row $i"))*)
            )(FMsg.Scroll.apply)
          ),
        _ => false,
        _ => View.empty
      ),
      Viewport(Columns(30), Rows(6))
    )
    val scrollOrigin = fullApp.regionOf(idScroll).get.origin
    val fh0 = TestHarness.fromTestApp(fullApp)
    val fh1 = fh0
      .step(ScriptStep.Paste("東京"))
      .step(ScriptStep.MoveTo(scrollOrigin))
      .step(ScriptStep.Wheel(WheelDirection.Down, scrollOrigin))
      .step(
        ScriptStep.Drag(scrollOrigin, Point(scrollOrigin.column, Rows(scrollOrigin.row.count + 1)))
      )
      .step(ScriptStep.ScheduleOnce(DelayMillis.parse(20L).get, FMsg.Tick))
    val tid = fh1.lastTimerId.get
    val fh2 = fh1
      .step(ScriptStep.CancelTimer(tid))
      .step(ScriptStep.Advance(DelayMillis.parse(50L).get))
    assert(fh2.app.state.draft.text == "東京")
    assert(fh2.app.state.scroll.offset.y.count > 0)
    assert(fh2.app.state.ticks == 0, "cancelled timer must not fire")
    assert(fh2.allAuditsClean)
    assert(fh2.verifyCellDiffEquivalence)
  }
end TestHarnessTest

class TestHarnessLaws extends PropertyTest[Any]:
  override def numSamples = 50
  override def nonRandomSeed = 6101L

  private val idAct = Id("act")

  "JDev.harness R61 arbitrary scripted key, timer, and resize sequences preserve CellDiff.Grid equivalence and monotonic VirtualClock time" -
    forAll(Gen.int) { seed =>
      var s = seed
      def nextInt(bound: Int): Int =
        s = s * 1664525 + 1013904223
        Math.floorMod(s, bound)

      val app = App[Int, Int](
        0,
        (st, delta) => Action.Continue(st + delta),
        st =>
          Ui.column(
            Ui.text(s"東京 val=$st"),
            Kit.button(idAct, s"Step $st", 1)
          ).panel("Prop"),
        _ => false,
        _ => View.empty
      )

      val initVp = Viewport(Columns(1 + nextInt(40)), Rows(1 + nextInt(12)))
      var harness = TestHarness.start(app, initVp)
      var prevNow = harness.clock.now.value

      val stepCount = 1 + nextInt(10)
      var k = 0
      while k < stepCount do
        val step: ScriptStep[Int] = nextInt(6) match
          case 0 => ScriptStep.Press(Key.Enter)
          case 1 => ScriptStep.ScheduleOnce(DelayMillis.parse(nextInt(50).toLong).get, 2)
          case 2 => ScriptStep.ScheduleEvery(IntervalMillis.parse(1L + nextInt(20).toLong).get, 3)
          case 3 =>
            ScriptStep.Advance(
              DelayMillis.parse(nextInt(80).toLong).get,
              MaxFirings.parse(1 + nextInt(20)).get
            )
          case 4 => ScriptStep.TickNext
          case _ =>
            ScriptStep.Resize(Viewport(Columns(1 + nextInt(45)), Rows(1 + nextInt(14))))
        harness = harness.step(step)
        assert(harness.clock.now.value >= prevNow)
        prevNow = harness.clock.now.value
        k += 1
      end while

      assert(harness.allAuditsClean)
      assert(harness.verifyCellDiffEquivalence)
    }
end TestHarnessLaws
