# terminal-workspaces Specification

## Purpose

Let operators inspect related data through a keyboard-driven workspace.

## Requirements

### Requirement: R18 Navigate panes

When a workspace shrinks or zooms, the library SHALL display the focused pane and retain traversal, direct focus and contextual keys. When a modal closes it SHALL restore the previous valid focus.

#### Scenario: JW.focus R18 Return to a preview

- **WHEN** the operator jumps to a preview, opens a dialog, resizes and dismisses it
- **THEN** the preview owns the next key and the dialog cannot invoke background shortcuts

### Requirement: R19 Filter items

While editing a query the control SHALL support cursor movement, deletion, submission and cancellation. Filtered lists SHALL keep selection by key when possible and never activate a missing row.

#### Scenario: JW.find R19 Missing match

- **WHEN** no item matches
- **THEN** Enter cannot activate a hidden item

### Requirement: R20 Read a document

The preview SHALL preserve styles when scrolling in two axes, support page, boundary, section and match navigation and bound the rendered cells to the viewport.

#### Scenario: JW.read R20 Long patch

- **WHEN** a user jumps to a later section and scrolls horizontally
- **THEN** the selected line remains visible with sanitized styled cells

### Requirement: R21 Review a simulated change

The JVM demo SHALL let an operator switch views and confirm or cancel a simulated change without running external commands. The driver SHALL decode navigation keys, keep plain output readable and suppress machine output.

#### Scenario: JW.act R21 Scripted review

- **WHEN** an operator selects a file and confirms the proposed change
- **THEN** only the fixture status changes and the operator can continue browsing
