# Spec Delta

## ADDED Requirements

### Requirement: R350 A file system adapter for Node.js

`NodeFiles.fileIo()` SHALL use Node.js `fs`. It SHALL create markers exclusively and delete only its proven inode. It SHALL check file kinds, never truncate, and encode U+FFFD for half a surrogate pair. Opens SHALL use `O_NONBLOCK` if available. It SHALL follow no log link except a Windows link swapped after the kind check. Tail reads SHALL match the output inode. Closed files SHALL refuse writes and reads; close SHALL be idempotent. Without `fs`, steps SHALL fail with `NodeFiles.unavailable`.

#### Scenario: @j1.files-node @R350 a directory with the name of a log file is not opened and not removed

- **WHEN** a directory holds the directory `acme_001.log`, and the Node.js adapter owns the marker `acme.log.lock`, opens `acme_001.log` to append and removes that name
- **THEN** each of the two steps fails with `not a regular log file`, and after the release the directory holds only `acme_001.log`

#### Scenario: @j1.files-node @R350 the second writer of a file set has the error of the exclusive create, and the release deletes the marker

- **WHEN** a writer of `acme` writes `first`, and a second writer with its own adapter value writes `second`
- **THEN** the second write fails with `AcquireOwnership`, the subject `<directory>/acme.log.lock` and the detail `Error: EEXIST: file already exists, open '<directory>/acme.log.lock'`, the directory holds `acme.log` and `acme.log.lock`, and after the close of the first writer it holds only `acme.log`

#### Scenario: @j1.files-node @R350 a missing marker ends ownership

- **WHEN** an owned marker is removed before release
- **THEN** release succeeds, deletes nothing, and the adapter can acquire again

#### Scenario: @j1.files-node @R350 a replacement marker stays owned

- **WHEN** writer A's marker is removed, writer B creates a marker, and A releases
- **THEN** B's marker stays, B still owns it, and writer C is refused

#### Scenario: @j1.files-node @R350 a replacement directory keeps its marker

- **WHEN** A's directory moves away, B acquires in a new directory at the old path, and A releases
- **THEN** B's marker stays, B still owns it, and writer C is refused

#### Scenario: @j1.files-node @R350 inode zero cannot prove ownership

- **WHEN** bigint fstat gives inode 0 for the exclusive create and the owner releases
- **THEN** release succeeds without deletion, the marker stays, and the adapter can serve another set

#### Scenario: @j1.files-node @R350 a real unlink failure keeps ownership

- **WHEN** unlink fails with EACCES and the owner retries after the failure is removed
- **THEN** the first release fails and blocks another ownership, and the retry succeeds

#### Scenario: @j1.files-node @R350 a closed appender never touches a reused descriptor

- **WHEN** a file is closed, another file opens, and the old appender takes writes, a tail read and a second close
- **THEN** writes and the read fail with `the log file is closed`, close succeeds, and the other file stays open and empty

#### Scenario: @j1.files-node @R350 a FIFO cannot block append or tail read

- **WHEN** a real FIFO takes the log name just before append or tail read on POSIX
- **THEN** O_NONBLOCK prevents a wait, append fails with ENXIO, and the tail read refuses a nonregular descriptor

#### Scenario: @j1.files-node @R350 EMLINK and ELOOP refuse a log link

- **WHEN** append or the read-only tail open reports EMLINK or ELOOP after the kind check
- **THEN** the step fails with `not a regular log file`

#### Scenario: @j1.files-node @R350 a second release deletes nothing, and the marker of the next writer stays

- **WHEN** an adapter releases its ownership of `acme.log.lock`, a second adapter takes the ownership of the same file set, and the first ownership is released again
- **THEN** the second release succeeds, the directory still holds `acme.log.lock`, and the release of the second adapter deletes it

#### Scenario: @j1.files-node @R350 a step for a directory that the adapter did not make is refused

- **WHEN** a new adapter lists an existing directory, takes the ownership there, opens `acme.log` and removes `acme.log`, with no `makeDirectory` before
- **THEN** each step fails with `the log directory was not created through this adapter`, and the directory stays empty

#### Scenario: @j1.files-node @R350 a foreign path is refused before mkdir

- **WHEN** a test replaces mkdir with a failing call and supplies an absolute path of another platform
- **THEN** the adapter gives `the log directory is not an absolute path of this platform` before mkdir

