# Design

## Context

J1.18 gave the file writer one portable source, `FileOutput[P]` over the port `FileIo[P]`,
and one adapter for a real file system, `JvmFileIo` in `moon-lander`. See
[proposal.md](proposal.md) for the motivation.

The pinned source fills the port two times. `files.native.mbt` serves the native target and
`files.js.mbt` with `adapters/node/index.ts` serves the JavaScript target. `moon.pkg` selects
one of them for each target.

| Topic | Pinned native adapter | Pinned Node.js adapter | Scala before this change |
| --- | --- | --- | --- |
| Ownership | A lock of the operating system on the marker file | The marker file, made with an exclusive create | JVM only: a lock with a list of the markers of the process |
| Release | Closes the file. The marker stays | Deletes the marker | JVM only: closes the channel. The marker stays |
| A marker that a crash left | Does not stop the next writer | Stops the next writer | JVM only: does not stop the next writer |
| Contract for an adapter | `ownership_wbtest.mbt`, 3 tests, native and Wasm | None | `FileIoContract`, for the lock rule only |
| Scenarios about written files | Acceptance programs on native and JS | The same | `FileDeliveryTest` and `ObjectJsonFilesTest`, JVM only |

## Goals / Non-Goals

**Goals:**

- Scala.js on Node.js and Scala Native each have a file system adapter with the ownership
  rule of the pinned adapter of that target.
- Each adapter has the checks of the JVM adapter, or this design says that it has not.
- One contract covers the two ownership rules, and the JVM adapter passes it with the
  expectations of J1.18.
- The pinned scenarios about written files run on the JVM, on Node.js and on Scala Native
  from one source, on a real directory.

**Non-Goals:**

- No `kyo-system` dependency. The TCK adds `ujson` 4.3.2 at compile scope.
- No change to `FileDeliveryTest` or `ObjectJsonFilesTest`.
- No file destination that a host on Node.js or Scala Native binds from a configuration file.
- No Scala Native adapter for Windows.

## Decisions

The worked example is the file set of the contract: the stem `acme`, the format `Text`, a
size policy, and the marker `acme.log.lock`. The fixture time of the delivery suite is
2026-10-27T14:23:07.024Z.

### ADP-1. The adapters are in the platform directories of `moon-lander-logging`

`moon-lander-logging` is a `CrossType.Pure` cross project. Its shared sources are in
`modules/logging/src`, and sbt-crossproject adds `modules/logging/.js/src` and
`modules/logging/.native/src` for one target each. `modules/hosting/.js/src/test` already
uses such a directory.

| Source | Directory | Entry point |
| --- | --- | --- |
| `NodeFiles.scala` | `modules/logging/.js/src/main/scala/moonrockz/lander/logging/` | `NodeFiles.fileIo()` |
| `NativeFiles.scala` | `modules/logging/.native/src/main/scala/moonrockz/lander/logging/` | `NativeFiles.fileIo()` |
| `moonrockz_lander_files.c` | `modules/logging/.native/src/main/resources/scala-native/` | Functions of `NativeGlue` |

The shared additions use no `java.io` or `java.nio`. The older shared `Session.scala` has a
`java.nio.charset.StandardCharsets` call. The JVM adapter stays in
`moon-lander`, as `JvmLogging.fileIo()`.

The directory type of the two new adapters is `LogDirectory`. `LoggingSettings.bind` gives a
`LogDirectory` on each target: an absolute path with `/` separators and no NUL character. A
`String` would let a caller pass a relative path or a text that no rule has read. The path of
an entry is `directory + "/" + entry`, as `dir + "/acme.log.lock"` in the pinned adapters.

Each adapter refuses a `LogDirectory` that is not absolute on its platform, with
`the log directory is not an absolute path of this platform`. `C:/logs` is a `LogDirectory`
on each target, and on a POSIX platform it is a relative name. Without the check the adapter
would create the directory `C:` below the working directory of the process.

### ADP-2. No `kyo-system` dependency. `kyo-system` does not give the steps of the port

The API of `kyo-system` 1.0.0-RC7 was read with `javap` from the JVM artifact, and the
Scala.js and Scala Native artifacts were searched for the calls that they make.

