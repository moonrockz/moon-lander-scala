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

## Select a deployment and profiles

Continue in the temporary directory from the first example. Replace the
example files there. Production changes the port to 8081. The metrics
profile extends the shutdown timeout to 90 seconds.

```bash
cat > check.toml <<'TOML'
[profiles]
include = ["common"]
default = ["development"]
[profiles.groups]
production = ["common", "metrics"]
[server]
port = 8080
shutdown_timeout = "30s"
TOML
printf 'server.port=8081\n' > check.Production.toml
printf 'server.shutdown_timeout="90s"\n' > check.profile.metrics.toml
CHECK_ENVIRONMENT=Production CHECK_PROFILES=development MOON_LANDER_TRACE=1 \
  "$java_bin" "@$check" --profiles production
```

The explicit selection overrides `development`. The group expands to
`production, common, metrics`. The last occurrence of `common` wins.
The first two profiles stay active even though they have no files.
The command prints `Server settings valid` and the trace includes these lines.

```text
check server.port file check.Production.toml
check server.shutdown_timeout file check.profile.metrics.toml
```

Disable profiles for one run, then try an invalid list and correct it.

```bash
CHECK_PROFILES=metrics MOON_LANDER_TRACE=1 \
  "$java_bin" "@$check" --environment Production --no-profiles
CHECK_PROFILES=common,,metrics "$java_bin" "@$check" || test "$?" = 2
CHECK_ENVIRONMENT=Production CHECK_SERVER__PORT=8082 MOON_LANDER_TRACE=1 \
  "$java_bin" "@$check" --profiles=common --profiles metrics
```

The first command retains Production and takes the 30-second timeout
from `check.toml`. The second identifies `CHECK_PROFILES` and exits before
starting the command. The last run takes the port from `CHECK_SERVER__PORT`
and the timeout from metrics.

### Selection rules

- `--environment` takes precedence over `CHECK_ENVIRONMENT` and the
  application default. Use the exact spelling in the filename. An empty
  variable falls through. `user` and `local` are reserved in any case.
- Use repeated `--profiles` options or comma-separated names. Names start
  with a lowercase ASCII letter and may contain lowercase letters, digits,
  underscores and hyphens, up to 64 characters. Empty list items fail.
- The first specified selection wins, in order of CLI, `CHECK_PROFILES`,
  `profiles.active`, `profiles.default` and the application fallback.
  An empty active array keeps includes. A blank variable or `--no-profiles`
  disables includes and profile files. Environment selection stays enabled.
- Only an existing `check.toml` supplies profile controls and enables
  adjacent files. `--config staging/check.toml` uses the staging directory.
  A custom primary runs alone. A malformed selected file fails even if
  a variable overrides its fields. Inactive files are never read.
- The check reserves the top-level `profiles` table and the two selector
  variables. Ordinary variables override all selected files. The greeting
  example keeps its original single-file behavior.

### Inspect a snapshot

Enable each policy independently with `DiscoveryOptions`. Call
`Discovery.resolve` with a `RunSnapshot` of variables and parsed files.
For an incomplete tree, answer each `LoadStep.Need` with `Discovery.resume`
and the matching `FileReply`. On `LoadStep.Done`, `snapshot.candidates`
records selected files and missing markers. `snapshot.profiles` contains
the selector, roots, active order, reasons and membership when enabled.
`Check.settings(snapshot)` binds the server and keeps the snapshot beside
it. None of these inspection operations reads the filesystem.

## Combine YAML, JSON5, and TOML layers (J1.10)

Use `MixedConfig.load` (portable across JVM, Scala.js, and Scala Native)
or `ConfigLoader.discover` (JVM filesystem) to merge conflicting JSON/JSON5,
YAML 1.2 (`Default` or `Strict`), and TOML documents with exact per-leaf
provenance, display redaction, and nested binding:

```scala
import kyo.{Chunk, Schema}
import moonrockz.lander.config.*

final case class Tls(enabled: Boolean, port: Int) derives ConfigCodec
final case class Service(tls: Tls, tags: Vector[String]) derives ConfigCodec

val merged = MixedConfig.load(
  Vector(
    RawLayer("base.json5", "{ /* defaults */ service: { tls: { enabled: true, port: 443 }, tags: ['v1'] } }"),
    RawLayer("env.yaml", "service:\n  tls:\n    port: 8443\n"),
    RawLayer("local.toml", "[service]\ntags = [\"v2\"]\n")
  )
)
```

- **Scalar/object replacement:** Overlaying a scalar over a table clears
  all stale descendant origins; overlaying a table over a scalar replaces
  it cleanly. Null overlays leave lower layers intact.
- **Nested binding & Kyo `Schema`:** Bind nested products, `Vector`/`List`/`Chunk`,
  `Map[String, A]`, finite `Double`, and full root configs with
  `Binding.root[A]`, or bridge any `kyo.Schema[A]` (including sealed `enum`
  ADTs) directly with `SchemaConfig.bind` / `SchemaConfig.bindRoot`.
- **Safe diagnostics & redaction:** Call `merged.redacted()` to mask
  sensitive keys (`password`, `token`, `secret`, `api_key`, etc.) across
  tables and sequences without mutating the snapshot. Secret references
  (`{ env = "TOKEN" }`) decode only into `SecretRef` and are never resolved
  during load or bind.
- **Ordered format layers:** Use `FormatGroup` and `FormatLayers` with
  `MixedDiscovery` / `ConfigLoader.discover` to control cross-format
  precedence independently of parser registration order while still
  rejecting intra-group ambiguity.