#### Scenario: @j1.files-node @R350 a log directory that is not an absolute path of the platform is refused

- **WHEN** an adapter makes the log directory `/lander-no-drive/logs` on Windows, or `C:/lander-drive/logs` on a different platform, and a writer writes one record there
- **THEN** the step fails with `the log directory is not an absolute path of this platform`, the write fails with `CreateDirectory` and that text, and no directory appears

#### Scenario: @j1.files-node @R350 a symbolic log directory is refused, and no file follows it

- **WHEN** `logs` is a symbolic link to an empty directory, and a writer of `acme` in `logs` writes one record
- **THEN** the write fails with `CreateDirectory`, the path of `logs` and the detail `symbolic log directory`, and the directory behind the link stays empty

#### Scenario: @j1.files-node @R350 a write to a file below a log directory that was replaced is refused

- **WHEN** an adapter has `acme.log` open in `logs` and wrote `one`, the directory `logs` moves to `moved`, a new directory takes the path `logs`, and the open file takes the write `two` and the question about whole lines
- **THEN** the two steps fail with `logging directory changed`, `moved/acme.log` holds only `one`, and the new `logs` stays empty. After close, a write and a tail read both fail with `the log file is closed`. On Windows, which does not move a directory with an open file, the write succeeds and `logs/acme.log` holds the two lines

#### Scenario: @j1.files-node @R350 a log directory that was replaced is refused at each step

- **WHEN** an adapter made the directory `logs`, which holds `acme.log` with `one`, the directory moves to `moved`, a new directory takes the path, and the adapter takes the ownership, lists, opens `acme.log`, removes `acme.log` and makes the directory again
- **THEN** the first four steps fail with `logging directory changed`, the fifth succeeds, the new `logs` stays empty, and `moved/acme.log` holds `one`

#### Scenario: @j1.files-node @R350 a symbolic link with the name of a log file is not opened and not removed

- **WHEN** `acme_001.log` is a symbolic link to the file `other.txt` with the text `keep`, and the adapter that owns the set opens `acme_001.log`, removes it and lists the directory
- **THEN** the open and the removal fail with `not a regular log file`, the listing gives `acme.log.lock` as regular and `acme_001.log` as not regular, the link stays, and `other.txt` holds `keep`

#### Scenario: @j1.files-node @R350 a log file that became a symbolic link is not opened

- **WHEN** `acme.log` is a symbolic link to the file `other.txt` with the text `keep`, and a writer of `acme` writes `one`
- **THEN** the write has no fault, `other.txt` holds `keep`, and `acme_001.log` holds `one`

#### Scenario: @j1.files-node @R350 one adapter value serves one writer in one directory

- **WHEN** one adapter value makes a first directory, makes a second directory, takes the ownership `acme.log.lock`, takes the ownership `other.log.lock`, releases, and takes `other.log.lock` again
- **THEN** the second directory fails with `this adapter serves another log directory`, the second ownership fails with `this adapter serves one writer`, the first directory holds only `acme.log.lock` while the writer owns it, the last ownership succeeds, and the directory is empty after its release

#### Scenario: @j1.files-node @R350 half of a surrogate pair is written as three bytes, as the byte count of the plan

- **WHEN** a writer writes the text `a`, U+D800, `b` and a line feed
- **THEN** `acme.log` holds the bytes `61 EF BF BD 62 0A`, and their number is `ByteCount.ofText` of the text

#### Scenario: @j1.files-node @R350 a runtime with no Node.js module fails each write with one error text

- **WHEN** an adapter for a runtime with no `process` and no `require`, and one for a runtime whose `process` has no `getBuiltinModule`, each make the directory `logs`, and a writer on the first writes one record
- **THEN** each step fails with `the Node.js file system is not available: this runtime has no process.getBuiltinModule and no require`, the write fails with `CreateDirectory` and that text, and no directory `logs` appears

#### Scenario: @j1.files-node @R350 the module comes from process.getBuiltinModule, or from require where the process has none

- **WHEN** one adapter has the `process` of Node.js and no `require`, a second has a `process` with no `getBuiltinModule` and the `require` of Node.js, and each writer writes one record
- **THEN** the two writes have no fault, and the two files hold `one` and `two`

