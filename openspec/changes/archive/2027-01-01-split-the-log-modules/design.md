# Design

## SPL-1. One package for three modules

The three modules keep the package `moonrockz.lander.logging`. A caller adds a dependency and keeps the imports, and the
parts can use `private[logging]` members of each other. Modules that are not on the class path give no name, which the
compiler checks in each module (R640).

**Rejected:** a package for each module. Each caller would change its imports for no gain.

## SPL-2. The reader has an object of its own

`bind`, `bindRules` and `defaultPath` were in the companion of `LoggingSettings`. A companion is in the module of its
class, so these members move to `LoggingConfig`. An extension on the companion would keep the old text, and would hide
which module a program needs.

## SPL-3. Settings refuse a shared file set in one place

The reader could call the private constructor before. Now it adds each file with `withFiles`, so a configuration cannot
make settings that `withFiles` refuses. This finds one more case: two directories with one handle. On Windows `logs` and
`Logs` are the same `Path`, and the second writer failed only when it opened its file. The reader also compares the
directories that it resolved, because a caller can give handles that have no equality.

## SPL-4. The JVM adapters are in the module of the sinks

`JvmConsole` and `JvmFiles` are beside the adapters of Node.js and Scala Native. Their tests run in
`moon-lander-logging-tck`, as the ones of the other targets do. `JvmLogging` stays in `moon-lander` for the programs that
use the launcher.

**Rejected:** a second object `JvmLogging` in the log package. Two wildcard imports would clash.

## SPL-5. The tests of the sinks use the samples of the API

The test sources of the sinks depend on the test sources of the API, and those of the reader on both. Published artifacts
have no test sources, so this changes nothing for a user.
