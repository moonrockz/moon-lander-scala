# Spec Delta

## ADDED Requirements

### Requirement: R604 The text of the console and of readable log files

`Format.console` SHALL write one event as `[<time> <level>] <category>: <message>` and `Format.text` SHALL write it as `<timestamp> [<level>] <category>: <message>`, each with a final line feed. Each further line and each line of the error text SHALL start with four spaces. A control character but line feed and TAB SHALL be the text `\xNN`. The context SHALL be on the first line as `{Key=Value ...}`, only on request, with `\x0a` for a line feed.

#### Scenario: @j1.console @R604 plain console output matches the examples byte for byte

- **WHEN** the six pinned example events, from `TRC` to `CRT`, are written with `Theme.Plain`
- **THEN** the text is the pinned text, which starts with `[14:23:07.012Z TRC] workspace.discovery: Inspecting /work/acme/src`

#### Scenario: @j1.console @R604 a console event without a category has no category separator

- **WHEN** an event without a category has the message `Loaded 3 files from src`
- **THEN** the console line is `[14:23:07.024Z INF] Loaded 3 files from src` and the file line is `2026-10-27T14:23:07.024Z [INF] Loaded 3 files from src`

#### Scenario: @j1.console @R604 text file output matches the examples byte for byte

- **WHEN** the pinned file examples are written, with an error of two lines and a message of three lines
- **THEN** the text is the pinned text, and each further line starts with four spaces

#### Scenario: @j1.console @R604 control characters become visible text before any style

- **WHEN** the category, the template and a value hold ESC, BEL, CR, DEL, NUL and U+009B
- **THEN** each of them is the text `\xNN`, TAB stays, and the line with styles is the plain line when its styles are removed

#### Scenario: @j1.console @R604 an error with CR LF line ends shows the CR and indents each line

- **WHEN** the error text is `first`, CR, LF and `second`
- **THEN** the file text has the lines `    first\x0d` and `    second` after the message

#### Scenario: @j1.console @R604 a value with a line break continues on an indented line

- **WHEN** the template `Multi\nline {Value}\n` has the value `a\nb`
- **THEN** the lines after the first are `    line a`, `    b` and four spaces

#### Scenario: @j1.console @R604 console and text formatting omit context by default and render escaped context on opt-in

- **WHEN** an event has the context `RequestId=req-42` and `Note` with ESC and CR, and it is written without and with the context
- **THEN** the first text has no context, and the second ends its line with `{RequestId=req-42 Note=\x1b[2J\x0d}`

#### Scenario: @j1.console @R604 context block stays on first event line and escapes LF in context values

- **WHEN** the message has two lines and the context value `Note` has a line feed
- **THEN** the first line ends with `{Note=first\x0asecond RequestId=req-7}` and the second line is `    Line 2`

#### Scenario: @j1.console @R604 the context comes before the error text

- **WHEN** an event with an error and the context `RequestId=req-7` is written with the context
- **THEN** the first line ends with `{RequestId=req-7}` and the error text is on the next line

#### Scenario: @j1.console @R604 no input adds a style, a control character or a line without its indent

- **WHEN** a category, a value, a context property and an error have any text
- **THEN** the plain line has no control character but line feed and TAB, each further line has its indent, and the line with styles differs from it only in its styles

### Requirement: R605 The styles and the color policy of the console

`Theme.Literate` SHALL give the time, the category and the context names, each level, the literal text, each JSON type of a value and the error text the ANSI style of the pinned formatter, and SHALL end each style before a line feed. `Color.Auto` SHALL write styles only for a color terminal when `NO_COLOR` is empty or not set and `TERM` is not `dumb`. `Color.Always` SHALL write them for each stream, and `Color.Never` for none.

#### Scenario: @j1.console @R605 literate output styles each part and plain output has none

- **WHEN** the pinned event `Loaded 3 files from src` is written with each theme
- **THEN** the literate line is the pinned line with its codes, and the plain line has no ESC

#### Scenario: @j1.console @R605 each JSON type of a value has its own style

- **WHEN** an event has a number, a text, two booleans, a null, an array and an object
- **THEN** their styles are 95, 96, 94, 94, 34, 92 and 92

#### Scenario: @j1.console @R605 each level code has its own emphasis

- **WHEN** an event of each level is written with `Theme.Literate`
- **THEN** the styles of the codes are 90, 37, 97, 93, `97;41` and `1;97;41`, and each line of an error text has the style 91

#### Scenario: @j1.console @R605 literate output without styles equals plain output for each event

- **WHEN** the pinned events are written with each theme
- **THEN** the literate text without its styles is the plain text, and no style is open at a line end

#### Scenario: @j1.console @R605 Auto colors need a color terminal, no NO_COLOR and a terminal that is not dumb

- **WHEN** each color mode meets each kind of terminal, `NO_COLOR` with and without a value, and `TERM=dumb`
- **THEN** Auto permits styles only for a color terminal with nothing against it, Always permits them each time and Never does not

#### Scenario: @j1.console @R605 a console renders Literate only when its color mode permits styles

- **WHEN** a console asks for its theme with Auto, Always and Never
- **THEN** Auto gives `Literate` for a color terminal and `Plain` for a redirected and an unknown one, Always gives `Literate` and Never gives `Plain`

