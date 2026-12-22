# Design

## Context

`Format.json(record, mode)` in `moon-lander-logging` writes one JSON Lines record. The mode
`JsonProperties.OrderedArray` is the default and gives schema version 1. The mode
`JsonProperties.NamedObject` gives schema version 2. A comparison with the pinned upstream
package `pkgs/logging/formatting` and its tests found the formatter equal in each rule that the
pinned specification names. The gap is evidence and one place of code. See
[proposal.md](proposal.md) for the motivation.

| Topic | Pinned upstream | Scala before this change |
| --- | --- | --- |
| Opt-in | `format_json_object_line` | `Format.json(record, JsonProperties.NamedObject)` |
| Default | `format_json_line`, schema version 1 | `Format.json(record)`, schema version 1 |
| Winner and history | Last value; all values of a repeated name | The same |
| Key order | First occurrence of each name | The same |
| File policy | `FileSink::new(json_properties=NamedObject)` | `FileSettings.properties` from `json_properties` |
| Formatter choice for a file | In the portable sink package | In the JVM adapter |
| Winner and history rule | One function | Two copies: `Format.json` and `ConsolePayload.render` |
| Evidence | 5 requirements, 10 scenarios, 15 tests and programs | Parts of 5 scenarios, no upstream values |
| Rolling file tests | Native and JS | JVM |

## Goals / Non-Goals

**Goals:**

- Every pinned scenario and every row of a pinned test has a Scala test with the upstream
  fixture values, or is listed with the reason it has no Scala equivalent.
- The 9 scenarios that need no file run on JVM, Scala.js and Scala Native with the same leaf
  count.
- The formatter choice for a file is one pure function that each platform sink can call.

**Non-Goals:**

- No file destination for Scala.js or Scala Native.
- No change to the bytes that `Format.json` writes.
- No JSON value type in the public API.

## Decisions

The worked example is the event of the pinned test: the template
`{path} {level} {path} {onlyArray} {path} {level} {duplicateProperties}` with the values
`"first"`, `"event"`, `null`, `[1,null]`, `{"nested":[true,2]}`, `false` and `"inside"`.

### NAM-1. The opt-in stays an argument of `Format.json`

```scala
enum JsonProperties:
  case OrderedArray, NamedObject

object Format:
  def json(record: LogRecord, mode: JsonProperties = JsonProperties.OrderedArray): String
```

Upstream has two functions. Scala has one function with a typed mode, and the file settings
hold the same type. A caller that gives no mode gets schema version 1, which is the pinned
compatibility rule. No signature changes.

For the worked example, `properties` is
`{"path":{"nested":[true,2]},"level":false,"onlyArray":[1,null],"duplicateProperties":"inside"}`
and `duplicateProperties` is `{"path":["first",null,{"nested":[true,2]}],"level":["event",false]}`.

Alternative: two functions as upstream. Rejected: the file settings would need a second switch
that says the same thing.

### NAM-2. One value holds the winner and the history

```scala
final case class NamedProperties private (
    winners: Vector[Property],
    history: Vector[(String, Vector[LogValue])]
)
object NamedProperties:
  def of(ordered: Vector[Property]): NamedProperties
  def of(event: LogEvent): NamedProperties // of(event.allProperties)
```

`winners` has one property for each name, in the order of the first occurrence of the names,
with the value of the last occurrence. `history` has each name that occurs more than one time,
in the same order, with every value. `Format.json` and `ConsolePayload.render` write this value
and hold no rule of their own. The laws of EVD-1 test the value, so they cover both writers.

Alternative: leave the two copies. Rejected: a change to one copy would make a file record and
a browser console record disagree, and no test compares them.

### REN-1. A file destination chooses its formatter in the portable module

```scala
final case class FileSettings[P](...):
  def render(record: LogRecord): String =
    format match
      case FileFormat.Text => Format.text(record, context)
      case FileFormat.JsonLines => Format.json(record, properties)
```

`JvmLogging.file` has this choice inline today. The method moves it to `FileSettings`, so the
rule "the policy does not change text rendering" is a property of a value and has a test on
three targets. A sink for another platform calls the same method.

Alternative: leave the choice in each adapter. Rejected: the pinned requirement is about the
public sink selection, and a second adapter could choose in a different way.

### VAL-1. Upstream JSON values are written through Kyo `Schema`

Upstream gives a property a `Json` value. Scala gives a value with a `LogEncoder`, and
`LogValue.encode` reads any type with a Kyo `Schema`. The tests write each upstream value in
this form:

