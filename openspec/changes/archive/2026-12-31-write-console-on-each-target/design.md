# Design

## CON-1. One destination and a port for the streams

`ConsoleOutput.destination` selects the theme, renders and writes for each target. `ConsoleIo` has
what differs: the kind of the terminal, the hint of the environment and the write. A write gives an
error text, as each step of `FileIo` does.

`TerminalCapability` and `ColorHint` are values with names and not flags. `ColorHint` has the two cases that
the policy uses, so `NO_COLOR` and `TERM` cannot disagree after they are read.

## CON-2. The text is built from pieces

The formatter makes a list of spans and breaks, and puts the context before the first break. One
function then writes the list with or without styles, so the two texts cannot differ in anything
else. Only the function that writes a break can add a line, so each further line has its indent.

## CON-3. Scala Native writes past the C library

The write goes to the descriptor or the handle. The C library would add a buffer, and on Windows its
own change of line ends.

A write to a pipe without a reader sends SIGPIPE, which ends a process by default. The JVM and
Node.js ignore that signal for the whole process. A library must not change the action of a program,
so the thread blocks the signal for the write and takes the one that the write made.

A Windows console reads bytes in its own code page. `WriteConsoleW` takes UTF-16, so the text does
not depend on that page.

**Rejected:** `System.err` of Scala Native. It gives no reason for a failure, and SIGPIPE ends the
process.

## CON-4. Auto on Scala Native

The pinned native runtime cannot ask for the kind of a stream, so Auto writes no styles there. The
requirement asks for styles when the destination reports support. Scala Native can ask the system,
so Auto works. This is a Scala addition and `PORTING.md` lists it.
