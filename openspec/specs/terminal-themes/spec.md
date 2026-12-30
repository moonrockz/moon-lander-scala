# terminal-themes Specification

## Purpose

Let applications style terminal reports, tables and grids with scoped themes and user preferences while preserving safe terminal output.

## Requirements

### Requirement: R12 Supply scoped styles

The application SHALL accept immutable semantic styles and table themes, with subtree overrides and typed per-cell styles. The host SHALL keep terminal escapes out of application content and plain output.

#### Scenario: JT.choose R12 Color changes without text changes

- **WHEN** a scoped theme changes the appearance of an unchanged label
- **THEN** its row is redrawn and adjacent scopes retain their styles

### Requirement: R13 Frame reports and controls

A report, selectable table and editable grid SHALL support caller-defined border geometry, padding, indices and separators while keeping active content visible on resize.

#### Scenario: JT.read R13 Narrow editor

- **WHEN** an operator edits a field and the available space shrinks to one cell
- **THEN** decorative cells yield to the active content and the draft survives

### Requirement: R14 Customize a preset

The library SHALL accept application-defined presets and validated overrides. The demo SHALL support TOML settings and fail on invalid theme inputs before terminal acquisition, with one sanitized stderr line except in silent machine mode.

#### Scenario: JT.adjust R14 Unknown preset

- **WHEN** a theme refers to an unavailable preset
- **THEN** decoding returns an error identifying the setting
