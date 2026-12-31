# Design

## NFW-1. One adapter, and a port for the calls

The file writer relies on rules that are the same on each platform: one writer for a value, a
directory that must stay the same, no link, no truncation, and the byte count of a partial write.
They stay in `NativeFileIo`. `NativeCalls` has what differs, with `PosixCalls` and `WindowsCalls`.
A call gives a value or a `CallError`. Its `CallFailure` names the four failures that the adapter
handles: `Missing`, `Exists`, `Link` and `Interrupted`. So the adapter compares no error number.

The calls of POSIX are the ones from before, and only moved.

The port takes no plain text or number that has a rule. A `HostPath` comes only from a log directory
of this platform and from the name of an entry below it. An `EntryName` leads to no other directory.
A `ByteOffset` is the position of a byte that a file with a known size has. The lock turns an
`OpenMarker` into a `LockedMarker`, and only that one can go to `closeMarker`. The plain `close`
does not take it, so no path can forget the end of the lock.

**Rejected:** the POSIX functions of the C library of Windows. They open no file without following
a link, and give no lock and no file number.

## NFW-2. The lock

`LockFileEx` on the marker is the ownership. It belongs to the open file and ends with the process,
as the lock of `flock(2)`. Another handle of the same process does not get it.

A lock of Windows has a range of bytes. The pinned adapter locks one byte near the end of the
range, and a JVM locks the first half. This adapter locks from byte 0 to the byte of the pinned
adapter, so it excludes both. A lock on Windows also stops a read of the locked bytes, so another
program cannot read the marker while a writer runs. The marker has no content.

The release unlocks the file before the close. Windows says that a lock of a closed file ends at a
time that depends on the system.

## NFW-3. Links

Each open has `FILE_FLAG_OPEN_REPARSE_POINT`, which opens a link itself and not its target. The
adapter then reads the kind from the handle, so nothing can change between the open and the check.
A symbolic link and a junction are links. An entry with another reparse point, such as a
deduplicated file, is not a regular log file, so a writer does not continue or remove it.

## NFW-4. Paths

A path goes through `GetFullPathNameW` and then gets the prefix `\\?\`, or `\\?\UNC\` for a
share. That form has no limit of 260 characters. Every path takes the same way, so each test runs
it.

## NFW-5. The error text

The text is the name of the call and the text of Windows for its error number, in English where
Windows has it: `open: Access is denied.`
