package moonrockz.lander.tui.demo

import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}

/** Simulated Conventional Commit composer exercising multiline editing, undo/redo, fuzzy command
  * palette and OSC 52 clipboard copy without touching git or disk.
  */
object CommitEditor:
  enum CommitType(val prefix: String, val label: String):
    case Feat extends CommitType("feat", "Feature")
    case Fix extends CommitType("fix", "Bug fix")
    case Docs extends CommitType("docs", "Documentation")
    case Refactor extends CommitType("refactor", "Refactor")
    case Test extends CommitType("test", "Tests")
    case Chore extends CommitType("chore", "Chore")

  /** Checked commit subject ensuring a non-blank summary and Conventional Commit header `<= 72`
    * display columns.
    */
  opaque type CommitSubject = String

  object CommitSubject:
    val idealMaxHeaderCols: Int = 50
    val hardMaxHeaderCols: Int = 72

    private val blankMsg: IssueMessage =
      IssueMessage.parse("Subject must not be blank").getOrElse(sys.error("invalid constant"))
    private val tooLongMsg: IssueMessage =
      IssueMessage
        .parse(s"Header exceeds $hardMaxHeaderCols display columns")
        .getOrElse(sys.error("invalid constant"))

    def headerWidth(commitType: CommitType, rawSubject: String): Columns =
      val clean = PrintableCells.sanitize(rawSubject).value.trim
      Line.plain(s"${commitType.prefix}(tui): $clean").width

    def parse(commitType: CommitType, raw: String): Either[IssueMessage, CommitSubject] =
      val clean = PrintableCells.sanitize(raw).value.trim
      if clean.isEmpty then Left(blankMsg)
      else if headerWidth(commitType, clean).count > hardMaxHeaderCols then Left(tooLongMsg)
      else Right(clean)

    extension (subject: CommitSubject) def text: String = subject
  end CommitSubject

  enum HeaderHealth(val severity: Severity):
    case Good extends HeaderHealth(Severity.Success)
    case Warning extends HeaderHealth(Severity.Warning)
    case Invalid extends HeaderHealth(Severity.Error)

  enum PaletteMode:
    case Closed
    case Open(search: Kit.Search)

  enum StagedChange(val code: String, val tone: Tone):
    case Added extends StagedChange("A", Tone.Success)
    case Modified extends StagedChange("M", Tone.Active)

  final case class StagedFile(change: StagedChange, path: PrintableCells)

  val stagedFiles: Vector[StagedFile] = Vector(
    StagedFile(StagedChange.Added, PrintableCells.sanitize("tui/app/Editor.scala")),
    StagedFile(StagedChange.Added, PrintableCells.sanitize("tui/app/History.scala")),
    StagedFile(StagedChange.Added, PrintableCells.sanitize("tui/app/Fuzzy.scala")),
    StagedFile(StagedChange.Added, PrintableCells.sanitize("tui/app/Clipboard.scala")),
    StagedFile(StagedChange.Modified, PrintableCells.sanitize("tui-terminal/Tui.scala"))
  )

  enum CommitTrailer(val line: String):
    case BreakingChange extends CommitTrailer("BREAKING CHANGE: describe migration path")
    case CoAuthoredBy extends CommitTrailer("Co-authored-by: Mission Control <bot@moonrockz.io>")

  private val sidebarScope = Id("sidebar")
  private val editorScope = Id("editor")
  val subjectFieldId: Id = editorScope / Id("subject")
  val bodyFieldId: Id = editorScope / Id("body")
  val paletteId: Id = Id("commit-palette")

  private val subjectLabel: FieldLabel =
    FieldLabel.parse("Subject").getOrElse(sys.error("invalid label"))

  private val defaultBodyText: String =
    """Add grapheme-accurate multiline editing, bounded undo/redo,
      |Unicode fuzzy command search and OSC 52 clipboard support.
      |
      |- Preserve preferred display columns across short lines
      |- Keep plain stderr and machine stdout escape-free""".stripMargin

  final case class State(
      commitType: CommitType = CommitType.Feat,
      subject: Input = Input("add multiline editor and fuzzy search"),
      body: EditorState = EditorState.fromText(defaultBodyText),
      lineNumbers: LineNumbers = LineNumbers.Shown,
      yank: Option[ClipboardText] = None,
      palette: PaletteMode = PaletteMode.Closed,
      toasts: ToastStack = ToastStack.empty(),
      issueCursor: Rows = Rows(0),
      scroll: ScrollState = ScrollState()
  ):
    def subjectParsed: Either[IssueMessage, CommitSubject] =
      CommitSubject.parse(commitType, subject.text)

    def headerCols: Columns = CommitSubject.headerWidth(commitType, subject.text)

    def headerHealth: HeaderHealth = subjectParsed match
      case Left(_) => HeaderHealth.Invalid
      case Right(_) =>
        if headerCols.count <= CommitSubject.idealMaxHeaderCols then HeaderHealth.Good
        else HeaderHealth.Warning

    def headerBadgeLabel: String =
      if subject.text.trim.isEmpty then "EMPTY"
      else s"${headerCols.count}/${CommitSubject.hardMaxHeaderCols}"

    def issues: Vector[ValidationIssue] =
      subjectParsed.left.toOption
        .map(msg => ValidationIssue(Some(subjectFieldId), subjectLabel, msg))
        .toVector

    def formattedHeader: String =
      s"${commitType.prefix}(tui): ${PrintableCells.sanitize(subject.text).value.trim}"

    def formattedMessage: String =
      val bodyStr = body.text.trim
      if bodyStr.isEmpty then formattedHeader
      else s"$formattedHeader\n\n$bodyStr"

    def isAnimating: Boolean = toasts.hasExpiring
  end State

  enum Msg:
    case EditSubject(next: Input)
    case BodyEvent(event: EditorEvent)
    case SetType(commitType: CommitType)
    case ToggleLineNumbers
    case InsertTrailer(trailer: CommitTrailer)
    case UndoBody
    case RedoBody
    case CopyCommit
    case PasteYankSubject
    case PasteYankBody
    case OpenPalette
    case FilterPalette(search: Kit.Search)
    case ClosePalette
    case MoveIssue(row: Rows)
    case JumpToField(target: Id)
    case Scroll(next: ScrollState)
    case ClearBody
    case ResetDraft
    case Tick
    case DismissToast(id: ToastId)
    case Quit
  end Msg

  private def paletteItems: Vector[Kit.PaletteItem[Msg]] = Vector(
    Kit.PaletteItem("Copy full commit message", Msg.CopyCommit, Some("OSC 52")),
    Kit.PaletteItem("Type: feat (Feature)", Msg.SetType(CommitType.Feat), Some("feat(tui)")),
    Kit.PaletteItem("Type: fix (Bug fix)", Msg.SetType(CommitType.Fix), Some("fix(tui)")),
    Kit.PaletteItem("Type: docs (Documentation)", Msg.SetType(CommitType.Docs), Some("docs(tui)")),
    Kit.PaletteItem(
      "Type: refactor (Refactor)",
      Msg.SetType(CommitType.Refactor),
      Some("refactor(tui)")
    ),
    Kit.PaletteItem("Type: test (Tests)", Msg.SetType(CommitType.Test), Some("test(tui)")),
    Kit.PaletteItem("Type: chore (Chore)", Msg.SetType(CommitType.Chore), Some("chore(tui)")),
    Kit.PaletteItem(
      "Insert BREAKING CHANGE trailer",
      Msg.InsertTrailer(CommitTrailer.BreakingChange),
      Some("Trailer")
    ),
    Kit.PaletteItem(
      "Insert Co-authored-by trailer",
      Msg.InsertTrailer(CommitTrailer.CoAuthoredBy),
      Some("Trailer")
    ),
    Kit.PaletteItem("Undo body edit", Msg.UndoBody, Some("Ctrl+Z")),
    Kit.PaletteItem("Redo body edit", Msg.RedoBody, Some("Ctrl+Y")),
    Kit.PaletteItem("Toggle line numbers", Msg.ToggleLineNumbers, Some("Gutter")),
    Kit.PaletteItem("Clear commit body", Msg.ClearBody, Some("Body")),
    Kit.PaletteItem("Reset simulated draft", Msg.ResetDraft, Some("Defaults"))
  )

  private def pushToast(s: State, severity: Severity, title: String, detail: String): State =
    val (nextToasts, _) = s.toasts.push(severity, title, detail)
    s.copy(toasts = nextToasts)

  private def update(s: State, msg: Msg): Action[State] = msg match
    case Msg.EditSubject(next) =>
      Action.Continue(s.copy(subject = next))
    case Msg.BodyEvent(EditorEvent.Change(next)) =>
      Action.Continue(s.copy(body = next))
    case Msg.BodyEvent(EditorEvent.Copy(clip)) =>
      val next = pushToast(
        s.copy(yank = Some(clip)),
        Severity.Success,
        "Copied selection",
        s"${clip.utf8Bytes} UTF-8 bytes sent via OSC 52"
      )
      Action.Copy(next, clip)
    case Msg.BodyEvent(EditorEvent.Cut(nextEd, clip)) =>
      val next = pushToast(
        s.copy(body = nextEd, yank = Some(clip)),
        Severity.Info,
        "Cut selection",
        s"${clip.utf8Bytes} UTF-8 bytes copied to clipboard"
      )
      Action.Copy(next, clip)
    case Msg.SetType(t) =>
      Action.Continue(
        pushToast(
          s.copy(commitType = t, palette = PaletteMode.Closed),
          Severity.Info,
          s"Commit type: ${t.prefix}",
          t.label
        )
      )
    case Msg.ToggleLineNumbers =>
      val nextMode =
        if s.lineNumbers == LineNumbers.Shown then LineNumbers.Hidden else LineNumbers.Shown
      Action.Continue(s.copy(lineNumbers = nextMode, palette = PaletteMode.Closed))
    case Msg.InsertTrailer(trailer) =>
      val prefix = if s.body.text.trim.isEmpty then "" else "\n\n"
      val nextBuf = s.body.buffer.moveDocEnd().insert(PasteText.fromRaw(prefix + trailer.line))
      val nextBody = s.body.updateBuffer(nextBuf, EditGroup.Standalone)
      val next = pushToast(
        s.copy(body = nextBody, palette = PaletteMode.Closed),
        Severity.Success,
        "Trailer inserted",
        "Appended to commit body"
      )
      Action.Focus(next, bodyFieldId)
    case Msg.UndoBody =>
      val next = s.copy(body = s.body.undo, palette = PaletteMode.Closed)
      Action.Continue(next)
    case Msg.RedoBody =>
      val next = s.copy(body = s.body.redo, palette = PaletteMode.Closed)
      Action.Continue(next)
    case Msg.CopyCommit =>
      val clip = ClipboardText.fromRaw(s.formattedMessage)
      val next = pushToast(
        s.copy(yank = Some(clip), palette = PaletteMode.Closed),
        Severity.Success,
        "Commit copied",
        s"${clip.utf8Bytes} UTF-8 bytes (Ctrl+V or OSC 52)"
      )
      Action.Copy(next, clip)
    case Msg.PasteYankSubject =>
      s.yank match
        case None => Action.Continue(s)
        case Some(clip) => Action.Continue(s.copy(subject = s.subject.paste(clip.toPaste)))
    case Msg.PasteYankBody =>
      s.yank match
        case None => Action.Continue(s)
        case Some(clip) =>
          val nextBuf = s.body.buffer.insert(clip.toPaste)
          Action.Continue(s.copy(body = s.body.updateBuffer(nextBuf, EditGroup.Standalone)))
    case Msg.OpenPalette =>
      Action.Continue(s.copy(palette = PaletteMode.Open(Kit.Search())))
    case Msg.FilterPalette(search) =>
      Action.Continue(s.copy(palette = PaletteMode.Open(search)))
    case Msg.ClosePalette =>
      Action.Continue(s.copy(palette = PaletteMode.Closed))
    case Msg.MoveIssue(r) =>
      Action.Continue(s.copy(issueCursor = r))
    case Msg.JumpToField(target) =>
      Action.Focus(s.copy(scroll = ScrollState()), target)
    case Msg.Scroll(sc) =>
      Action.Continue(s.copy(scroll = sc))
    case Msg.ClearBody =>
      val nextBody = s.body.updateBuffer(TextBuffer.empty, EditGroup.Standalone)
      Action.Continue(s.copy(body = nextBody, palette = PaletteMode.Closed))
    case Msg.ResetDraft =>
      val next = pushToast(State(), Severity.Warning, "Draft reset", "Restored simulated commit.")
      Action.Continue(next)
    case Msg.Tick =>
      Action.Continue(s.copy(toasts = s.toasts.tick))
    case Msg.DismissToast(id) =>
      Action.Continue(s.copy(toasts = s.toasts.dismiss(id)))
    case Msg.Quit =>
      Action.Exit(s)
  end update

  private def view(s: State): View[Msg] = View.responsive { area =>
    val stagedRows = stagedFiles.map { f =>
      View.line(Line.plain(s"${f.change.code} ", f.change.tone) ++ Line.plain(f.path.value))
    }
    val statusBadges = View
      .hstack(gap = Columns(1))(
        Kit.badge(s.commitType.prefix.toUpperCase(java.util.Locale.ROOT), Severity.Info),
        Kit.badge(s.headerBadgeLabel, s.headerHealth.severity)
      )
      .fitHeight
    val historyBadges = View
      .hstack(gap = Columns(1))(
        Kit.badge(s"Undo ${s.body.undoCount}", Severity.Info),
        Kit.badge(s"Redo ${s.body.redoCount}", Severity.Info)
      )
      .fitHeight
    val sidebar = View
      .vstack(gap = Rows(1))(
        statusBadges,
        historyBadges,
        Kit.divider(Some("Staged (simulated)")),
        View.vstack()(stagedRows*).fitHeight,
        Kit.divider(Some("Actions")),
        Kit.button(Id("palette-btn"), "Commands (Ctrl+P)", Msg.OpenPalette),
        Kit.button(Id("copy-btn"), "Copy commit", Msg.CopyCommit)
      )
      .panel("Commit")
      .scope(sidebarScope)

    val subjectNote: FieldNote = s.subjectParsed match
      case Left(err) => FieldNote.Error(err.value)
      case Right(_) =>
        val w = s.headerCols.count
        if w <= CommitSubject.idealMaxHeaderCols then
          FieldNote.Hint(s"Header: ${s.formattedHeader} ($w/50 ideal)")
        else FieldNote.Hint(s"Header is $w/72 cols — consider trimming under 50.")

    val issues = s.issues
    val validationBlock: Vector[View[Msg]] =
      if issues.isEmpty then Vector.empty
      else
        Vector(
          Kit.validationSummary(Id("validation"), issues, s.issueCursor)(
            Msg.MoveIssue.apply,
            Msg.JumpToField.apply
          )
        )

    val subjectInput = Kit
      .textField(Id("subject"), s.subject, "concise summary")(Msg.EditSubject.apply)
      .shortcuts(Shortcut(Key.Ctrl(Control.V), "Paste yank", Msg.PasteYankSubject))

    val bodyEditor = Kit
      .textArea(
        Id("body"),
        s.body,
        placeholder = "Explain why this change is needed...",
        lineNumbers = s.lineNumbers,
        tabPolicy = TabPolicy.FocusTraversal
      )(Msg.BodyEvent.apply)
      .shortcuts(Shortcut(Key.Ctrl(Control.V), "Paste yank", Msg.PasteYankBody))
      .minHeight(Rows(6))

    val cardFooter = View
      .hstack(gap = Columns(1))(
        Kit.button(Id("undo-btn"), "Undo", Msg.UndoBody).fitWidth,
        Kit.button(Id("redo-btn"), "Redo", Msg.RedoBody).fitWidth,
        Kit.button(Id("reset-btn"), "Reset", Msg.ResetDraft).fitWidth
      )
      .fitHeight

    val composerCard = Kit
      .card(
        Some(s"Conventional Commit (${s.commitType.prefix})"),
        Some(Line.plain(s" ${s.headerBadgeLabel} ", s.headerHealth.severity.tone)),
        Some(cardFooter)
      )(
        View.vstack(gap = Rows(1))(
          Kit.field("Subject", subjectInput, subjectNote),
          Kit.field(
            "Body (Alt+C Copy · Ctrl+X Cut · Ctrl+Z/Y Undo/Redo)",
            bodyEditor,
            FieldNote.Hint(
              s"${s.body.buffer.lineCount} lines · Ln ${s.body.buffer.caretPos.line.index + 1}, Col ${s.body.buffer.caretPos.column.index + 1}"
            )
          )
        )
      )
      .fitHeight

    val mainBody = View.vstack(gap = Rows(1))((validationBlock :+ composerCard)*)
    val mainPane = Kit
      .scroll(Id("scroll"), s.scroll)(mainBody)(Msg.Scroll.apply)
      .panel("Message Composer")
      .scope(editorScope)

    val workspace = Workspace(Vector(sidebar), mainPane, Columns(32))

    val yankHint = s.yank.fold("Clipboard: empty")(c => s"Yank: ${c.utf8Bytes}B")
    val status = Kit.statusBar(
      left = Vector(Line.plain(s" ${s.commitType.prefix}(tui)"), Line.plain(yankHint)),
      center = Vector(Line.plain(s"Undo:${s.body.undoCount} Redo:${s.body.redoCount}")),
      right = Vector(Line.plain("Ctrl+P Palette"), Line.plain("Alt+C Copy"), Line.plain("q Quit "))
    )

    val root = if area.rows.count < 4 then workspace else View.column(workspace, status)
    val layered = s.palette match
      case PaletteMode.Closed => root
      case PaletteMode.Open(search) =>
        root.overlay(
          Kit.fuzzyPalette(paletteId, paletteItems, search)(
            Msg.FilterPalette.apply,
            Msg.ClosePalette
          ),
          Viewport(Columns(58), Rows(14)),
          Some(Msg.ClosePalette)
        )

    layered.withToasts(s.toasts, ToastCorner.TopRight, Some(Msg.DismissToast.apply))
  }

  def application(theme: Theme): App[State, Msg] = App(
    State(),
    update,
    view,
    s => !s.isAnimating,
    s =>
      val bodyLines = s.formattedMessage.split("\n", -1).toVector.map(Line.plain(_))
      Block(Line.plain("Moon Lander commit draft (simulated)") +: bodyLines)
    ,
    (_, key) =>
      key match
        case Key.Ctrl(Control.P) => Some(Msg.OpenPalette)
        case Key.Text('q') => Some(Msg.Quit)
        case _ => None
    ,
    theme
  )

  val app: App[State, Msg] = application(
    Theme.dark.copy(borders = TableBorders.rounded, table = TableTheme.rounded)
  )
end CommitEditor
