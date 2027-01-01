# Spec Delta

## ADDED Requirements

### Requirement: R613 Programs that write logs in a process of their own

A program on the JVM, on Node.js and on Scala Native that opens a log session SHALL have each accepted record on its console and in its files when its process ends. The process SHALL leave no ownership after a clean close. A file failure SHALL NOT stop the console. On the JVM and on Scala Native the ownership of a file set SHALL end with a killed process. On Linux and Windows a writer of one of these two targets SHALL stop a writer of the other one.

#### Scenario: @j1.programs @R613 a standalone session writes the console and both files, then drains before exit

- **WHEN** a program writes an event with two properties, an event with the text `é 😀 ✓` and an error of two lines to the console, to text files and to JSON Lines files, and closes its session
- **THEN** the exit code is 0, each of the three outputs has the three records in order, the report counts 3 accepted events and 3 written ones for each destination, and no writer owns the files

#### Scenario: @j1.programs @R613 No event means no file output

- **WHEN** a program writes one information event, and the filter of its text file takes errors only
- **THEN** the console has the event, and the program makes no log directory, log file or ownership marker

#### Scenario: @j1.programs @R613 a large volume reaches the pipe and the file completely and in order

- **WHEN** a program writes 4000 events of 72 characters to a console that is a pipe and to a text file
- **THEN** each of the two has the 4000 lines in order and no other line of the log

#### Scenario: @j1.programs @R613 File output fails but console output survives

- **WHEN** the parent of the log directory is a file, or the program has no write permission for the log directory on a POSIX platform, and the program writes three events
- **THEN** the exit code is 0, the console has the three events, the report has 0 written records and a failure for the files, and the directory has no new entry

#### Scenario: @j1.programs @R613 a burst, size rolls, retention and a restart through the public API

- **WHEN** a program writes events on two days of its clock to a colored console, to text files with a limit of 400 bytes that keep 3 files, and to daily JSON Lines files, then writes 500 events while the console waits and the queue takes 64, and a second process does the same in that directory
- **THEN** the report counts 436 events for which the queue was full, each output has the first 64 events of the burst, the JSON Lines files hold one file for each day, 3 text files of at most 400 bytes stay, the second process continues the files of the first one, and entries with similar names and the target of a symbolic link do not change

#### Scenario: @j1.programs @R613 Per-sink rules route one event differently to console and file

- **WHEN** a program writes a debug event in a category that only the file rules take, switches the filter of the session, and writes a second one, and a critical event comes in a category that the rules turn off
- **THEN** the console has only the event after the switch, the file has the two debug events, and no output has the critical event

#### Scenario: @j1.programs @R613 context enrichment reaches the outputs that ask for it

- **WHEN** a program writes an event with the property `Target` and two context properties, one of them with that name, to a console and a text file that show the context, to a text file that does not, and to JSON Lines files of named properties
- **THEN** the first two outputs have `{Target=native RequestId=req-99}` after the message, the second text file has only the message, and the JSON record has the value of the event in `properties` and the two values in `duplicateProperties`

#### Scenario: @j1.programs @R613 Restart after a killed process on native and wasm

- **WHEN** a process on the JVM or on Scala Native is killed while it writes to a file set, a second process wrote an event to that set before the kill, and a third one writes an event after it
- **THEN** the second process fails with `another writer has the lock`, the third one writes its event after the records of the killed process, and the files have no event of the second one, for each pair of the two targets on Linux and Windows

#### Scenario: @j1.programs @R613 a second writer in the process of the owner does not end its lock

- **WHEN** a process on the JVM or on Scala Native owns a file set, a second session of that process writes an event to the set and closes, and then another process on one of the two targets writes an event to it
- **THEN** the second session and the other process each fail with `another writer has the lock`, and the files have no event of the two

#### Scenario: @j1.programs @R613 A file without a lock

- **WHEN** an empty file has the name of the ownership marker and no process has a lock on it, and a program on the JVM or on Scala Native writes its first event
- **THEN** the program owns the file set and writes each event

#### Scenario: @j1.programs @R613 Concurrent owner or stale ownership marker

- **WHEN** a process on Node.js owns a file set or was killed while it owned the set, and another process writes an event to that set and to a second file set
- **THEN** the writes to the first set fail with `EEXIST`, the marker stays, the second set and the console have each event, and a program can write again after someone deletes the marker