| Step of the port | `kyo-system` RC7 |
| --- | --- |
| Open to append, with the size | `FileSystem.Write.openWrite(path, append, WriteOptions(createFolders))` gives a `WriteHandle` with `writeBytes`, `writeString`, `finish` and `close`. It gives no size. `openReadWriteChannel` gives a `RawChannel` with `size`, but with no append mode |
| No link followed for the file | No open has an option for it. `WriteOpen` is `Existing`, `Create` or `CreateNew` |
| The bytes that a failed write left | A failed `writeBytes` gives an error with no byte count |
| List with the kind of each entry | `list(path)` gives paths. The kind needs `isRegularFile`, `isSymbolicLink` or `exists(followLinks)` for each one |
| Remove only a regular file | `remove(path)` checks no kind |
| Size | `stat` gives `PathStat(lastModifiedMs, sizeBytes)` and no kind, device or file number |
| Ownership | `tryLock(path, LockMode.Exclusive)` gives a `Lock`. On Scala.js it is a scheme with lock files (`NodePathLock` calls `linkSync`, `renameSync`, `writeFileSync` and reads a process number), which is neither pinned rule. On Scala Native it is `FileChannel.tryLock` of the Java library, with a registry of the paths of the process |
| Reaching `fs` | The Scala.js artifact has a static `@JSImport("node:fs")` facade, so a bundle for a browser that links it has an `import` of `node:fs` |

A hand-written adapter gives each step without `kyo-system`. The TCK adds `ujson` 4.3.2. The Scala Native
adapter calls the POSIX bindings that Scala Native ships (`posixlib`), which `moon-lander`
already links. Adding `kyo-system` stays a decision of the owner, and this change does not
ask for it.

**Rejected:** `kyo-system` for the steps that it has, and own code for the rest. Two ways to
one directory would have two sets of rules about links, and the lock would follow neither
pinned adapter.

### NOD-1. The Node.js adapter finds `fs` at its first step, with no `import`

```scala
object NodeFiles:
  def fileIo(): FileIo[LogDirectory]
  val unavailable: String
```

The adapter reads the module at its first step and not when the program loads:

1. `process.getBuiltinModule("node:fs")`, where `process` has that function. It works in a
   CommonJS module and in an ES module.
2. `require("node:fs")`, where the runtime has a `require` function. It serves a CommonJS
   module of a Node.js release with no `getBuiltinModule`.
3. Each step fails with the text of `NodeFiles.unavailable`:
   `the Node.js file system is not available: this runtime has no process.getBuiltinModule and no require`.

The adapter reads `process` and `require` with `js.typeOf` first, because a read of a name
that the runtime does not define raises. The source has no `@JSImport`, so the linked code
has no `import` and no `require` call of its own.

`modules/browser` and `browserExample` link an ES module for a browser. They depend on
`moon-lander-logging`, so the adapter is on their class path. The Scala.js linker keeps only
code that the program reaches, and a program that does not call `NodeFiles.fileIo()` holds
none of the adapter. A browser program that does call it links and loads, and each write
gives a `FileFault` of `CreateDirectory` with the text above. The verification greps the
linked output of `browser` for `node:fs` and `getBuiltinModule`.

**Rejected:** `@JSImport("node:fs", JSImport.Namespace)`. A module that holds it has a static
`import`, and a browser refuses to load such a module even when no code calls the adapter.

**Rejected:** a separate module for the adapter. The linker already removes the adapter from
a program that does not call it, and a module more would give each user one more artifact to
choose.

### NOD-2. The Node.js ownership is the marker file