#### Scenario: @j1.files-node @R350 a partial write names the bytes that the file has, and the writer does not write them again

- **WHEN** the module takes 5 bytes in all and then fails each write with `ENOSPC: no space left`, and a writer writes `abc`, `defgh` and `ijk`, each with a line feed
- **THEN** the second write fails with `Write` and `Error: ENOSPC: no space left (after 1 bytes)`, the third fails with `Error: ENOSPC: no space left` and no byte count, and the file holds `abc`, a line feed and `d`

#### Scenario: @j1.files-node @R350 a write that takes no byte is a short write

- **WHEN** the module takes 3 bytes in all and then takes no byte and raises nothing, and a writer writes `abcdef` with a line feed
- **THEN** the write fails with `Write` and `short log write (after 3 bytes)`, and the file holds `abc`

#### Scenario: @j1.files-node @R350 a log file that becomes a symbolic link after the check of its kind is not followed, where the platform has O_NOFOLLOW

- **WHEN** the module replaces `acme.log` by a symbolic link to the file `other.txt` with the text `keep` just before the open of `acme.log`, on a platform whose `fs.constants` has `O_NOFOLLOW`
- **THEN** the open fails with `not a regular log file`, and `other.txt` holds `keep`. Windows has no `O_NOFOLLOW`, and the scenario asserts there only that `other.txt` holds `keep`

#### Scenario: @j1.files-node @R350 a regular replacement cannot approve a truncated output

- **WHEN** the open truncated file `acme.jsonl` moves to `saved.jsonl` and a regular file ending in LF takes its old name before the tail reopen
- **THEN** the write fails with `logging file changed`, `saved.jsonl` keeps its truncated bytes, and no record is appended to either file

### Requirement: R351 A file system adapter for Scala Native

On Scala Native, `NativeFiles.fileIo()` SHALL give a `FileIo[LogDirectory]` on POSIX calls. Its ownership SHALL be the `flock(2)` lock on the marker file: the marker SHALL stay after the release, and a second open file SHALL fail with `another writer has the lock`. It SHALL follow no link for a log file or the marker, SHALL open and remove only a regular file, SHALL never truncate, and SHALL write half of a surrogate pair as U+FFFD. A closed file SHALL take no call.

#### Scenario: @j1.files-native @R351 a directory with the name of a log file is not opened and not removed

- **WHEN** a directory holds the directory `acme_001.log`, and the Scala Native adapter owns the marker `acme.log.lock`, opens `acme_001.log` to append and removes that name
- **THEN** each of the two steps fails with `not a regular log file`, and after the release the directory holds `acme.log.lock` and `acme_001.log`

#### Scenario: @j1.files-native @R351 the second writer of a file set has the detail of the lock, and the marker stays after the release

- **WHEN** a writer of `acme` writes `first`, and a second writer with its own adapter value writes `second`
- **THEN** the second write fails with `AcquireOwnership`, the subject `<directory>/acme.log.lock` and the detail `another writer has the lock`, and the directory holds `acme.log` and `acme.log.lock` before and after the close of the first writer

#### Scenario: @j1.files-native @R351 the ownership is the lock of the operating system on the marker file

- **WHEN** the test takes the `flock(2)` lock on `acme.log.lock` from its own descriptor, the adapter takes the ownership, the test closes its descriptor, the adapter takes the ownership again, the test tries the lock two times from new descriptors, the adapter releases, and the test tries the lock once more
- **THEN** the first ownership fails with `another writer has the lock`, the second succeeds, the two tries of the test get no lock, and the last try gets the lock

#### Scenario: @j1.files-native @R351 a symbolic link with the name of the marker is not followed

- **WHEN** `acme.log.lock` is a symbolic link to the file `other.txt` with the text `keep`, the adapter takes the ownership, and a writer of `acme` writes `one`
- **THEN** the ownership fails with a text that starts with `open: `, the write fails with `AcquireOwnership`, the test gets the lock on `other.txt`, which holds `keep`, and the directory holds only the link

#### Scenario: @j1.files-native @R351 a FIFO with the name of the marker fails the ownership and does not stop the writer

- **WHEN** `acme.log.lock` is a FIFO with no reader, and the adapter takes the ownership
- **THEN** the step returns with a failure whose text starts with `open: `, and the directory holds only the FIFO