| Upstream value | Scala value |
| --- | --- |
| `Json::null()` | `LogValue.empty` |
| `[1, Json::null()]` | `Vector[Option[Int]](Some(1), None)` |
| `{ "nested": [true, 2] }` | `NestedJson(Vector(true, 2))` with `nested: Vector[Boolean \| Int]` |
| `{ "items": [false, 2] }` | `ItemsJson(Vector(false, 2))` |
| `[1, Json::null(), { "nested": true }]` | `Vector[Option[Int \| FlagJson]]` with `FlagJson(nested = true)` |
| `{}` | a case class with no field |
| `2.5`, `true`, text | `Double`, `Boolean`, `String` |

The decoded record is compared with the upstream JSON, so the form of the Scala value does not
enter the assertion.

Alternative: a public JSON tree type for properties. Rejected: `Schema` already gives each
type its JSON form, and a second way to say a value would need its own rules.

### EVD-1. Three suites and one feature

- `ObjectJsonParityTest` (`moon-lander-logging`, three targets): one group for each of R333 to
  R337 and one leaf for each scenario or pinned row. Each record is decoded with `ujson`, which
  shares no code with the formatter.
- `ObjectJsonLaws` (`moon-lander-logging`, three targets): for generated context and template
  properties, the decoded record equals a model that folds the ordered list in a different way
  from the formatter. A second law says the two schemas hold the same ordered values.
- `ObjectJsonFilesTest` (`moon-lander`, JVM): the pinned acceptance program through
  `JvmLogging.bind`, `JvmLogging.file` and `Session.open`, with a restart; the pinned file rows
  for context properties; the configured file of the pinned host program; and one leaf that
  compares the file names, markers and kept files of the two policies.

The pinned rows of other capabilities stay with their owners: the console and text lines of
the two pinned acceptance programs (`logging-sinks`), the `--log-level` flag
(`host-lifecycle`) and the browser console payload (`browser-console-logging`, ported).
- `named_properties.feature` (`acceptance`, JVM): the maintainer's view of the journey.

### EVD-2. Seeded faults

Each fault goes into the code one at a time, and at least one test must fail. The run seeded
29 faults:

- `Format.scala` (18): first value wins, run one time against `loggingJVM` and one time
  against `lander`; history without the winner; history for a name that occurs one time;
  history only from three values; an empty `duplicateProperties` is written; names in sorted
  order; names in the order of the last occurrence; history in reverse order; schema version
  1 for the object mode; schema version 2 for the array mode; the object mode as the default;
  a property that replaces record metadata; `duplicateProperties` before `properties`;
  history values as text; the winner as text; the array mode drops the last pair; context
  left out of named JSON.
- `Event.scala` (2): template properties before context properties; inner context before
  outer context.
- `ConsolePayload.scala` (2): a console payload history without the winner; a history name
  written without JSON escapes.
- `Settings.scala` (6): the text format changed by the policy; a text file that ignores its
  context setting; the ordered array for a file with the object policy, run one time against
  `loggingJVM` and one time against `lander`; the object format for each JSON file; the
  object format as the binder default.
- `JvmLogging.scala` (1): a JVM file that writes the ordered array.

### STA-1. The capability stays `partial`

The pinned requirement "Public rolling sink selection" says that tests decode rolling files
"on native and JS", the two upstream targets with a file system. The Scala rolling file
destination is in `moon-lander` and runs on the JVM. The evidence rule in `PORTING.md` asks for
a run on every target that the module supports, and `moon-lander` supports the JVM. A reader
of `ported` would still expect files on Scala.js and Scala Native, because upstream has them.
The status therefore waits for `logging-sinks` or for the owner.

## Risks / Trade-offs

- A union type in a `Schema` may not derive, or may encode with a wrapper, on one target → the
  first step of task 1.1 is a leaf that asserts the JSON text of each value of VAL-1, and it
  runs on the three targets. A value that fails there gets a hand-written `Schema` in the test.
- A rolled file name is an input of the JVM suite → the suite reads the files in the order of
  their names. The order of the names is the order of the writes for a size policy.
- `ujson` reads a JSON number as a `Double` → the pinned values are small whole numbers and
  `2.5`, which a `Double` holds exactly.

## Migration Plan

No migration. `FileSettings.render` is new, and no existing member changes.

## Open Questions

- Whether `object-json-properties` can be `ported` with a JVM-only rolling file destination
  (STA-1). The owner decides. The recommendation is to wait for `logging-sinks`.
