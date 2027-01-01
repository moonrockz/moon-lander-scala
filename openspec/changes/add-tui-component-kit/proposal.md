# Reusable TUI component kit: forms, chrome, feedback and anchored popovers

## Why

With Unicode text measurement, constraint layout, scrolling, keyboard chords, mouse hit testing, and scoped focus in place, applications built on `moon-lander-tui` still have to hand-roll common application UI controls: inline form fields, checkboxes, toggle switches, radio groups, select dropdowns, multi-selects, password fields, validation summaries, cards, badges, dividers, status bars, empty states, deterministic spinners, alert banners, toast notification stacks, and anchored popovers. Providing these as typed, theme-aware, pure Scala 3 components in `Kit` and `View` eliminates boilerplate and establishes consistent keyboard, mouse, narrow-terminal, and no-color behavior across Moonrockz applications.

## What Changes

Add a cohesive set of pure, cross-compiled UI components and supporting domain models to `moon-lander-tui`, showcase them together in a runnable `--settings` configuration application and two new `--gallery` examples (`Forms` and `Feedback`), and publish an illustrated user-journey guide:

- **Form controls and validation:** `CheckState`, `ToggleState`, `Orientation`, `InputMask`, `OptionCount`, `SelectState[+A]`, `MultiSelectState[A]`, `FieldLabel`, `IssueMessage`, `FieldNote`, `ValidationIssue`, `Kit.checkbox`, `Kit.toggle`, `Kit.radioGroup`, `Kit.select` (with anchored floating dropdown portal when open), `Kit.multiSelect`, non-modal inline `Kit.textField` and `Kit.passwordField`, `Kit.field`, and `Kit.validationSummary` (static and interactive jump-to-field variants).
- **Layout chrome and semantic roles:** `Severity`, new `Role` entries (`Card`, `CardFrame`, `CardTitle`, `Badge`, `Divider`, `Popover`, `PopoverFrame`, `Toast`) automatically supported by `Theme.fromSettings` and `Theme.midnight`, `Kit.card`, `Kit.badge`, `Kit.styledBadge`, `Kit.divider`, `Kit.verticalDivider`, `Kit.statusBar`, and `Kit.emptyState`.
- **Deterministic feedback widgets:** `SpinnerStyle`, `SpinnerFrame`, `Kit.spinner`, `Kit.alert`, `ToastId`, `PositiveTicks`, `ToastLifetime`, `Toast`, `ToastStack`, `ToastCorner`, and non-modal `View.withToasts`.
- **Anchored popovers and portals:** `Placement`, `PopoverGap`, `PopoverGeometry.place`, `View.anchor(id)`, portal-hoisted `View.popover(anchorId, content, limit, placement, onBackdrop)` with automatic edge flipping, viewport clamping, interior shield, backdrop dismissal, and focus restoration, unified with inline control portals (`Kit.select`) and single-pass layout resolution.
- **Demos, acceptance and docs:** Runnable `--settings` configuration workspace in `modules/tui-demo` (`Settings.scala`), new `Forms` (`f`) and `Feedback` (`p`) examples in `--gallery` (`Gallery.scala`), deterministic unit/property/acceptance/BDD tests across JVM, Scala.js, and Scala Native, live macOS PTY verification, fresh screenshots, and `website/docs/journeys/terminal-component-kit.md`.

```mermaid
journey
  title Compose forms, chrome, feedback and popovers in terminal applications
  section Forms
    JKit.forms Toggle checkboxes, switches, radios, selects, secrets and validation summaries: 5: Developer
  section Chrome
    JKit.chrome Compose cards, badges, dividers, status bars and empty states: 5: Developer
  section Feedback
    JKit.feedback Drive deterministic spinners, alert banners and toast stacks: 5: Developer
  section Overlays
    JKit.popover Anchor popovers with flipping, clamping, backdrop dismiss and focus restore: 5: Developer
  section Application
    JKit.settings Operate a settings workspace and component gallery examples: 5: Developer
```

### Out of scope

- Multiline text editor, selection ranges, undo/redo, OSC 52 system clipboard, and fuzzy autocomplete/command matching (Milestone 4).
- Virtualized lists for 100k+ rows, event-driven runtime wakeup, inline non-alternate-screen rendering, and terminal color-depth auto-detection (Milestone 5).
- Data-visualization widgets (sparklines, charts, gauges), syntax-highlighted code/JSON viewers, and draggable split separators (future milestones).
- Persisting settings to disk or network (the `--settings` fixture remains purely in-memory and simulated).
- Upstream `moonrockz/moon-lander` capability porting (this is a new Scala TUI capability).

## Capabilities

### New Capabilities

- `terminal-component-kit`: Pure typed form controls (checkbox, toggle, radio group, select dropdown, multi-select, inline text/password fields, labeled field wrapper, validation summary), layout chrome (cards, badges, dividers, status bars, empty states, semantic roles), deterministic feedback (spinners, alert banners, bounded toast stacks), anchored popovers with edge flipping and portal hoisting, and interactive settings/gallery showcases.

### Modified Capabilities

<!-- No archived specs under `openspec/specs/` change requirements. New `Role` cases extend `SkinSettings` automatically without altering existing role names or theme defaults. -->

## Tracking

Requested directly by the user as Milestone 3 of the TUI roadmap, following PR #104 (Milestones 1 & 2) on branch `feat/tui-component-kit`.

## Impact

- `modules/tui` (`moon-lander-tui`): pure Scala 3, zero I/O, zero Kyo runtime dependencies; cross-compiled on JVM, Scala.js, and Scala Native.
- `modules/tui-terminal` (`moon-lander-tui-terminal`): no public API changes; existing JVM JLine driver runs `--settings` and `--gallery` (with background tick fiber in `tuiDemo` for live spinner/toast demonstration).
- `modules/tui-demo` (`tuiDemo`): JVM-only unpublished fixture; adds `--settings` (`Settings.scala`), updates `Toolchain.scala` CLI dispatch, and adds `Forms` (`f`) and `Feedback` (`p`) to `--gallery` (`Gallery.scala`).
- `modules/acceptance`: JVM-only `cucumber-scala` BDD scenarios and `kyo-test` acceptance suites (`SettingsAcceptanceTest`, updated `GalleryTest`).
- `website/` and `modules/tui/README.md`: illustrated guide `website/docs/journeys/terminal-component-kit.md`, fresh screenshots, sidebar and README updates.
