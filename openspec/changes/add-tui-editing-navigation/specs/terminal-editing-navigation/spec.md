## ADDED Requirements

### Requirement: R48 Multiline text editor and Unicode word navigation
When an application needs multiline text authoring or word-level editing, the library SHALL provide a pure grapheme-accurate multiline editor (`Kit.textArea`) with typed cursor/selection states, preserved preferred-column vertical motion, word navigation and deletion, multiline bracketed paste, cell-overlay caret rendering, automatic caret viewport scrolling, optional line numbers, configurable `TabPolicy`, and matching word navigation/deletion on single-line `Input` controls.

#### Scenario: JEdit.textarea R48 Multiline editing, word motion, selection, paste and caret scrolling
- **WHEN** an operator types Unicode text, splits and joins lines, navigates by word or vertically across shorter lines, selects ranges with `Shift` keys or left-button mouse drag, pastes multiline escape-bearing text, switches `TabPolicy`, or receives external buffer updates and viewport resizes inside `Kit.textArea`
- **THEN** the buffer preserves non-empty line invariants and sanitized grapheme clusters, replaces active selections atomically on typing/paste/deletion, retains preferred display columns across short lines, renders a cell-overlay caret aligned 1-to-1 with click columns, automatically scrolls the viewport to keep the caret visible unless manually wheel-scrolled, absorbs boundary editing keys without firing outer shortcuts, honors `TabPolicy.InsertSpaces` while `Shift+Tab` traverses focus, and stays display-column bounded down to `1x1`

#### Scenario: JEdit.textarea R48 Single-line Input word navigation and deletion parity
- **WHEN** an operator uses `Ctrl+Left`, `Ctrl+Right`, `Alt+Left`, `Alt+Right`, `Alt+B`, `Alt+F`, `Ctrl+W`, `Alt+Backspace`, `Alt+D`, or `Ctrl+Delete` inside `Input`, `Kit.textField`, or `Kit.passwordField`
- **THEN** the caret steps or deletes across Unicode word boundaries deterministically without leaking edit keys to outer shortcuts or revealing masked characters

### Requirement: R49 Deterministic bounded undo and redo history
When an application records reversible edits, the library SHALL provide a pure immutable bounded `History[A]` with checked `HistoryLimit`, explicit deterministic edit-group coalescing, idempotent boundary `undo`/`redo`, and integrated `Ctrl+Z` / `Ctrl+Y` / `Ctrl+Shift+Z` handling in `EditorState`.

#### Scenario: JEdit.history R49 Bounded undo/redo round-trips and coalescing without wall-clock state
- **WHEN** an operator enters consecutive characters, performs consecutive single-character deletions, inserts a newline, word-delete, cut, or paste, moves the caret, performs another edit, and invokes undo and redo repeatedly (including beyond `HistoryLimit` and at empty boundaries)
- **THEN** consecutive characters in `EditGroup.Typing` and consecutive single-character deletions in `EditGroup.Deleting` each coalesce within their own group while switching edit groups, cursor moves, newlines, pastes, word-deletes, and cuts create distinct checkpoints, cursor-only moves preserve the redo stack, a new edit after undo clears redo, history depth never exceeds `HistoryLimit`, and undo followed by redo restores exact buffer text and cursor state

### Requirement: R50 Ranked Unicode fuzzy search and highlighted command palette
When an application filters and ranks commands or items by partial operator input, the library SHALL provide pure Unicode-aware fuzzy subsequence matching (`FuzzyQuery`, `Fuzzy.matchText`, `Fuzzy.search`) returning scores and matched cluster positions with stable tie-breaking, alongside `Kit.fuzzyPalette` highlighting matched characters and optional command details.

#### Scenario: JEdit.fuzzy R50 Subsequence ranking, Unicode folding, match highlights and palette controls
- **WHEN** an operator types a fuzzy query (including camelCase initials, word-boundary initials, mixed case, Greek final sigma, NFC/NFD Latin accents, or an empty query) into `Fuzzy.search` or `Kit.fuzzyPalette`
- **THEN** exact and prefix matches outrank scattered matches, shorter candidates break score ties before original-order tie-breaking, every returned match position maps strictly to a valid rendered cluster index, `Kit.fuzzyPalette` highlights matched characters via `Role.Match` cleanly across `Theme.dark`, `Theme.midnight`, and custom TOML overrides and supports keyboard (`Up`/`Down`/`Ctrl+N`/`Ctrl+P`/`PageUp`/`PageDown`/`Ctrl+W`/`Ctrl+U`), paste, mouse click/wheel and backdrop dismissal while keeping `Kit.palette` backward-compatible

### Requirement: R51 Sanitized byte-bounded clipboard integration and OSC 52 emission
When an application copies or cuts text to a terminal clipboard, the library SHALL represent clipboard payloads via sanitized byte-bounded `ClipboardText` and typed `ClipboardTarget`, provide pure cross-compiled RFC 4648 Base64 `Osc52.encodeCopy` and strict `Osc52.parseFrame`/`decodeWire` over opaque `Osc52Frame`s, support pure `Action.Copy` recorded in headless `TestApp`, and emit OSC 52 frames only during active interactive JVM sessions.

#### Scenario: JEdit.clipboard R51 Pure Action.Copy, OSC 52 framing and clean non-interactive outputs
- **WHEN** an application copies or cuts selected text from `Kit.textArea` (with `Alt+C` / `Ctrl+X`, or no-op when no selection exists) or emits `Action.Copy` with Unicode or control-bearing input in headless `TestApp` and on the JVM terminal driver across `Interactive`, `Plain`, and `Machine` modes (including right before quit or `Ctrl-C`)
- **THEN** control and escape hazards are neutralized and UTF-8 payloads (including newline bytes) are bounded at `ClipboardText.maxBytes`, strict wire decoding rejects OSC 52 queries (`"?"`), invalid Base64, invalid UTF-8, and oversized frames, `TestApp` records each write in `ClipboardLedger` across `Running` and `Stopped` phases, `Tui.Screen` flushes `\u001b]52;<c|p>;<base64>\u001b\\` only while entered in `Mode.Interactive` (before exit teardown), and `Mode.Plain` and `Mode.Silent` emit zero OSC 52 bytes

### Requirement: R52 Commit message editor fixture and editing gallery showcase
When running the JVM demo fixtures, the library SHALL provide a simulated `--commit` Conventional Commit editor exercising multiline editing, undo/redo, fuzzy command palette and clipboard copy together, and add `Editor` (`e`) and `Fuzzy` (`z`) examples to `--gallery`, keeping plain output escape-free, machine output silent, and terminal state cleanly restored on exit or `Ctrl-C`.

#### Scenario: JEdit.commit R52 Commit message editor and gallery examples work end to end
- **WHEN** an operator edits a commit subject and multiline body, undoes and redoes edits, opens the fuzzy command palette via `Ctrl+P` to insert a trailer or change commit type, and copies the message in `--commit`, or explores `Editor` (`e`) and `Fuzzy` (`z`) in `--gallery`
- **THEN** header length badges, validation jumps, undo/redo counters, fuzzy match highlights and clipboard copy toasts stay synchronized without touching `.git` or disk, `--plain` writes a clean escape-free commit summary on stderr with empty stdout, `--machine` stays silent, every viewport down to `1x1` has zero ID conflicts and reachable Tab traversal, and terminal state restores cleanly on quit or `Ctrl-C`
