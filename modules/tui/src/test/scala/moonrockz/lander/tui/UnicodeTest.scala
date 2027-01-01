package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import scala.compiletime.testing.typeChecks

class UnicodeTest extends Test[Any]:
  "JLayout.unicode R31 Grapheme cannot be constructed with raw strings outside PrintableCells" in {
    assert(!typeChecks("""new PrintableCells.Grapheme("", CellWidth.Narrow)"""))
    assert(!typeChecks("""new PrintableCells.Grapheme("\u001b", CellWidth.Wide)"""))
    assert(typeChecks("""val gs: Vector[Grapheme] = PrintableCells.sanitize("ok").clusters"""))
  }

  "JLayout.unicode R31 measure ASCII, accented, combining, CJK, Hangul and emoji clusters" in {
    val cases = Vector(
      ("hello", 5, 5),
      ("café", 4, 4),
      ("cafe\u0301", 4, 4), // e + combining acute = 1 cluster, width 1
      ("東京", 2, 4), // 2 wide CJK = 4 cols
      ("한글", 2, 4), // 2 Hangul syllables = 4 cols
      ("\u1100\u1161\u11a8", 1, 2), // Hangul L+V+T = 1 cluster, width 2
      ("🚀", 1, 2), // default Emoji_Presentation = width 2
      ("\u2764\ufe0f", 1, 2), // heart + VS16 = width 2
      ("\u2764\ufe0e", 1, 1), // heart + VS15 = width 1
      ("1\ufe0f\u20e3", 1, 2), // keycap = width 2
      ("\ud83d\udc68\u200d\ud83d\udc69\u200d\ud83d\udc67\u200d\ud83d\udc66", 1, 2), // family ZWJ
      ("\ud83c\uddfa\ud83c\uddf8\ud83c\uddef\ud83c\uddf5", 2, 4), // US + JP flags
      ("\ud83d\udc4d\ud83c\udffd", 1, 2), // thumbs up + skin tone
      ("\ud83c\udff4\udb40\udc67\udb40\udc62\udb40\udc65\udb40\udc6e\udb40\udc67\udb40\udc7f", 1, 2)
    )
    cases.foreach { case (text, expectedClusters, expectedWidth) =>
      val cells = PrintableCells.sanitize(text)
      assert(cells.value == text, s"preserved: $text")
      assert(cells.clusters.size == expectedClusters, s"clusters for $text: ${cells.clusters}")
      assert(cells.width == Columns(expectedWidth), s"width for $text: ${cells.width}")
    }
    succeed
  }

  "JLayout.unicode R31 sanitize controls, bidi, format hazards, surrogates and boundary traps" in {
    assert(PrintableCells.sanitize("\u0000\u001b\u007f\u009b\u2028\u2029").value == "??????")
    assert(PrintableCells.sanitize("\u202e\u2066\u200e\u061c\ufeff\u200b\u00ad").value == "???????")
    // Reversed / separated surrogates are unpaired; noncharacters are replaced with '?'
    assert(PrintableCells.sanitize("\udfff\ud800\ufdd0\ufffe\uffff").value == "?????")
    assert(PrintableCells.sanitize("\ud800a\udfff").value == "?a?")
    // Orphan combining mark, variation selector, ZWJ, Hangul V/T, uncomposed Hangul L, Prepend
    assert(PrintableCells.sanitize("\u0301a").value == "?a")
    assert(PrintableCells.sanitize("\ufe0fa").value == "?a")
    assert(PrintableCells.sanitize("\u200d🚀").value == "?🚀")
    assert(PrintableCells.sanitize("\u1161\u11a8\u1100").value == "???")
    assert(PrintableCells.sanitize("\u06001").value == "?1")
    // Dangling trailing ZWJ and unpaired trailing Regional Indicator
    val zwjTrail = PrintableCells.sanitize("👩\u200d")
    assert(zwjTrail.value == "👩?" && zwjTrail.width == Columns(3))
    val riOdd = PrintableCells.sanitize("\ud83c\uddfa\ud83c\uddf8\ud83c\uddfa")
    assert(riOdd.value == "\ud83c\uddfa\ud83c\uddf8?" && riOdd.width == Columns(3))
    // Concatenation across previously hostile boundaries stays strictly additive
    val rocket = PrintableCells.sanitize("🚀")
    assert(
      PrintableCells.sanitize(zwjTrail.value + rocket.value).width ==
        Columns(zwjTrail.width.count + rocket.width.count)
    )
    val riSingle = PrintableCells.sanitize("\ud83c\uddfa")
    val riOther = PrintableCells.sanitize("\ud83c\uddf8")
    assert(riSingle.value == "?" && riOther.value == "?")
    assert(PrintableCells.sanitize(riSingle.value + riOther.value).width == Columns(2))
  }

  "JLayout.unicode R31 odd-column clip, drop and pad preserve column geometry across spans" in {
    val wide = Line.plain("界", Tone.Active) ++ Line.plain("x", Tone.Success)
    // Clipping at odd width 1 must omit wide glyph and NOT let trailing span jump left
    assert(wide.clip(Columns(1)).text == "")
    assert(wide.clip(Columns(1)).width == Columns(0))
    assert(wide.pad(Columns(1)).text == " ")
    assert(wide.pad(Columns(1)).width == Columns(1))
    assert(wide.clip(Columns(2)).text == "界")
    assert(wide.clip(Columns(3)).text == "界x")

    // Dropping into the middle of a wide glyph emits one leading space in that span's style
    val row = Line.plain("界界界", Tone.Active)
    assert(row.drop(Columns(1)).text == " 界界" && row.drop(Columns(1)).width == Columns(5))
    assert(row.drop(Columns(2)).text == "界界" && row.drop(Columns(2)).width == Columns(4))
    assert(row.drop(Columns(3)).text == " 界" && row.drop(Columns(3)).width == Columns(3))
    assert(row.drop(Columns(5)).text == " " && row.drop(Columns(5)).width == Columns(1))
    assert(row.drop(Columns(6)).text == "" && row.drop(Columns(6)).width == Columns(0))
  }

  "JLayout.unicode R31 isKeyChar accepts standalone printable BMP chars and rejects hazards" in {
    val valid = Vector(' ', 'A', '~', 'é', 'ñ', 'α', 'Ж', '東', '京', '한')
    val invalid = Vector(
      '\u0000', '\u001b', '\n', '\r', '\t', '\u007f', '\u0080', '\u009b', '\u00ad', '\u0301',
      '\u0600', '\u1100', '\u1161', '\u11a8', '\u200b', '\u200c', '\u200d', '\u2028', '\u2029',
      '\u202e', '\ud800', '\udfff', '\ufdd0', '\ufe0f', '\ufeff', '\ufffe', '\uffff'
    )
    assert(valid.forall(Unicode.isKeyChar))
    assert(invalid.forall(c => !Unicode.isKeyChar(c)))
  }

  "JLayout.wrap R32 Ellipsis.parse enforces non-empty, safe printable and 1..8 width bounds" in {
    assert(Ellipsis.unicode.value == "…" && Ellipsis.unicode.width == Columns(1))
    assert(Ellipsis.ascii.value == "..." && Ellipsis.ascii.width == Columns(3))
    assert(Ellipsis.parse("a").isRight)
    assert(Ellipsis.parse("12345678").isRight)
    assert(Ellipsis.parse("界界界界").isRight)
    assert(Ellipsis.parse("").isLeft)
    assert(Ellipsis.parse("123456789").isLeft)
    assert(Ellipsis.parse("界界界界a").isLeft)
    assert(Ellipsis.parse("\u001b").isLeft)
    assert(Ellipsis.parse("\n").isLeft)
    assert(Ellipsis.parse("\u0301").isLeft)
    assert(Ellipsis.parse("\u202e").isLeft)
    assert(Ellipsis.parse("\ud800").isLeft)
  }

  "JLayout.wrap R32 truncation applies ellipsis with last kept style and clips narrow budgets" in {
    val line = Line.plain("hello ", Tone.Active) ++ Line.plain("東京世界", Tone.Success)
    assert(line.truncate(Columns(14), Overflow.Ellipsis()).text == "hello 東京世界")
    val ell = line.truncate(Columns(9), Overflow.Ellipsis())
    assert(ell.text == "hello 東…")
    assert(ell.width == Columns(9))
    assert(ell.spans.last.tone == Tone.Success)

    // Odd budget where wide glyph does not fit leaves room before ellipsis
    val odd = line.truncate(Columns(8), Overflow.Ellipsis())
    assert(odd.text == "hello …")
    assert(odd.width == Columns(7) && odd.width.count <= 8)
    assert(odd.spans.last.tone == Tone.Active)

    // Budget narrower than ellipsis clips text without appending marker
    val narrow = line.truncate(Columns(2), Overflow.Ellipsis(Ellipsis.ascii))
    assert(narrow.text == "he" && narrow.width == Columns(2))
    assert(line.truncate(Columns(0), Overflow.Ellipsis()).text == "")

    // Empty leading span does not mask style of first non-empty span when limit == marker width
    val leadingEmpty = Line.plain("", Tone.Normal) ++ Line.plain("東京", Tone.Active)
    val oneCol = leadingEmpty.truncate(Columns(1), Overflow.Ellipsis())
    assert(oneCol.text == "…" && oneCol.spans.last.tone == Tone.Active)
  }

  "JLayout.wrap R32 word and character wrapping preserve styles and terminate at width 1" in {
    val styled = Line.plain("Launch ", Tone.Heading) ++ Line.plain("東京基地 🚀 ready", Tone.Active)
    val wordWrapped = styled.wrap(Columns(10), Wrap.Word)
    assert(wordWrapped.forall(_.width.count <= 10))
    assert(wordWrapped.map(_.text) == Vector("Launch 東", "京基地 🚀", "ready"))
    assert(wordWrapped.head.spans.map(_.tone) == Vector(Tone.Heading, Tone.Active))

    val charWrapped = Line.plain("a東京b", Tone.Success).wrap(Columns(3), Wrap.Character)
    assert(charWrapped.map(_.text) == Vector("a東", "京b"))
    assert(charWrapped.forall(_.width == Columns(3)))

    // Width 1 with wide clusters must terminate cleanly with '?' fallback
    val widthOne = Line.plain("東a", Tone.Failure).wrap(Columns(1), Wrap.Word)
    assert(widthOne.map(_.text) == Vector("?", "a"))
    assert(widthOne.forall(l => l.width == Columns(1) && l.tone == Tone.Failure))

    // Paragraph wrapping splits explicit newlines while keeping blank lines
    val para = View.wrap("First\r\n\n東京 ready", Columns(6), Wrap.Word)
    assert(para.lines.map(_.text) == Vector("First", "", "東京", "ready"))
    assert(View.wrap("abc", Columns(0), Wrap.Word) == View.empty)
  }

  "JLayout.wrap R32 Line.align centers and right-aligns Unicode by display width" in {
    val label = Line.plain("東京", Tone.Heading)
    assert(label.align(Columns(6), Alignment.Left).text == "東京  ")
    assert(label.align(Columns(6), Alignment.Center).text == " 東京 ")
    assert(label.align(Columns(6), Alignment.Right).text == "  東京")
    assert(label.align(Columns(6), Alignment.Right).width == Columns(6))
  }

  "JLayout.unicode R35 Table, Panel, Overlay, Document, Input, Grid, Tabs and Menu align Unicode" in {
    import moonrockz.lander.tui.app.{View as Ui, *}

    // 1. Table borders stay rectangular across CJK, emoji and ASCII cells
    val table = Table(
      Vector(("東京", "🚀"), ("Madrid", "OK")),
      Vector(
        Table.Column[(String, String)]("Base", _._1),
        Table.Column[(String, String)]("St", _._2).align(Alignment.Right)
      )
    ).withTheme(TableTheme.rounded)
    val tableFrame = table.render(Viewport(Columns(30), Rows(8)))
    assert(tableFrame.lines.map(_.width).distinct.size == 1)
    assert(
      tableFrame.lines.forall(l =>
        l.text.endsWith("│") || l.text.endsWith("╮") || l.text.endsWith("┤") || l.text.endsWith("╯")
      )
    )

    // 2. Panel with Unicode title keeps rectangular top and bottom borders
    val panelApp = App[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ => Ui.text("body").panel("東京 🚀"),
      _ => true,
      _ => View.empty
    )
    val panelFrame = TestApp(panelApp, Viewport(Columns(16), Rows(4))).snapshot.frame
    assert(panelFrame.lines.forall(_.width == Columns(16)))
    assert(panelFrame.lines.head.text.startsWith("+") && panelFrame.lines.head.text.endsWith("+"))

    // 3. Overlay covering an odd column inside wide glyphs replaces split halves with spaces
    val bg = Ui.canvas(_ => View(Vector.fill(3)(Line.plain("界界界", Tone.Success))))
    val overlayApp = App[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ => bg.overlay(Ui.text("AB"), Viewport(Columns(2), Rows(1))),
      _ => true,
      _ => View.empty
    )
    val ov = TestApp(overlayApp, Viewport(Columns(6), Rows(3))).snapshot.frame
    assert(ov.lines(1).text == "界AB界")
    val oddOv = TestApp(
      overlayApp.copy(view = _ => bg.overlay(Ui.text("X"), Viewport(Columns(1), Rows(1)))),
      Viewport(Columns(6), Rows(3))
    ).snapshot.frame
    // width=1 centered in 6 -> x=2 -> "界" (0..1) + "X" (2) + " " (right half of col 2..3) + "界" (4..5)
    assert(oddOv.lines(1).text == "界X 界" && oddOv.lines(1).width == Columns(6))

    // 4. Document case-insensitive search handles wide CJK, length-changing 'İ' and Greek final sigma
    val doc = Document(
      Vector(Line.plain("a東京b"), Line.plain("İabc"), Line.plain("ΟΣ"), Line.plain("İstanbul ΟΣ"))
    )
    val foundCjk = doc.find("京")
    assert(foundCjk.cursor == Rows(0) && foundCjk.offset == Columns(3))
    val foundSigma = Document(Vector(Line.plain("ΟΣ"))).find("ΟΣ")
    assert(foundSigma.hasMatch && foundSigma.cursor == Rows(0) && foundSigma.offset == Columns(0))
    val foundMixed = Document(Vector(Line.plain("İstanbul ΟΣ"))).find("ΟΣ")
    assert(foundMixed.hasMatch && foundMixed.offset == Columns(9))
    val mixedApp = App[Document, Document](
      foundMixed,
      (_, d) => Action.Continue(d),
      d => Kit.viewer(Id("doc"), d)(identity),
      _ => true,
      _ => View.empty
    )
    val mixedFrame = TestApp(mixedApp, Viewport(Columns(16), Rows(2))).snapshot.frame
    assert(
      mixedFrame
        .lines(0)
        .spans
        .exists(s => s.text.value == "ΟΣ" && s.style.attributes(Attribute.Underline))
    )
    val docApp = App[Document, Document](
      doc.find("abc"),
      (_, d) => Action.Continue(d),
      d => Kit.viewer(Id("doc"), d)(identity),
      _ => true,
      _ => View.empty
    )
    val docFrame = TestApp(docApp, Viewport(Columns(12), Rows(3))).snapshot.frame
    assert(
      docFrame
        .lines(1)
        .spans
        .exists(s => s.text.value == "abc" && s.style.attributes(Attribute.Underline))
    )

    // 5. Input steps by grapheme cluster, pans wide text and rejects combining/control keys
    val input0 = Input("a東e\u0301")
    assert(input0.caret == Columns(4))
    val input1 = input0.edit(Key.Left)
    assert(input1.caret == Columns(3))
    val input2 = input1.edit(Key.Backspace)
    assert(input2.text == "ae\u0301" && input2.caret == Columns(1))
    val inserted = input2.edit(Key.Text('京')).edit(Key.Text('\u0301')).edit(Key.Text('\u202e'))
    assert(inserted.text == "a京e\u0301" && inserted.caret == Columns(3))
    assert(inserted.edit(Key.Backspace) == input2)

    // 6. Grid editing wide draft at 1x1 renders '?' fallback and drops full cluster on Backspace
    val gridModel = Grid(Vector("a"), (s: String) => s)(
      Grid.Field[String]("Name", identity, Columns(10)).editable((_, s) => Right(s))
    )
    val gridApp = App[Grid[String, String], Grid[String, String]](
      gridModel,
      (_, g) => Action.Continue(g),
      g => Kit.grid(Id("g"), g)(identity, _ => g),
      _ => true,
      _ => View.empty
    )
    val wideEdit = TestApp(gridApp, Viewport(Columns(16), Rows(4)))
      .press(Key.Text('e'))
      .press(Key.Text('東'))
      .press(Key.Text('\u0301')) // rejected combining mark
    assert(wideEdit.state.draft.map(_.text).contains("a東"))
    assert(wideEdit.resize(Viewport(Columns(1), Rows(1))).text == "?")
    assert(wideEdit.press(Key.Backspace).state.draft.map(_.text).contains("a"))

    // 7. Tabs and MenuBar size and align wide Unicode titles cleanly
    val tabsApp = App[String, String](
      "東京",
      (_, s) => Action.Continue(s),
      cur =>
        Kit.tabs(Id("t"), Vector("Estación", "東京", "Résumé"), cur)(identity, identity, Ui.text(_)),
      _ => true,
      _ => View.empty
    )
    val tabsFrame = TestApp(tabsApp, Viewport(Columns(14), Rows(3))).snapshot.frame
    assert(tabsFrame.lines.head.width.count <= 14 && tabsFrame.lines.head.text.contains("[東京]"))

    val menuBar = MenuBar(
      Menu("東京", Vector(Menu.Item.Command("開く 🚀", "open"))),
      Menu("設定", Vector(Menu.Item.Command("保存", "save")))
    )
    val menuApp = App[MenuBar.Open[String], MenuBar.Open[String]](
      menuBar.open,
      (_, m) => Action.Continue(m),
      m => Kit.menuBar(Id("m"), m)(identity, _ => m, m)(Ui.text("body")),
      _ => true,
      _ => View.empty
    )
    val menuFrame = TestApp(menuApp, Viewport(Columns(24), Rows(6))).snapshot.frame
    assert(menuFrame.lines.forall(_.width.count <= 24))
    assert(menuFrame.text.contains("[東京]") && menuFrame.text.contains("開く 🚀"))
  }