#### Scenario: @j1.files-native @R351 a step for a directory that the adapter did not make is refused

- **WHEN** a new adapter lists an existing directory, takes the ownership there, opens `acme.log` and removes `acme.log`, with no `makeDirectory` before
- **THEN** each step fails with `the log directory was not created through this adapter`, and the directory stays empty

#### Scenario: @j1.files-native @R351 a foreign path is refused before mkdir

- **WHEN** a test replaces mkdir with a failing call and supplies an absolute path of another platform
- **THEN** the adapter gives `the log directory is not an absolute path of this platform` before mkdir

#### Scenario: @j1.files-native @R351 a log directory that is not an absolute path of the platform is refused

- **WHEN** an adapter makes the log directory `C:/lander-drive/logs`, and a writer writes one record there
- **THEN** the step fails with `the log directory is not an absolute path of this platform`, the write fails with `CreateDirectory` and that text, and the working directory of the process gets no entry `C:`

#### Scenario: @j1.files-native @R351 a symbolic log directory is refused, and no file follows it

- **WHEN** `logs` is a symbolic link to an empty directory, and a writer of `acme` in `logs` writes one record
- **THEN** the write fails with `CreateDirectory`, the path of `logs` and the detail `symbolic log directory`, and the directory behind the link stays empty

#### Scenario: @j1.files-native @R351 a log directory below a parent that is a symbolic link is created

- **WHEN** `var` is a symbolic link to a directory, and a writer of `acme` in `var/app/logs` writes `one`
- **THEN** the write has no fault, and `app/logs/acme.log` below the directory behind the link holds `one`

#### Scenario: @j1.files-native @R351 a write to a file below a log directory that was replaced is refused

- **WHEN** an adapter has `acme.log` open in `logs` and wrote `one`, the directory `logs` moves to `moved`, a new directory takes the path `logs`, and the open file takes the write `two` and the question about whole lines
- **THEN** the two steps fail with `logging directory changed`, `moved/acme.log` holds only `one`, and the new `logs` stays empty. After close, a write and a tail read both fail with `the log file is closed`

#### Scenario: @j1.files-native @R351 a log directory that was replaced is refused at each step

- **WHEN** an adapter made the directory `logs`, which holds `acme.log` with `one`, the directory moves to `moved`, a new directory takes the path, and the adapter takes the ownership, lists, opens `acme.log`, removes `acme.log` and makes the directory again
- **THEN** the first four steps fail with `logging directory changed`, the fifth succeeds, the new `logs` stays empty, and `moved/acme.log` holds `one`

#### Scenario: @j1.files-native @R351 a symbolic link with the name of a log file is not opened and not removed

- **WHEN** `acme_001.log` is a symbolic link to the file `other.txt` with the text `keep`, and the adapter that owns the set opens `acme_001.log`, removes it and lists the directory
- **THEN** the open and the removal fail with `not a regular log file`, the listing gives `acme.log.lock` as regular and `acme_001.log` as not regular, the link stays, and `other.txt` holds `keep`

#### Scenario: @j1.files-native @R351 a log file that became a symbolic link is not opened

- **WHEN** `acme.log` is a symbolic link to the file `other.txt` with the text `keep`, and a writer of `acme` writes `one`
- **THEN** the write has no fault, `other.txt` holds `keep`, and `acme_001.log` holds `one`

#### Scenario: @j1.files-native @R351 one adapter value serves one writer in one directory

- **WHEN** one adapter value makes a first directory, makes a second directory, takes the ownership `acme.log.lock`, takes the ownership `other.log.lock`, releases, and takes `other.log.lock` again
- **THEN** the second directory fails with `this adapter serves another log directory`, the second ownership fails with `this adapter serves one writer` and makes no marker, the last ownership succeeds, and the first directory holds `acme.log.lock` and `other.log.lock` at the end

#### Scenario: @j1.files-native @R351 a closed file and a released ownership take no call of the operating system again

- **WHEN** an adapter closes `acme.log` after the write `one`, the test opens and locks `other.txt`, the closed file takes the write `two`, the question about whole lines and a second close, the adapter releases, the test opens and locks `acme.log.lock`, and the adapter releases a second time
- **THEN** the write and the question fail with `the log file is closed`, the second close and the second release succeed, each descriptor of the test still has its lock, `acme.log` holds only `one`, and `other.txt` is empty

