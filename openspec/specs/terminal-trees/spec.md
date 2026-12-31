# terminal-trees Specification

## Purpose

Let callers present finite trees of work in a report or keyboard control and mark shared prerequisites explicitly.

## Requirements

### Requirement: R15 Build a finite plan

When supplied a tree, the renderer SHALL preserve every occurrence in preorder before expansion and viewport clipping, with optional styled details and caller-designated references.

#### Scenario: JR.plan R15 Explicit reuse

- **WHEN** two equal prerequisites and a reference leaf occur
- **THEN** both prerequisites are shown normally and only the reference has an arrow when at least four columns are available for its label

### Requirement: R16 Read nested branches

When rendering a report or control, the library SHALL use themeable connectors, continue only ancestors with later siblings and reserve visible space for the label in narrow viewports.

#### Scenario: JR.read R16 Last child

- **WHEN** a last child has children and its parent has a following sibling
- **THEN** the parent's continuation remains visible and the last child's continuation is blank

### Requirement: R17 Print a plan

The JVM example SHALL produce a runnable simulated plan, support readable plain and ASCII output, and honor machine silence. Where the charset of the stream has no box characters, the plan SHALL use ASCII in their place and keep its columns.

#### Scenario: JR.output R17 Machine mode

- **WHEN** the caller requests machine output for the tree
- **THEN** neither stdout nor stderr contains UI text

#### Scenario: JR.output R17 Stream with no box characters

- **WHEN** the caller prints the plan in plain mode to a stream whose charset has no box characters, such as Windows-1252
- **THEN** each box character is one ASCII character, and each label keeps its column
