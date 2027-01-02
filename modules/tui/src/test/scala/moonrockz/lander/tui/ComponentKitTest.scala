package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class ComponentKitTest extends Test[Any]:
  private def screen[S, M](
      initial: S,
      update: (S, M) => Action[S],
      view: S => Ui[M],
      size: Viewport = Viewport(Columns(60), Rows(16)),
      shortcut: (S, Key) => Option[M] = (_: S, _: Key) => None,
      theme: Theme = Theme.dark
  ): TestApp[S, M] =
    TestApp(App(initial, update, view, _ => true, _ => View.empty, shortcut, theme), size)

  "JKit.forms JKit.feedback JKit.popover R43 R45 R46 opaque bounds reject raw Ints and axis swaps" in {
    assert(PositiveTicks.parse(0).isEmpty && PositiveTicks.parse(-3).isEmpty)
    val three = PositiveTicks.parse(3).getOrElse(fail("3 ticks"))
    assert(three.decrement.flatMap(_.decrement).flatMap(_.decrement).isEmpty)
    assert(ToastLimit.parse(0).isEmpty && ToastLimit.parse(9).isEmpty)
    assert(ToastLimit.parse(4).map(_.value).contains(4))
    assert(PopoverGap.parse(-1).isEmpty && PopoverGap.zero.cells == 0 && PopoverGap.one.cells == 1)
    assert(SpinnerFrame.parse(-1).isEmpty && SpinnerFrame.parse(0).contains(SpinnerFrame.zero))
    assert(ToastId.parse(0L).isEmpty && ToastId.parse(-1L).isEmpty && ToastId.parse(1L).isDefined)
    assert(OptionCount.parse(-1).isEmpty && OptionCount.parse(0).contains(OptionCount.zero))
    assert(FieldLabel.parse("   ").isEmpty && IssueMessage.parse("  ").isEmpty)
    assert(ValidationIssue.parse(None, " ", "msg").isEmpty)
    assert(ValidationIssue.parse(None, "Field", " ").isEmpty)
    // SelectState.move clamps without Int overflow
    val bigMove =
      SelectState
        .Open("JVM", Rows(1))
        .move(RowDelta(Int.MaxValue), OptionCount.of(Vector("a", "b", "c", "d")))
    assert(bigMove == SelectState.Open("JVM", Rows(3)))

    assert(!typeChecks("""val t: moonrockz.lander.tui.app.PositiveTicks = 3"""))
    assert(!typeChecks("""val l: moonrockz.lander.tui.app.ToastLimit = 3"""))
    assert(!typeChecks("""val f: moonrockz.lander.tui.app.SpinnerFrame = 0"""))
    assert(!typeChecks("""moonrockz.lander.tui.app.SpinnerFrame(-1)"""))
    assert(!typeChecks("""moonrockz.lander.tui.app.ToastId(-1L)"""))
    assert(!typeChecks("""val g: moonrockz.lander.tui.app.PopoverGap = 1"""))
    assert(
      !typeChecks(
        """moonrockz.lander.tui.app.SelectState.Open("JVM", moonrockz.lander.tui.Rows(1)).move(4, -1)"""
      )
    )
    assert(
      !typeChecks(
        """moonrockz.lander.tui.app.MultiSelectState[String]().move(moonrockz.lander.tui.Rows(1), -3)"""
      )
    )
    assert(!typeChecks("""
      val l = moonrockz.lander.tui.app.FieldLabel.parse("Host").get
      val m = moonrockz.lander.tui.app.IssueMessage.parse("Required").get
      moonrockz.lander.tui.app.ValidationIssue(None, m, l)
    """))
    assert(!typeChecks("""
      moonrockz.lander.tui.app.Kit.field("Host", moonrockz.lander.tui.app.View.text("x"), Some("err"), Some("hint"))
    """))
    assert(!typeChecks("""
      moonrockz.lander.tui.app.PopoverGeometry.place(
        moonrockz.lander.tui.app.Rect.empty,
        moonrockz.lander.tui.Viewport(moonrockz.lander.tui.Columns(10), moonrockz.lander.tui.Rows(3)),
        moonrockz.lander.tui.Viewport(moonrockz.lander.tui.Columns(40), moonrockz.lander.tui.Rows(20)),
        moonrockz.lander.tui.app.Placement.RightStart,
        moonrockz.lander.tui.Rows(1)
      )
    """))
    assert(
      !typeChecks(
        """new moonrockz.lander.tui.app.ToastStack(Vector.empty, moonrockz.lander.tui.app.ToastLimit.default, 1L)"""
      )
    )
  }

  "JKit.forms R43 checkbox, toggle, vertical/horizontal radioGroup and atomic multiSelect" in {
    final case class Model(
        check: CheckState = CheckState.Unchecked,
        sw: ToggleState = ToggleState.Off,
        radioV: String = "Beta",
        radioH: String = "Madrid",
        multi: MultiSelectState[String] = MultiSelectState()
    )
    enum Msg:
      case Check(next: CheckState)
      case Switch(next: ToggleState)
      case RadioV(next: String)
      case RadioH(next: String)
      case Multi(next: MultiSelectState[String])

    val vOpts = Vector("Alpha", "Beta", "Gamma")
    val hOpts = Vector("東京", "Estación", "Madrid")
    val mOpts = Vector("Logging", "Config", "Actors", "TUI")

    val app = screen[Model, Msg](
      Model(),
      (s, m) =>
        m match
          case Msg.Check(n) => Action.Continue(s.copy(check = n))
          case Msg.Switch(n) => Action.Continue(s.copy(sw = n))
          case Msg.RadioV(n) => Action.Continue(s.copy(radioV = n))
          case Msg.RadioH(n) => Action.Continue(s.copy(radioH = n))
          case Msg.Multi(n) => Action.Continue(s.copy(multi = n))
      ,
      m =>
        Ui.vstack()(
          Kit.checkbox(Id("chk"), "Verify TLS", m.check)(Msg.Check.apply),
          Kit.toggle(Id("tog"), "JSONL logs", m.sw)(Msg.Switch.apply),
          Kit.radioGroup(Id("rv"), vOpts, m.radioV, Orientation.Vertical)(
            identity,
            Msg.RadioV.apply
          ),
          Kit
            .radioGroup(Id("rh"), hOpts, m.radioH, Orientation.Horizontal)(
              identity,
              Msg.RadioH.apply
            )
            .width(Columns(20)),
          Kit.multiSelect(Id("ms"), mOpts, m.multi)(identity, Msg.Multi.apply)
        ),
      Viewport(Columns(32), Rows(14))
    )

    // Checkbox & Toggle via keyboard and mouse
    val s1 = app.press(Key.Text(' '))
    assert(s1.state.check == CheckState.Checked)
    val togRect = s1.regionOf(Id("tog")).getOrElse(fail("tog rect"))
    val s2 = s1.click(togRect.origin)
    assert(s2.state.sw == ToggleState.On && s2.focus.contains(Id("tog")))
    assert(s2.press(Key.Left).state.sw == ToggleState.Off)
    assert(s2.press(Key.Left).press(Key.Right).state.sw == ToggleState.On)

    // Vertical radioGroup click + wheel
    val rvRect = s2.regionOf(Id("rv")).getOrElse(fail("rv rect"))
    val s3 = s2.click(Point(rvRect.x, Rows(rvRect.y.count + 2)))
    assert(s3.state.radioV == "Gamma")
    assert(s3.wheel(WheelDirection.Up, rvRect.origin).state.radioV == "Beta")

    // Narrow horizontal radioGroup scrolled to "Madrid": clicking cue column 0 ignores off-screen options,
    // while clicking visible "Estación" selects it accurately; inactive cue uses Tone.Normal (not Tone.Active)
    val rhRect = s3.regionOf(Id("rh")).getOrElse(fail("rh rect"))
    val rhCueSpan = s3.snapshot.frame.lines(rhRect.y.count).spans.head
    assert(rhCueSpan.style == Theme.dark(Tone.Normal), s"inactive cue had style ${rhCueSpan.style}")
    val clickedCue = s3.click(rhRect.origin)
    assert(
      clickedCue.state.radioH == "Madrid",
      s"cue click leaked off-screen selection: ${clickedCue.state.radioH}"
    )
    val s4 = s3.click(Point(Columns(rhRect.x.count + 3), rhRect.y))
    assert(s4.state.radioH == "Estación", s"got ${s4.state.radioH} from:\n${s3.text}")

    // Atomic multiSelect click: clicking row 2 ("Actors") moves cursor to 2 AND toggles "Actors",
    // so pressing Space immediately toggles "Actors" back off (not row 0 "Logging")!
    val msRect = s4.regionOf(Id("ms")).getOrElse(fail("ms rect"))
    val s5 = s4.click(Point(msRect.x, Rows(msRect.y.count + 2)))
    assert(s5.state.multi.cursor == Rows(2) && s5.state.multi.selected == Set("Actors"))
    val s6 = s5.press(Key.Text(' '))
    assert(s6.state.multi.cursor == Rows(2) && s6.state.multi.selected.isEmpty)

    // Empty options and missing selection never crash
    val emptyApp = screen[String, String](
      "missing",
      (_, m) => Action.Continue(m),
      sel =>
        Ui.vstack()(
          Kit.radioGroup(Id("er"), Vector.empty[String], sel)(identity, identity),
          Kit.radioGroup(Id("mr"), Vector("one", "two"), sel)(identity, identity),
          Kit.multiSelect(Id("em"), Vector.empty[String], MultiSelectState[String]())(
            identity,
            _ => sel
          )
        ),
      Viewport(Columns(24), Rows(6))
    )
    assert(emptyApp.text.contains("No options"))
    assert(emptyApp.press(Key.Down).state == "one")
  }

  "JKit.forms R43 non-modal textField, masked passwordField, click-to-caret, boundary keys and scoped validationSummary" in {
    final case class FormState(
        host: Input = Input(""),
        secret: Input = Input("東京🚀"),
        scroll: ScrollState = ScrollState(),
        issueCursor: Rows = Rows(0),
        leaked: Vector[String] = Vector.empty
    )
    enum Msg:
      case EditHost(next: Input)
      case EditSecret(next: Input)
      case Scroll(next: ScrollState)
      case MoveIssue(row: Rows)
      case Jump(target: Id)
      case Leaked(name: String)

    val scopeId = Id("form")
    val hostRuntimeId = scopeId / Id("host")
    val secretRuntimeId = scopeId / Id("secret")

    def issuesFor(s: FormState): Vector[ValidationIssue] =
      val out = Vector.newBuilder[ValidationIssue]
      if s.host.text.trim.isEmpty then
        ValidationIssue.parse(Some(hostRuntimeId), "Host", "Host is required").foreach(out += _)
      if s.secret.size < 4 then
        ValidationIssue
          .parse(Some(secretRuntimeId), "Token", "Token needs 4+ chars")
          .foreach(out += _)
      out.result()

    val app = screen[FormState, Msg](
      FormState(),
      (s, m) =>
        m match
          case Msg.EditHost(n) => Action.Continue(s.copy(host = n))
          case Msg.EditSecret(n) => Action.Continue(s.copy(secret = n))
          case Msg.Scroll(sc) => Action.Continue(s.copy(scroll = sc))
          case Msg.MoveIssue(r) => Action.Continue(s.copy(issueCursor = r))
          case Msg.Jump(id) => Action.Focus(s, id)
          case Msg.Leaked(lbl) => Action.Continue(s.copy(leaked = s.leaked :+ lbl))
      ,
      s =>
        val issues = issuesFor(s)
        val content = Ui
          .vstack(gap = Rows(1))(
            Kit.validationSummary(Id("val"), issues, s.issueCursor)(
              Msg.MoveIssue.apply,
              Msg.Jump.apply
            ),
            Ui.text("spacer-1"),
            Ui.text("spacer-2"),
            Ui.text("spacer-3"),
            Ui.text("spacer-4"),
            Kit.field(
              "Host",
              Kit.textField(Id("host"), s.host, "api.moonrockz.io")(Msg.EditHost.apply),
              if s.host.text.trim.isEmpty then FieldNote.Error("Host is required")
              else FieldNote.None
            ),
            Kit.field(
              "API Token",
              Kit.passwordField(Id("secret"), s.secret, "enter secret")(Msg.EditSecret.apply)
            )
          )
          .scope(scopeId)
        Kit
          .scroll(Id("sc"), s.scroll)(content)(Msg.Scroll.apply)
          .shortcuts(Shortcut(Key.Backspace, "LeakBS", Msg.Leaked("bs")))
      ,
      Viewport(Columns(34), Rows(8)),
      shortcut = (_, k) =>
        k match
          case Key.Text('q') => Some(Msg.Leaked("quit"))
          case Key.Backspace => Some(Msg.Leaked("global-bs"))
          case _ => None
    )

    // 1. Validation summary starts focused at top; pressing Enter jumps focus to off-screen scoped host field & auto-scrolls it into view!
    assert(app.focus.contains(scopeId / Id("val")))
    val jumpedHost = app.press(Key.Enter)
    assert(jumpedHost.focus.contains(hostRuntimeId))
    assert(jumpedHost.state.scroll.offset.y.count > 0)
    assert(jumpedHost.text.contains("|api.moonrockz.io"))

    // 2. Boundary Backspace and Left on EMPTY textField do NOT leak to View.shortcuts or app.shortcut; typing 'q' edits without quitting
    val afterBoundary =
      jumpedHost.press(Key.Backspace).press(Key.Left).press(Key.Text('q')).paste("ok\u001b[31m\n")
    assert(afterBoundary.state.leaked.isEmpty)
    assert(afterBoundary.state.host.text == "qok?[31m")

    // 3. Tab moves non-modally to passwordField; cleartext "東京🚀" NEVER renders; masked "•••" renders instead
    val onSecret = afterBoundary.press(Key.Tab)
    assert(onSecret.focus.contains(secretRuntimeId))
    assert(!onSecret.text.contains("東京") && !onSecret.text.contains("🚀"))
    assert(onSecret.text.contains("•••|"))

    // 4. Scrolled plain textField and wide-Unicode masked passwordField click-to-caret placement
    val longDraft = Input("abcdefghijklmnop")
    val movedPlain = longDraft.moveToColumn(Columns(2), Columns(10), Focus.Active, InputMask.Plain)
    assert(movedPlain.edit(Key.Text('X')).text == "abcdefghiXjklmnop")

    val maskedDraft = Input("東京🚀")
    val movedMasked =
      maskedDraft.moveToColumn(Columns(1), Columns(10), Focus.Active, InputMask.Masked)
    assert(movedMasked.edit(Key.Text('!')).text == "東!京🚀")
    val movedInactive =
      maskedDraft.moveToColumn(Columns(2), Columns(10), Focus.Inactive, InputMask.Masked)
    assert(movedInactive.edit(Key.Text('!')).text == "東京!🚀")

    // 5. Valid form renders 0-row validation summary; inactive textField cue uses Tone.Normal
    val valid = onSecret.press(Key.Text('!'))
    assert(issuesFor(valid.state).isEmpty)
    assert(!valid.text.contains("Validation"))
    val inactiveHostRect = valid.regionOf(hostRuntimeId).getOrElse(fail("host rect"))
    val hostCueStyle = valid.snapshot.frame.lines(inactiveHostRect.y.count).spans.head.style
    assert(hostCueStyle == Theme.dark(Tone.Normal), s"inactive textField cue style: $hostCueStyle")
  }

  "JKit.forms JKit.popover R43 R46 Kit.select and View.popover flip, clamp, preserve 0x0 modal isolation, respect Workspace.deck and hide withHints globals" in {
    final case class S(
        scroll: ScrollState = ScrollState(),
        sel: SelectState[String] = SelectState.Closed("JVM"),
        popOpen: Boolean = false,
        quitAttempts: Int = 0
    )
    enum Msg:
      case Scroll(next: ScrollState)
      case Sel(next: SelectState[String])
      case TogglePop(open: Boolean)
      case QuitAttempt

    val runtimes = Vector("JVM", "Scala.js", "Scala Native", "WASM")
    val app = screen[S, Msg](
      S(),
      (s, m) =>
        m match
          case Msg.Scroll(sc) => Action.Continue(s.copy(scroll = sc))
          case Msg.Sel(nx) => Action.Continue(s.copy(sel = nx))
          case Msg.TogglePop(o) => Action.Continue(s.copy(popOpen = o))
          case Msg.QuitAttempt => Action.Continue(s.copy(quitAttempts = s.quitAttempts + 1))
      ,
      s =>
        val body = Ui.vstack()(
          Ui.text("line-0"),
          Ui.text("line-1"),
          Ui.text("line-2"),
          Ui.text("line-3"),
          Ui.text("line-4"),
          Ui.text("line-5"),
          Ui.text("line-6"),
          Kit.select(Id("rt"), runtimes, s.sel)(identity, Msg.Sel.apply),
          Kit.button(Id("help"), "Help", Msg.TogglePop(true)).anchor(Id("help")),
          Ui.text("line-9"),
          Ui.text("line-10"),
          Ui.text("line-11")
        )
        val scrolled = Kit.scroll(Id("sc"), s.scroll)(body)(Msg.Scroll.apply).scope(Id("pane"))
        val withPop =
          if !s.popOpen then scrolled
          else
            scrolled.popover(
              Id("pane") / Id("help"),
              Kit
                .dialog(
                  Id("pop"),
                  "Help",
                  View.line("Anchored help"),
                  Msg.TogglePop(false),
                  Msg.TogglePop(false)
                ),
              Viewport(Columns(24), Rows(4)),
              Placement.BelowStart,
              Some(Msg.TogglePop(false))
            )
        withPop.withHints(Shortcut(Key.Text('q'), "Quit", Msg.QuitAttempt))
      ,
      Viewport(Columns(40), Rows(10)),
      shortcut = (_, k) => Option.when(k == Key.Text('q'))(Msg.QuitAttempt)
    )

    // 1. Closed Kit.select lets mouse wheel bubble to enclosing Kit.scroll
    assert(app.text.contains("q Quit"))
    val wheeled = app.wheel(WheelDirection.Down, Columns(4), Rows(2))
    assert(wheeled.state.scroll.offset.y == Rows(3))

    // 2. Open Kit.select near bottom of scrolled viewport: floats unclipped, flips above, hides 'q Quit' global hint
    val opened = app.press(Key.Enter)
    assert(opened.state.sel.isOpen)
    assert(opened.text.contains("Scala Native"))
    assert(!opened.text.contains("q Quit"))

    // 3. Resizing open Kit.select inside Kit.scroll to 0x0 preserves modal trap (pressing 'q' does NOT leak!)
    val atZero = opened.resize(Viewport(Columns(0), Rows(0))).press(Key.Text('q'))
    assert(atZero.state.quitAttempts == 0)
    val restored = atZero.resize(Viewport(Columns(40), Rows(10)))
    assert(restored.state.sel.isOpen)

    // 4. Navigate and commit via keyboard; also verify Escape cancel restores previous value & trigger focus
    val committed = restored.press(Key.Down).press(Key.Down).press(Key.Enter)
    assert(committed.state.sel == SelectState.Closed("Scala Native"))
    assert(committed.focus.contains(Id("pane") / Id("rt")))

    val cancelled = committed.press(Key.Enter).press(Key.Up).press(Key.Escape)
    assert(cancelled.state.sel == SelectState.Closed("Scala Native"))
    assert(cancelled.focus.contains(Id("pane") / Id("rt")))

    // 5. Anchored View.popover inside Kit.scroll flips above near bottom, absorbs border click, dismisses on exterior click
    val onHelp = cancelled.press(Key.Tab)
    assert(onHelp.focus.contains(Id("pane") / Id("help")))
    val helpRect = onHelp.regionOf(Id("pane") / Id("help")).getOrElse(fail("help rect"))
    val popOpen = onHelp.press(Key.Enter)
    assert(popOpen.state.popOpen && popOpen.text.contains("Anchored help"))
    val popRect = popOpen.regionOf(Id("pop")).getOrElse(fail("pop rect"))
    assert(
      popRect.y.count < helpRect.y.count,
      s"expected flip above helpRect=$helpRect, got popRect=$popRect"
    )
    // Clicking the popover border (1 row above popRect.y) is shielded and keeps popover open
    val borderClick = popOpen.click(Columns(popRect.x.count), Rows((popRect.y.count - 1).max(0)))
    assert(borderClick.state.popOpen)
    // Clicking far top-right exterior dismisses via backdrop and restores focus to help button
    val dismissed = borderClick.click(Columns(39), Rows(0))
    assert(!dismissed.state.popOpen && dismissed.focus.contains(Id("pane") / Id("help")))

    // 6. Workspace.deck hidden-pane anchor falls back cleanly to centered placement;
    //    Action.Focus switching panes while opening a popover anchors to the newly focused pane!
    val deckPop = screen[Boolean, Boolean](
      true,
      (_, m) => Action.Continue(m),
      open =>
        val ws = Workspace(
          Vector(Kit.button(Id("p0"), "Pane 0", false).panel("P0")),
          Kit.button(Id("p1"), "Pane 1", false).panel("P1"),
          mode = Workspace.Mode.Zoom
        )
        if !open then ws
        else
          ws.popover(
            Id("p1"), // hidden while p0 is focused!
            Kit.dialog(Id("dp"), "Centered", View.line("Fallback"), false, false),
            Viewport(Columns(16), Rows(4)),
            Placement.BelowStart,
            Some(false)
          )
      ,
      Viewport(Columns(40), Rows(12))
    )
    val dpRect = deckPop.regionOf(Id("dp")).getOrElse(fail("centered fallback rect"))
    // Centered 16x4 inside 40x12 -> box at x=12, y=4; dialog inner control at x=13, y=5
    assert(dpRect.x == Columns(13) && dpRect.y == Rows(5), s"unexpected rect $dpRect")

    val jumpPop = screen[Boolean, Boolean](
      false,
      (_, open) => if open then Action.Focus(true, Id("p1")) else Action.Continue(false),
      open =>
        val ws = Workspace(
          Vector(Ui.vstack()(Kit.button(Id("p0"), "Pane 0", true)).panel("P0")),
          Ui.vstack()(Kit.button(Id("p1"), "Pane 1", false).anchor(Id("p1"))).panel("P1"),
          mode = Workspace.Mode.Zoom
        )
        if !open then ws
        else
          ws.popover(
            Id("p1"),
            Kit.dialog(Id("jp"), "Anchored", View.line("On P1"), false, false),
            Viewport(Columns(16), Rows(4)),
            Placement.BelowStart,
            Some(false)
          )
      ,
      Viewport(Columns(40), Rows(12))
    )
    val openedJump = jumpPop.press(Key.Enter)
    val jpRect = openedJump.regionOf(Id("jp")).getOrElse(fail("anchored jump rect"))
    // p1 sits at (1, 1) inside panel P1 -> popover places below at y=2 (inner y=3), NOT centered (x=13, y=5)
    assert(
      jpRect.x == Columns(2) && jpRect.y == Rows(3),
      s"expected anchored below p1, got $jpRect"
    )

    // 7. Duplicate non-interactive .anchor(Id("dup")) falls back to centered; control(id).anchor(id) does NOT self-conflict
    val dupAnchor = screen[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ =>
        Ui.row(Ui.text("A").anchor(Id("dup")), Ui.text("B").anchor(Id("dup")))
          .popover(Id("dup"), Kit.button(Id("pb"), "Pop", ()), Viewport(Columns(10), Rows(1))),
      Viewport(Columns(30), Rows(5))
    )
    val dupRect = dupAnchor.regionOf(Id("pb")).getOrElse(fail("dup popover rect"))
    assert(dupRect.x == Columns(10) && dupRect.y == Rows(2), s"expected centered, got $dupRect")

    // 8. Out-of-bounds SelectState.Open, empty options and ZWJ emoji width stay safe
    val oob = screen[SelectState[String], SelectState[String]](
      SelectState.Open("JVM", Rows(999)),
      (_, next) => Action.Continue(next),
      st => Kit.select(Id("s"), Vector("JVM", "JS"), st)(identity, identity),
      Viewport(Columns(24), Rows(8))
    )
    assert(oob.press(Key.Enter).state == SelectState.Closed("JS"))
    val emptySel = SelectState.Closed("None").open(Vector.empty[String])
    assert(!emptySel.isOpen)
    val zwjMeasure = Kit
      .select(Id("zwj"), Vector.empty[String], SelectState.Closed("👨\u200d👩\u200d👧\u200d👦"))(
        identity,
        identity
      )
      .measure(Viewport(Columns(40), Rows(4)))
    assert(zwjMeasure.columns == Columns(10), s"expected display width 2+8=10, got $zwjMeasure")
  }

  "JKit.chrome R44 cards measure wrapped paragraphs in scroll, preserve narrow footers, emptyState centers button, statusBar never overlaps" in {
    final case class CardState(scroll: ScrollState = ScrollState(), hits: Int = 0)
    enum Msg:
      case Scroll(next: ScrollState)
      case Hit

    // 1. Wrapped paragraph + footer button inside Kit.card inside short (Rows(4)) Kit.scroll reaches BOTH final line and clickable footer
    val cardScroll = screen[CardState, Msg](
      CardState(),
      (s, m) =>
        m match
          case Msg.Scroll(sc) => Action.Continue(s.copy(scroll = sc))
          case Msg.Hit => Action.Continue(s.copy(hits = s.hits + 1))
      ,
      s =>
        val card = Kit.card(
          Some("Telemetry"),
          Some(Line.plain(" LIVE ", Tone.Success)),
          Some(Kit.button(Id("save"), "Save", Msg.Hit))
        )(
          Ui.paragraph(
            "One two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen FINAL_WORD.",
            Wrap.Word
          )
        )
        Kit.scroll(Id("sc"), s.scroll)(card.fitHeight)(Msg.Scroll.apply)
      ,
      Viewport(Columns(24), Rows(4))
    )
    val atEnd = cardScroll.press(Key.PageDown).press(Key.PageDown).press(Key.PageDown)
    assert(atEnd.text.contains("FINAL_WORD") && atEnd.text.contains("Save"), atEnd.text)
    val saveRect = atEnd.regionOf(Id("save")).getOrElse(fail("card footer Save rect"))
    assert(atEnd.click(saveRect.origin).state.hits == 1)

    // Narrow < 5x3 card preserves footer button
    val narrowCard = screen[Int, Int](
      0,
      (s, n) => Action.Continue(s + n),
      _ => Kit.card(Some("T"), None, Some(Kit.button(Id("f"), "Ok", 1)))(Ui.text("body")),
      Viewport(Columns(4), Rows(2))
    )
    assert(narrowCard.focus.contains(Id("f")) && narrowCard.press(Key.Enter).state == 1)

    // 2. Kit.emptyState centers title, detail and clickable Kit.button horizontally in 80-col viewport
    val empty = screen[Int, Int](
      0,
      (s, n) => Action.Continue(s + n),
      _ =>
        Kit.emptyState(
          "No matching settings",
          "Clear your filter to restore all sections.",
          Some(Kit.button(Id("reset"), "Reset filter", 1))
        ),
      Viewport(Columns(80), Rows(16))
    )
    val btnRect = empty.regionOf(Id("reset")).getOrElse(fail("reset button rect"))
    assert(btnRect.x.count > 20 && btnRect.y.count > 3, s"button not centered: $btnRect")
    assert(empty.click(btnRect.origin).state == 1)

    // 3. Kit.statusBar never overlaps wide left/center/right segments
    val bar = screen[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ =>
        Kit.statusBar(
          Vector(Line.plain("L" * 38)),
          Vector(Line.plain("CENTER_10!")),
          Vector(Line.plain("R" * 5))
        ),
      Viewport(Columns(80), Rows(1))
    )
    val barText = bar.text
    assert(
      barText.contains("L" * 38) && barText.contains("CENTER_10!") && barText.contains("R" * 5)
    )
    assert(bar.snapshot.frame.lines.head.width == Columns(80))

    // 4. Kit.divider & Kit.verticalDivider
    val divs = screen[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ => Ui.hstack()(Kit.divider(Some("Net")).fillWidth(), Kit.verticalDivider),
      Viewport(Columns(20), Rows(2))
    )
    assert(divs.text.contains("Net"))
  }

  "JKit.feedback R45 spinners, dismissible alerts and non-modal toasts stay clickable above open Kit.select" in {
    // 1. Deterministic spinner glyphs & uniform 1-column width across every SpinnerStyle
    SpinnerStyle.values.foreach { style =>
      assert(style.frames.nonEmpty, style.toString)
      assert(
        style.frames.forall(g => Line.plain(g).width == Columns(1)),
        s"non-uniform glyph width in $style"
      )
    }
    var f = SpinnerFrame.zero
    val seen = Vector.fill(4) {
      val g = f.glyph(SpinnerStyle.Line)
      f = f.next
      g
    }
    assert(seen == Vector("-", "\\", "|", "/"))

    // 2. Dismissible alert works via keyboard and mouse
    val alertApp = screen[Boolean, Boolean](
      true,
      (_, m) => Action.Continue(m),
      open =>
        if !open then Ui.text("cleared")
        else
          Kit.alert(Id("close"), Severity.Warning, "Simulated", "Changes stay in memory.", false)
      ,
      Viewport(Columns(40), Rows(5))
    )
    assert(alertApp.text.contains("[WARN]") && alertApp.text.contains("Simulated"))
    assert(!alertApp.press(Key.Enter).state)
    val closeRect = alertApp.regionOf(Id("close")).getOrElse(fail("alert close rect"))
    assert(!alertApp.click(closeRect.origin).state)

    // 3. ToastStack: Sticky survives Expires flood, clear preserves monotonic ToastId
    val (s0, stickyId) =
      ToastStack.empty().push(Severity.Error, "Sticky fault", "", ToastLifetime.Sticky)
    val afterFlood = (1 to 20).foldLeft(s0) { (acc, i) =>
      acc.push(Severity.Info, s"Transient $i", "", ToastLifetime.Expires(PositiveTicks.one))._1
    }
    assert(afterFlood.items.exists(_.id == stickyId))
    assert(afterFlood.size == ToastStack.maxRetained)
    assert(afterFlood.visible.size == ToastLimit.default.value)
    val afterTick = afterFlood.tick
    assert(afterTick.items.map(_.id) == Vector(stickyId))
    val cleared = afterTick.clear
    val (_, postClearId) = cleared.push(Severity.Success, "Fresh")
    assert(postClearId.value > stickyId.value + 20L)

    // 4. View.withToasts is non-modal AND stays clickable above an open Kit.select!
    final case class TState(
        sel: SelectState[String] = SelectState.Open("JVM", Rows(0)),
        toasts: ToastStack,
        bgClicks: Int = 0
    )
    enum TMsg:
      case Sel(next: SelectState[String])
      case Dismiss(id: ToastId)
      case BgClick

    val (initToasts, tId) =
      ToastStack.empty().push(Severity.Success, "Saved", "Config updated", ToastLifetime.Sticky)
    val toastApp = screen[TState, TMsg](
      TState(SelectState.Open("JVM", Rows(0)), initToasts),
      (s, m) =>
        m match
          case TMsg.Sel(n) => Action.Continue(s.copy(sel = n))
          case TMsg.Dismiss(id) => Action.Continue(s.copy(toasts = s.toasts.dismiss(id)))
          case TMsg.BgClick => Action.Continue(s.copy(bgClicks = s.bgClicks + 1))
      ,
      s =>
        Ui.vstack()(
          Kit.select(Id("sel"), Vector("JVM", "JS"), s.sel)(identity, TMsg.Sel.apply),
          Kit.button(Id("bg"), "Background", TMsg.BgClick)
        ).withToasts(s.toasts, ToastCorner.TopRight, Some(TMsg.Dismiss.apply)),
      Viewport(Columns(60), Rows(12))
    )
    assert(toastApp.text.contains("Saved") && toastApp.text.contains("Select"))
    // Click top-right toast card while Kit.select is open -> dismisses toast, does NOT cancel select!
    val dismissedToast = toastApp.click(Columns(50), Rows(1))
    assert(dismissedToast.state.toasts.isEmpty && dismissedToast.state.sel.isOpen)

    // Now close select and verify non-modal toast leaves background button clickable
    val closedWithToast = toastApp.press(Key.Escape)
    assert(!closedWithToast.state.sel.isOpen && closedWithToast.state.toasts.nonEmpty)
    val bgRect = closedWithToast.regionOf(Id("bg")).getOrElse(fail("bg rect"))
    val clickedBg = closedWithToast.click(bgRect.origin)
    assert(clickedBg.state.bgClicks == 1 && clickedBg.state.toasts.items.map(_.id) == Vector(tId))

    // 5. Toasts inside View.overlay stay translated inside modal, inside Kit.scroll stay clipped to inner viewport,
    //    and inside Workspace.Mode.Zoom render for the active pane only
    val (ovToasts, _) = ToastStack.empty().push(Severity.Info, "OvToast", "")
    val ovApp = screen[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ =>
        Ui.text("background")
          .overlay(
            Ui.text("modal").withToasts(ovToasts, ToastCorner.TopLeft),
            Viewport(Columns(20), Rows(6))
          ),
      Viewport(Columns(40), Rows(12))
    )
    // Centered 20x6 in 40x12 starts at (10, 3) -> toast must NOT appear at row 0!
    assert(!ovApp.snapshot.frame.lines.head.text.contains("OvToast"))
    assert(ovApp.text.contains("OvToast"))

    val scrollToasts = screen[ScrollState, ScrollState](
      ScrollState(),
      (_, next) => Action.Continue(next),
      sc =>
        val tall = Ui
          .vstack()(Vector.fill(15)(Ui.text("row"))*)
          .withToasts(ovToasts, ToastCorner.BottomRight)
        Kit.scroll(Id("tsc"), sc)(tall)(identity)
      ,
      Viewport(Columns(30), Rows(6))
    )
    assert(scrollToasts.snapshot.frame.lines.size <= 6)
    assert(scrollToasts.text.contains("OvToast"))

    val zoomToasts = screen[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ =>
        Workspace(
          Vector(Kit.button(Id("zp0"), "P0", ()).withToasts(ovToasts, ToastCorner.TopRight)),
          Kit.button(Id("zp1"), "P1", ()),
          mode = Workspace.Mode.Zoom
        ),
      Viewport(Columns(40), Rows(8))
    )
    assert(zoomToasts.text.contains("OvToast"))
    assert(!zoomToasts.press(Key.Tab).text.contains("OvToast"))
  }