| Pinned function of `adapters/node/index.ts` and `files.js.mbt` | Scala step |
| --- | --- |
| `text(error)`: `String(error)`, with `/` for `\` on Windows, and `unknown error` for an empty text | `describe` |
| `makeDirectory`: `mkdir` with `recursive` | `makeDirectory`: `mkdirSync` with `recursive`, then the checks of HRD-1 |
| `createExclusive`: `open(path, "wx")`, then a close whose error is ignored | `takeOwnership`: exclusive create, bigint descriptor identity, descriptor kept until release |
| `removeFile`: `unlink` | The release of the ownership: `unlinkSync(marker)`. `removeFile`: `unlinkSync` after the check of the kind |
| `openAppend`: `open(path, "a")` and the size of `handle.stat()` | `openAppend`: `openSync` with `O_WRONLY`, `O_APPEND`, `O_CREAT` and the available flags `O_NOFOLLOW` and `O_NONBLOCK`, with the size from `fstatSync` |
| `writeFile`: a loop that counts the written bytes, and `<error> (after <n> bytes)` when the count is above 0 | `write`: the byte loop and partial error text. Zero bytes fails with `short log write`; upstream keeps looping |
| `listDirectory`: a sorted `readdir` and `lstat`. `ENOENT` leaves the entry out, and a different error gives size 0 and not regular | `listDirectory`: the same rules except nonregular entries have size 0, where the pin gives stat.size |

A second writer gets the error of the exclusive create, for example
`Error: EEXIST: file already exists, open '/logs/acme.log.lock'`. A marker that a crash left
stops the next writer until a person deletes it. Node.js has no lock of the operating system
in `fs`, so the adapter cannot tell a marker with an owner from one without.

Release compares bigint device and inode with the descriptor of the exclusive create.
It deletes only a matching regular marker with nonzero inode. The descriptor stays open
to prevent inode reuse after unlink. A missing or foreign marker, or inode 0, ends
ownership without deletion. A real unlink error keeps ownership until retry. A change
between lstat and unlink remains outside the guarantee.

The adapter calls the synchronous functions of `fs` inside `Sync.defer`. The pinned adapter
awaits the functions of `fs/promises`. A synchronous step is complete when it returns, so the
adapter needs no bridge from a promise to a fiber, and a record is in the file when the write
returns. The cost is that a slow disk stops the event loop of Node.js for the time of one
write. The writer runs in the delivery fiber of the session, which already writes one record
at a time.

### NAT-1. The Scala Native adapter calls POSIX, with one C source

```scala
object NativeFiles:
  def fileIo(): FileIo[LogDirectory]
  val unsupported: String
