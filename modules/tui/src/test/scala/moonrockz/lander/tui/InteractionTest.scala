package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}
import scala.compiletime.testing.typeChecks

class InteractionTest extends Test[Any]:
  private def screen[S, M](
      initial: S,
      update: (S, M) => Action[S],
      view: S => Ui[M],
      size: Viewport = Viewport(Columns(40), Rows(12)),
      shortcut: (S, Key) => Option[M] = (_: S, _: Key) => None
  ): TestApp[S, M] =
    TestApp(App(initial, update, view, _ => true, _ => View.empty, shortcut), size)

  "JInteract.keys R37 canonical chord normalization, non-BMP rules, hints and encapsulation" in {
    // Redundant chords normalize to dedicated Key cases
    assert(Key.chord(ChordKey.Tab, ChordModifiers.Shift) == Key.BackTab)
    assert(Key.chord(ChordKey.Alpha(Letter.C), ChordModifiers.Ctrl) == Key.Interrupt)
    assert(Key.chord(ChordKey.Alpha(Letter.D), ChordModifiers.Ctrl) == Key.Eof)
    assert(Key.chord(ChordKey.Alpha(Letter.H), ChordModifiers.Ctrl) == Key.Backspace)
    assert(Key.chord(ChordKey.Alpha(Letter.I), ChordModifiers.Ctrl) == Key.Tab)
    assert(Key.chord(ChordKey.Alpha(Letter.J), ChordModifiers.Ctrl) == Key.Enter)
    assert(Key.chord(ChordKey.Alpha(Letter.M), ChordModifiers.Ctrl) == Key.Enter)
    assert(Key.chord(ChordKey.Alpha(Letter.A), ChordModifiers.Ctrl) == Key.Ctrl(Control.A))
    assert(Key.chord(ChordKey.Alpha(Letter.A), ChordModifiers.Shift) == Key.Text('A'))

    // Distinct chords keep exact modifiers, including Shift on symbols (e.g. Shift+Space)
    val spaceSym = KeySymbol.parse(' ').getOrElse(fail("space symbol"))
    val shiftSpace = Key.shift(ChordKey.Symbol(spaceSym))
    assert(shiftSpace != Key.Text(' '))
    shiftSpace match
      case Key.Chord(KeyChord(ChordKey.Symbol(s), ChordModifiers.Shift)) =>
        assert(s.value == ' ')
      case other => fail(s"unexpected Shift+Space: $other")

    val altF = Key.alt(ChordKey.Alpha(Letter.F))
    val altShiftF = Key.chord(ChordKey.Alpha(Letter.F), ChordModifiers.ShiftAlt)
    val ctrlRight = Key.ctrl(ChordKey.Right)
    assert(altF != altShiftF)
    assert(Shortcut(altF, "File", ()).hint.text == "Alt+F File")
    assert(Shortcut(altShiftF, "Find", ()).hint.text == "Alt+Shift+F Find")
    assert(Shortcut(ctrlRight, "Next", ()).hint.text == "Ctrl+Right Next")
    assert(Shortcut(Key.F10, "Quit", ()).hint.text == "F10 Quit")
    assert(Shortcut(Key.Insert, "Mark", ()).hint.text == "Insert Mark")

    // KeySymbol rejects ASCII letters and unsafe/combining chars
    assert(KeySymbol.parse('a').isEmpty && KeySymbol.parse('Z').isEmpty)
    assert(KeySymbol.parse('\u001b').isEmpty && KeySymbol.parse('\u0301').isEmpty)
    assert(KeySymbol.parse('/').map(_.value).contains('/'))

    // Key.text canonicalizes BMP vs non-BMP and rejects unsafe or multi-cluster inputs
    assert(Key.text("a").contains(Key.Text('a')))
    assert(Key.text("東").contains(Key.Text('東')))
    assert(Key.text("\u001b").isEmpty && Key.text("\u0301").isEmpty && Key.text("\ud83d").isEmpty)
    assert(Key.text("ab").isEmpty && Key.text("").isEmpty && Key.text(null).isEmpty)
    val rocket = Key.text("🚀").getOrElse(fail("rocket cluster"))
    rocket match
      case Key.Cluster(KeyCluster(g)) =>
        assert(g.value == "🚀" && g.width == Columns(2))
      case other => fail(s"expected Key.Cluster, got $other")
    assert(KeyCluster.parse("a").isEmpty)
    assert(KeyCluster.parse("e\u0301").map(_.value).contains("e\u0301"))

    // Unicode.isKeyCodePoint rejects orphan regional indicators, supplementary Hangul V, tags, ZWJ
    assert(Unicode.isKeyCodePoint(0x1f680)) // 🚀
    assert(Unicode.isKeyCodePoint(0x20bb7)) // 𠮷
    assert(!Unicode.isKeyCodePoint(0x1f1fa)) // orphan Regional Indicator U
    assert(!Unicode.isKeyCodePoint(0x16d63)) // supplementary Hangul V
    assert(!Unicode.isKeyCodePoint(0xe0041)) // Tag char
    assert(!Unicode.isKeyCodePoint(0x200d)) // ZWJ
    assert(!Unicode.isKeyCodePoint(0xd83d)) // surrogate

    // Encapsulation: callers outside app cannot bypass smart constructors
    assert(!typeChecks("""new moonrockz.lander.tui.app.KeyChord(
      moonrockz.lander.tui.app.ChordKey.Tab,
      moonrockz.lander.tui.app.ChordModifiers.Shift)"""))
    assert(!typeChecks("""new moonrockz.lander.tui.app.KeyCluster(
      moonrockz.lander.tui.PrintableCells.sanitize("a").clusters.head)"""))
    assert(!typeChecks("""val s: moonrockz.lander.tui.app.KeySymbol = 'a'"""))
    assert(!typeChecks("""new moonrockz.lander.tui.app.PasteText(Vector.empty)"""))
    assert(!typeChecks("""moonrockz.lander.tui.app.ChordModifiers.fromSgr(0)"""))
    assert(ChordModifiers.SgrCode.parse(0).isDefined)
    assert(ChordModifiers.SgrCode.parse(128).isEmpty)
    assert(ChordModifiers.SgrCode.parse(256).isEmpty)
    assert(ChordModifiers.SgrCode.parse(96).isEmpty)
  }

  "JInteract.keys R37 JInteract.paste R38 non-BMP clusters and hostile paste stay safe across editors" in {
    // PasteText null, empty, newline-only and trailing-newline handling
    assert(PasteText.fromRaw(null) == PasteText.empty)
    assert(PasteText.fromRaw("").isEmpty && PasteText.fromRaw("").singleLine.value == "")
    assert(PasteText.fromRaw("\n").isEmpty && PasteText.fromRaw("\n").singleLine.value == "")
    assert(PasteText.fromRaw("README.md\n").singleLine.value == "README.md")
    val hostile = PasteText.fromRaw("q\u001b[31m\r\n東京 🚀 \u202eok\n")
    assert(!hostile.text.contains('\u001b') && !hostile.text.contains('\u202e'))
    assert(hostile.singleLine.value == "q?[31m 東京 🚀 ?ok")

    // Non-BMP editing in Input
    val rocket = Key.text("🚀").getOrElse(fail("rocket"))
    val kanji = Key.text("𠮷").getOrElse(fail("kanji"))
    val edited = Input("a").edit(rocket).edit(kanji)
    assert(edited.text == "a🚀𠮷" && edited.caret == Columns(5))
    assert(edited.edit(Key.Left).caret == Columns(3))
    assert(
      edited.edit(Key.Backspace).text == "a🚀" && edited.edit(Key.Backspace).caret == Columns(3)
    )

    // Kit.input receives paste without quitting or submitting on embedded 'q' or '\n'
    enum Msg:
      case Edit(draft: Input)
      case Submit(value: String)
      case Dismiss
      case Quit
    val inputApp = screen[Input, Msg](
      Input("hi "),
      (s, m) =>
        m match
          case Msg.Edit(next) => Action.Continue(next)
          case Msg.Submit(v) => Action.Exit(Input(s"SUBMIT:$v"))
          case Msg.Dismiss => Action.Exit(Input("DISMISSED"))
          case Msg.Quit => Action.Exit(Input("QUIT"))
      ,
      draft => Kit.input(Id("draft"), draft)(Msg.Edit.apply, Msg.Submit.apply, Msg.Dismiss),
      shortcut = (_, k) => Option.when(k == Key.Text('q'))(Msg.Quit)
    )
    val afterPaste = inputApp.paste("q\u001b[31m\r\n🚀\n").press(rocket)
    assert(!afterPaste.stopped)
    assert(afterPaste.state.text == "hi q?[31m 🚀🚀")

    // Kit.palette accepts non-BMP cluster and paste without firing shortcuts or quitting
    val cmds = Vector(Kit.Command[Either[Kit.Search, String]]("Launch 🚀 rocket", Right("ok")))
    val palApp = screen[Either[Kit.Search, String], Either[Kit.Search, String]](
      Left(Kit.Search()),
      (_, m) =>
        m match
          case Left(search) => Action.Continue(Left(search))
          case Right(done) => Action.Exit(Right(done))
      ,
      s =>
        Kit.palette[Either[Kit.Search, String]](Id("pal"), cmds, s.left.getOrElse(Kit.Search()))(
          Left.apply,
          Right("dismiss")
        ),
      shortcut = (_, k) => Option.when(k == Key.Text('q'))(Right("quit"))
    )
    val palPasted = palApp.paste("🚀\n").press(Key.Enter)
    assert(palPasted.stopped && palPasted.state == Right("ok"))

    // Height-1 Kit.palette renders option row at y=0 and click activates it consistently
    val palTiny = screen[Either[Kit.Search, String], Either[Kit.Search, String]](
      Left(Kit.Search()),
      (_, m) =>
        m match
          case Left(search) => Action.Continue(Left(search))
          case Right(done) => Action.Exit(Right(done))
      ,
      s =>
        Kit.palette[Either[Kit.Search, String]](Id("pal"), cmds, s.left.getOrElse(Kit.Search()))(
          Left.apply,
          Right("dismiss")
        ),
      Viewport(Columns(24), Rows(1))
    )
    assert(palTiny.text.contains("Launch"))
    val palTinyClick = palTiny.click(Columns(2), Rows(0))
    assert(palTinyClick.stopped && palTinyClick.state == Right("ok"))

    // Grid cell editor accepts Key.Cluster and Event.Paste safely
    val gridModel = Grid(Vector("base"), (s: String) => s)(
      Grid.Field[String]("Name", identity, Columns(14)).editable((_, s) => Right(s))
    )
    val gridApp = screen[Grid[String, String], Grid[String, String]](
      gridModel,
      (_, g) => Action.Continue(g),
      g => Kit.grid(Id("g"), g)(identity, _ => g)
    )
    val gridEdited = gridApp.press(Key.Text('e')).press(rocket).paste("ok\n")
    assert(gridEdited.state.draft.map(_.text).contains("base🚀ok"))
  }

  "JInteract.mouse R39 hit testing, hover, conflict isolation, hidden deck exclusion and lost-release recovery" in {
    // Compile-time check: TestApp mouse helpers reject raw (Int, Int) and swapped (Rows, Columns)
    assert(!typeChecks("""
      val app: moonrockz.lander.tui.app.TestApp[Int, Int] = ???
      app.click(1, 2)
    """))
    assert(!typeChecks("""
      val app: moonrockz.lander.tui.app.TestApp[Int, Int] = ???
      app.click(moonrockz.lander.tui.Rows(1), moonrockz.lander.tui.Columns(2))
    """))

    // Duplicate IDs are suppressed for both keyboard and mouse clicks
    val dupApp = screen[Int, Int](
      0,
      (s, n) => Action.Continue(s + n),
      _ => Ui.row(Kit.button(Id("dup"), "A", 1), Kit.button(Id("dup"), "B", 2)),
      Viewport(Columns(30), Rows(3))
    )
    assert(dupApp.conflicts == Set(Id("dup")))
    assert(dupApp.regionOf(Id("dup")).isEmpty)
    assert(dupApp.click(Columns(2), Rows(0)).state == 0)
    assert(dupApp.click(Columns(18), Rows(0)).state == 0)

    // Hover tracks topmost visible control and skips clicks on hidden Workspace.deck panes
    val deckApp = screen[Vector[String], String](
      Vector.empty,
      (s, m) => Action.Continue(s :+ m),
      _ =>
        Workspace(
          Vector(Kit.button(Id("left"), "Left", "L").panel("Left")),
          Kit.button(Id("right"), "Right", "R").panel("Right"),
          mode = Workspace.Mode.Zoom
        ),
      Viewport(Columns(30), Rows(6))
    )
    assert(deckApp.focus.contains(Id("left")))
    assert(deckApp.regionOf(Id("left")).isDefined && deckApp.regionOf(Id("right")).isEmpty)
    val hovered = deckApp.moveTo(Columns(3), Rows(1))
    assert(hovered.hovered.contains(Id("left")))
    val clicked = hovered.click(Columns(3), Rows(1))
    assert(clicked.state == Vector("L"))

    // Lost-release recovery: Move, Wheel, other-button Drag/Release, new Press and resize disappearance exit Dragging
    val lines = View(Vector.tabulate(30)(i => Line.plain(f"Row $i%02d")))
    val scrollApp = screen[ScrollState, ScrollState](
      ScrollState(),
      (_, next) => Action.Continue(next),
      s => Kit.scroll(Id("s"), s)(Ui.block(lines))(identity),
      Viewport(Columns(16), Rows(6))
    )
    val thumb = scrollApp.regionOf(Id("s").child("vthumb")).getOrElse(fail("vthumb"))
    val pressed = scrollApp.mouse(MouseEvent(MouseAction.Press(MouseButton.Left), thumb.origin))

    // 1. Move exits Dragging
    val dragAfterMove = pressed
      .moveTo(Columns(0), Rows(0))
      .mouse(MouseEvent(MouseAction.Drag(MouseButton.Left), Point(thumb.x, Rows(5))))
    assert(dragAfterMove.state == ScrollState())

    // 2. Wheel exits Dragging (wheel scrolls once; subsequent Drag does not scrub)
    val afterWheel = pressed.wheel(WheelDirection.Down, Point(Columns(2), Rows(2)))
    val dragAfterWheel = afterWheel.mouse(
      MouseEvent(MouseAction.Drag(MouseButton.Left), Point(thumb.x, Rows(5)))
    )
    assert(afterWheel.state.offset.y == Rows(3) && dragAfterWheel.state == afterWheel.state)

    // 3. Other-button Drag and Release exit Dragging
    val dragAfterOtherDrag = pressed
      .mouse(MouseEvent(MouseAction.Drag(MouseButton.Right), thumb.origin))
      .mouse(MouseEvent(MouseAction.Drag(MouseButton.Left), Point(thumb.x, Rows(5))))
    assert(dragAfterOtherDrag.state == ScrollState())
    val dragAfterOtherRel = pressed
      .mouse(MouseEvent(MouseAction.Release(MouseButton.Right), thumb.origin))
      .mouse(MouseEvent(MouseAction.Drag(MouseButton.Left), Point(thumb.x, Rows(5))))
    assert(dragAfterOtherRel.state == ScrollState())

    // 4. New Press on non-capturing area exits Dragging
    val dragAfterNewPress = pressed
      .mouse(MouseEvent(MouseAction.Press(MouseButton.Left), Point(Columns(1), Rows(1))))
      .mouse(MouseEvent(MouseAction.Drag(MouseButton.Left), Point(thumb.x, Rows(5))))
    assert(dragAfterNewPress.state == ScrollState())

    // 5. Target disappearance on resize exits Dragging even after resizing back
    val dragAfterResize = pressed
      .resize(Viewport(Columns(16), Rows(40))) // no scrollbar -> vthumb disappears
      .resize(Viewport(Columns(16), Rows(6)))
      .mouse(MouseEvent(MouseAction.Drag(MouseButton.Left), Point(thumb.x, Rows(5))))
    assert(dragAfterResize.state == ScrollState())
  }

  "JInteract.mouse R39 built-in controls handle clicks, EveryRow tables, Unicode tabs, menus, dialogs and scrollbar drag" in {
    // 1. Table with Separators.EveryRow and scrolling: data rows hit accurately, borders/dividers ignored
    val rows = Vector.tabulate(8)(i => s"item-$i")
    val report = Table(rows, Vector(Table.Column[String]("Name", identity)))
      .withTheme(TableTheme.rounded.copy(separators = Separators.EveryRow))
    val tblApp = screen[String, String](
      "item-3",
      (_, next) => Action.Continue(next),
      sel => Kit.table(Id("tbl"), report, sel)(identity, s => s"ACT:$s"),
      Viewport(Columns(20), Rows(9))
    )
    // Rows(9): 0=top border, 1=header, 2=header sep, 3=first data row, 4=divider, 5=second data row, 6=divider, 7=third, 8=bottom
    val beforeBorderClick = tblApp
      .click(Columns(4), Rows(0))
      .click(Columns(4), Rows(1))
      .click(Columns(4), Rows(2))
      .click(Columns(4), Rows(4))
      .click(Columns(4), Rows(8))
    assert(beforeBorderClick.state == "item-3")
    val clickedData = tblApp.click(Columns(4), Rows(3))
    assert(clickedData.state == "item-2") // cursor 3 with capacity 3 => start = 2
    // After selecting item-2, table centers cursor 2 at start = 1, so item-2 is now at row 5
    val clickedAgain = clickedData.click(Columns(4), Rows(5))
    assert(clickedAgain.state == "ACT:item-2")

    // 2. Scrolled Unicode tabs: clicking rendered tab selects exact page
    val pages = Vector("東京基地", "Estación", "Madrid")
    val tabsApp = screen[String, String](
      "Madrid",
      (_, next) => Action.Continue(next),
      cur => Kit.tabs(Id("tabs"), pages, cur)(identity, identity, Ui.text(_)),
      Viewport(Columns(18), Rows(3))
    )
    // Narrow width scrolls left past "東京基地" so "Estación" and "[Madrid]" are visible
    val clickedEstacion = tabsApp.click(Columns(2), Rows(0))
    assert(clickedEstacion.state == "Estación")

    // 3. Closed menu strip click opens group; open menu row-0 click switches group; outside dismisses
    val bar = MenuBar(
      Menu("File", Vector(Menu.Item.Command("Open", "open"))),
      Menu("Edit", Vector(Menu.Item.Command("Copy", "copy")))
    )
    enum MenuState:
      case Closed(last: String)
      case Opened(session: MenuBar.Open[String])
    enum MenuMsg:
      case Open(session: MenuBar.Open[String])
      case Run(cmd: String)
      case Dismiss
    val menuApp = screen[MenuState, MenuMsg](
      MenuState.Closed("none"),
      (s, m) =>
        m match
          case MenuMsg.Open(session) => Action.Continue(MenuState.Opened(session))
          case MenuMsg.Run(cmd) => Action.Continue(MenuState.Closed(cmd))
          case MenuMsg.Dismiss => Action.Continue(MenuState.Closed("dismissed"))
      ,
      {
        case MenuState.Closed(last) =>
          Kit.menuBar(bar, MenuMsg.Open.apply)(Ui.text(last))
        case MenuState.Opened(session) =>
          Kit.menuBar(Id("menu"), session)(MenuMsg.Open.apply, MenuMsg.Run.apply, MenuMsg.Dismiss)(
            Ui.text("body")
          )
      },
      Viewport(Columns(30), Rows(8))
    )
    // Row 0: " File " (cols 0..5), " Edit " (cols 6..11)
    val openedEdit = menuApp.click(Columns(8), Rows(0))
    openedEdit.state match
      case MenuState.Opened(sess) => assert(sess.menu.title == "Edit")
      case other => fail(s"expected Edit menu open, got $other")
    // Clicking "File" on row 0 while Edit is open switches to File (does NOT dismiss!)
    val switchedFile = openedEdit.click(Columns(2), Rows(0))
    switchedFile.state match
      case MenuState.Opened(sess) => assert(sess.menu.title == "File")
      case other => fail(s"expected File menu open, got $other")
    // Clicking popup border stays open (interior shield); clicking outside dismisses
    val clickedMenuBorder = switchedFile.click(Columns(1), Rows(1))
    clickedMenuBorder.state match
      case MenuState.Opened(sess) => assert(sess.menu.title == "File")
      case other => fail(s"clicking popup border dismissed menu: $other")
    // Clicking popup item invokes command ("File" popup: row 1 top border, row 2 "Open")
    val invoked = switchedFile.click(Columns(3), Rows(2))
    assert(invoked.state == MenuState.Closed("open"))
    // Clicking backdrop outside open menu dismisses
    val dismissedMenu = switchedFile.click(Columns(25), Rows(6))
    assert(dismissedMenu.state == MenuState.Closed("dismissed"))

    // 4. 2-arg overlay(Kit.dialog(...)) absorbs interior border/title clicks and dismisses on outside clicks
    enum DState:
      case Open, BgClicked, Dismissed
    val dlgApp = screen[DState, DState](
      DState.Open,
      (_, m) => Action.Continue(m),
      {
        case DState.Open =>
          Kit
            .button(Id("bg"), "Background", DState.BgClicked)
            .overlay(
              Kit.dialog(
                Id("dlg"),
                "Confirm",
                View.line("Proceed?"),
                DState.BgClicked,
                DState.Dismissed
              ),
              Viewport(Columns(20), Rows(5))
            )
        case other => Ui.text(other.toString)
      },
      Viewport(Columns(40), Rows(10))
    )
    // Centered 20x5 in 40x10 occupies x=10..29, y=2..6: border/title clicks must stay Open
    assert(dlgApp.click(Columns(10), Rows(2)).state == DState.Open)
    assert(dlgApp.click(Columns(15), Rows(2)).state == DState.Open)
    assert(dlgApp.click(Columns(29), Rows(6)).state == DState.Open)
    val afterBackdrop = dlgApp.click(Columns(1), Rows(0))
    assert(afterBackdrop.state == DState.Dismissed)

    // Blank padding inside a form overlay is also shielded from backdrop dismissal
    val paddedOverlay = screen[DState, DState](
      DState.Open,
      (_, m) => Action.Continue(m),
      {
        case DState.Open =>
          Ui.text("base")
            .overlay(
              Ui.vstack()(Ui.text("Header"), Kit.button(Id("ok"), "OK", DState.BgClicked))
                .pad(Insets.symmetric(horizontal = Columns(1), vertical = Rows(1))),
              Viewport(Columns(16), Rows(5)),
              Some(DState.Dismissed)
            )
        case other => Ui.text(other.toString)
      },
      Viewport(Columns(40), Rows(10))
    )
    // Centered 16x5 in 40x10 occupies x=12..27, y=2..6; (12, 2) is top-left blank padding, (13, 3) is static Header
    assert(paddedOverlay.click(Columns(12), Rows(2)).state == DState.Open)
    assert(paddedOverlay.click(Columns(13), Rows(3)).state == DState.Open)
    assert(paddedOverlay.click(Columns(2), Rows(1)).state == DState.Dismissed)

    // 4b. Kit.styledTree clicks (wide disclosure toggle vs narrow label non-toggle) and wheel
    val treeNodes = Vector(
      Tree.branch("root")(Tree.leaf("child")),
      Tree.branch("other")(Tree.leaf("leaf"))
    )
    final case class TreeState(cursor: String = "root", expanded: Set[String] = Set.empty)
    val wideTree = screen[TreeState, TreeState](
      TreeState(),
      (_, next) => Action.Continue(next),
      st =>
        Kit.styledTree[String, TreeState](Id("tr"), treeNodes, st.expanded, st.cursor)(
          n => Tree.Label(n),
          next => st.copy(cursor = next),
          n =>
            st.copy(
              cursor = n,
              expanded = if st.expanded(n) then st.expanded - n else st.expanded + n
            )
        ),
      Viewport(Columns(20), Rows(6))
    )
    // Wide tree: clicking disclosure column (col 2) on non-selected branch "other" (row 1) toggles it
    val toggledDisclosure = wideTree.click(Columns(2), Rows(1))
    assert(toggledDisclosure.state == TreeState("other", Set("other")))
    // Clicking label column (col 6) on non-selected branch "root" (row 0) selects without toggling
    val selectedOnly = toggledDisclosure.click(Columns(6), Rows(0))
    assert(selectedOnly.state == TreeState("root", Set("other")))
    // Wheel down moves cursor from "root" to "other"
    val wheeledTree = selectedOnly.wheel(WheelDirection.Down, Columns(4), Rows(0))
    assert(wheeledTree.state.cursor == "other")
    // Narrow tree (< 5 columns -> flags hidden): clicking col 1 on non-selected branch selects WITHOUT toggling
    val narrowTree = screen[TreeState, TreeState](
      TreeState(),
      (_, next) => Action.Continue(next),
      st =>
        Kit.styledTree[String, TreeState](Id("tr"), treeNodes, st.expanded, st.cursor)(
          n => Tree.Label(n),
          next => st.copy(cursor = next),
          n =>
            st.copy(
              cursor = n,
              expanded = if st.expanded(n) then st.expanded - n else st.expanded + n
            )
        ),
      Viewport(Columns(4), Rows(6))
    )
    val narrowClick = narrowTree.click(Columns(1), Rows(1))
    assert(narrowClick.state == TreeState("other", Set.empty))

    // 5. Scrollbar track paging (immune to jiggle) + multi-frame bidirectional thumb drag (even off-column)
    val bigDoc = View(Vector.tabulate(40)(i => Line.plain(f"Line $i%02d " + ("x" * 40))))
    val sbApp = screen[ScrollState, ScrollState](
      ScrollState(),
      (_, next) => Action.Continue(next),
      s =>
        Kit.scroll(Id("sb"), s, ScrollAxes.Both, ScrollbarPolicy.Always)(Ui.block(bigDoc))(
          identity
        ),
      Viewport(Columns(20), Rows(10))
    )
    val vtrack = sbApp.regionOf(Id("sb").child("vtrack")).getOrElse(fail("vtrack"))
    val vthumb0 = sbApp.regionOf(Id("sb").child("vthumb")).getOrElse(fail("vthumb0"))
    assert(vthumb0.y == Rows(0))
    // Click track below thumb with 1-cell jiggle before release: pages once, does NOT scrub to bottom!
    val pagedDown = sbApp
      .mouse(MouseEvent(MouseAction.Press(MouseButton.Left), Point(vtrack.x, Rows(8))))
      .mouse(MouseEvent(MouseAction.Drag(MouseButton.Left), Point(vtrack.x, Rows(7))))
      .mouse(MouseEvent(MouseAction.Release(MouseButton.Left), Point(vtrack.x, Rows(7))))
    assert(pagedDown.state.offset.y == Rows(8)) // pageDown on 9 inner rows => +8
    // Now drag vthumb downward to bottom, then upward back to top across multiple frames off-column!
    val vthumb1 = pagedDown.regionOf(Id("sb").child("vthumb")).getOrElse(fail("vthumb1"))
    val scrubbedDown = pagedDown.dragPath(
      vthumb1.origin,
      Vector(Point(Columns(2), Rows(6)), Point(Columns(2), Rows(8)))
    )
    assert(scrubbedDown.state.offset.y.count > pagedDown.state.offset.y.count)
    val vthumb2 = scrubbedDown.regionOf(Id("sb").child("vthumb")).getOrElse(fail("vthumb2"))
    val scrubbedUp = scrubbedDown.dragPath(
      vthumb2.origin,
      Vector(Point(Columns(0), Rows(4)), Point(Columns(0), Rows(0)))
    )
    assert(scrubbedUp.state.offset.y == Rows(0))
    // Horizontal thumb drag works too
    val hthumb = scrubbedUp.regionOf(Id("sb").child("hthumb")).getOrElse(fail("hthumb"))
    val scrubbedRight = scrubbedUp.dragPath(
      hthumb.origin,
      Vector(Point(Columns(10), Rows(2)), Point(Columns(18), Rows(2)))
    )
    assert(scrubbedRight.state.offset.x.count > 0)
  }

  "JInteract.focus R40 scoped IDs avoid '/' collisions, prefix Action.Focus works, nested overlay modals restore focus" in {
    // Id delimiter collision check + case Id(n) unapply compatibility
    assert(Id("a/b") != Id("a") / Id("b"))
    val matched = Id("/project") match
      case Id(name) => name
    assert(matched == "/project")

    // Two sibling panes reuse identical child IDs including names with '/'
    enum Msg:
      case Hit(side: String)
      case JumpRight
    val scopedApp = screen[Vector[String], Msg](
      Vector.empty,
      (s, m) =>
        m match
          case Msg.Hit(side) => Action.Continue(s :+ side)
          case Msg.JumpRight => Action.Focus(s, Id("/artifacts"))
      ,
      _ =>
        Ui.row(
          Kit.button(Id("/list"), "Left", Msg.Hit("L")).panel("Left").scope(Id("/project")),
          Kit.button(Id("/list"), "Right", Msg.Hit("R")).panel("Right").scope(Id("/artifacts"))
        ),
      Viewport(Columns(40), Rows(5)),
      shortcut = (_, k) => Option.when(k == Key.Text('r'))(Msg.JumpRight)
    )
    assert(scopedApp.conflicts.isEmpty)
    assert(scopedApp.focus.contains(Id("/project") / Id("/list")))
    // Prefix-aware Action.Focus targets first descendant under Id("/artifacts")
    val jumped = scopedApp.press(Key.Text('r'))
    assert(jumped.focus.contains(Id("/artifacts") / Id("/list")))
    val hitRight = jumped.press(Key.Enter)
    assert(hitRight.state == Vector("R"))
    // Clicking scoped left button focuses & invokes it
    val leftRect = hitRight.regionOf(Id("/project") / Id("/list")).getOrElse(fail("left rect"))
    val clickedLeft = hitRight.click(leftRect.origin)
    assert(clickedLeft.focus.contains(Id("/project") / Id("/list")))
    assert(clickedLeft.state == Vector("R", "L"))

    // Nested modal inside non-modal overlay restores exact focused button B when inner modal closes
    enum Layer:
      case Base, OverlayForm, InnerModal
    val nestedApp = screen[Layer, Layer](
      Layer.Base,
      (_, next) => Action.Continue(next),
      {
        case Layer.Base =>
          Ui.row(
            Kit.button(Id("bg1"), "BG1", Layer.OverlayForm),
            Kit.button(Id("bg2"), "BG2", Layer.OverlayForm)
          )
        case Layer.OverlayForm =>
          Ui.row(
            Kit.button(Id("bg1"), "BG1", Layer.OverlayForm),
            Kit.button(Id("bg2"), "BG2", Layer.OverlayForm)
          ).overlay(
            Ui.column(
              Kit.button(Id("formA"), "FormA", Layer.InnerModal),
              Kit.button(Id("formB"), "FormB", Layer.InnerModal)
            ),
            Viewport(Columns(20), Rows(4)),
            Some(Layer.Base)
          )
        case Layer.InnerModal =>
          Ui.row(
            Kit.button(Id("bg1"), "BG1", Layer.OverlayForm),
            Kit.button(Id("bg2"), "BG2", Layer.OverlayForm)
          ).overlay(
            Ui.column(
              Kit.button(Id("formA"), "FormA", Layer.InnerModal),
              Kit.button(Id("formB"), "FormB", Layer.InnerModal),
              Kit
                .dialog(Id("inner"), "Inner", View.line("Hi"), Layer.OverlayForm, Layer.OverlayForm)
            ),
            Viewport(Columns(20), Rows(6))
          )
      },
      Viewport(Columns(40), Rows(10))
    )
    // Focus bg2 -> open overlay -> Tab to formB -> open inner modal -> close inner modal -> must restore formB -> close overlay -> must restore bg2!
    val onBg2 = nestedApp.press(Key.Tab)
    assert(onBg2.focus.contains(Id("bg2")))
    val onFormB = onBg2.press(Key.Enter).press(Key.Tab)
    assert(onFormB.focus.contains(Id("formB")))
    val inInner = onFormB.press(Key.Enter)
    assert(inInner.focus.contains(Id("inner")))
    val backToForm = inInner.press(Key.Escape)
    assert(backToForm.focus.contains(Id("formB")))
    val backToBg = backToForm.click(Columns(0), Rows(0))
    assert(backToBg.focus.contains(Id("bg2")))
  }

  "JInteract.focus R41 interactive Kit.scroll ensures focus visibility, corrects partial-scroll clicks, bubbles wheel and collapses at 0x0" in {
    final case class Model(
        scroll: ScrollState = ScrollState(),
        list: Picker[String, String] = Picker(Vector("r0", "r1", "r2", "r3"))(identity, identity),
        events: Vector[String] = Vector.empty
    )
    enum Msg:
      case Scrolled(next: ScrollState)
      case Listed(next: Picker[String, String])
      case Pressed(label: String)
      case ShortcutJ

    val app = screen[Model, Msg](
      Model(),
      (s, m) =>
        m match
          case Msg.Scrolled(next) => Action.Continue(s.copy(scroll = next))
          case Msg.Listed(next) => Action.Continue(s.copy(list = next))
          case Msg.Pressed(lbl) => Action.Continue(s.copy(events = s.events :+ lbl))
          case Msg.ShortcutJ => Action.Continue(s.copy(events = s.events :+ "shortcut-j"))
      ,
      m =>
        val body = Ui.vstack()(
          Kit
            .button(Id("b0"), "Top", Msg.Pressed("top"))
            .shortcuts(Shortcut(Key.Text('j'), "LocalJ", Msg.ShortcutJ)),
          Ui.text("spacer-1"),
          Kit
            .list[String, String, Msg](Id("sublist"), m.list)(
              Line.plain(_),
              Msg.Listed.apply,
              item => Msg.Pressed(s"list:$item")
            )
            .height(Rows(4)),
          Ui.text("spacer-2"),
          Ui.text("spacer-3"),
          Kit.button(Id("b1"), "Bottom", Msg.Pressed("bottom"))
        )
        Kit.scroll(Id("scroller"), m.scroll, ScrollAxes.Both, ScrollbarPolicy.Always)(body)(
          Msg.Scrolled.apply
        )
      ,
      Viewport(Columns(24), Rows(5))
    )

    // 1. Child shortcut 'j' on b0 is NOT stolen by Kit.scroll fallback
    assert(app.focus.contains(Id("b0")))
    assert(app.press(Key.Text('j')).state.events == Vector("shortcut-j"))

    // 2. Wheel hovering directly over button b0 bubbles down to Kit.scroll and scrolls freely!
    val b0Rect = app.regionOf(Id("b0")).getOrElse(fail("b0 rect"))
    val wheeled = app.wheel(WheelDirection.Down, b0Rect.origin)
    assert(wheeled.state.scroll.offset.y == Rows(3))
    // Focus stays on b0 and does NOT fight the manual wheel scroll
    assert(wheeled.focus.contains(Id("b0")))

    // 3. Partially scrolled child Kit.list: sublist starts at content row 2; at scrollY=3, row 1 ("r1") is at viewport row 0!
    val clickedPartial = wheeled.click(Columns(2), Rows(0))
    assert(clickedPartial.focus.contains(Id("sublist")))
    assert(clickedPartial.state.list.current.contains("r1"))

    // 4. Tabbing from sublist to off-screen b1 (at content row 8) automatically scrolls b1 into view!
    val tabbedToBottom = clickedPartial.press(Key.Tab)
    assert(tabbedToBottom.focus.contains(Id("b1")))
    assert(tabbedToBottom.regionOf(Id("b1")).isDefined)
    assert(tabbedToBottom.text.contains("Bottom"))
    // Clicking the newly visible b1 fires it
    val b1Rect = tabbedToBottom.regionOf(Id("b1")).getOrElse(fail("b1 rect"))
    assert(tabbedToBottom.click(b1Rect.origin).state.events.contains("bottom"))

    // 5. Resizing to 0x0 under ScrollAxes.Both exposes zero focusable bindings
    val zero = app.resize(Viewport(Columns(0), Rows(0)))
    assert(zero.focus.isEmpty)

    // 6. Nested interactive Kit.scroll scrolls BOTH outer and inner containers when tabbing to a deep control
    final case class Nested(
        outer: ScrollState = ScrollState(),
        inner: ScrollState = ScrollState(),
        hits: Vector[String] = Vector.empty
    )
    enum NMsg:
      case Outer(next: ScrollState)
      case Inner(next: ScrollState)
      case Hit(name: String)

    val nestedScroll = screen[Nested, NMsg](
      Nested(),
      (s, m) =>
        m match
          case NMsg.Outer(o) => Action.Continue(s.copy(outer = o))
          case NMsg.Inner(i) => Action.Continue(s.copy(inner = i))
          case NMsg.Hit(n) => Action.Continue(s.copy(hits = s.hits :+ n))
      ,
      st =>
        val innerContent = Ui.vstack()(
          Ui.text("in-0"),
          Ui.text("in-1"),
          Ui.text("in-2"),
          Ui.text("in-3"),
          Ui.text("in-4"),
          Ui.text("in-5"),
          Kit.button(Id("deep"), "Deep", NMsg.Hit("deep"))
        )
        val innerScroller = Kit
          .scroll(Id("inner"), st.inner, ScrollAxes.Vertical, ScrollbarPolicy.Always)(innerContent)(
            NMsg.Inner.apply
          )
          .height(Rows(4))
        val outerContent = Ui.vstack()(
          Kit.button(Id("top"), "Top", NMsg.Hit("top")),
          Ui.text("out-1"),
          Ui.text("out-2"),
          Ui.text("out-3"),
          Ui.text("out-4"),
          Ui.text("out-5"),
          innerScroller
        )
        Kit.scroll(Id("outer"), st.outer, ScrollAxes.Vertical, ScrollbarPolicy.Always)(
          outerContent
        )(
          NMsg.Outer.apply
        )
      ,
      Viewport(Columns(24), Rows(5))
    )
    assert(nestedScroll.focus.contains(Id("top")))
    assert(nestedScroll.regionOf(Id("deep")).isEmpty)
    val tabbedDeep = nestedScroll.press(Key.Tab)
    assert(tabbedDeep.focus.contains(Id("deep")))
    assert(tabbedDeep.state.outer.offset.y.count > 0 && tabbedDeep.state.inner.offset.y.count > 0)
    assert(tabbedDeep.text.contains("Deep"))
    val deepRect = tabbedDeep.regionOf(Id("deep")).getOrElse(fail("deep rect visible"))
    assert(tabbedDeep.click(deepRect.origin).state.hits == Vector("deep"))
  }