end ComponentKitTest

class ComponentKitLaws extends PropertyTest[Any]:
  override def numSamples = 180
  override def nonRandomSeed = 9421L

  "JKit.popover R46 PopoverGeometry.place stays strictly in viewport bounds across all 6 placements and Int.MaxValue anchors" -
    forAll(Gen.int, Gen.int) { (s1, s2) =>
      val vw = Math.floorMod(s1, 80)
      val vh = Math.floorMod(s1 >>> 7, 30)
      val dw = Math.floorMod(s2, 50)
      val dh = Math.floorMod(s2 >>> 6, 20)
      val extreme = (s1 & 31) == 0
      val ax = if extreme then Int.MaxValue - 5 else Math.floorMod(s2 >>> 12, (vw + 10).max(1))
      val ay = if extreme then Int.MaxValue - 5 else Math.floorMod(s2 >>> 18, (vh + 10).max(1))
      val aw = 1 + Math.floorMod(s1 >>> 14, 15)
      val ah = 1 + Math.floorMod(s1 >>> 18, 6)
      val gap = PopoverGap.parse(Math.floorMod(s1 >>> 22, 4)).getOrElse(PopoverGap.zero)
      val placement = Placement.fromOrdinal(Math.floorMod(s2 >>> 24, Placement.values.length))
      val anchor = Rect(Point(Columns(ax), Rows(ay)), Viewport(Columns(aw), Rows(ah)))
      val desired = Viewport(Columns(dw), Rows(dh))
      val viewport = Viewport(Columns(vw), Rows(vh))
      val placed = PopoverGeometry.place(anchor, desired, viewport, placement, gap)
      if vw == 0 || vh == 0 || dw == 0 || dh == 0 then assert(placed.isEmpty)
      else
        val w = dw.min(vw).toLong
        val h = dh.min(vh).toLong
        assert(placed.width.count.toLong == w && placed.height.count.toLong == h)
        assert(placed.x.count >= 0 && placed.y.count >= 0)
        assert(placed.x.count.toLong + w <= vw.toLong)
        assert(placed.y.count.toLong + h <= vh.toLong)
        if !extreme then
          val g = gap.cells.toLong
          val ar = ax.toLong + aw.toLong
          val ab = ay.toLong + ah.toLong
          val spaceBelow = (vh.toLong - ab - g).max(0L)
          val spaceAbove = (ay.toLong - g).max(0L)
          val spaceRight = (vw.toLong - ar - g).max(0L)
          val spaceLeft = (ax.toLong - g).max(0L)
          placement match
            case Placement.BelowStart | Placement.BelowEnd =>
              if spaceBelow < h && spaceAbove >= h then
                assert(placed.y.count.toLong + h <= ay.toLong - g)
            case Placement.AboveStart | Placement.AboveEnd =>
              if spaceAbove < h && spaceBelow >= h then assert(placed.y.count.toLong >= ab + g)
            case Placement.RightStart =>
              if spaceRight < w && spaceLeft >= w then
                assert(placed.x.count.toLong + w <= ax.toLong - g)
            case Placement.LeftStart =>
              if spaceLeft < w && spaceRight >= w then assert(placed.x.count.toLong >= ar + g)
        end if
      end if
    }

  "JKit.feedback R45 ToastStack preserves monotonic IDs, bounded size and Sticky survival" -
    forAll(Gen.int) { seed =>
      var s = seed
      val lim = ToastLimit.parse(1 + Math.floorMod(s, 8)).getOrElse(ToastLimit.default)
      var stack = ToastStack.empty(lim)
      var lastId = 0L
      var stickyIds = Set.empty[ToastId]
      var step = 0
      while step < 25 do
        s = s * 1664525 + 1013904223
        Math.floorMod(s, 5) match
          case 0 | 1 =>
            val isSticky = stickyIds.size < 3 && (s & 16) == 0
            val life =
              if isSticky then ToastLifetime.Sticky
              else
                ToastLifetime.Expires(
                  PositiveTicks.parse(1 + Math.floorMod(s >>> 5, 4)).getOrElse(PositiveTicks.one)
                )
            val sev = Severity.fromOrdinal(Math.floorMod(s >>> 8, Severity.values.length))
            val (next, id) = stack.push(sev, s"T$step", "", life)
            assert(id.value > lastId)
            lastId = id.value
            if isSticky then stickyIds += id
            stack = next
          case 2 =>
            stack = stack.tick
          case 3 =>
            stack.items.headOption.foreach { h =>
              stack = stack.dismiss(h.id)
              stickyIds -= h.id
            }
          case _ =>
            stack = stack.clear
            stickyIds = Set.empty
        end match
        assert(stack.size <= ToastStack.maxRetained)
        assert(stack.visible.size <= lim.value)
        assert(stickyIds.forall(id => stack.items.exists(_.id == id)))
        step += 1
      end while
      succeed
    }

  "JKit.chrome R44 Kit.statusBar never overflows and preserves exact line width down to 1x1" -
    forAll(Gen.int, Gen.int) { (s1, s2) =>
      val w = 1 + Math.floorMod(s1, 90)
      val lw = Math.floorMod(s2, 45)
      val cw = Math.floorMod(s2 >>> 6, 30)
      val rw = Math.floorMod(s2 >>> 12, 45)
      val bar = Kit.statusBar(
        Option.when(lw > 0)(Line.plain("L" * lw)).toVector,
        Option.when(cw > 0)(Line.plain("C" * cw)).toVector,
        Option.when(rw > 0)(Line.plain("R" * rw)).toVector
      )
      val frame = TestApp(
        App[Unit, Unit]((), (_, _) => Action.Continue(()), _ => bar, _ => true, _ => View.empty),
        Viewport(Columns(w), Rows(1))
      ).snapshot.frame
      assert(frame.lines.size == 1 && frame.lines.head.width.count == w)
    }

  "JKit.feedback R45 View.withToasts stays strictly inside viewport across all 4 corners from 1x1 to 80x24" -
    forAll(Gen.int, Gen.int) { (s1, s2) =>
      val w = 1 + Math.floorMod(s1, 80)
      val h = 1 + Math.floorMod(s1 >>> 7, 24)
      val corner = ToastCorner.fromOrdinal(Math.floorMod(s2, ToastCorner.values.length))
      val count = 1 + Math.floorMod(s2 >>> 3, 4)
      val stack = (1 to count).foldLeft(ToastStack.empty()) { (acc, i) =>
        acc.push(Severity.Info, s"Event $i", "detail line")._1
      }
      val app = TestApp(
        App[Unit, Unit](
          (),
          (_, _) => Action.Continue(()),
          _ => Ui.text("base").withToasts(stack, corner, Some(_ => ())),
          _ => true,
          _ => View.empty
        ),
        Viewport(Columns(w), Rows(h))
      )
      assert(app.snapshot.frame.lines.size <= h)
      assert(app.snapshot.frame.lines.forall(_.width.count <= w))
    }

  "JKit.forms R43 SelectState and MultiSelectState stay clamped across arbitrary transitions" -
    forAll(Gen.int) { seed =>
      val n = Math.floorMod(seed, 7)
      val opts = Vector.tabulate(n)(i => s"opt-$i")
      var sel: SelectState[String] = SelectState.Closed("opt-0")
      var ms = MultiSelectState[String]()
      var s = seed
      var step = 0
      while step < 12 do
        s = s * 1664525 + 1013904223
        Math.floorMod(s, 5) match
          case 0 => sel = sel.open(opts)
          case 1 =>
            sel = sel.move(RowDelta(Math.floorMod(s >>> 4, 7) - 3), OptionCount.of(opts))
          case 2 => sel = sel.commit(opts)
          case 3 => sel = sel.cancel
          case _ =>
            ms = ms.toggleAt(Rows(Math.floorMod(s >>> 5, 10)), opts)
        if opts.isEmpty then assert(!sel.isOpen && ms.cursor == Rows(0))
        else
          sel match
            case SelectState.Open(_, hi) => assert(hi.count >= 0 && hi.count < opts.size)
            case SelectState.Closed(_) => ()
          assert(ms.cursor.count >= 0 && ms.cursor.count < opts.size)
        step += 1
      end while
      succeed
    }
end ComponentKitLaws
