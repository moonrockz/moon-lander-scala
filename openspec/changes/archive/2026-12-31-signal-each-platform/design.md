# Design

## SIG-1. One state for a hold on the signals

`SignalHold[H]` is `Listening(replaced)`, `Stopping(replaced)` or `Released`. `H` is what gives
the signals back: the old handlers on the JVM, the listeners on Node.js. A signal goes through
`SignalHold.signal`, which gives the next hold and one action: `RequestStop`, `EndProcess` or
`Ignore`. A released hold has nothing to give back, so a release cannot run twice, and a late
signal does nothing.

The C file cannot use the Scala value, because a signal handler may touch nothing of Scala. It
has the same states in one atomic number, `lease << 2 | phase`. The number of the lease is in
the same value, so a handler that runs late cannot act for another lease.

A handler can lose its processor between its read of that number and the change. The change then
applies only to the lease that the handler read. The Node.js hold has all listeners before the
first registration, because `process.on` runs the `newListener` callbacks of the program at once.

**Rejected:** a flag for "a signal came" and a flag for "released". They allow a hold that is
released and listening.

## SIG-2. The adapters are in the platform directories of `moon-lander-hosting`

| Target | Source | First signal | Second signal |
| --- | --- | --- | --- |
| JVM | `.jvm/.../ProcessSignals.scala`, `sun.misc.Signal` | The signal thread of the JVM requests the stop | `Runtime.halt` with its code |
| Scala.js | `.js/.../ProcessSignals.scala`, `process.on` | The listener requests the stop | `process.exit` with its code |
| Scala Native | `.native/.../ProcessSignals.scala` and `moonrockz_lander_signals.c`, `sigaction` | The handler writes to a pipe, and a thread that waits on it requests the stop | `_exit` with its code, inside the handler |

Each is `ProcessSignals.platform`, a `Signals`. A program passes it as
`SignalSource.Installed(ProcessSignals.platform)`. A library that never names it links no
listener and no C call.

The adapter of Kyo, `OsSignal`, is private and cannot give the old handlers back.

**Rejected:** a value that the Native handler sets and the 50 ms watcher reads, as the pinned
driver does. The run would then need a probe for an installed owner, which has a callback on
the other two targets.

## SIG-3. The signals of each platform

| Kind | Code | Linux and macOS | Windows |
| --- | --- | --- | --- |
| Interrupt | 130 | SIGINT | Ctrl-C |
| Terminate | 143 | SIGTERM | The close of the console: SIGHUP in Node.js, SIGTERM in the JVM |
| Quit | 131 | SIGQUIT in Node.js and Scala Native | Ctrl-Break in Node.js |

The JVM keeps SIGQUIT and Ctrl-Break for its thread dump, and `Signal.handle` refuses them.
Scala Native on Windows refuses all three.

## SIG-4. The tests send real signals

A Node.js child sends the signal to itself. On Windows one process cannot send a console event
to another, so the child emits the event. A Scala Native test sends the first signal to the
test program itself during a run. For two signals it forks a child that runs only C, because a
fork copies one thread. The JVM worker raises the signal in its own process on each system, and
gets it from another process on Linux and macOS.

## SIG-5. `partial` until Windows

The J1.20 section of `PORTING.md` has the five rules of `ported`. Four of them hold. Scala Native
on Windows refuses the signals, and the owner chose to close that gap in a later change. The
status stays `partial` until then.
