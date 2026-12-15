---
sidebar_position: 3
---

# Check typed server settings

The JVM example checks a server configuration before running a single Kyo
command. It opens no socket. From the repository root, prepare the launcher
and run it in a clean directory with no `CHECK_` variables set.

```bash
mise exec -- sbt "lander/prepareCheck"
check="$PWD/target/check.args"
java_bin="$(mise which java)"
cd "$(mktemp -d)"
"$java_bin" "@$check"
# Server settings valid
```

## Override part of the record

The typed default supplies port 8080, a worker range of 1 through 16 and
a 30-second shutdown timeout. An explicit `--config PATH` selects a file
in place of `check.toml`. Environment variables override the selected file.
The binder fills only missing fields from the default. An invalid supplied
field fails even when the default would be valid.

```bash
cat > check.toml <<'TOML'
[server]
port = 8081
min_workers = 8
shutdown_timeout = "1m 30s"
TOML
CHECK_SERVER__MAX_WORKERS=12 MOON_LANDER_TRACE=1 "$java_bin" "@$check"
```

The command prints `Server settings valid`. The trace on stderr shows the
source for every field followed by one command lifetime.

```text
check server.max_workers environment CHECK_SERVER__MAX_WORKERS
check server.min_workers file check.toml
check server.port file check.toml
check server.shutdown_timeout file check.toml
check Started
check Stopping
check Stopped
```

## Diagnose and retry

Try a malformed duration, then two independently invalid settings. Each
command exits with status 2 before the command starts. Diagnostics include
field paths and sources and omit input values.

```bash
CHECK_SERVER__SHUTDOWN_TIMEOUT=30d "$java_bin" "@$check" || test "$?" = 2
printf '[server]\nport=0\nmin_workers=8\n' > check.toml
CHECK_SERVER__MAX_WORKERS=4 "$java_bin" "@$check" || test "$?" = 2
```

The second invocation reports both violations together.

```text
server.port [file check.toml]: port out of range
server.min_workers [file check.toml], server.max_workers [environment CHECK_SERVER__MAX_WORKERS]: inconsistent worker range
```

Correct both settings for a single run.

```bash
CHECK_SERVER__PORT=8080 CHECK_SERVER__MAX_WORKERS=12 "$java_bin" "@$check"
# Server settings valid
```

## Derive a codec

Use `ConfigDecoder` to read, `ConfigEncoder` to write, or `ConfigCodec`
for both. The example below uses the same explicit alias in both directions.
Encoding produces an immutable value in memory. The encoded record includes
only declared fields and omits absent options and source metadata.

```scala
import kyo.Result
import moonrockz.lander.config.*
import moonrockz.lander.core.TimeLimit

final case class Settings(shutdownTimeout: TimeLimit, count: Long)

val codec = ConfigCodec.derived[Settings]
  .aliased(Map("shutdownTimeout" -> "shutdown_timeout"))
  .getOrElse(sys.error("invalid field mapping"))

val input = ConfigValue.Record(Map(
  "shutdown_timeout" -> ConfigValue.Text("1m 30s"),
  "count" -> ConfigValue.Whole(9007199254740993L)
))
val decoded = codec.decode(ConfigNode.fromValue(input))
val roundTrip = decoded.flatMap(s => codec.decode(ConfigNode.fromValue(codec.encode(s))))
assert(roundTrip.map(_.shutdownTimeout.millis) == Result.succeed(90000))
assert(roundTrip.map(_.count) == Result.succeed(9007199254740993L))
```

For default field names use `final case class Endpoint(port: Int) derives ConfigCodec`.
For a custom opaque type, use `ConfigDecoder[Int].emap(Port.from)` with a
checked constructor and `ConfigEncoder[Int].contramap[Port](_.value)` for
the reverse direction. Supply safe rule descriptions in custom errors.
Time limits encode in canonical text, so equal durations can change spelling.

Use `new Binding(sectionPath, codec.decoder)` to bind a section from
`Config.section`. A decoder alone also works. Binding keeps each winning
source in `Bound.origins`. The [shared scenarios](../architecture/testing-and-tcks.md)
exercise binding against both implementations.