```

| Pinned function of `files.native.mbt` | Scala step |
| --- | --- |
| `make_directory`: a recursive `mkdir` | `makeDirectory`: `mkdir(2)` for each missing parent and for the directory, then the checks of HRD-1 |
| `take_ownership`: open for a write, create when missing, `try_lock(Exclusive)`, and `another writer has the lock` | `takeOwnership`: `open(2)` with `O_WRONLY` and `O_CREAT`, then `flock(2)` with `LOCK_EX` and `LOCK_NB`, and the same text |
| The release closes the file and deletes nothing | The release closes once, deletes nothing and reports close errors; the pin reports none |
| `open_append` with the size | `openAppend`: `open(2)` with `O_RDWR`, `O_APPEND` and `O_CREAT`, and the size of `fstat(2)` |
| `write` | `write`: counts bytes and adds `(after N bytes)` on partial failure; the pin does not. Scala close also reports close errors, unlike the pin |
| `list_directory`: `readdir` with hidden entries, sorted, and the kind without following a link. An entry that disappeared is left out, and one that cannot be inspected is not regular | `listDirectory`: `readdir(3)`, sorted, and `lstat(2)` for each entry, with the same two rules |
| `remove_file` | `removeFile`: `unlink(2)` after the check of the kind |

The bindings of Scala Native 0.5.12 have `open`, `write`, `pread`, `close`, `unlink`,
`lstat`, `fstat`, `stat`, `mkdir` and `opendir`. Three things are missing, and the C source
`moonrockz_lander_files.c` gives them:

- **`O_NOFOLLOW`.** The bindings have no such flag. Its number depends on the processor
  family: Linux has `0x20000` on x86-64 and `0x8000` on AArch64. A number in Scala would be
  wrong on one of them, so a C function returns the number of the platform.
- **`flock(2)`.** The bindings have only the record for `fcntl` locks.
- **The name of the next entry.** The binding of `readdir` copies each name into an array of
  256 bytes and cuts a longer name. The C function returns the name of the operating system.

Scala Native compiles a C source below `resources/scala-native` of a module on the class path
when it links, so a program that depends on `moon-lander-logging` needs no setting.

An error text is the call and the text of the operating system for the error number, for
example `open: No such device or address`.

On Windows, `NativeFiles.fileIo()` gives a port whose steps fail with
`the Scala Native file system adapter needs a POSIX platform, and Windows is none`. The
choice is `LinktimeInfo.isWindows`, so a Windows program links no POSIX call. No test links
or runs that branch.

**Rejected:** the Java library of Scala Native (`java.nio.file.Files`, `FileChannel`). Its C
sources have no `O_NOFOLLOW`, and its lock is an `fcntl` lock, which belongs to the process:
the close of any descriptor of the marker in the process ends it. The JVM adapter needs a
list of markers for the same reason.

### NAT-2. The Scala Native ownership is a `flock(2)` lock on the marker

A `flock(2)` lock belongs to the open file and not to the process. A second `open` of the
marker in the same process is a second open file, and its `flock` with `LOCK_NB` fails with
`EWOULDBLOCK`. So the operating system refuses a second writer of the same process, and the
adapter keeps no list of markers. A read of the marker through another descriptor, and the
close of that descriptor, do not end the ownership.

The test `the ownership is the lock of the operating system on the marker file` takes the
lock from a second descriptor of the test, with its own declaration of `flock`. The adapter
then fails with `another writer has the lock`. After the test closes its descriptor the
adapter owns the set, a new descriptor of the test gets no lock two times in a row, and after
the release it gets the lock.

The operating system ends the lock when the last descriptor of the open file closes, also
when the process dies. The marker file stays, and a marker with no lock does not stop the
next writer. Each descriptor of the adapter has `O_CLOEXEC`, so a program that the process
starts does not keep the lock alive.

A marker close can release the lock and return an error. The writer keeps the handle
only for a release retry. A write before that retry succeeds returns the release fault.
After a successful release the next write must acquire ownership and plan from disk.
The same rule applies when a Node.js unlink fails and the marker stays.

The JVM ownership handle closes its marker channel and directory stream only once.
This keeps a retry from deleting a later writer's entry in the process registry. A test
checks that a second JVM cannot lock the marker until that writer releases it.

On NFS, Linux turns a `flock` lock into an `fcntl` lock of the whole file, which belongs to
the process. No test runs on NFS. `PORTING.md` lists this.

### HRD-1. The checks of the JVM adapter, and the state of each in the new adapters

| Check of `JvmFileIo` | Node.js | Scala Native |
| --- | --- | --- |
| A log directory that is a symbolic link is refused (`symbolic log directory`) | Yes, with `lstat` | Yes, with `lstat` of the last name. A parent can be a link |
| The adapter remembers the directory, and each step and each write fails when the path leads to a different directory (`logging directory changed`) | Yes. The identity is the device and the file number of `lstat` with `bigint` | Yes. The identity is `st_dev` and `st_ino` of `lstat` |
| A step for a directory that the adapter did not make is refused | Yes | Yes |
| One value serves one directory and one writer | Yes | Yes |
| While it owns a set, it opens and deletes through a handle of the directory (`SecureDirectoryStream`), so a directory that changes between the check and the call is not used | No. `fs` has no `openat` | No. POSIX has `openat` and `unlinkat`, and this change does not call them. The check runs just before each call |
| The marker is opened with no link followed | Yes. `wx` creates only when no entry has the name, and a link is an entry | Yes, with `O_NOFOLLOW` |
| A list of the markers of the process, because the lock belongs to the process | Not needed. The marker is the ownership | Not needed. See NAT-2 |
| The kind of an entry is read without following a link before an open or a removal, and only a regular file passes (`not a regular log file`) | Yes | Yes |
| The open of a log file follows no link | Yes on a POSIX platform, with `O_NOFOLLOW`. No on Windows, where `fs.constants` has no such flag: the check of the kind is the only guard there | Yes, with `O_NOFOLLOW` |
| No open truncates | Yes: `O_WRONLY`, `O_APPEND`, `O_CREAT` | Yes: `O_RDWR`, `O_APPEND`, `O_CREAT` |
| The size at the open, and a failure for a size that is no byte count | Yes, from `fstat`, which must also say that the descriptor is a regular file | Yes, the same |
| The last byte is read without following a link | A second descriptor with `O_RDONLY`, `O_NONBLOCK` and `O_NOFOLLOW` where available; its device and nonzero inode must match the output. Windows lacks `O_NOFOLLOW` | Yes: `pread` on the descriptor of the log file |
| UTF-8, with U+FFFD for half of a surrogate pair, so the file grows by `ByteCount.ofText` | Yes, with `Utf8.encode` | Yes, with `Utf8.encode` |
| A write loop, `short log write` for a write that takes no byte, and `(after N bytes)` for a partial write | Yes | Yes. A call that a signal stops (`EINTR`) is tried again |
| The listing follows no link, leaves out an entry that disappeared, and gives an entry that cannot be inspected as not regular | Yes | Yes |
| A second release succeeds | Yes, and it deletes nothing, so the marker of a later writer stays. A release that fails keeps the ownership, because the marker is the ownership | Yes. A descriptor is closed one time |

The Scala Native adapter has these checks that the JVM adapter leaves to the Java library:

- On Node.js and Native a closed file takes no call (`the log file is closed`), and a second close or release does
  nothing. The operating system gives the number of a closed descriptor to the next open
  file, so a call on a closed descriptor could reach a file of another owner.
- Each open has `O_NONBLOCK`, so a FIFO with the name of the marker fails the open and does
  not stop the writer for ever.
- Each open has `O_CLOEXEC`.

**Rejected:** the same fixed list of checks for each adapter without regard to the platform.
Windows has no `O_NOFOLLOW` in Node.js, and a list that says "yes" there would be false.

### TCK-1. One contract for the two ownership rules

```scala
enum OwnershipRule:
  case Lock
  case Marker

