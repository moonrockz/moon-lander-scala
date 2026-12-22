# Write and route a log event

A library writes events to a `Logger`. The application decides which events
are kept and where they go. This is journey J1.14. For each scenario of the
Moon-Lander logging specification, the event, its category, its line of text
and each error message are the same as Moon-Lander for MoonBit gives.
[Parity with Moon-Lander](#parity-with-moon-lander) lists the four rules
that the Scala port adds.

The examples use `Logger.memory`, which keeps events in order so that a test
can read them. [Diagnose and observe a configured host](observe.md) covers
sessions, files and the console.

## Write an event

A write takes a template and one `Arg` for each hole. The event keeps the
template, the values with their types, and the rendered message.

```scala
import kyo.{Result, Sync, <}
import moonrockz.lander.logging.*

val events: Vector[LogEvent] < Sync =
  for
    memory <- Logger.memory
    _ <- memory.info("Loaded {Count} files from {Path}", Arg(3), Arg("src"))
    kept <- memory.events
  yield kept

// kept.head.message == "Loaded 3 files from src"
// kept.head.property("Count").map(_.json) == Some("3")
```

A template and its values do not have to agree. A hole with no value stays
in the message as written, and a value with no hole is dropped. Neither
fails the caller: `"From {Path} to {Target}"` with the one value `a` gives
`From a to {Target}` and one property.

The template and each `Arg` are read only when the level is enabled, so a
`Debug` write behind a `Warning` filter costs a level check.

## Keep the error

Each level method has a second form that takes a `Throwable` first. The
event keeps the value and its text, so a test or a sink can match on the
error type.

```scala
object NotFound extends Exception("not found"):
  override def toString = "NotFound"

for
  memory <- Logger.memory
  _ <- memory.error(NotFound, "Load failed")
  kept <- memory.events
yield
  assert(kept.head.error.map(_.value) == Some(NotFound))
  assert(Format.line(kept.head) == "[ERR] Load failed\n  error: NotFound")
```

The text is the `toString` of the error, read one time when the event is
made. A plain `RuntimeException("x")` prints with its class name. Override
`toString` on your error types for a short text, and keep secrets out of it.

## Name the source with a category

`logger.category(name)` gives a logger that names each event it writes. When
wrappers nest, the category at the call site names the event.

```scala
def build(logger: Logger): Unit < Sync =
  logger.category("morphir.build").info("Built")

// The application passes logger.category("morphir").
// The event has the category "morphir.build".
```

A rule for `morphir.build` then decides whether the event is kept, in either
wrapping order of the filter and the category.

## Choose what is kept

`Level` goes from `Trace` to `Critical` and compares with `<`, `<=`, `>` and
`>=`. A `LevelFilter` is `AtLeast(level)` or `Off`. The default is
`AtLeast(Information)`.

| Call | Keeps |
| --- | --- |
| `logger.minLevel(Level.Warning)` | `Warning`, `Error` and `Critical` |
| `logger.filtered(rules)` | What `rules.resolve(category)` allows |
| `logger.minLevel(switch)` | What the `LevelSwitch` allows at the time of the write |
| `logger.filtered(switch)` | What the `FilterSwitch` allows at the time of the write |

`FilterRules` holds a default filter and a filter for each category prefix.
The longest matching prefix wins, and a prefix matches whole segments:
`db.query` applies to `db.query.plan` and not to `db.query2`.

```scala
val rules: Result[FilterError, FilterRules] =
  CategoryPrefix.parse("morphir.build").map { prefix =>
    FilterRules.fromLevel(Level.Warning).withRule(prefix, LevelFilter.AtLeast(Level.Debug))
  }
```

A switch changes what an existing logger keeps. No new logger is needed.

```scala
for
  memory <- Logger.memory
  switch <- LevelSwitch.init(LevelFilter.AtLeast(Level.Warning))
  logger = memory.minLevel(switch)
  _ <- logger.debug("First debug dropped")
  _ <- switch.set(LevelFilter.AtLeast(Level.Debug))
  _ <- logger.debug("Second debug kept")
  _ <- switch.set(LevelFilter.Off)
  _ <- logger.critical("Muted critical")
  kept <- memory.events
yield assert(kept.map(_.message) == Vector("Second debug kept"))
```

## Read a rejected category prefix

`CategoryPrefix.parse` returns a `kyo.Result`. A failure holds the input and
one case of `CategoryPrefixRule`. Match on the rule in code. Show `message`
to a person.

| Input | Rule | Reason in the message |
| --- | --- | --- |
| empty text | `Empty` | prefix must not be empty |
| more than 256 characters | `TooLong` | prefix must be at most 256 characters |
| `.morphir` | `LeadingDot` | prefix must not start with '.' |
| `morphir.` | `TrailingDot` | prefix must not end with '.' |
| `morphir..build` | `EmptySegment` | prefix must not contain an empty segment ('..') |
| `morphir build` | `InvalidCharacter(0x20)` | character ' ' is not allowed in a category prefix |

The full message for the last row is
`Invalid category prefix "morphir build": character ' ' is not allowed in a category prefix`.
The first four rules are checked in the order of the table. The last two
come from one pass from the left, which reports the first bad character or
empty segment: `a b..c` gives `InvalidCharacter(0x20)`. A prefix holds the
characters U+0021 to U+007E.

## Send an event to several loggers

`Logger.fanOut(a, b)` gives each event to each logger that has its level
enabled. It copies the list, so a later change to the collection you passed
does not change the logger. `Logger.silent` keeps nothing.

`logger.withProperty("Tenant", "acme")` adds a context property to each
event. Nested properties keep their order from the outer wrapper to the
inner wrapper, and they come before the template properties in
`allProperties`. A context property does not fill a template hole.

## Parity with Moon-Lander

The [pinned specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/logging/spec.md)
has 22 requirements and 51 scenarios. `LoggingParityTest` names a test after
each of 50 of them and uses the upstream fixture values, with an `Int` where
upstream writes a whole number. The other scenario compares interface files
that only the MoonBit toolchain writes.
`LoggingParityLaws` and `LoggingCombinatorLaws` add generated checks for the
level order, the first broken prefix rule, the longest prefix, template
rendering, number layout, the call-site category and fan-out delivery. The suites are portable
sources for the JVM, Scala.js and Scala Native.

The Scala port adds four rules. `Format.line` escapes control characters. A
filter that wraps a category wrapper uses that category. A `Double` prints
in one layout on each target, so 3.0 is `3.0` where Moon-Lander prints `3`.
Use an `Int` or a `Long` for a count. Values are read when the write runs,
and only for an enabled level. See
[PORTING.md](https://github.com/moonrockz/moon-lander-scala/blob/main/PORTING.md)
for the reasons, the differences in API shape and what `ported` means in
this repository. `logging` stays `partial` in `openspec/port.yaml` until the
Scala.js and Scala Native runs are recorded there.
