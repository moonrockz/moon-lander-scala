# configuration-binding Specification

## Purpose

A command can require a text setting and identify the input to fix without
exposing its contents in diagnostics.

This partial J1 specification tracks the upstream revision pinned in
`openspec/port.yaml`. Exact text binding and value-free errors. Other types and derived records remain open.

## Requirements

### Requirement: R4 Exact text binding

When a command binds a required text field, the binder SHALL return the text
and its origin from the supplied configuration without reading external state.
A missing field or non-text winner SHALL produce a typed error naming the path,
expected type and origin if present. Diagnostics SHALL omit configured values.

#### Scenario: @j1.observe @R4 A typed binding

- **WHEN** greeting.name has the text Ada from HELLO_GREETING__NAME
- **THEN** binding it twice gives the same text and variable origin

#### Scenario: @j1.recover @R4 Wrong type

- **WHEN** hello.toml supplies the integer 82461 for greeting.name over a text default
- **THEN** the binding error identifies greeting.name, hello.toml and the expected text type
- **AND** the report omits 82461 and the default is not used

#### Scenario: @j1.recover @R4 Missing field

- **WHEN** a command requires a field absent from all sources
- **THEN** the error identifies the missing path without inventing an origin
