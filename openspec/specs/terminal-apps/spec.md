# terminal-apps Specification

## Purpose

Let applications compose controls and follow background work using one deterministic input and layout model.

## Requirements

### Requirement: R5 Typed application loop
When keys, resize events or background messages arrive, the application SHALL process them serially and ignore events after exit.

#### Scenario: JA.watch Inspect during work
- **WHEN** a result arrives while a control is selected
- **THEN** the updated result appears with the same control focused if it remains visible

### Requirement: R6 Bounded layout and incremental rendering
When the viewport changes, the renderer SHALL reflow fixed and flexible rows, columns, borders and scrollable content within bounds. On subsequent frames at the same size it SHALL rewrite only changed rows and clear removed content.

#### Scenario: JA.watch Shorter report
- **WHEN** a report shrinks by a line
- **THEN** the old trailing line is erased and unchanged lines are left alone

### Requirement: R7 Composable controls
While interactive, the UI SHALL offer selectable tables, trees, progress indicators, logs, dialogs and command palettes. A modal SHALL restrict key routing to its own controls.

#### Scenario: JA.act Choose a command
- **WHEN** the operator filters a palette and presses Enter
- **THEN** the selected command reaches the application once without triggering a background control

### Requirement: R8 Headless interaction
When running in memory, the test harness SHALL use the same transitions, layout and focus routing as the live session.

#### Scenario: JA.focus Switch panels
- **WHEN** a test sends Tab then an arrow key and resizes the screen
- **THEN** focus, application state and rendered text are observable without a terminal

### Requirement: R9 Dashboard tracks
When a screen declares row and column tracks, the layout SHALL align cells in row-major order, reserve fixed tracks, divide remaining space between flexible tracks and route focus through visible controls.

#### Scenario: JA.grid Resize the dashboard
- **WHEN** a column shrinks to zero
- **THEN** its controls leave traversal and remaining cells stay aligned

### Requirement: R10 Browse a data grid
While a grid has focus, the operator SHALL be able to move between cells, sort in either direction, mark multiple rows and resize columns. A window SHALL follow the active cell on both axes and retain frozen leading columns as space allows.

#### Scenario: JA.grid Sort marked tasks
- **WHEN** the operator marks two tasks and sorts by priority
- **THEN** both marks and the active task follow their keys into the new order

### Requirement: R11 Edit a cell
While editing, the grid SHALL isolate input, validate submitted text and either apply the change to the current keyed row or keep an error and the draft. Escape SHALL discard that draft when the editor is visible. A zero-sized editor SHALL preserve its draft and block shortcuts until visible again.

#### Scenario: JA.grid Edit a priority
- **WHEN** the operator corrects an invalid priority and submits
- **THEN** the edited task keeps its key and moves to its new sorted position
