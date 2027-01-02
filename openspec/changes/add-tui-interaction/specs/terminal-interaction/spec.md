## ADDED Requirements

### Requirement: R37 Canonical keyboard chords, function keys and non-BMP input
When modifier combinations, function keys `F1`–`F12`, `Insert` or printable non-BMP Unicode clusters arrive, the library SHALL represent each key in one canonical form without duplicate BMP encodings, preserve distinct modifiers including `Shift` on symbols, format chords in shortcut hints, and extend single-line editing beyond BMP `Key.Text` to standalone non-BMP clusters while rejecting combining, bidi, format, control, orphan regional-indicator and Hangul-jamo code points.

#### Scenario: JInteract.keys R37 Canonical chord normalization and hints
- **WHEN** a caller or terminal decoder constructs `Shift+Tab`, `Ctrl+C`, `Ctrl+A`, `Shift+Space`, `Ctrl+Right`, `Alt+F`, `Alt+Shift+F`, `F5` or `F10`
- **THEN** redundant combinations normalize to their dedicated key cases (`BackTab`, `Interrupt`, `Ctrl(A)`), `Shift+Space` and distinct chords keep their exact modifiers without nesting, BMP `'a'` cannot be wrapped as `Key.Cluster`, and shortcut hints format every chord and function key readably

#### Scenario: JInteract.keys R37 Non-BMP grapheme editing
- **WHEN** a single-line input, grid editor or command palette receives a standalone printable non-BMP cluster such as `🚀` or `𠮷` followed by cursor movement and `Backspace`
- **THEN** the cluster inserts cleanly at the caret, advances the caret by its display width, and deletes as one cluster while standalone combining, format, unpaired-surrogate, orphan regional-indicator and Hangul-jamo inputs are ignored

### Requirement: R38 Sanitized bracketed paste
When pasted text arrives as a paste event, the library SHALL accept `null` or empty payloads safely, sanitize every line through the Unicode cell boundary, omit empty newline-only lines when collapsing to single-line controls so `isEmpty` matches `singleLine.value.isEmpty`, and deliver paste exclusively to the focused control without firing shortcuts, submission keys or escape dismissal embedded in the payload.

#### Scenario: JInteract.paste R38 Hostile multiline paste into a single-line field
- **WHEN** text containing ANSI escapes, `q`, `\r\n`, emoji and bidi controls, or a value ending with `\n`, is pasted into a focused input, grid editor or command palette
- **THEN** escapes and bidi controls become `?`, trailing or empty newlines do not insert spurious spaces, the app does not quit or submit, and the field remains open for further editing

#### Scenario: JInteract.paste R38 Bounded terminal paste framing
- **WHEN** the JVM terminal receives a bracketed paste sequence (`ESC[200~ ... ESC[201~`), including overlapping `\u001b\u001b[201~`, an over-limit payload, or an unclosed paste that times out
- **THEN** the decoder handles overlapping escape prefixes cleanly, captures up to the capture cap while draining bounded overflow until `ESC[201~` or timeout without hanging or leaking trailing characters, and emits one sanitized paste event

### Requirement: R39 Geometry-based mouse hit testing, hover, wheel and drag
When a view lays out controls and containers, the library SHALL record clipped viewport hit regions matching rendered geometry, exclude duplicate-ID conflicts from pointer dispatch, route clicks, hover, bubbling wheel ticks and active button drags through the top routing layer, support typed deterministic mouse helpers in the headless harness, and exit drag capture cleanly on release, motion after lost release, new press, wheel or target disappearance.

#### Scenario: JInteract.mouse R39 Click-to-focus, activation and wheel scrolling
- **WHEN** a pointer clicks a button, scrolled Unicode tab, list row, styled table row or divider under `Separators.EveryRow`, tree branch, or closed/open menu strip, or scrolls the mouse wheel over a scrollable pane
- **THEN** focus moves to the clicked control, exact rendered rows/tabs/groups are targeted, hover tracks the topmost visible control, duplicate-ID controls ignore clicks, and hidden compact-deck panes never intercept clicks