trait RealFiles[P]:
  def fileIo: FileIo[P]
  def ownership: OwnershipRule
  def emptyDirectory: P < (Async & Scope)
  def child(parent: P, name: String): P
  def names(directory: P): Option[Vector[String]] < Async
  def read(directory: P, name: String): Option[String] < Async
  def putFile(directory: P, name: String, text: String): Unit < Async
  def putDirectory(directory: P, name: String): Unit < Async

abstract class FileIoContract[P] extends Test[Async] with RealFiles[P]
```

`FileIoContract` has 9 leaves for each rule. Eight are the leaves of J1.18. One of them now
also asserts what the directory holds after each close: `acme.log` and the marker under
`Lock`, and only `acme.log` under `Marker`. The ninth leaf has a name and a body for each
rule:

| Rule | Leaf | Expected |
| --- | --- | --- |
| `Lock` | `a lock file without an owner does not stop the next writer (adapted from ownership_wbtest.mbt)` | The leaf of J1.18, with no change |
| `Marker` | `a marker file that exists stops the next writer, and a close deletes the marker of its writer` | The stale marker fails the write with `AcquireOwnership`, keeps its text `left by a crash`, and no file appears. In a second directory the marker exists while the writer is active and is gone after the close |

No leaf of the `Lock` rule lost an assertion, so the JVM adapter passes with the expectations
of J1.18 and one assertion more.

The second way of each target shares no code with its adapter. The JVM uses `java.nio`, as in
J1.18. Node.js uses the module `fs` through `require`. Scala Native uses the Java library and
its own declaration of `flock`.

A leaf that needs a symbolic link asserts that the platform made the link. On a POSIX
platform it fails when no link exists. On Windows, a process can lack the right to link to a
file, and the Node.js leaves for a link to a file then assert only what holds without one.

### TCK-2. `FileDeliveryContract` runs the rolling file scenarios on a real directory

```scala
abstract class FileDeliveryContract[P] extends Test[Async] with RealFiles[P]
```

Each leaf sets the clock to the fixture time with `Clock.withTimeControl`, writes only through
`Session.open` and `FileOutput.destination`, and reads the directory through the second way.
It decodes each JSON Lines record with `ujson`, which shares no code with the formatter.

| Group | Leaves | Source |
| --- | --- | --- |
| R336 Public rolling sink selection | 8 | The 8 file leaves of `ObjectJsonFilesTest`, with the same names and expected values. The configured-file leaf loads the pinned TOML with `MixedConfig.load` and `LoggingSettings.bind`; the others use values |
| R353 Rolling file scenarios on a real directory | 10 | The pinned `logging-sinks` scenarios about written files, and the Scala rule about a broken last line |

The ten leaves of R353 and their pinned scenarios:

| Leaf | Pinned scenario |
| --- | --- |
| One day has several size rolls, and the first event of the next day opens the file of that day | Daily and size rolling, Rollover is observable in named JSON |
| A backward clock does not reopen an older period | The clock moves backward |
| Record larger than the file limit | Record larger than the file limit |
| No event means no file output | No event means no file output |
| Concurrent owner: a second session fails, removes no marker and changes no file | Concurrent owner |
| A file without a lock, or a stale ownership marker, by the rule of the adapter | A file without a lock (native), Stale ownership marker (Node.js) |
| Restart after a clean close continues the newest file and truncates nothing | Restart after a clean close |
| Another file resembles a log: retention deletes only old regular files of the set | Another file resembles a log |
| A new roll cannot open: the write fails, and retention deletes nothing | A new roll cannot open |
| A truncated JSON Lines tail is not continued (Scala only) | None. The Scala rule of J1.18 |

`FileDeliveryTest` and `ObjectJsonFilesTest` stay as they are. They hold the JVM rows that
need `JvmLogging.bind` or a failed deletion.

### EVD-1. Where the leaves of an adapter live

| Class | Project | Leaves |
| --- | --- | --- |
| `JvmFileIoTest` | `lander` | 9 of the contract and 9 of the JVM adapter |
| `JvmFileDeliveryContractTest` | `lander` | 18 |
| `NodeFileIoTest` | `loggingTckJS` | 9 of the contract and 16 of the Node.js adapter |
| `NodeFileDeliveryTest` | `loggingTckJS` | 18 |
| `NodeFilesTest` | `loggingJS` | 11 that need a module in place of `fs` |
| `NativeFileIoTest` | `loggingTckNative` | 9 of the contract and 16 of the Scala Native adapter |
| `NativeFileDeliveryTest` | `loggingTckNative` | 18 |
| `NativeFilesTest` | `loggingNative` | 10 that replace or inspect system calls |

The leaves that replace a call are in the logging module, because the entry points for a
replaced call are private to the logging package. So `loggingJS` has 11 leaves more than
`loggingJVM`, and `loggingNative` has 10 more.

### EVD-2. Seeded faults

At least 12 single faults go into each new adapter, one at a time. Each one must fail at
least one test. The faults of the Node.js adapter run against the Scala.js tests, and the
faults of the Scala Native adapter run against the Scala Native tests on Linux or macOS.
`PORTING.md` lists each fault with the test that fails.

## Risks / Trade-offs

- **A marker that a crash left stops a Node.js service.** This is the pinned rule. The guide
  tells the operator to delete the marker after a crash.
- **A slow disk stops the event loop of Node.js for one write.** See NOD-2.
- **The directory check and the call are two steps.** A process that can replace the log
  directory between them can redirect one open. The JVM adapter closes this on a platform
  with `SecureDirectoryStream`. The two new adapters do not.
- **Windows has no `O_NOFOLLOW` in Node.js.** A process that can replace a log file by a link
  between the check of its kind and the open can redirect that open.
- **Tested systems.** Native tests ran on Linux AArch64, Linux x64 and macOS ARM64. No BSD test has run.
- **An unlinked Native marker.** The lock stays on the old inode and another writer can
  lock a new marker. No later check detects this. Never delete a lock-rule marker while
  a writer runs. Stale marker removal applies to Node.js only.
- **A C source needs a C compiler at link time.** Scala Native already needs `clang` to link.

## Migration Plan

No caller changes. A service on Node.js or Scala Native that wants a file builds
`FileOutput.destination(settings, NodeFiles.fileIo())` or
`FileOutput.destination(settings, NativeFiles.fileIo())`.

## Open Questions

- Should a host on Node.js and Scala Native bind file destinations from the configuration, as
  `JvmLogging.outputs` does on the JVM? That needs a home for the host adapters of each
  target and is a slice of its own.
- Should the Scala Native adapter open and delete through a descriptor of the directory
  (`openat`, `unlinkat`), as the JVM adapter does where it can?
