# terminal-skins Specification

## Purpose

Give terminal applications user-defined styles for controls, surfaces and interaction states.

## Requirements

### Requirement: R22 Resolve scoped surfaces

When an application chooses a skin, the view SHALL fill requested surfaces within the viewport, retain inner overrides and distinguish frame, title, key and caption styles.

#### Scenario: JSkin.paint R22 Empty space

- **WHEN** two panes of uneven content appear side by side
- **THEN** each surface covers its own empty cells and the active pane is identifiable without color

### Requirement: R23 Distinguish selection from marks

When the cursor moves or focus changes, the list SHALL distinguish ordinary, marked, active and inactive cursor rows including marked cursors, retaining visible cues without color.

#### Scenario: JSkin.mark R23 Switch panes

- **WHEN** the operator marks an item and transfers focus
- **THEN** the mark stays on that item and the cursor shows the inactive style

### Requirement: R24 Configure a skin

When a user supplies overrides the application SHALL apply valid settings to the base theme, reject malformed settings, and keep machine output empty.

#### Scenario: JSkin.inspect R24 Inspect and return

- **WHEN** a user opens and dismisses a dialog in the two-pane fixture
- **THEN** the dialog has its own surface and the original pane regains focus with marks intact

#### Scenario: JSkin.paint R24 Override a color

- **WHEN** the supplied palette overrides one background
- **THEN** that background changes and other roles retain the base styles

#### Scenario: JSkin.paint R24 Reject malformed settings

- **WHEN** a role is unknown or a TOML value has the wrong type
- **THEN** the demo rejects it before acquiring the terminal with a sanitized diagnostic, or silently in machine mode
