# Forms, chrome, feedback and popovers

Structured terminal workflows need more than tables and command prompts:
they need inline form fields, validation summaries, cards, badges,
deterministic progress feedback, non-modal toast notifications and
anchored popovers that escape scroll viewports without losing focus.
`moon-lander-tui` provides this component kit as pure, cross-compiled
Scala 3 controls that run identically in memory on JVM, Scala.js and
Scala Native and interactively on the JVM terminal driver.

## Try the settings workspace and gallery

Run the simulated Mission Control settings workspace (`--settings`) or
jump to examples **f** (`Forms`) and **p** (`Feedback`) inside the
component gallery:

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --settings
mise exec -- java @target/tui.args --gallery
```

[![The simulated settings workspace showing the sidebar section list, filter field, status badges, General card with an open portal-hoisted Runtime target select dropdown, radio group, toggle, top-right Settings saved toast and bottom status bar.](./img/tui-settings.png)](./img/tui-settings.png "Open full-size screenshot")

In `--settings`:

- Use **Up**/**Down** in the sidebar to switch between **General**,
  **Transport** and **Security**, or type in **Filter** to narrow
  controls (non-matching queries render `Kit.emptyState` with a
  **Clear filter** recovery button).
- **Tab** / **Shift+Tab** moves across inline `Kit.textField`,
  `Kit.passwordField`, `Kit.select`, `Kit.radioGroup`, `Kit.multiSelect`,
  `Kit.toggle` and `Kit.checkbox` controls. Blank required fields surface
  a `Kit.validationSummary` whose **Enter** or click jumps focus directly
  to the offending field, switching sections and scrolling it into view.
- Press **Ctrl+S** (or click **Verify & Save**) to run a simulated
  verification cycle driven by live 250 ms ticks: the status bar spinner
  steps cleanly and posts an expiring **Settings saved** toast in the
  top-right corner. Click any toast to dismiss it immediately.
- Press **F1** (or click **Help ?**) to open an anchored help popover;
  press **Esc** or click outside to dismiss it.
- In CI or redirected runs, `--plain` writes a single non-interactive
  summary to stderr with the API token masked (`•••••••••••• (masked)`),
  leaving stdout clean. `--machine` suppresses all UI output.

In `--gallery`, press **f** for typed forms or **p** for cards, badges,
spinners, alerts, toasts and anchored popovers:

[![Gallery example p showing all four severity badges, a labeled divider, stepped Dots spinner, control buttons, a warning alert banner, an anchored popover below the Popover button, a clickable top-right Notification toast and a three-zone status bar.](./img/tui-component-kit-gallery.png)](./img/tui-component-kit-gallery.png "Open full-size screenshot")

## Typed form controls and validation

Form state lives in explicit ADTs instead of raw booleans or strings:

- `CheckState` (`Checked`, `Unchecked`) with `Kit.checkbox`
- `ToggleState` (`On`, `Off`) with `Kit.toggle`
- `Orientation` (`Vertical`, `Horizontal`) with `Kit.radioGroup`
- `SelectState[A]` (`Closed(selected)`, `Open(selected, highlighted)`) with `Kit.select`
- `MultiSelectState[A]` (`cursor`, `selected`) with `Kit.multiSelect`
- `InputMask` (`Plain`, `Masked`) backing non-modal `Kit.textField` and `Kit.passwordField`
- `ValidationIssue(field, label: FieldLabel, message: IssueMessage)` with `Kit.field` (`FieldNote`) and `Kit.validationSummary`

Inline `Kit.textField` and `Kit.passwordField` absorb printable keys,
paste and boundary editing keys (`Backspace`, `Delete`, `Left`, `Right`,
`Home`, `End`) while keeping `Tab` / `Shift+Tab` traversal and non-typing
chords such as `Ctrl+S` available to the surrounding workspace.
`Kit.passwordField` renders every Unicode grapheme cluster as `•`
without ever exposing plaintext characters on screen.

```scala
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*

val issues = Option
  .when(service.text.trim.isEmpty)(
    ValidationIssue.parse(Some(Id("form") / Id("service")), "Service", "Must not be blank")
  )
  .flatten
  .toVector