end UnicodeTest

class UnicodeLaws extends PropertyTest[Any]:
  override def numSamples = 180
  override def nonRandomSeed = 4219L

  private val hostilePieces: Vector[String] = Vector(
    "a",
    " ",
    "é",
    "e\u0301",
    "界",
    "東",
    "한",
    "\u1100",
    "\u1161",
    "\u11a8",
    "\u1100\u1161",
    "🚀",
    "👩\u200d",
    "\u200d",
    "👩\u200d🚀",
    "\ud83c\uddfa",
    "\ud83c\uddf8",
    "\ud83c\uddfa\ud83c\uddf8",
    "\u2764\ufe0f",
    "\u2764\ufe0e",
    "1\ufe0f\u20e3",
    "\u0301",
    "\ufe0f",
    "\u0600",
    "\u001b",
    "\n",
    "\u009b",
    "\u202e",
    "\u200b",
    "\u200c",
    "\u00ad",
    "\ufeff",
    "\ud800",
    "\udfff",
    "\ufffe"
  )

  private def buildHostile(seed: Int, count: Int): String =
    val sb = new StringBuilder()
    var s = seed
    var i = 0
    while i < count do
      s = s * 1664525 + 1013904223
      val idx = Math.floorMod(s, hostilePieces.size)
      val _ = sb.append(hostilePieces(idx))
      i += 1
    sb.toString

  "JLayout.unicode R31 PrintableCells is idempotent and closed under concatenation" - forAll(
    Gen.int
  ) { seed =>
    val a = PrintableCells.sanitize(buildHostile(seed, 1 + (seed & 7)))
    val b = PrintableCells.sanitize(buildHostile(seed ^ 0x9e3779b9, 1 + ((seed >>> 3) & 7)))
    assert(PrintableCells.sanitize(a.value) == a)
    assert(a.clusters.forall(g => g.width == Columns(1) || g.width == Columns(2)))
    assert(a.width.count == a.clusters.map(_.width.count).sum)
    val joined = PrintableCells.sanitize(a.value + b.value)
    assert(joined.clusters == a.clusters ++ b.clusters)
    assert(joined.width == Columns(a.width.count + b.width.count))
    val twoSpan = Line.plain(a.value, Tone.Active) ++ Line.plain(b.value, Tone.Success)
    assert(twoSpan.width == Line.plain(a.value + b.value).width)
  }

  "JLayout.unicode R31 drop, clip and pad satisfy exact display-column invariants" - forAll(
    Gen.int
  ) { seed =>
    val a = buildHostile(seed, 2 + (seed & 7))
    val b = buildHostile(seed * 31, 2 + ((seed >>> 4) & 7))
    val line = Line.plain(a, Tone.Active) ++ Line.plain(b, Tone.Success)
    val cut = Columns((seed >>> 8) & 15)
    val target = Columns((seed >>> 12) & 15)
    val dropped = line.drop(cut)
    assert(dropped.width == Columns((line.width.count - cut.count).max(0)))
    val clipped = line.clip(target)
    assert(clipped.width.count <= target.count)
    val padded = line.pad(target)
    assert(padded.width == target)
  }

  "JLayout.wrap R32 wrapping and truncation never overflow target width" - forAll(Gen.int) { seed =>
    val a = buildHostile(seed, 3 + (seed & 15))
    val b = buildHostile(seed ^ 0x55aa55aa, 3 + ((seed >>> 4) & 15))
    val line = Line.plain(a, Tone.Heading) ++ Line.plain(b, Tone.Normal)
    val w = Columns((seed >>> 8) & 15)
    val mode = Wrap.values(Math.floorMod(seed >>> 12, Wrap.values.length))
    val wrapped = line.wrap(w, mode)
    if w.count == 0 then assert(wrapped.isEmpty)
    else
      assert(wrapped.nonEmpty)
      assert(wrapped.forall(_.width.count <= w.count))
    val trunc = line.truncate(w, Overflow.Ellipsis())
    assert(trunc.width.count <= w.count)
    val truncAscii = line.truncate(w, Overflow.Ellipsis(Ellipsis.ascii))
    assert(truncAscii.width.count <= w.count)
  }
end UnicodeLaws
