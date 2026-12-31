# Spec Delta

## MODIFIED Requirements

### Requirement: R351 A file system adapter for Scala Native

On Scala Native, `NativeFiles.fileIo()` SHALL give a `FileIo[LogDirectory]` on the calls of POSIX or of Windows. Its ownership SHALL be a lock of the operating system on the marker: the marker SHALL stay after the release, and a second open file SHALL fail with `another writer has the lock`. It SHALL follow no link for a log file or the marker, SHALL open and remove only a regular file, SHALL never truncate, and SHALL write half of a surrogate pair as U+FFFD. A closed file SHALL take no call.

#### Scenario: @j1.files-native @R351 a directory with the name of a log file is not opened and not removed

- **WHEN** a directory holds the directory `acme_001.log`, and the Scala Native adapter owns the marker `acme.log.lock`, opens `acme_001.log` to append and removes that name
- **THEN** each of the two steps fails with `not a regular log file`, and after the release the directory holds `acme.log.lock` and `acme_001.log`

#### Scenario: @j1.files-native @R351 the second writer of a file set has the detail of the lock, and the marker stays after the release

- **WHEN** a writer of `acme` writes `first`, and a second writer with its own adapter value writes `second`
- **THEN** the second write fails with `AcquireOwnership`, the subject `<directory>/acme.log.lock` and the detail `another writer has the lock`, and the directory holds `acme.log` and `acme.log.lock` before and after the close of the first writer

#### Scenario: @j1.files-native @R351 the ownership is the lock of the operating system on the marker file

- **WHEN** the test takes the lock of the pinned adapter on `acme.log.lock` from its own open file, which is the lock of `flock(2)` on a POSIX platform and one byte near the end of the lock range on Windows, the adapter takes the ownership, the test closes its file, the adapter takes the ownership again, the test tries the lock two times from new open files, the adapter releases, and the test tries the lock once more
- **THEN** the first ownership fails with `another writer has the lock`, the second succeeds, the two tries of the test get no lock, and the last try gets the lock

#### Scenario: @j1.files-native @R351 a symbolic link with the name of the marker is not followed

- **WHEN** `acme.log.lock` is a symbolic link to the file `other.txt` with the text `keep`, the adapter takes the ownership, and a writer of `acme` writes `one`
- **THEN** the ownership fails with a text that starts with `open: `, the write fails with `AcquireOwnership`, the test gets the lock on `other.txt`, which holds `keep`, and the directory holds only the link

#### Scenario: @j1.files-native @R351 a FIFO with the name of the marker fails the ownership and does not stop the writer

- **WHEN** `acme.log.lock` is a FIFO with no reader on a POSIX platform, and the adapter takes the ownership
- **THEN** the step returns with a failure whose text starts with `open: `, and the directory holds only the FIFO

#### Scenario: @j1.files-native @R351 a junction with the name of the marker or of the log directory is refused

- **WHEN** on Windows `acme.log.lock` and `logs` are junctions to an empty directory, and the adapter takes the ownership, lists the directory and makes the directory `logs`
- **THEN** the ownership fails with a text that starts with `open: `, the listing gives each junction as not regular, `logs` fails with `symbolic log directory`, and the directory behind the junctions stays empty

#### Scenario: @j1.files-native @R351 the lock of the marker also stops a JVM writer

- **WHEN** on Windows the test has the lock that `FileChannel.tryLock` of a JVM takes on `acme.log.lock`, and the adapter takes the ownership, and then the two change their roles
- **THEN** the ownership fails with `another writer has the lock`, and the test gets no lock while the adapter has the ownership

#### Scenario: @j1.files-native @R351 a log directory on a network share is used

- **WHEN** on Windows a writer of `acme` writes `one` in `var/logs` below a path that starts with `//localhost/C$`, and a second writer writes there
- **THEN** the first write creates the directories and has no fault, and the second one fails with `another writer has the lock`

#### Scenario: @j1.files-native @R351 a log directory whose path has more than 260 characters is used

- **WHEN** a writer of `acme` with a limit of 4 bytes writes `one` and `two` in a log directory with such a path, and an adapter lists the directory and removes `acme.log`
- **THEN** each step succeeds, and the directory holds `acme.log.lock` and `acme_001.log` with `two`

