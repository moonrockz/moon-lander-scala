Feature: Watch work without interfering with scripts
  @JT.watch @R3
  Scenario: Capture a simulated resolution
    When I capture the toolchain fixture with default output
    Then the fixture reports the resolved tools and failure once on stderr

  @JT.watch @R3
  Scenario: Leave machine output to the caller
    When I capture the toolchain fixture with machine output
    Then the fixture emits no UI output

  @JA.focus @R7 @R8
  Scenario: Inspect an action in a headless task screen
    When I focus the second task button and resize the screen
    Then Enter runs only the second task action

  @JA.grid @R9 @R10 @R11
  Scenario: Reorder a task without losing marked rows
    When I mark two tasks and sort their priorities
    And I edit the selected priority in a narrow dashboard
    Then the selected task moves first and both marks remain

  @JT.read @JT.adjust @R13 @R14
  Scenario: Customize the standalone report
    When I capture the table with a custom TOML theme
    Then the indexed report uses the requested frame without terminal escapes

  @JT.choose @JT.adjust @R12 @R14
  Scenario: Reject unsafe theme settings before terminal startup
    When I supply a hostile theme key and an unknown preset
    Then the demo fails safely and machine mode stays silent

  @JR.plan @JR.read @JR.output @R15 @R16 @R17
  Scenario: Read a nested package plan without starting an interactive session
    When I print the example tree in plain mode
    Then stderr shows the package plan with target details and aligned branches

  @JR.output @R17
  Scenario: Print the plan to a stream that has no box characters
    When I print the example tree in plain mode to a stream without box characters
    Then stderr shows the same plan with ASCII in place of each box character

  @JR.output @R17
  Scenario: Request ASCII connectors
    When I print the example tree with ASCII connectors
    Then the plan uses only printable ASCII cells and line breaks

  @JR.output @R17
  Scenario: Omit the plan in machine mode
    When I capture the example tree in machine mode
    Then the fixture emits no UI output

  @JW.focus @JW.find @JW.read @JW.act @R18 @R19 @R20 @R21
  Scenario: Inspect and mark a simulated file without touching a repository
    When I filter the workspace and confirm the selected file from its preview
    Then the preview retains focus and only the matching file is staged

  @JW.act @R21
  Scenario: Print a simulated review
    When I capture the review workspace in plain mode
    Then the workspace summarizes the files on stderr without commands

  @JW.act @R21
  Scenario: Suppress the review
    When I capture the review workspace in machine mode
    Then the fixture emits no UI output

  @JSkin.paint @JSkin.mark @JSkin.inspect @R22 @R23 @R24
  Scenario: Inspect a marked item on the other side of a split screen
    When I mark a file in the second pane and open its details
    Then the dialog isolates the keyboard and returns to the marked file

  @JSkin.paint @R24
  Scenario: Load a user skin before entering the terminal
    When I supply valid and malformed pane skins
    Then the pane example accepts valid settings and rejects invalid settings safely

  @JSkin.paint @R24
  Scenario: Keep the report layout when a skin changes only the cursor
    When I load a cursor skin alone and with a table preset
    Then the cursor skin keeps the report defaults and an explicit table preset wins

  @JSkin.paint @R24
  Scenario: Bound the size of a theme file
    When I supply a theme at the byte limit and one byte over it
    Then the demo accepts the limit and rejects the extra byte before display

  @JM.open @JM.navigate @JM.choose @R25 @R26 @R27
  Scenario: Use the menu on the second pane
    When I use a menu to mark and inspect a file in the second pane
    Then the menu returns to that pane with exactly one marked file

  @JGallery.output @R30
  Scenario Outline: Read the gallery catalogue without a terminal
    When I capture the gallery with <mode> output
    Then the gallery lists the examples and their keys once on stderr

    Examples:
      | mode    |
      | default |
      | plain   |

  @JGallery.output @R30
  Scenario: Keep gallery output out of machine streams
    When I capture the gallery with machine output
    Then the fixture emits no UI output

  @JLayout.unicode @JLayout.wrap @R31 @R32 @R35
  Scenario: Wrap and align multilingual text without breaking terminal columns
    When I lay out a multilingual panel with wide CJK glyphs, accents, emoji and escapes
    Then control escapes are neutralized and every wrapped or bordered line fits display columns

  @JLayout.compose @JLayout.scroll @R33 @R34
  Scenario: Compose a constrained layout inside a scrollable container
    When I scroll a responsive multilingual dashboard across vertical and two-axis modes
    Then scroll offsets clamp cleanly, scrollbars stay bounded and inactive axes reset to zero

  @JLayout.explore @R36
  Scenario: Explore the multilingual layout and scroll examples in the gallery
    When I open the layout and scroll previews in the interactive gallery
    Then both previews cycle their modes cleanly and remain bounded down to one cell

  @JInteract.keys @JInteract.paste @R37 @R38
  Scenario: Edit with modifier chords, non-BMP clusters and sanitized paste
    When I apply modifier chords, emoji input and hostile multiline paste in a single-line field
    Then redundant chords normalize cleanly and pasted escapes or newlines never trigger shortcuts

  @JInteract.mouse @JInteract.focus @R39 @R40 @R41
  Scenario: Scroll interactive controls by focus and mouse with scoped IDs
    When I navigate scoped interactive controls inside a scroll container by Tab, click and mouse wheel
    Then tabbing reveals off-screen controls, wheel scrolls freely and backdrop clicks restore focus

  @JInteract.workspace @R42
  Scenario: Operate the dual-pane workspace with function keys, chords, paste and mouse
    When I drive the dual-pane workspace with function keys, Alt chords, paste and pointer clicks
    Then every modal, menu, filter and rename stays bounded and F10 exits cleanly

  @JKit.forms @JKit.popover @R43 @R46
  Scenario: Typed forms validate inputs, mask secrets and float anchored select popups
    When I edit a form with text, masked password, anchored select and validation jump
    Then cleartext secrets stay hidden, the dropdown commits and validation jumps to the field

  @JKit.chrome @JKit.feedback @R44 @R45
  Scenario: Chrome cards, deterministic spinners, alerts and non-modal toasts compose cleanly
    When I compose cards, badges, spinners, dismissible alerts and corner toast stacks
    Then toasts expire deterministically, stay clickable above selects and leave base controls active

  @JKit.settings @R47
  Scenario: Settings workspace prints a masked plain summary and stays silent in machine mode
    When I capture the settings workspace with plain output
    Then stderr summarizes the simulated settings with a masked token and zero escapes
    When I capture the settings workspace with machine output
    Then the fixture emits no UI output

  @JEdit.textarea @JEdit.history @JEdit.clipboard @R48 @R49 @R51
  Scenario: Multiline editor supports word motion, selection, undo/redo and OSC 52 copy
    When I edit a multiline buffer with word motion, selection, undo, redo and Alt+C copy
    Then edits round-trip through undo and redo and copy produces a valid bounded OSC 52 frame

  @JEdit.fuzzy @R50
  Scenario: Fuzzy search ranks prefix and word-boundary matches across Unicode text
    When I query the fuzzy command palette with initials and accented Unicode text
    Then ranked results outrank scattered matches and highlight matched clusters

  @JEdit.commit @R52
  Scenario: Commit message editor prints a clean plain draft and stays silent in machine mode
    When I capture the commit editor with plain output
    Then stderr summarizes the simulated commit draft with zero escapes
    When I capture the commit editor with machine output
    Then the fixture emits no UI output

  @JScale.syntax @JScale.vlist @JScale.diff @R53 @R54 @R55
  Scenario: Virtualized list, pluggable syntax highlighting and cell diffs preserve invariants
    When I scroll a 100,000-row virtual list, highlight Unicode code across strategies and diff frames
    Then rendering stays visible-window bounded, highlights preserve precedence and cell patches match full repaints

  @JScale.explorer @R57
  Scenario: Scale explorer prints a clean plain summary and stays silent in machine mode without native warnings
    When I capture the scale explorer with plain output
    Then stderr summarizes the simulated scale explorer with zero escapes and zero native warnings
    When I capture the scale explorer with machine output
    Then the fixture emits no UI output

  @JDev.inspect @JDev.audit @JDev.golden @JDev.harness @R58 @R59 @R60 @R61
  Scenario: Layout inspector, frame audits, golden codec, virtual clock and raw ANSI driver verify TUI invariants deterministically
    When I run a scripted developer tooling session with layout inspection, frame audit, golden codec and raw input
    Then the layout tree, frame audit, golden round-trip, cell-diff equivalence and split ANSI feed all pass

  @JDev.playground @R62
  Scenario: Developer playground prints a clean plain inspection report and stays silent in machine mode
    When I capture the developer playground with plain output
    Then stderr summarizes the simulated developer playground with zero escapes
    When I capture the developer playground with machine output
    Then the fixture emits no UI output
