# terminal-progress Specification

## Purpose

Let an operator follow a fixed batch of work and inspect results without corrupting redirected output.

## Requirements

### Requirement: R1 Follow work
When progress arrives, the UI SHALL retain selection and keep each successful or failed outcome stable.

#### Scenario: JT.watch Late update
- **WHEN** a running update arrives for a failed task
- **THEN** the failure remains visible

### Requirement: R2 Inspect selection
While interactive, the UI SHALL support moving the selection and inspecting details, fit the viewport and render data without interpreting control sequences.

#### Scenario: JT.inspect Narrow screen
- **WHEN** an operator selects the next item and opens details on a narrow screen
- **THEN** the selected item's details are shown within the available columns

### Requirement: R3 Unattended output
Unless machine mode takes precedence, when running in CI, with any standard stream redirected or in plain mode, the UI SHALL finish without reading keys and emit an escape-free summary on stderr. In machine mode the UI SHALL emit nothing. With color disabled it SHALL convey status without color.

#### Scenario: JT.watch Redirected output
- **WHEN** a script captures the fixture's output
- **THEN** stdout stays empty and stderr includes each tool's outcome

### Requirement: R4 Return to shell
When a session quits, fails or is cancelled, the driver SHALL release the terminal and restore input settings.

#### Scenario: JT.exit Quit while busy
- **WHEN** the operator quits before work finishes
- **THEN** control returns to the shell with its original input settings