### Requirement: R606 The console destination on each target

`ConsoleOutput.destination` SHALL write each event to the selected stream of a `ConsoleIo`, and to standard error by default. The JVM, Node.js and Scala Native SHALL each have an adapter that writes UTF-8, with half of a surrogate pair as U+FFFD, and that completes when the operating system has the text. Events of two sessions SHALL stay whole, also when they are written at the same time. A failed write SHALL stop only the console.

#### Scenario: @j1.console @R606 the default console writes to standard error, and standard output stays free

- **WHEN** a program writes `{"count":1}` to standard output and logs `Loaded 3` in the category `app`
- **THEN** standard output holds only the JSON text, and standard error holds only the event

#### Scenario: @j1.console @R606 a program can select standard output

- **WHEN** the console settings select standard output and the program logs `ready`
- **THEN** standard output holds the event and standard error is empty

#### Scenario: @j1.console @R606 redirected output is plain for Auto and has styles for Always

- **WHEN** the streams lead to files, and one session has Auto and one has Always
- **THEN** the first event has no ESC and the second has styles

#### Scenario: @j1.console @R606 text is UTF-8, and half of a surrogate pair is U+FFFD

- **WHEN** an event has characters of two, three and four bytes and half of a surrogate pair
- **THEN** the stream holds each character in UTF-8 and U+FFFD for the half

#### Scenario: @j1.console @R606 a large volume is complete and in order

- **WHEN** a session logs 2000 events and closes
- **THEN** the report counts 2000 written events, and the stream holds each one in its order

#### Scenario: @j1.console @R606 two sessions of a process write whole events

- **WHEN** two sessions each log 40 events of 20000 characters to one stream at the same time
- **THEN** each line is one whole event, and the events of each session keep their order

#### Scenario: @j1.console @R606 texts that are written at the same time stay whole

- **WHEN** 8 writes of 200000 equal characters and a line end go to one stream at the same time
- **THEN** each write succeeds, and each line holds the characters of one write

#### Scenario: @j1.console @R606 a console without a reader stops, and another destination goes on

- **WHEN** no reader is left for standard error, and a session with a console and a second destination logs two events
- **THEN** the report has one `Write` failure and 2 undelivered records for the console, the second destination has both events, and the process goes on

### Requirement: R607 The console of Node.js

On Scala.js, `NodeConsole.consoleIo` SHALL write through `process.stdout` and `process.stderr`, and a write SHALL complete with the callback of the stream. It SHALL read the kind of a terminal from `isTTY` and `hasColors()`. An `error` event of a stream SHALL not end the process. In a runtime without process streams, each write SHALL fail with `NodeConsole.unavailable` and the terminal SHALL be unknown.

#### Scenario: @j1.console @R607 a stream is a color terminal, a plain terminal, redirected or unknown

- **WHEN** `isTTY` is true, false, missing or no boolean, and `hasColors` gives true, gives false or is missing
- **THEN** a terminal with colors is `ColorTerminal`, one without is `PlainTerminal`, a stream that is no terminal is `Redirected`, and each other one is `Unknown`

#### Scenario: @j1.console @R607 the hint comes from the environment of the process

- **WHEN** `process.env` has `NO_COLOR=1`, `TERM=dumb`, an empty `NO_COLOR` or no variable
- **THEN** the first two refuse colors and the last two permit them

#### Scenario: @j1.console @R607 a runtime without process streams has an unknown terminal and a failed write

- **WHEN** `process` is not defined, is null, or has no streams
- **THEN** the terminal is `Unknown` and a write fails with `the console is not available: this runtime has no process streams`

#### Scenario: @j1.console @R607 a write completes with the callback, and a failure has the text of Node.js

- **WHEN** one stream holds its callback, one calls it with the error `write EPIPE` and one raises `closed`
- **THEN** the first write waits for the callback, the others fail with `Error: write EPIPE` and `TypeError: closed`, and each stream has one `error` listener

### Requirement: R608 The console of Scala Native

On Scala Native, `NativeConsole.consoleIo` SHALL write to the standard streams of Linux, macOS and Windows. A pipe without a reader SHALL give a failed write, and SHALL leave no SIGPIPE and no changed signal action. A stream that cannot take all bytes at once SHALL get the rest later. A terminal SHALL count as a color terminal, and a Windows console SHALL get its ANSI mode and the characters as UTF-16, whatever its code page is.

#### Scenario: @j1.console @R608 a write to a pipe without a reader leaves no signal and changes no action

- **WHEN** no reader is left for standard error and a text is written
- **THEN** the write fails, and SIGPIPE has its default action, does not wait and is not blocked

#### Scenario: @j1.console @R608 a real terminal shows colors and each character

- **WHEN** standard error is a pseudoterminal, or on Windows a console with code page 437, and characters of two, three and four bytes are written
- **THEN** the stream is a color terminal, and the terminal has the characters

#### Scenario: @j1.console @R608 a stream that cannot take all bytes at once gets the rest later

- **WHEN** a text of 1 MiB goes to a pipe with a slow reader, which is nonblocking on a POSIX platform
- **THEN** the write succeeds and the reader gets each byte in its order
