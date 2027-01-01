## ADDED Requirements

### Requirement: R28 Discover controls
When a developer runs the interactive gallery, it SHALL offer a keyboard catalogue, a searchable jump command and a live preview with contextual keys. A narrow window SHALL show the focused pane.

#### Scenario: JGallery.browse Find the grid
- **WHEN** the developer searches for grid, confirms and narrows the terminal
- **THEN** the grid has focus and the developer can return to the catalogue

### Requirement: R29 Try controls and palettes
The gallery SHALL use real controls with simulated data and allow changing theme without resetting the active example. While a modal is open, it SHALL isolate input from gallery shortcuts.

#### Scenario: JGallery.try Edit a cell
- **WHEN** the developer types q in the grid editor and submits
- **THEN** the fixture changes and the gallery stays open

#### Scenario: JGallery.theme Compare a selection
- **WHEN** the developer cycles the palette after selecting a table row
- **THEN** the appearance changes and the selected row remains active

### Requirement: R30 Noninteractive output
When plain output is requested or the terminal is unavailable, the gallery SHALL print a static catalogue to stderr. Machine mode SHALL leave both streams empty.

#### Scenario: JGallery.output Read the catalogue
- **WHEN** the developer runs the gallery in plain mode
- **THEN** the component names and controls are readable without terminal escapes