end InteractionTest

class InteractionLaws extends PropertyTest[Any]:
  override def numSamples = 180
  override def nonRandomSeed = 8831L

  private val cpRanges = Vector(
    (0, 0x200),
    (0x2000, 0x2100),
    (0xd7f0, 0xe010),
    (0x1f1e0, 0x1f690),
    (0x20bb0, 0x20bc0),
    (0xe0000, 0xe0085)
  )

  private val pastePieces = Vector(
    "abc",
    "東京",
    "🚀",
    "e\u0301",
    "\n",
    "\r\n",
    "\t",
    "\u001b[31m",
    "\u202e",
    "\ud800",
    "q",
    ""
  )

  private def rectFrom(seed: Int): Rect =
    val x = Math.floorMod(seed, 21)
    val y = Math.floorMod(seed >>> 5, 21)
    val w = Math.floorMod(seed >>> 10, 16)
    val h = Math.floorMod(seed >>> 15, 16)
    Rect(Point(Columns(x), Rows(y)), Viewport(Columns(w), Rows(h)))

  "JInteract.keys R37 Unicode.isKeyCodePoint guarantees lossless PrintableCells round-trip" -
    forAll(Gen.int) { seed =>
      val (lo, hi) = cpRanges(Math.floorMod(seed, cpRanges.size))
      val cp = lo + Math.floorMod(seed >>> 4, hi - lo + 1)
      if Unicode.isKeyCodePoint(cp) then
        val raw = new String(Character.toChars(cp))
        assert(PrintableCells.sanitize(raw).value == raw)
        assert(Key.text(raw).isDefined)
      else succeed
    }

  "JInteract.paste R38 PasteText isEmpty agrees with singleLine and neutralizes controls" -
    forAll(Gen.int) { seed =>
      val count = Math.floorMod(seed, 9)
      val sb = new StringBuilder()
      var s = seed
      var i = 0
      while i < count do
        s = s * 1664525 + 1013904223
        val _ = sb.append(pastePieces(Math.floorMod(s, pastePieces.size)))
        i += 1
      val p = PasteText.fromRaw(sb.toString)
      assert(p.isEmpty == p.singleLine.value.isEmpty)
      assert(!p.text.contains('\u001b') && !p.text.contains('\u202e') && !p.text.contains('\r'))
      assert(!p.singleLine.value.contains('\n'))
    }

  "JInteract.focus R40 Id scoping is collision-free and stripPrefix inverts /" -
    forAll(Gen.int) { seed =>
      val segs = Vector("left", "right", "/project", "/artifacts", "a/b", "panel", "list", "item")
      val a = segs(Math.floorMod(seed, segs.size))
      val b = segs(Math.floorMod(seed >>> 5, segs.size))
      val prefix = Id(a)
      val child = Id(b)
      val combined = prefix / child
      assert(combined.stripPrefix(prefix).contains(child))
      assert(Id(s"$a/$b") != combined)
      assert(prefix.stripPrefix(prefix).isEmpty)
    }

  "JInteract.mouse R39 Rect intersect is commutative, idempotent and matches point containment" -
    forAll(Gen.int, Gen.int) { (s1, s2) =>
      val r1 = rectFrom(s1)
      val r2 = rectFrom(s2)
      val inter = r1.intersect(r2)
      assert(inter == r2.intersect(r1))
      assert(r1.intersect(r1) == r1)
      val px = Math.floorMod(s1 ^ s2, 36)
      val py = Math.floorMod((s1 >>> 8) ^ (s2 >>> 8), 36)
      val pt = Point(Columns(px), Rows(py))
      assert(inter.contains(pt) == (r1.contains(pt) && r2.contains(pt)))
      val shifted = r1.translate(Columns(3), Rows(4))
      assert(shifted.size == r1.size)
    }

  "JInteract.keys R37 Key.chord is total, canonical and never produces redundant Key.Chord forms" -
    forAll(Gen.int) { seed =>
      val allKeys = Vector(
        ChordKey.Up,
        ChordKey.Down,
        ChordKey.Left,
        ChordKey.Right,
        ChordKey.Home,
        ChordKey.End,
        ChordKey.PageUp,
        ChordKey.PageDown,
        ChordKey.Insert,
        ChordKey.Delete,
        ChordKey.Tab,
        ChordKey.Enter,
        ChordKey.Escape,
        ChordKey.Backspace,
        ChordKey.F1,
        ChordKey.F9,
        ChordKey.F12
      ) ++ Letter.values.toVector.map(ChordKey.Alpha.apply) ++
        Vector(' ', '/', '1', '-').flatMap(KeySymbol.parse).map(ChordKey.Symbol.apply)
      val mods = ChordModifiers.values.toVector
      val k = allKeys(Math.floorMod(seed, allKeys.size))
      val m = mods(Math.floorMod(seed >>> 7, mods.size))
      val built = Key.chord(k, m)
      built match
        case Key.Chord(KeyChord(ck, cm)) =>
          assert(!(ck == ChordKey.Tab && cm == ChordModifiers.Shift))
          ck match
            case ChordKey.Alpha(_) =>
              assert(cm != ChordModifiers.Ctrl && cm != ChordModifiers.Shift)
            case _ => ()
        case _ => ()
      val hint = Shortcut(built, "Run", ()).hint.text
      assert(hint.nonEmpty && !hint.contains('\u001b'))
    }

  "JInteract.mouse R39 arbitrary mouse and resize streams keep PointerState total and offsets clamped" -
    forAll(Gen.int) { seed =>
      val lines = View(Vector.tabulate(24)(i => Line.plain(f"Row $i%02d " + ("x" * 24))))
      val base = TestApp(
        App[ScrollState, ScrollState](
          ScrollState(),
          (_, next) => Action.Continue(next),
          s =>
            Kit.scroll(Id("sb"), s, ScrollAxes.Both, ScrollbarPolicy.Always)(Ui.block(lines))(
              identity
            ),
          _ => true,
          _ => View.empty
        ),
        Viewport(Columns(16), Rows(6))
      )
      var cur = base
      var s = seed
      var stepIdx = 0
      while stepIdx < 12 do
        s = s * 1664525 + 1013904223
        val col = Columns(Math.floorMod(s >>> 3, 20))
        val row = Rows(Math.floorMod(s >>> 8, 10))
        val pt = Point(col, row)
        val btn = MouseButton.fromOrdinal(Math.floorMod(s >>> 13, 3))
        val wh = WheelDirection.fromOrdinal(Math.floorMod(s >>> 15, 4))
        Math.floorMod(s, 6) match
          case 0 => cur = cur.moveTo(pt)
          case 1 => cur = cur.mouse(MouseEvent(MouseAction.Press(btn), pt))
          case 2 => cur = cur.mouse(MouseEvent(MouseAction.Drag(btn), pt))
          case 3 => cur = cur.mouse(MouseEvent(MouseAction.Release(btn), pt))
          case 4 => cur = cur.wheel(wh, pt)
          case _ =>
            val w = Columns(Math.floorMod(s >>> 18, 22))
            val h = Rows(Math.floorMod(s >>> 23, 12))
            cur = cur.resize(Viewport(w, h))
        assert(cur.state.offset.x.count >= 0 && cur.state.offset.y.count >= 0)
        assert(cur.snapshot.frame.lines.size <= cur.snapshot.size.rows.count)
        stepIdx += 1
      end while
      succeed
    }
end InteractionLaws
