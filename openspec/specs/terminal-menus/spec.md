# terminal-menus Specification

## Purpose

Let operators find keyboard commands inside groups without losing their work.

## Requirements

### Requirement: R25 Navigate commands

When a menu opens, the control SHALL capture keyboard input and let users move between groups and levels, skipping unavailable items and separators.

#### Scenario: JM.navigate R25 Browse a group

- **WHEN** the user wraps around an enabled list or enters and leaves a submenu
- **THEN** the cursor selects an enabled row when available and the parent position survives a return

### Requirement: R26 Display the menu

When a user resizes the viewport, the menu SHALL fit it, show the selection when space permits and retain the previous focus for dismissal.

#### Scenario: JM.open R26 Compact display

- **WHEN** a menu with checked items shrinks to one row
- **THEN** the selected row stays visible with a monochrome cue and no label emits terminal control codes

### Requirement: R27 Invoke one command

When an operator chooses an enabled command, the fixture SHALL apply it once to the originating pane. On cancellation it SHALL leave the data unchanged.

#### Scenario: JM.choose R27 Run a pane command

- **WHEN** the user opens a menu with m or F9 from the second pane and chooses a command
- **THEN** only that pane changes and focus returns there after any dialog closes

#### Scenario: JM.choose R27 No actions

- **WHEN** a user opens an empty or fully disabled level
- **THEN** Enter does nothing and Escape still returns
