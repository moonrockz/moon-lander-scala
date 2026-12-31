# Design

## SNW-1. One C file with one state

The state of a lease, the decision about a signal and the messages to the waiting thread are the
same on both platforms. Each platform gives five functions: make the pipe, send, receive, add the
actions and remove them. So the rule "a late handler does nothing to the next lease" has one
source.

**Rejected:** a second C file for Windows. It would repeat the state, and the two could differ.

## SNW-2. The three console events

| Event | Kind | Code |
| --- | --- | --- |
| `CTRL_C_EVENT` | Interrupt | 130 |
| `CTRL_CLOSE_EVENT` | Terminate | 143 |
| `CTRL_BREAK_EVENT` | Quit | 131 |

These are the events and the codes of the pinned driver. The handler gives `FALSE` for the events
of a logoff and of a shutdown, so they go on to the next handler. A second event ends the process
with `TerminateProcess`, which waits for no lock.

Windows ends a process when its handler of a close returns. The handler waits instead, so the stop
hooks can run. The time limit belongs to Windows, and was 5 seconds in the measurement. Windows
sends the process no other event in that time, so a second signal cannot end it earlier. The pinned
driver waits in the same way.

`SetConsoleCtrlHandler(NULL, FALSE)` turns Ctrl+C on for a process that started in a process group
of its own. Windows has no function that reads the earlier value, so the release cannot put it
back.

## SNW-3. Real events in the tests

An event goes to each process of a console, and the console of a test run belongs to sbt too. So a
test starts its own program again, with a hidden console of its own. A C constructor does the work
of that child before Scala Native starts, as the forked child does on POSIX. The tests inside the
test process call the handler in a new thread, as Windows does.

## SNW-4. The build on Windows

Scala Native 0.5.12 is built for `x86_64-pc-windows-msvc` on each Windows machine. The scheduler of
Kyo 1.0.0-RC7 calls `pthread_self`, which Windows does not have. `project/windows/pthread_self.c`
gives the ID of the thread. sbt runs in the foreground there, because a test program inherits the
output of sbt, and a full pipe stops it.