#### Scenario: @j1.files-native @R351 a step for a directory that the adapter did not make is refused

- **WHEN** a new adapter lists an existing directory, takes the ownership there, opens `acme.log` and removes `acme.log`, with no `makeDirectory` before
- **THEN** each step fails with `the log directory was not created through this adapter`, and the directory stays empty

#### Scenario: @j1.files-native @R351 a foreign path is refused before mkdir

- **WHEN** a test replaces mkdir with a failing call and supplies an absolute path of another platform
- **THEN** the adapter gives `the log directory is not an absolute path of this platform` before mkdir

#### Scenario: @j1.files-native @R351 a log directory that is not an absolute path of the platform is refused

- **WHEN** an adapter makes the log directory `C:/lander-drive/logs` on a POSIX platform, or `/lander-no-drive/logs` on Windows, and a writer writes one record there
- **THEN** the step fails with `the log directory is not an absolute path of this platform`, the write fails with `CreateDirectory` and that text, and no directory appears

#### Scenario: @j1.files-native @R351 a symbolic log directory is refused, and no file follows it

- **WHEN** `logs` is a symbolic link to an empty directory, and a writer of `acme` in `logs` writes one record
- **THEN** the write fails with `CreateDirectory`, the path of `logs` and the detail `symbolic log directory`, and the directory behind the link stays empty

#### Scenario: @j1.files-native @R351 a log directory below a parent that is a symbolic link is created

- **WHEN** `var` is a symbolic link to a directory, and a writer of `acme` in `var/app/logs` writes `one`
- **THEN** the write has no fault, and `app/logs/acme.log` below the directory behind the link holds `one`

#### Scenario: @j1.files-native @R351 a write to a file below a log directory that was replaced is refused

- **WHEN** an adapter has `acme.log` open in `logs` and wrote `one`, the directory `logs` moves to `moved`, a new directory takes the path `logs`, and the open file takes the write `two` and the question about whole lines
- **THEN** the two steps fail with `logging directory changed`, `moved/acme.log` holds only `one`, and the new `logs` stays empty. After close, a write and a tail read both fail with `the log file is closed`. On Windows, which does not move a directory with an open file, the write succeeds and `logs/acme.log` holds the two lines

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

- **WHEN** the disk takes 5 bytes in all and is full after that, and a writer writes `abc`, `defgh` and `ijk`, each with a line feed
- **THEN** the second write fails with `Write` and `write: No space left on device (after 1 bytes)`, the third fails with `write: No space left on device` and no byte count, and the file holds `abc`, a line feed and `d`. On Windows the reason is `write: There is not enough space on the disk.`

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

- **WHEN** on a POSIX platform the entry `acme.log` becomes a FIFO just before the adapter opens `acme.log`
- **THEN** the open fails with `not a regular log file`, and the FIFO stays

#### Scenario: @j1.files-native @R351 no descriptor of the adapter stays open in a program that the process starts

- **WHEN** an adapter takes the ownership and opens `acme.log`, and the test reads the flags of each file that an open gave
- **THEN** the adapter opened 2 files. On a POSIX platform each one has `O_NONBLOCK` and `FD_CLOEXEC`, and on Windows no handle can be inherited

#### Scenario: @j1.files-native @R351 a failed marker close cannot authorize a roll

- **WHEN** closing the marker releases the lock and reports EIO, another writer takes the lock and the first writer tries to roll
- **THEN** the first writer reports the release fault and creates no file. After a close retry it must acquire the lock again. The other writer creates `acme_001.log` and releases. The next record goes there and `acme.log` stays unchanged.

#### Scenario: @j1.files-native @R351 a competing mkdir succeeds

- **WHEN** another process creates the last directory name before mkdir, so that the call fails
- **THEN** makeDirectory succeeds for a directory, and refuses a symbolic link

#### Scenario: @j1.files-native @R351 each error of an open that meets a link is a nonregular file refusal

- **WHEN** the open reports ELOOP or EMLINK, or on Windows `ERROR_STOPPED_ON_SYMLINK`, after the kind check
- **THEN** append fails with `not a regular log file`