#### Scenario: @j1.files-native @R351 half of a surrogate pair is written as three bytes, as the byte count of the plan

- **WHEN** a writer writes the text `a`, U+D800, `b` and a line feed
- **THEN** `acme.log` holds the bytes `61 EF BF BD 62 0A`, and their number is `ByteCount.ofText` of the text

#### Scenario: @j1.files-native @R351 a partial write names the bytes that the file has, and the writer does not write them again

- **WHEN** the disk takes 5 bytes in all and then fails each `write` with `ENOSPC`, and a writer writes `abc`, `defgh` and `ijk`, each with a line feed
- **THEN** the second write fails with `Write` and `write: No space left on device (after 1 bytes)`, the third fails with `write: No space left on device` and no byte count, and the file holds `abc`, a line feed and `d`

#### Scenario: @j1.files-native @R351 a write that takes no byte is a short write

- **WHEN** the disk takes 3 bytes in all and then takes no byte and reports no error, and a writer writes `abcdef` with a line feed
- **THEN** the write fails with `Write` and `short log write (after 3 bytes)`, and the file holds `abc`

#### Scenario: @j1.files-native @R351 a write that a signal stops before its first byte is tried again

- **WHEN** the first 2 calls of `write` fail with `EINTR`, each later call takes 4 bytes at most, and a writer writes `abcdef` with a line feed
- **THEN** the write has no fault, the file holds the 7 bytes, and the adapter called `write` 4 times

#### Scenario: @j1.files-native @R351 a log file that becomes a symbolic link after the check of its kind is not followed

- **WHEN** the entry `acme.log` becomes a symbolic link to the file `other.txt` with the text `keep` just before the adapter opens `acme.log`
- **THEN** the open fails with `not a regular log file`, and `other.txt` holds `keep`

#### Scenario: @j1.files-native @R351 a log file that becomes a FIFO after the check of its kind is not written

- **WHEN** the entry `acme.log` becomes a FIFO just before the adapter opens `acme.log`
- **THEN** the open fails with `not a regular log file`, and the FIFO stays

#### Scenario: @j1.files-native @R351 no descriptor of the adapter stays open in a program that the process starts

- **WHEN** an adapter takes the ownership and opens `acme.log`, and the test reads the flags of each descriptor that an open gave
- **THEN** the adapter opened 2 descriptors, and each open requested `O_NONBLOCK`, and each descriptor has `FD_CLOEXEC`

#### Scenario: @j1.files-native @R351 a failed marker close cannot authorize a roll

- **WHEN** closing the marker releases the lock and reports EIO, another writer takes the lock and the first writer tries to roll
- **THEN** the first writer reports the release fault and creates no file. After a close retry it must acquire the lock again. The other writer creates `acme_001.log` and releases. The next record goes there and `acme.log` stays unchanged.

#### Scenario: @j1.files-native @R351 a competing mkdir succeeds

- **WHEN** another process creates the last directory name before mkdir returns EEXIST
- **THEN** makeDirectory succeeds for a directory, and refuses a symbolic link

#### Scenario: @j1.files-native @R351 EMLINK refuses a log link

- **WHEN** open reports EMLINK after the kind check
- **THEN** append fails with `not a regular log file`

### Requirement: R352 One contract for the two ownership rules

`FileIoContract[P]` SHALL take the `OwnershipRule` of its adapter, `Lock` or `Marker`, and SHALL have the same number of leaves for each rule. WHILE no writer is active, the directory of a file set SHALL hold the marker under `Lock` and SHALL NOT hold it under `Marker`. A marker with no owner SHALL NOT stop a writer under `Lock` and SHALL stop it under `Marker`. The JVM, Node.js and Scala Native adapters SHALL each pass the contract in a real directory.

#### Scenario: @j1.files-contract @R352 a second writer fails while the first one is active, and works after it (adapted from ownership_wbtest.mbt)

- **WHEN** a writer of `acme` writes `first`, a second writer and a session write to the same set, the first writer writes `more` and closes, and a later writer writes `fourth` and closes
- **THEN** each refused write fails with `AcquireOwnership` and the path of the marker, the directory holds `acme.log` and `acme.log.lock` while the first writer is active, after each close it holds `acme.log` and the marker under `Lock` and only `acme.log` under `Marker`, and `acme.log` holds `first`, `more` and `fourth`

