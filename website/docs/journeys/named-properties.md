# Read named log properties

A maintainer reads a JSON Lines log file to find the value of one property.
With named properties, each value is at its name, and a name that occurred
more than one time has its whole history. This is journey J1.16. For each
scenario of the Moon-Lander `object-json-properties` specification, the
record decodes to the same value as the record of Moon-Lander for MoonBit.
[Parity with Moon-Lander](#parity-with-moon-lander) says what the evidence
covers.

[Write and route a log event](log-events.md) covers templates and context
properties. [Configure logging settings](log-settings.md) covers the keys of
a log file.

## The two schemas

`Format.json` writes one record as one line. With no second argument it
writes schema version 1, where `properties` is an array in the order of the
event:

```scala
import kyo.Instant
import moonrockz.lander.logging.*

val event = LogEvent.bind(
  Level.Information,
  None,
  "{path} {path} {level}",
  Seq(Arg("/repo/morphir.toml"), Arg("/repo/app/morphir.toml"), Arg("event value"))
)
val record = LogRecord(1, Instant.Epoch, event)

Format.json(record)
```

```json
{"schemaVersion":1,"timestamp":"1970-01-01T00:00:00.000Z","level":"Information","category":null,"messageTemplate":"{path} {path} {level}","message":"/repo/morphir.toml /repo/morphir.toml event value","properties":[{"name":"path","value":"/repo/morphir.toml"},{"name":"path","value":"/repo/app/morphir.toml"},{"name":"level","value":"event value"}],"error":null}
```

`Format.json(record, JsonProperties.NamedObject)` writes schema version 2:

```json
{"schemaVersion":2,"timestamp":"1970-01-01T00:00:00.000Z","level":"Information","category":null,"messageTemplate":"{path} {path} {level}","message":"/repo/morphir.toml /repo/morphir.toml event value","properties":{"path":"/repo/app/morphir.toml","level":"event value"},"duplicateProperties":{"path":["/repo/morphir.toml","/repo/app/morphir.toml"]},"error":null}
```

The rules of schema version 2:

- `properties` is an object. Each name holds its last value.
- The names are in the order of their first occurrence.
- `duplicateProperties` holds each name that occurred more than one time,
  with every value in its order. The last value is the one in `properties`.
- A record with no repeated name has no `duplicateProperties` key.
- A property named `level`, `properties` or `duplicateProperties` stays
  inside `properties`. The record `level` is always the level of the event.
- Each value keeps its JSON type. One property with an array value stays an
  array and makes no history.
- A number that is not finite is `null`.
- A record is one line that ends with one line feed.

The message shows the first value of a repeated name. `LogEvent.property`
also returns the first value. Only the record of schema version 2 puts the
last value at the name.

## Context properties

Context properties come before the template properties, from the outer scope
to the inner scope. A template property wins over a context property, and an
inner scope wins over an outer scope:

```scala
logger
  .withProperty("Target", "native")
  .withProperty("Target", "js")
  .info("Building {Target}", Arg("wasm"))
```

```json
"properties":{"Target":"wasm"},"duplicateProperties":{"Target":["native","js","wasm"]}
```

## Values

A `String`, `Int`, `Long`, `Double` or `Boolean` is a property value as it
is. For another type, give a value that has a Kyo `Schema`:

```scala
import kyo.Schema

final case class Change(files: Vector[String], dryRun: Boolean) derives Schema

logger.info("Applied {Change}", Arg(LogValue.encode(Change(Vector("a.mbt"), false))))
```

`LogValue.empty` is the JSON `null`. A `None` inside a collection, such as
`Vector[Option[Int]]`, writes `null` at its place.

`NamedProperties.of(event)` gives the same winners and history as a value,
for code that reads an event and writes no JSON.

## Select the schema for a file

A log file writes schema version 1 unless its settings select the object
format:

```toml
[logging.files.audit]
directory = "logs"
format = "jsonl"
json_properties = "named_object"
```

`json_properties` takes `ordered_array` or `named_object`. It applies to the
`jsonl` format. A `text` file writes the same lines with either value. The
key does not change file names, the ownership marker, rolling or retention.

Two files cannot share a directory, a stem and a format, so one file set has
one schema. When you change the schema of a file that already has records,
give the file a new `stem`, or readers find both schemas in one set.

`FileSettings.render(record)` gives the line of one record for a file on the
JVM, Scala.js and Scala Native. `JvmLogging.file` uses it to write.

## Parity with Moon-Lander

The [pinned specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/object-json-properties/spec.md)
has 5 requirements and 10 scenarios. `ObjectJsonParityTest` names a test
after each of the 9 scenarios that need no file, and uses the values of the
upstream tests. It is a portable source for the JVM, Scala.js and Scala
Native. `ObjectJsonLaws` compares generated events with a model that reads
the property list by index. `ObjectJsonFilesTest` runs the upstream
acceptance program on the rolling file destination of the JVM: two files
that roll after each record, a drain, a restart, and each file decoded.

Moon-Lander requires the file tests on each of its targets with a file
system. Since J1.19 the suite `FileDeliveryContract` writes the same four
events through a session on a real directory, and decodes each file with an
independent JSON parser, on the JVM, on Node.js and on Scala Native. It has
the 8 file tests of `ObjectJsonFilesTest` under the same names. Its configured-file
leaf loads the pinned TOML with `MixedConfig.load` and binds it with
`LoggingSettings.bind` on each target, including the environment override.
The other leaves give the settings as values. `ObjectJsonFilesTest` keeps
the JVM host binding path. `object-json-properties` is
`ported` in `openspec/port.yaml`.
[Write rolled log files](file-writer.md#write-to-a-file-set-on-nodejs-or-scala-native)
shows the file destination of each target.

The JSON text of a number differs from Moon-Lander: a `Double` that holds 3
prints as `3.0`. The decoded value is the same. See
[PORTING.md](https://github.com/moonrockz/moon-lander-scala/blob/main/PORTING.md)
for the list of differences and what `ported` means in this repository.