#### Scenario: JInteract.mouse R39 Scrollbar track paging and bidirectional thumb drag
- **WHEN** a pointer clicks a scrollbar track (with minor mouse jiggle before release) or drags a scrollbar thumb upward and downward even outside the scrollbar column
- **THEN** track clicks page without starting a thumb scrub, thumb drags scrub smoothly in both directions across `[0, maxOffset]`, and `Release`, lost-release `Move`, or scrollbar removal on resize ends drag capture cleanly

### Requirement: R40 Scoped component IDs, focus trapping and backdrop dismissal
When a view wraps reusable subtrees in an ID scope, a focus trap or a modal overlay, the library SHALL isolate descendant IDs without string-delimiter collisions, preserve additive modal depth for modals opened inside overlays, support prefix-based focus requests, invoke the backdrop action on clicks outside an overlay rectangle (while keeping open menu-strip group clicks clickable), and restore the exact prior focus when each layer closes.

#### Scenario: JInteract.focus R40 Collision-free scoped subtrees and prefix focus
- **WHEN** two sibling panes reuse identical child control IDs (including names containing `/`) under distinct `View.scope` prefixes and an action focuses a scope prefix
- **THEN** both subtrees have zero ID conflicts, both are independently focusable and clickable, `Action.Focus` targeting a scope prefix focuses its first descendant control, and each child renders its active state cleanly

#### Scenario: JInteract.focus R40 Nested modal focus restoration and backdrop dismissal
- **WHEN** a form inside a modal overlay opens an inner modal, or an operator opens a dialog or open menu bar and clicks outside its rectangle (or clicks another menu title on row 0)
- **THEN** closing the inner modal restores the form's previously focused control, clicking another menu title switches groups instead of dismissing, clicking the backdrop dismisses dialogs and menus without touching background controls, and focus returns to the prior layer

### Requirement: R41 Interactive scroll containers with focus-driven visibility
When `Kit.scroll` wraps focusable child controls, the container SHALL collapse bindings at `0x0`, preserve child shortcuts, keep children reachable by keyboard and clip-corrected mouse hit testing, bubble unhandled wheel events to the container, scroll newly focused off-screen children into view via `ScrollState`, and allow subsequent manual scrolling freely.

#### Scenario: JInteract.focus R41 Off-screen tab focus, partially scrolled clicks and wheel bubbling
- **WHEN** an operator tabs from a visible button inside `Kit.scroll` to an off-screen button, clicks a partially scrolled child list row, and scrolls the mouse wheel while hovering over a button inside the container
- **THEN** tabbing updates `ScrollState` to bring the newly focused button into view, clicking the partially scrolled list selects the visible row rather than a clipped row, wheel events over the button scroll the container freely, and resizing to `0x0` exposes zero focusable bindings

### Requirement: R42 Terminal protocol decoding, mode cleanup and interactive workspace fixtures
When running on the JVM terminal, the driver SHALL decode chords, non-BMP pairs, bracketed paste and SGR 1006 mouse events via a bounded pure decoder, drain buffered events with motion coalescing, restore only enabled terminal modes in LIFO order on exit, error or interruption, and showcase these capabilities in `--panes` and `--gallery` example `0` while keeping plain output escape-free and machine output silent.

#### Scenario: JInteract.workspace R42 Dual-pane workspace, gallery example and terminal cleanup
- **WHEN** an operator drives `--panes` or `--gallery` example `0` with function keys (`F1`, `F3`, `F5`–`F7`, `F9`, `F10`), chords (`Alt+F`, `Ctrl+Right`), bracketed paste and mouse clicks/wheel, or floods mouse motion before `Ctrl+C`
- **THEN** panes, menus, filter/rename modals and scrollable interactive forms respond identically in headless tests and on a real terminal, buffered motion coalesces without delaying `Ctrl+C`, every frame stays display-column bounded down to `1x1`, and only enabled terminal modes plus `termios` are restored on exit, error or interruption
