package moonrockz.lander.tui.demo

import moonrockz.lander.tui.{View as Block, *}
import moonrockz.lander.tui.app.{View, *}

/** Simulated Mission Control settings workspace. All edits live in memory. */
object Settings:
  enum Section(val title: String, val summary: String):
    case General extends Section("General", "Identity, runtime and logging")
    case Transport extends Section("Transport", "Endpoint and enabled modules")
    case Security extends Section("Security", "Credentials and policy checks")

  enum RuntimeTarget(val label: String):
    case Jvm extends RuntimeTarget("JVM 25")
    case Js extends RuntimeTarget("Scala.js")
    case Native extends RuntimeTarget("Scala Native")

  enum LogLevel(val label: String):
    case Debug extends LogLevel("Debug")
    case Info extends LogLevel("Info")
    case Warn extends LogLevel("Warn")
    case Error extends LogLevel("Error")

  enum Capability(val label: String):
    case Logging extends Capability("Logging")
    case Config extends Capability("Config")
    case Actors extends Capability("Actors")
    case SignalR extends Capability("SignalR")
    case Tui extends Capability("TUI")

  enum BannerState:
    case Visible, Dismissed

  enum PopoverState:
    case Closed, Help

  /** Non-blank sanitized service identifier for simulated settings. */
  opaque type ServiceName = String

  object ServiceName:
    private val blankMsg: IssueMessage =
      IssueMessage.parse("Must not be blank").getOrElse(sys.error("invalid constant"))

    def parse(raw: String): Either[IssueMessage, ServiceName] =
      val clean = PrintableCells.sanitize(raw).value.trim
      if clean.nonEmpty then Right(clean) else Left(blankMsg)

    extension (name: ServiceName) def text: String = name

  /** HTTP/HTTPS control-plane endpoint URL. */
  opaque type EndpointUrl = String

  object EndpointUrl:
    private val schemeMsg: IssueMessage =
      IssueMessage
        .parse("Start with https:// or http://")
        .getOrElse(sys.error("invalid constant"))

    def parse(raw: String): Either[IssueMessage, EndpointUrl] =
      val clean = PrintableCells.sanitize(raw).value.trim
      if clean.startsWith("https://") || clean.startsWith("http://") then Right(clean)
      else Left(schemeMsg)

    extension (url: EndpointUrl) def text: String = url

  /** Secret API token containing at least 4 display clusters; never exposed cleartext in summaries.
    */
  opaque type ApiToken = String

  object ApiToken:
    private val shortMsg: IssueMessage =
      IssueMessage
        .parse("Require at least 4 characters")
        .getOrElse(sys.error("invalid constant"))

    def parse(raw: String): Either[IssueMessage, ApiToken] =
      val cells = PrintableCells.sanitize(raw)
      if cells.clusters.size >= 4 then Right(cells.value) else Left(shortMsg)

    extension (token: ApiToken)
      def text: String = token
      def masked: String = "•" * PrintableCells.sanitize(token).clusters.size

  enum VerifyPhase:
    case Idle
    case Checking(frame: SpinnerFrame, remaining: PositiveTicks, candidate: SavedSnapshot)

    def isActive: Boolean = this match
      case Idle => false
      case Checking(_, _, _) => true

  enum SaveStatus(val label: String, val severity: Severity):
    case Saved extends SaveStatus("SAVED", Severity.Success)
    case Dirty extends SaveStatus("UNSAVED", Severity.Warning)
    case Invalid extends SaveStatus("INVALID", Severity.Error)

  final case class SavedSnapshot(
      serviceName: ServiceName,
      endpoint: EndpointUrl,
      apiToken: ApiToken,
      runtime: RuntimeTarget,
      logLevel: LogLevel,
      capabilities: Set[Capability],
      autoReconnect: ToggleState,
      jsonLogs: ToggleState,
      verifyTls: CheckState,
      strictSchema: CheckState
  )

  private val sidebarScope = Id("sidebar")
  private val contentScope = Id("content")
  val serviceFieldId: Id = contentScope / Id("service-name")
  val endpointFieldId: Id = contentScope / Id("endpoint")
  val tokenFieldId: Id = contentScope / Id("api-token")
  val runtimeSelectId: Id = contentScope / Id("runtime")
  val helpButtonId: Id = sidebarScope / Id("help-btn")

  private val serviceLabel: FieldLabel =
    FieldLabel.parse("Service name").getOrElse(sys.error("invalid label"))
  private val endpointLabel: FieldLabel =
    FieldLabel.parse("Endpoint").getOrElse(sys.error("invalid label"))
  private val tokenLabel: FieldLabel =
    FieldLabel.parse("API token").getOrElse(sys.error("invalid label"))

  final case class State(
      section: Section = Section.General,
      serviceName: Input = Input("lander-worker"),
      endpoint: Input = Input("https://control.moonrockz.io"),
      apiToken: Input = Input("ml_live_9481"),
      runtime: SelectState[RuntimeTarget] = SelectState.Closed(RuntimeTarget.Jvm),
      logLevel: LogLevel = LogLevel.Info,
      capabilities: MultiSelectState[Capability] =
        MultiSelectState(Rows(0), Set(Capability.Logging, Capability.Config, Capability.Tui)),
      autoReconnect: ToggleState = ToggleState.On,
      jsonLogs: ToggleState = ToggleState.On,
      verifyTls: CheckState = CheckState.Checked,
      strictSchema: CheckState = CheckState.Checked,
      filter: Input = Input(""),
      banner: BannerState = BannerState.Visible,
      popover: PopoverState = PopoverState.Closed,
      verify: VerifyPhase = VerifyPhase.Idle,
      toasts: ToastStack = ToastStack.empty(),
      scroll: ScrollState = ScrollState(),
      issueCursor: Rows = Rows(0),
      saved: SavedSnapshot = initialSnapshot
  ):
    def serviceError: Option[IssueMessage] = ServiceName.parse(serviceName.text).left.toOption
    def endpointError: Option[IssueMessage] = EndpointUrl.parse(endpoint.text).left.toOption
    def tokenError: Option[IssueMessage] = ApiToken.parse(apiToken.text).left.toOption

    def parsedSnapshot: Either[Vector[ValidationIssue], SavedSnapshot] =
      val svc = ServiceName.parse(serviceName.text)
      val ep = EndpointUrl.parse(endpoint.text)
      val tok = ApiToken.parse(apiToken.text)
      (svc, ep, tok) match
        case (Right(s), Right(e), Right(t)) =>
          Right(
            SavedSnapshot(
              s,
              e,
              t,
              runtime.selected,
              logLevel,
              capabilities.selected,
              autoReconnect,
              jsonLogs,
              verifyTls,
              strictSchema
            )
          )
        case _ =>
          val errs = Vector.newBuilder[ValidationIssue]
          svc.left.foreach(m => errs += ValidationIssue(Some(serviceFieldId), serviceLabel, m))
          ep.left.foreach(m => errs += ValidationIssue(Some(endpointFieldId), endpointLabel, m))
          tok.left.foreach(m => errs += ValidationIssue(Some(tokenFieldId), tokenLabel, m))
          Left(errs.result())
      end match
    end parsedSnapshot

    def issues: Vector[ValidationIssue] = parsedSnapshot.left.getOrElse(Vector.empty)

    def saveStatus: SaveStatus = parsedSnapshot match
      case Left(_) => SaveStatus.Invalid
      case Right(snap) => if snap == saved then SaveStatus.Saved else SaveStatus.Dirty

    def isAnimating: Boolean = verify.isActive || toasts.hasExpiring

    def matchingSections: Vector[Section] =
      val q = filter.text.trim.toLowerCase(java.util.Locale.ROOT)
      if q.isEmpty then Section.values.toVector
      else
        Section.values.toVector.filter(sec =>
          sec.title.toLowerCase(java.util.Locale.ROOT).contains(q) ||
            sec.summary.toLowerCase(java.util.Locale.ROOT).contains(q)
        )
  end State

  private val initialSnapshot: SavedSnapshot = SavedSnapshot(
    ServiceName.parse("lander-worker").fold(m => sys.error(m.value), identity),
    EndpointUrl.parse("https://control.moonrockz.io").fold(m => sys.error(m.value), identity),
    ApiToken.parse("ml_live_9481").fold(m => sys.error(m.value), identity),
    RuntimeTarget.Jvm,
    LogLevel.Info,
    Set(Capability.Logging, Capability.Config, Capability.Tui),
    ToggleState.On,
    ToggleState.On,
    CheckState.Checked,
    CheckState.Checked
  )

  enum Msg:
    case SelectSection(section: Section)
    case EditService(next: Input)
    case EditEndpoint(next: Input)
    case EditToken(next: Input)
    case EditFilter(next: Input)
    case ClearFilter
    case ChangeRuntime(next: SelectState[RuntimeTarget])
    case SelectLogLevel(level: LogLevel)
    case ChangeCapabilities(next: MultiSelectState[Capability])
    case ToggleReconnect(next: ToggleState)
    case ToggleJsonLogs(next: ToggleState)
    case ToggleTls(next: CheckState)
    case ToggleStrict(next: CheckState)
    case DismissBanner
    case ToggleHelp(state: PopoverState)
    case MoveIssue(row: Rows)
    case JumpToField(target: Id)
    case Scroll(next: ScrollState)
    case StartVerify
    case ResetDefaults
    case Tick
    case DismissToast(id: ToastId)
    case Quit
  end Msg

  private val verifyTicks: PositiveTicks = PositiveTicks.parse(5).getOrElse(PositiveTicks.one)
  private val shortToast: ToastLifetime =
    ToastLifetime.ticks(4).getOrElse(ToastLifetime.default)

  private def sectionFor(target: Id): Option[Section] =
    if target == serviceFieldId || target == runtimeSelectId then Some(Section.General)
    else if target == endpointFieldId then Some(Section.Transport)
    else if target == tokenFieldId then Some(Section.Security)
    else None

  private def editForm(s: State)(f: State => State): Action[State] =
    val next = f(s)
    Action.Continue(if next.verify.isActive then next.copy(verify = VerifyPhase.Idle) else next)

  private def update(s: State, msg: Msg): Action[State] = msg match
    case Msg.SelectSection(sec) =>
      Action.Continue(s.copy(section = sec, scroll = ScrollState()))
    case Msg.EditService(next) => editForm(s)(_.copy(serviceName = next))
    case Msg.EditEndpoint(next) => editForm(s)(_.copy(endpoint = next))
    case Msg.EditToken(next) => editForm(s)(_.copy(apiToken = next))
    case Msg.EditFilter(next) =>
      val updated = s.copy(filter = next)
      val matched = updated.matchingSections
      val activeSec =
        if matched.contains(s.section) then s.section else matched.headOption.getOrElse(s.section)
      Action.Continue(updated.copy(section = activeSec))
    case Msg.ClearFilter =>
      Action.Continue(s.copy(filter = Input(""), section = Section.General))
    case Msg.ChangeRuntime(next) => editForm(s)(_.copy(runtime = next))
    case Msg.SelectLogLevel(lvl) => editForm(s)(_.copy(logLevel = lvl))
    case Msg.ChangeCapabilities(next) => editForm(s)(_.copy(capabilities = next))
    case Msg.ToggleReconnect(next) => editForm(s)(_.copy(autoReconnect = next))
    case Msg.ToggleJsonLogs(next) => editForm(s)(_.copy(jsonLogs = next))
    case Msg.ToggleTls(next) => editForm(s)(_.copy(verifyTls = next))
    case Msg.ToggleStrict(next) => editForm(s)(_.copy(strictSchema = next))
    case Msg.DismissBanner => Action.Continue(s.copy(banner = BannerState.Dismissed))
    case Msg.ToggleHelp(st) => Action.Continue(s.copy(popover = st))
    case Msg.MoveIssue(r) => Action.Continue(s.copy(issueCursor = r))
    case Msg.JumpToField(target) =>
      val nextSec = sectionFor(target).getOrElse(s.section)
      val nextFilter = if s.matchingSections.contains(nextSec) then s.filter else Input("")
      Action.Focus(s.copy(section = nextSec, filter = nextFilter, scroll = ScrollState()), target)
    case Msg.Scroll(sc) => Action.Continue(s.copy(scroll = sc))
    case Msg.StartVerify =>
      if s.verify.isActive then Action.Continue(s)
      else
        s.parsedSnapshot match
          case Left(errs) =>
            val (toasts, _) = s.toasts.push(
              Severity.Error,
              "Validation failed",
              s"Fix ${errs.size} issue(s) before saving.",
              ToastLifetime.default
            )
            Action.Continue(s.copy(toasts = toasts))
          case Right(candidate) =>
            val (toasts, _) = s.toasts.push(
              Severity.Info,
              "Verifying configuration",
              s"Checking ${candidate.runtime.label} profile...",
              shortToast
            )
            Action.Continue(
              s.copy(
                verify = VerifyPhase.Checking(SpinnerFrame.zero, verifyTicks, candidate),
                toasts = toasts
              )
            )
    case Msg.ResetDefaults =>
      val (toasts, _) =
        s.toasts.push(Severity.Warning, "Defaults restored", "Simulated profile reset.")
      Action.Continue(
        State(
          banner = s.banner,
          toasts = toasts
        )
      )
    case Msg.Tick =>
      val tickedToasts = s.toasts.tick
      s.verify match
        case VerifyPhase.Idle =>
          Action.Continue(s.copy(toasts = tickedToasts))
        case VerifyPhase.Checking(frame, rem, candidate) =>
          rem.decrement match
            case Some(left) =>
              Action.Continue(
                s.copy(
                  verify = VerifyPhase.Checking(frame.next, left, candidate),
                  toasts = tickedToasts
                )
              )
            case None =>
              val (doneToasts, _) = tickedToasts.push(
                Severity.Success,
                "Settings saved",
                s"${ServiceName.text(candidate.serviceName)} (${candidate.runtime.label}) ready."
              )
              Action.Continue(
                s.copy(
                  verify = VerifyPhase.Idle,
                  saved = candidate,
                  toasts = doneToasts
                )
              )
      end match
    case Msg.DismissToast(id) => Action.Continue(s.copy(toasts = s.toasts.dismiss(id)))
    case Msg.Quit => Action.Exit(s)
  end update

  private def sectionBody(s: State): View[Msg] =
    val matched = s.matchingSections
    if matched.isEmpty then
      Kit.emptyState(
        "No matching settings",
        s"No section matched '${s.filter.text}'. Clear the filter to restore all sections.",
        Some(Kit.button(Id("clear-filter"), "Clear filter", Msg.ClearFilter))
      )
    else
      val alertView: Vector[View[Msg]] = s.banner match
        case BannerState.Visible =>
          Vector(
            Kit
              .alert(
                Id("sim-banner"),
                Severity.Info,
                "Simulated configuration",
                "Changes remain in memory until you exit.",
                Msg.DismissBanner
              )
              .fitHeight
          )
        case BannerState.Dismissed => Vector.empty

      val issues = s.issues
      val validationView: Vector[View[Msg]] =
        if issues.isEmpty then Vector.empty
        else
          Vector(
            Kit.validationSummary(Id("validation"), issues, s.issueCursor)(
              Msg.MoveIssue.apply,
              Msg.JumpToField.apply
            )
          )

      val formCard: View[Msg] = s.section match
        case Section.General =>
          val serviceNote = s.serviceError.fold[FieldNote](
            FieldNote.Hint("Lowercase identifier for logs and metrics.")
          )(m => FieldNote.Error(m.value))
          Kit
            .card(
              Some("General"),
              Some(Line.plain(s" ${s.saveStatus.label} ", s.saveStatus.severity.tone)),
              Some(
                View
                  .hstack(gap = Columns(2))(
                    Kit.button(Id("save-btn"), "Verify & Save", Msg.StartVerify).fitWidth,
                    Kit.button(Id("reset-btn"), "Reset", Msg.ResetDefaults).fitWidth
                  )
                  .fitHeight
              )
            )(
              View.vstack(gap = Rows(1))(
                Kit.field(
                  "Service name",
                  Kit.textField(Id("service-name"), s.serviceName, "lander-worker")(
                    Msg.EditService.apply
                  ),
                  serviceNote
                ),
                Kit.field(
                  "Runtime target",
                  Kit.select(Id("runtime"), RuntimeTarget.values.toVector, s.runtime)(
                    _.label,
                    Msg.ChangeRuntime.apply
                  ),
                  FieldNote.Hint("Press Enter or click to choose a compilation target.")
                ),
                Kit.divider(Some("Diagnostics")),
                Kit.field(
                  "Log level",
                  Kit.radioGroup(
                    Id("log-level"),
                    LogLevel.values.toVector,
                    s.logLevel,
                    Orientation.Horizontal
                  )(_.label, Msg.SelectLogLevel.apply)
                ),
                Kit.toggle(Id("json-logs"), "Structured JSONL logs", s.jsonLogs)(
                  Msg.ToggleJsonLogs.apply
                )
              )
            )
            .fitHeight
        case Section.Transport =>
          val endpointNote =
            s.endpointError.fold[FieldNote](FieldNote.None)(m => FieldNote.Error(m.value))
          Kit
            .card(
              Some("Transport & Capabilities"),
              Some(Line.plain(s" ${s.capabilities.selected.size} active ", Tone.Heading)),
              Some(Kit.button(Id("save-btn"), "Verify & Save", Msg.StartVerify).fitWidth)
            )(
              View.vstack(gap = Rows(1))(
                Kit.field(
                  "Control-plane endpoint",
                  Kit.textField(Id("endpoint"), s.endpoint, "https://control.moonrockz.io")(
                    Msg.EditEndpoint.apply
                  ),
                  endpointNote
                ),
                Kit.toggle(Id("reconnect"), "Auto-reconnect on drop", s.autoReconnect)(
                  Msg.ToggleReconnect.apply
                ),
                Kit.divider(Some("Enabled capabilities")),
                Kit.multiSelect(Id("caps"), Capability.values.toVector, s.capabilities)(
                  _.label,
                  Msg.ChangeCapabilities.apply
                )
              )
            )
            .fitHeight
        case Section.Security =>
          val tokenNote = s.tokenError.fold[FieldNote](
            FieldNote.Hint("Masked on screen and in plain summaries; supports bracketed paste.")
          )(m => FieldNote.Error(m.value))
          Kit
            .card(
              Some("Security & Policy"),
              Some(Line.plain(" MASKED ", Tone.Active)),
              Some(Kit.button(Id("save-btn"), "Verify & Save", Msg.StartVerify).fitWidth)
            )(
              View.vstack(gap = Rows(1))(
                Kit.field(
                  "API token",
                  Kit.passwordField(Id("api-token"), s.apiToken, "enter token")(
                    Msg.EditToken.apply
                  ),
                  tokenNote
                ),
                Kit.divider(Some("Checks")),
                Kit.checkbox(Id("tls"), "Verify TLS certificates", s.verifyTls)(
                  Msg.ToggleTls.apply
                ),
                Kit.checkbox(Id("schema"), "Strict OpenSpec schema validation", s.strictSchema)(
                  Msg.ToggleStrict.apply
                )
              )
            )
            .fitHeight

      val body = View.vstack(gap = Rows(1))((alertView ++ validationView :+ formCard)*)
      Kit.scroll(Id("scroll"), s.scroll)(body)(Msg.Scroll.apply)
    end if
  end sectionBody

  private def view(s: State): View[Msg] = View.responsive { area =>
    val matched = s.matchingSections
    val picker =
      Picker(if matched.isEmpty then Section.values.toVector else matched)(identity, _.title)
        .select(s.section)
    val navList = Kit.list[Section, Section, Msg](Id("sections"), picker)(
      sec => Line.plain(sec.title),
      next => Msg.SelectSection(next.current.getOrElse(s.section)),
      Msg.SelectSection.apply
    )
    val filterField =
      Kit.textField(Id("filter"), s.filter, "filter...")(Msg.EditFilter.apply)
    val helpBtn =
      Kit.button(Id("help-btn"), "Help ?", Msg.ToggleHelp(PopoverState.Help)).anchor(Id("help-btn"))
    val badges = View
      .hstack(gap = Columns(1))(
        Kit.badge(s.saveStatus.label, s.saveStatus.severity),
        Kit.badge(s"${s.capabilities.selected.size} mods", Severity.Info)
      )
      .fitHeight
    val sidebar = View
      .vstack(gap = Rows(1))(
        navList.height(Rows(3)),
        Kit.divider(Some("Filter")),
        filterField,
        badges,
        helpBtn
      )
      .panel("Settings")
      .scope(sidebarScope)

    val mainPane = sectionBody(s).panel(s.section.title).scope(contentScope)
    val workspace = Workspace(Vector(sidebar), mainPane, Columns(24))

    val centerZone: Vector[Line] = s.verify match
      case VerifyPhase.Checking(frame, _, _) =>
        Vector(Line.plain(s"${frame.glyph(SpinnerStyle.Dots)} Verifying...", Tone.Active))
      case VerifyPhase.Idle =>
        Vector(Line.plain(s.saveStatus.label, s.saveStatus.severity.tone))

    val status = Kit.statusBar(
      left = Vector(Line.plain(s" ${s.section.title}"), Line.plain(s.runtime.selected.label)),
      center = centerZone,
      right = Vector(Line.plain("Ctrl+S Save"), Line.plain("F1 Help"), Line.plain("q Quit "))
    )
    val root = if area.rows.count < 4 then workspace else View.column(workspace, status)

    val withPopover = s.popover match
      case PopoverState.Closed => root
      case PopoverState.Help =>
        val helpContent = Kit.dialog(
          Id("help-popover"),
          "Settings help",
          Block(
            Vector(
              Line.plain("Tab moves across controls"),
              Line.plain("Ctrl+S verify & save"),
              Line.plain("Click outside or Esc closes")
            )
          ),
          Msg.ToggleHelp(PopoverState.Closed),
          Msg.ToggleHelp(PopoverState.Closed)
        )
        root.popover(
          helpButtonId,
          helpContent,
          Viewport(Columns(34), Rows(6)),
          Placement.BelowStart,
          Some(Msg.ToggleHelp(PopoverState.Closed)),
          PopoverGap.one
        )

    withPopover.withToasts(s.toasts, ToastCorner.TopRight, Some(Msg.DismissToast.apply))
  }

  def application(theme: Theme): App[State, Msg] = App(
    State(),
    update,
    view,
    s => !s.isAnimating,
    s =>
      val caps = Capability.values.toVector
        .filter(s.capabilities.selected)
        .map(_.label)
        .mkString(", ")
      Block(
        Vector(
          Line.plain("Moon Lander settings (simulated)"),
          Line.plain(s"Service: ${s.serviceName.text}"),
          Line.plain(s"Runtime: ${s.runtime.selected.label}"),
          Line.plain(s"Endpoint: ${s.endpoint.text}"),
          Line.plain(s"Log level: ${s.logLevel.label} (JSONL: ${s.jsonLogs})"),
          Line.plain(s"Capabilities: ${if caps.isEmpty then "none" else caps}"),
          Line.plain(s"API token: ${"•" * s.apiToken.size} (masked)"),
          Line.plain(s"Verify TLS: ${s.verifyTls}   Strict schema: ${s.strictSchema}")
        )
      )
    ,
    (_, key) =>
      key match
        case Key.Ctrl(Control.S) => Some(Msg.StartVerify)
        case Key.F1 => Some(Msg.ToggleHelp(PopoverState.Help))
        case Key.Text('q') => Some(Msg.Quit)
        case _ => None
    ,
    theme
  )

  val app: App[State, Msg] = application(
    Theme.dark.copy(borders = TableBorders.rounded, table = TableTheme.rounded)
  )
end Settings