#### Scenario: @j1.files-contract @R352 a lock file without an owner does not stop the next writer (adapted from ownership_wbtest.mbt)

- **WHEN** the rule is `Lock`, the directory holds `acme.log.lock` with the text `left by a crash`, a writer writes `after the crash` and closes, and a second writer writes `next` and closes
- **THEN** the four steps have no fault, the directory holds `acme.log` and `acme.log.lock` after each close, and `acme.log` holds the two lines

#### Scenario: @j1.files-contract @R352 a marker file that exists stops the next writer, and a close deletes the marker of its writer

- **WHEN** the rule is `Marker`, the directory holds `acme.log.lock` with the text `left by a crash`, and a writer writes `after the crash`. In a second directory a writer writes `one` and closes, and a second writer writes `two` and closes
- **THEN** the first write fails with `AcquireOwnership` and the path of the marker, the first directory holds only the marker with its text, the second directory holds `acme.log` and `acme.log.lock` while its writer is active and only `acme.log` after each close, and `acme.log` holds `one` and `two`

#### Scenario: @j1.files-contract @R352 The contract runs for each adapter with the same leaf count

- **WHEN** `JvmFileIoTest`, `NodeFileIoTest` and `NativeFileIoTest` run `FileIoContract` in a temporary directory, the first and the third with the rule `Lock` and the second with the rule `Marker`
- **THEN** each one passes 9 leaves of the contract, and the leaves that need a symbolic link fail on a POSIX platform that makes no link

### Requirement: R353 The rolling file scenarios on each target

`FileDeliveryContract[P]` SHALL assert the pinned written-file scenarios listed in `PORTING.md` through `Session` and `FileOutput.destination` on a real directory with a controlled clock and independent reads. Process death and injected session failures SHALL remain outside this contract. It SHALL have the same number of leaves for each `OwnershipRule`. The JVM, Node.js and Scala Native adapters SHALL each pass it.

#### Scenario: @j1.files-deliver @R353 One day has several size rolls, and the first event of the next day opens the file of that day

- **WHEN** a session with the JSON Lines set `acme`, named properties and a daily policy with a limit of 700 bytes takes 7 events at 2026-10-27T14:23:07.024Z, drains, and takes 2 events at 2026-10-28T00:00:00Z
- **THEN** the files of the first day are `acme-20261027.jsonl`, `acme-20261027_001.jsonl` and so on with no gap, the second day has only `acme-20261028.jsonl` with `record 7` and `record 8`, no file with two records is above 700 bytes, a file rolls only when the next record does not fit, and the 9 decoded records have schema version 2 and the numbers 0 to 8 in order

#### Scenario: @j1.files-deliver @R353 A backward clock does not reopen an older period

- **WHEN** a session with the daily text set `acme` takes `day 28` at 2026-10-28T00:00:00Z, drains, and takes `back on day 27` at 2026-10-27T14:23:07.024Z
- **THEN** the directory holds only the file `acme-20261028.log`, apart from the marker, with the lines `2026-10-28T00:00:00.000Z [INF] day 28` and `2026-10-27T14:23:07.024Z [INF] back on day 27`

#### Scenario: @j1.files-deliver @R353 Record larger than the file limit

- **WHEN** a session with the text set `acme` and a size limit of 16 bytes takes `larger than the limit` and `next`
- **THEN** `acme.log` holds the whole first line, and `acme_001.log` holds the second line

#### Scenario: @j1.files-deliver @R353 No event means no file output

- **WHEN** a session with the set `acme` in the missing directory `var/logs` opens and closes with no event
- **THEN** the session accepted 0 events, and no directory `var` appears

#### Scenario: @j1.files-deliver @R353 Concurrent owner: a second session fails, removes no marker and changes no file

- **WHEN** a first session writes `first` to the daily set `acme` and drains, a second session on the same set takes `second` and `again` and closes, the first takes `more` and closes, and a third session takes `third`
- **THEN** the second session accepted 2 events, has one `Write` failure for `file.acme` and the counts 0 confirmed and 2 lost, the directory holds `acme-20261027.log` and `acme.log.lock` while the first session is active, and the file holds `first`, `more` and `third` at the end