val form: View[Msg] = View
  .vstack(gap = Rows(1))(
    Kit.validationSummary(Id("validation"), issues, cursor)(Msg.SelectIssue.apply, Msg.JumpTo.apply),
    Kit.field(
      "Service",
      Kit.textField(Id("service"), service, "lander-worker")(Msg.EditService.apply),
      issues.headOption.fold[FieldNote](FieldNote.None)(i => FieldNote.Error(i.message.value))
    ),
    Kit.field(
      "API token",
      Kit.passwordField(Id("token"), token, "required")(Msg.EditToken.apply)
    ),
    Kit.field(
      "Runtime",
      Kit.select(Id("runtime"), targets, runtimeState)(_.label, Msg.ChangeRuntime.apply)
    ),
    Kit.toggle(Id("jsonl"), "Structured JSONL logs", jsonLogs)(Msg.SetJsonLogs.apply)
  )
  .scope(Id("form"))
```

## Layout chrome and semantic skins

`Severity` (`Info`, `Success`, `Warning`, `Error`) drives consistent
styling across badges, alerts and toasts, while eight new semantic skin
`Role` entries (`Card`, `CardFrame`, `CardTitle`, `Badge`, `Divider`,
`Popover`, `PopoverFrame`, `Toast`) allow TOML themes to restyle chrome
without modifying view code:

- **`Kit.badge(label, severity)` / `Kit.styledBadge(label, style)`:**
  compact inline status pills that keep all four severities visually
  distinct across `Theme.dark`, `Theme.midnight` and custom TOML skins.
- **`Kit.card(title, badge, footer)(body)`:** bordered section container
  with optional header badge and footer bar that measures exact wrapped
  inner width inside `Kit.scroll` and degrades gracefully on narrow
  viewports.
- **`Kit.divider(label)` / `Kit.verticalDivider`:** labeled horizontal
  and vertical rules styled via `Role.Divider`.
- **`Kit.statusBar(left, center, right)`:** single-row three-zone bar
  with clamped, non-overlapping alignment down to `1x1`.
- **`Kit.emptyState(title, detail, action)`:** centered zero-results
  placeholder with wrapped detail text and an optional recovery button.

## Deterministic feedback and non-modal toasts

Animations never own timers inside `moon-lander-tui`. Applications pass
explicit ticks or frames into pure state transitions:

- **`Kit.spinner(frame, label, style)`:** renders `SpinnerFrame` using
  `SpinnerStyle.Dots`, `SpinnerStyle.Line`, `SpinnerStyle.Arc` or `SpinnerStyle.Pulse`.
- **`Kit.alert(...)`:** static or dismissible (`Id` + `onDismiss`)
  severity banner accessible by keyboard and mouse.
- **`ToastStack` + `View.withToasts(stack, corner, onDismiss)`:**
  encapsulates monotonic `ToastId` generation, `ToastLimit` capping
  (evicting expiring toasts before `ToastLifetime.Sticky` items) and
  deterministic `tick` aging via `PositiveTicks`.

`View.withToasts` renders after portal resolution so visible toast cards
stay above open select dropdowns and popovers without trapping keyboard
focus or stealing clicks outside the toast rectangles.

## Anchored popovers and single-pass portal hoisting

Mark any trigger with `.anchor(id)` and attach a popup with
`View.popover(anchorId, popup, limit, placement, onBackdrop, gap)`:

```scala
val trigger = Kit.button(Id("help-btn"), "Help ?", Msg.OpenHelp).anchor(Id("help-btn"))

val screen = workspace.popover(
  anchorId = Id("help-btn"),
  popup = helpDialog,
  limit = Viewport(Columns(34), Rows(6)),
  placement = Placement.BelowStart,
  onBackdrop = Some(Msg.CloseHelp),
  gap = PopoverGap.one
)
```

During layout, both `View.popover` and open `Kit.select` hoist a portal
to the root viewport and resolve anchor geometry in a single pass via
`PopoverGeometry.place`. Popovers escape `Kit.scroll` and narrow side
panes without clipping, automatically flip across the opposite edge
(`BelowStart` ↔ `AboveStart`, `RightStart` ↔ `LeftStart`) when space runs
out, clamp inside the terminal viewport, fall back to centered placement
when the anchor is scrolled out of sight, and restore focus to the
trigger on close or backdrop click.

## Platform coverage and testing

| Capability | JVM | Scala.js | Scala Native |
| --- | :---: | :---: | :---: |
| Form controls, chrome, feedback, `PopoverGeometry` and `TestApp` | ✅ | ✅ | ✅ |
| Interactive `--settings` and `--gallery` terminal driver (`Tui.runApp`) | ✅ | — | — |
| Non-interactive `--plain` / `--machine` reports | ✅ | — | — |

Verify the component kit cross-platform suites and acceptance journeys
locally:

```sh
mise exec -- sbt "tuiJVM/testFull; tuiJS/testFull; tuiNative/testFull; tuiTerminal/testFull; acceptance/testFull"
```
