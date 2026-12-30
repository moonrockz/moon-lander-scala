# Terminal progress design

## Context

Logging already handles plain text and NO_COLOR. Kyo Console handles lines and the installed Kyo UI is HTML oriented. Interactive selection needs timed key input and window dimensions.

## Decisions

- **Call**. A pure immutable `Board[A]` owns a nonempty ordered set of keys, a focus within it and a list or detail mode. Navigation clamps at the ends. Only the selected item supplies detail. Each key starts queued, can report running text repeatedly, then succeeds or fails with a reason. Completion can also occur immediately. Unknown keys, regressions to queued and updates after completion have no effect. Quit returns the current snapshot and leaves the loop.
- **Call**. Compose typed lines from application labels, details, status and navigation. Convert data to printable ASCII, bound rows and columns before adding styles and keep the selection in view. Favor small batches with linear scans and fresh immutable frames.
- **Call**. The Kyo loop consumes a quick, caller-supplied poll effect of type `Option[Update[A]] < Async`. The caller owns work and cancellation of that work. The driver owns a scoped JLine system terminal on JVM. Use `Sync.acquireReleaseWith` to pair acquisition and synchronous release. Restore a full native termios snapshot after JLine closes because the JLine attributes omit some settings on macOS. Only interactive sessions enter raw mode. Disable ISIG while reading so Ctrl-C is a key. Use bounded reads, quit on q, Ctrl-C or EOF, and restore on scope exit including fiber cancellation or a thrown callback. No public pluggable terminal contract in this slice. Test the concrete boundary with a controlled terminal and real process checks.
- **Call**. Disable interaction in CI, on unsupported terminals, when any standard stream is redirected or when the caller requests plain or machine output. Plain prints once at completion. Machine skips all UI writes. Interactive completion waits for inspection. Color is optional and never the only cue.
- **Call**. The example supplies fixture events and tool metadata. A task example exercises the same board without provisioning, running tasks or importing factory code. No Unicode cell-width guarantee, remote transport or signal recovery after forced process death.