#### Scenario: @j1.files-deliver @R353 A file without a lock: a marker with no owner does not stop the session

- **WHEN** the rule is `Lock`, the directory holds `acme.log.lock` with `left by a crash` and `acme-20261027.log` with `old`, and a session takes `after the crash`
- **THEN** the session accepted 1 event with no failure, the directory holds the same two entries, and the file holds `old` and the new line

#### Scenario: @j1.files-deliver @R353 A stale ownership marker stops the session, and the marker and the files stay

- **WHEN** the rule is `Marker`, the directory holds `acme.log.lock` with `left by a crash` and `acme-20261027.log` with `old`, and a session takes `after the crash` and `again`
- **THEN** the session accepted 2 events and has one `Write` failure for `file.acme`, the directory holds the same two entries, the file holds only `old`, and the marker holds `left by a crash`

#### Scenario: @j1.files-deliver @R353 Restart after a clean close continues the newest file and truncates nothing

- **WHEN** a session with the text set `acme` and a size limit of 80 bytes takes `one`, `two` and `three` and closes, and a second session takes `four` and `five`
- **THEN** after the first close `acme.log` holds `one` and `two` and `acme_001.log` holds `three`, and at the end `acme.log` is the same, `acme_001.log` holds `three` and `four`, and `acme_002.log` holds `five`

#### Scenario: @j1.files-deliver @R353 Another file resembles a log: retention deletes only old regular files of the set

- **WHEN** the directory holds the files `acme.log`, `acme_002.log`, `acme_003.log`, `acme-old.log`, `acme.log.bak`, `acme_04.log` and `other.log` and the directories `acme_001.log` and `notes`, and a session with a size limit of 4 bytes and 2 files kept takes `new`
- **THEN** `acme.log` and `acme_002.log` are gone, `acme_003.log` and the new `acme_004.log` stay, and the directory `acme_001.log` and each entry that the set does not own stay as they were

#### Scenario: @j1.files-deliver @R353 A new roll cannot open: the write fails, and retention deletes nothing

- **WHEN** a session with a size limit of 4 bytes and 1 file kept takes `kept` and drains, a directory takes the name `acme_001.log`, and the session takes `lost`
- **THEN** the session has one `Write` failure for `file.acme` and the counts 1 confirmed and 1 lost, `acme.log` holds `kept`, and the directory `acme_001.log` stays

#### Scenario: @j1.files-deliver @R353 A truncated JSON Lines tail is not continued (Scala only)

- **WHEN** the directory holds `audit.jsonl` with the text `{"schema` and no line feed, and a session with the JSON Lines set `audit` takes `resumed`
- **THEN** `audit.jsonl` keeps its text, and `audit_001.jsonl` holds one whole record with the message `resumed`

#### Scenario: @j1.files-deliver @R353 The delivery suite runs for each adapter with the same leaf count

- **WHEN** `JvmFileDeliveryContractTest`, `NodeFileDeliveryTest` and `NativeFileDeliveryTest` run `FileDeliveryContract` in a temporary directory
- **THEN** each one passes 18 leaves: the 8 file leaves of R336 and 10 leaves of R353

## MODIFIED Requirements

### Requirement: R348 Failures of a file set

IF a write step fails, THEN the writer SHALL stop with one fault and keep only successful changes. A failed open SHALL keep the active name. A failed write SHALL count no bytes and replay none. A failed close SHALL drop the file. Close SHALL release ownership and report each fault. IF release fails, THEN the writer SHALL keep the handle for retry and refuse writes with that fault until close succeeds. The next write SHALL acquire ownership and plan from disk.

#### Scenario: @j1.file-fail @R348 a full disk stops the file and a partial write is not replayed (pinned test)

- **WHEN** the disk takes 10 more characters, and a session with the file set `acme` takes two events
- **THEN** the writer calls one write, `acme-20261027.log` holds `2026-10-27`, the fault is `Write` with `ENOSPC: no space left on device (after 10 bytes)`, the two records are lost, and the close releases the marker

#### Scenario: @j1.file-fail @R348 a directory that cannot be created is a create directory failure (pinned test)

- **WHEN** the creation of `/logs` fails with `EACCES: permission denied`, and a session takes one event
- **THEN** the fault is `CreateDirectory` with the subject `/logs`, its message is `logging: create directory failed for files /logs/acme.log.lock (/logs): EACCES: permission denied`, and the writer called only `mkdir /logs`

