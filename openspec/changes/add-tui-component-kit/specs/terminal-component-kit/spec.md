## ADDED Requirements

### Requirement: R43 Typed form controls and validation summaries
When an application builds interactive terminal forms, the library SHALL provide pure keyboard- and mouse-accessible checkboxes, toggles, radio groups, inline select dropdowns, multi-selects, non-modal text and password fields, labeled field wrappers, and validation summaries using typed states so cleartext secrets never render in password fields and invalid fields can be jumped to by focus.

#### Scenario: JKit.forms R43 Toggle checkboxes, switches, radios and multi-selects by keyboard and mouse
- **WHEN** an operator focuses and interacts with a checkbox, toggle switch, vertical or horizontal radio group, and multi-select using `Space`, `Enter`, arrow keys, mouse clicks and wheel events
- **THEN** each control transitions its typed state (`CheckState`, `ToggleState`, selected option, or membership set) deterministically, preserves focus and narrow-terminal display bounds, and never crashes on empty options or missing selections

#### Scenario: JKit.forms R43 Inline text, masked password fields and jump-to-field validation summary
- **WHEN** an operator tabs between a non-modal text field and password field, pastes Unicode or escape-bearing text, enters `q` while focused, and activates an entry in a validation summary
- **THEN** both fields accept sanitized edits and paste without firing global quit shortcuts, the password field masks every grapheme cluster without revealing cleartext, empty validation summaries take zero rows, and activating a linked validation issue moves focus directly to the offending field

#### Scenario: JKit.forms R43 Select dropdown lifecycle and anchored floating popup
- **WHEN** an operator opens a `Kit.select` inside a scrolled or padded container, navigates options with keys or wheel, and either commits an option or cancels via `Escape` or backdrop click
- **THEN** the dropdown floats above the enclosing container anchored to the trigger, commits the highlighted choice into `Closed(choice)` on confirmation, or restores `Closed(previous)` and trigger focus on cancellation without swallowing wheel scroll while closed

### Requirement: R44 Layout chrome, cards, badges, dividers, status bars and empty states
When composing application surfaces, the library SHALL provide semantic `Severity` levels, skinnable `Role` entries for cards, badges, dividers, popovers and toasts, framed cards preserving child interaction, width-bounded badges, horizontal and vertical dividers, priority-truncating three-zone status bars, and centered empty states with optional recovery actions.

#### Scenario: JKit.chrome R44 Cards, badges, dividers, status bars and empty states degrade cleanly
- **WHEN** a view composes cards with titles/badges/footers, semantic badges, labeled dividers, a left/center/right status bar and an empty state with an action button across wide, narrow and `1x1` viewports and custom skins
- **THEN** every component honors custom `Theme.fromSettings` roles and non-color accessibility tags, preserves interactive child bindings and hit regions inside cards and empty states, drops center status segments before overlapping left/right, and stays within viewport columns

### Requirement: R45 Deterministic spinners, alert banners and non-modal toast stacks
When reporting asynchronous or transient feedback, the library SHALL provide pure tick-driven spinners with uniform-width glyph sets, accessible alert banners with optional dismissal, and bounded non-modal toast stacks with strictly positive tick lifetimes, monotonic IDs, corner placement and click-to-dismiss without trapping focus or blocking background controls.

#### Scenario: JKit.feedback R45 Spinners and alert banners stay deterministic and accessible
- **WHEN** an application advances `SpinnerFrame` across spinner styles and renders `Info`, `Success`, `Warning` and `Error` alert banners (including in mono mode and narrow terminals)
- **THEN** each spinner frame renders deterministically with uniform width without reading wall-clock time, each alert shows a non-color severity tag alongside wrapped detail text, and an optional dismiss control fires only when activated

#### Scenario: JKit.feedback R45 Bounded non-modal toast stacks expire cleanly and keep focus on base views
- **WHEN** an application pushes more notifications than the stack's `ToastLimit`, ticks lifetimes, and clicks both a toast and an underlying button on `View.withToasts`
- **THEN** at most `ToastLimit` toasts render in the chosen corner, `Expires` toasts evict deterministically once their positive ticks reach zero while `Sticky` toasts remain until dismissed, clicking a toast dismisses only that toast, and base focus and clicks outside toasts remain unobstructed

### Requirement: R46 Anchored popovers with edge flipping, clamping and portal hoisting
When a view attaches an anchored popover to an element ID (explicitly via `View.popover` or via an inline control portal), the library SHALL compute placement relative to the anchor's screen rectangle, flip automatically to the opposite edge when the preferred edge overflows, clamp strictly within viewport bounds, fall back cleanly when the anchor is hidden, shield interior clicks from backdrop dismissal, and restore prior focus on close.

#### Scenario: JKit.popover R46 Flipping, viewport clamping, interior shield and focus restore
- **WHEN** an anchored popover opens near the bottom or right viewport edge, receives a click inside its border, and then closes via `Escape` or an exterior backdrop click (or opens when its anchor is clipped off-screen)
- **THEN** the popover flips above or left when room exists, remains strictly inside `[0, viewport)` even down to `1x1`, absorbs interior border/padding clicks without dismissing, falls back to centered placement if the anchor is absent, and restores focus to the underlying control on close

### Requirement: R47 Interactive settings workspace and component gallery showcase
When running the JVM demo fixtures, the library SHALL provide a simulated `--settings` configuration workspace exercising every Milestone 3 component together and add `Forms` and `Feedback` examples to `--gallery`, keeping plain output escape-free, machine output silent, and terminal state cleanly restored on quit or interruption.

#### Scenario: JKit.settings R47 Settings workspace and gallery showcase work end to end
- **WHEN** an operator edits settings fields, toggles switches, selects a runtime from the anchored dropdown, fixes a validation error by jumping from the validation summary, triggers a popover and verification/toast ticks in `--settings`, or explores `Forms` (`f`) and `Feedback` (`p`) in `--gallery`
- **THEN** all form states, validation summaries, popovers, spinners and toasts stay synchronized without touching disk or network, live interactive ticks animate active spinners and expire toasts while initial idle state allows `--plain`, `--machine` and non-TTY runs to terminate cleanly with zero hangs, every viewport down to `1x1` has zero ID conflicts, and terminal state restores on exit or `Ctrl-C`
