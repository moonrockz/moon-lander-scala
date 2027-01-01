# Run log programs as processes

## Why

An operator restarts a service after a crash and expects its log to go on. Until this change each
test of the log files had its writers in the process of the test. No test killed a writer, and no
test started a writer on Node.js or Scala Native in a process of its own. Moon-Lander for MoonBit has
acceptance programs for this.

The programs showed a defect. On Linux a JVM writer and a Scala Native writer did not stop each other,
because the JVM takes a record lock and the Scala Native adapter took a `flock`. Two such processes
could write one file set at the same time.

## User Journey

```mermaid
journey
    title J1.25 — Trust the log of a process that ends
    section Read the log of a program
      See each record after a clean end: 5: Operator
      See on the console that a file failed: 5: Operator
    section Restart after a crash
      Start the JVM or Scala Native program again with no manual step: 5: Operator
      Delete the marker of a killed Node.js program: 3: Operator
    section Share a log directory
      See the second writer fail, also one of another target: 5: Operator
```

Stable step key: `@j1.programs`.

## What Changes

- **`modules/log-programs`**, not published: one program for the JVM, Node.js and Scala Native with the
  session scenarios of the pinned acceptance programs, and tests that start it as a process.
- **`moon-lander-logging` on Scala Native for Linux**: the ownership is also a record lock on the open
  marker file, so a JVM writer and a Scala Native writer stop each other.
- **CI**: the JVM, Node.js and Native slices run the new tests.

## Out of Scope

- The pinned programs that run a host with a log session. They need a logging bridge for a host on
  Node.js and Scala Native, which does not exist.
- The lock between a JVM writer and a Scala Native writer on macOS. No test shows it.