#### Scenario: @j1.file-fail @R348 A listing failure before the plan is a list directory fault, and the next record lists again (pinned source)

- **WHEN** the first listing fails with `EIO: listing failed`, and a writer writes the records `lost` and `kept`
- **THEN** the first write fails with `ListDirectory` and the subject `/logs`, `/logs` holds only the marker, the second write lists again and succeeds, and `acme-20261027.log` holds only `kept`

#### Scenario: @j1.file-fail @R348 A failed open does not move the state (pinned source)

- **WHEN** a writer with `Size` at 40 bytes writes while the open of `acme.log` fails with `EACCES`, writes again, writes while the open of `acme_001.log` fails with `EMFILE`, and writes again
- **THEN** the first and the third write fail with `OpenFile` and the name of the file, the second and the fourth succeed, and the opens and closes are `open acme.log`, `open acme.log`, `close acme.log`, `open acme_001.log` and `open acme_001.log`

#### Scenario: @j1.file-fail @R348 A failed write does not count its bytes (pinned source)

- **WHEN** a writer with `Size` at 68 bytes writes a record of 34 bytes, a record that fails with a full disk, a record of 34 bytes and a record of 33 bytes
- **THEN** `acme.log` holds the first and the third record, which is an exact fit, and the fourth record is in `acme_001.log`

#### Scenario: @j1.file-fail @R348 A failed close at a roll drops the file, and a record with no open file is a write fault (pinned source)

- **WHEN** the close of `acme.log` fails with `EIO: close failed`, and a writer with `Size` at 40 bytes writes a record of 35 bytes, a second one, a record of 2 bytes and a fourth record
- **THEN** the second write fails with `CloseFile`, the third fails with `Write` and `no file is open`, the fourth opens `acme_001.log` and succeeds, and `acme.log` is closed one time

#### Scenario: @j1.file-fail @R348 Close gives each fault, keeps the ownership after a failed release, and a later close is safe (pinned source)

- **WHEN** the close of `acme-20261027.log` fails with `EIO: close failed` and the release fails with `EPERM: not permitted`, and a writer with one record closes three times with a write between the first two closes, and release succeeds on the second close
- **THEN** the first close gives `CloseFile` and `ReleaseOwnership` with the subject `/logs/acme.log.lock` and the marker stays, an intervening write gives the release fault without a file system call, the second close calls only the release and gives no fault, and the third close calls no step

#### Scenario: @j1.file-fail @R348 A JVM release retry protects the next writer

- **WHEN** a marker close releases its lock and reports an error, another writer acquires the marker, the first writer retries close and a third local writer tries to write
- **THEN** the first handle closes once. The local writer and a probe in a second JVM cannot take the lock. The probe can take it after the second writer closes.

#### Scenario: @j1.file-fail @R348 A failed step of the acquisition is tried again at the next record (pinned source)

- **WHEN** a writer writes while the creation of `/logs` fails with `EACCES`, writes while `acme.log.lock` exists, and writes two times after the marker is gone
- **THEN** the first write fails with `CreateDirectory`, the second with `AcquireOwnership` and `EEXIST: file already exists`, the others succeed, and the writer called `mkdir` 3 times and `take` 2 times

#### Scenario: @j1.file-fail @R348 a failed open stops the write, deletes nothing and leaves the earlier file

- **WHEN** a writer on an adapter under `FileIoContract` with a limit of 4 bytes and `KeepNewest(1)` writes `aaaa`, a directory takes the name `acme_001.log`, and the writer writes `bbbb` and `cccc`
- **THEN** each of the two writes fails with `OpenFile` and the subject `acme_001.log`, `acme.log` holds `aaaa`, and nothing is deleted

#### Scenario: @j1.file-fail @R348 Report a failed open with its file and delete nothing

- **WHEN** a JVM writer with a limit of 4 bytes and `KeepNewest(1)` writes `aaaa`, a directory takes the name `acme_001.log`, and the writer writes `bbbb`
- **THEN** the write fails with `logging: open file failed for files <marker> (acme_001.log): not a regular log file`, where `<marker>` is the path of `acme.log.lock`, and `acme.log` holds `aaaa`
