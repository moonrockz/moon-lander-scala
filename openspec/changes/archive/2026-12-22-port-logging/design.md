# Design

## Context

`moon-lander-logging` has one `Logger` trait whose only abstract member is `receive`. Wrappers
(`category`, `withProperty`, `filtered`) and `Logger.fanOut` build on it, and every write is
`Unit < Sync`. A comparison with the pinned upstream package `pkgs/logging` and its tests found
that most of the 51 pinned scenarios are implemented and few are asserted. It also found the
differences below. See [proposal.md](proposal.md) for the motivation.

| Topic | Pinned upstream | Scala before this change |
| --- | --- | --- |
| Nested category wrappers | The wrapper at the call site names the event | The wrapper nearest the receiver names it |
| Level check of a write | `enabled(level)` | `enabledFor(None, level)` |
| Error on an event | The error value, on every level method | The text of a `Throwable`, on `write` only |
| Category prefix error | Input, one of six rules, a message | One of three cases, no input, no message |
| Level order | `<`, `>=` on `Level` | `ordinal` only |
| Minimum level and level switch | `min_level`, `LevelSwitch` | `filtered(FilterRules(...))`, `FilterSwitch` |
| Fan-out | Copies its list, asks each `enabled` | Keeps the given sequence, asks each `enabledFor(None, _)` |
| Decimal number text | One text on every target | `3.0` on JVM and Scala Native, `3` on Scala.js |
| Evidence | 22 requirements, 51 scenarios | 21 scenarios asserted, 10 of them in part |

## Goals / Non-Goals

**Goals:**

- Every pinned scenario with a Scala equivalent has a Scala test with the upstream fixture
  values on three targets.
- The observable differences in the table go away, or stay as a listed Scala addition.
- The API stays idiomatic Scala 3 and Kyo: values that cannot change, typed errors as
  `Result`, effects in the type.

**Non-Goals:**

- No change to `Session`, its limits or its reentrancy guard.
- No change to the console, file or JSON formats.
- No structured JSON tree for property values. `LogValue` keeps its JSON text and its display
  text.

## Decisions

The worked example is an application that gives `logger.category("morphir")` to a build
library, and the library wraps it again with `category("morphir.build")` before it writes
`Built`.

### CAT-1. The category at the call site names the event (Owner)

`Logger.category(name)` sets `name` only on an event that has no category, and asks its inner
logger with the category it was asked with, or with `name` when it was asked with none:

```scala
final def category(name: String): Logger = new Logger:
  override private[logging] val assignedCategory = Some(name)
  override def enabled(level: Level) = self.enabledFor(assignedCategory, level)
  override def enabledFor(category: Option[String], level: Level) =
    self.enabledFor(category.orElse(assignedCategory), level)
  def receive(event: LogEvent) =
    val named = event.named(name) // keeps a category that the event has
    self.enabledFor(named.category, named.level).map(ok => if ok then self.receive(named) else ())
```

In the example the event now has the category `morphir.build`, and a rule for `morphir.build`
decides whether it is written. This is the pinned scenario "Innermost category wins in nested
wrappers".

The wrapper asks its inner logger before it forwards an event given to `receive`, as upstream
does. Over a closed `Session` that check is false, so such an event is dropped like a write
and is not counted as `rejected`. `DeliveryContract` asserts this.

This is an Owner decision because the old rule was deliberate: a comment in `Logger.scala` said
"A category set by a downstream receiver takes precedence". Alternative considered: keep the
old rule and record the difference. Rejected for this proposal because it leaves `logging` at
`partial`, and because the old rule lets an application silently rename every event of every
library it hosts. No test, feature file or document in the repository depended on the old
rule, and no source nests two category wrappers: `Hello.scala` wraps the session logger one
time with `host`.

The Scala addition that a filter outside a category wrapper uses that category stays (local
R30, `LoggerTest` "filters see the assigned category in either decorator order"). The filter
reads `assignedCategory` only when it is asked with no category:

```scala
override def enabled(level: Level) =
  current().map(rules => if rules.allows(assignedCategory, level) then self.enabled(level) else false)
override def enabledFor(category: Option[String], level: Level) =
  current().map(rules =>
    if rules.allows(category.orElse(assignedCategory), level) then self.enabledFor(category, level)
    else false
  )
```

Upstream has no test with the filter outside the category wrapper. There it checks the rules
with no category. The Scala result differs only in that arrangement, and `PORTING.md` lists it.

### CHK-1. A write asks `enabled` (Call)

`write` calls `enabled(level)`, as upstream does. Every wrapper in the module defines `enabled`
in step with `enabledFor`, so the results are the same for them. The pinned test "with_property
remains transparent on log" has a backend that enables `Information` through `enabled` and
nothing through `enabled_for`. It receives the event upstream and did not in Scala. The
`Session` logger overrides both members, so it does not change.

### ERR-1. An event holds the error value and its text (Owner)

```scala
/** The error given to a write, and its text read one time when the event was bound. */
final case class LogError(value: Throwable, text: String)
```

`LogEvent.error` becomes `Option[LogError]`. Each level method has a second form,
`error(cause: Throwable, template: => String, args: Arg*)`, and `Log` has
`write(level, cause, template, args*)`. The text is still read inside the bind guard of the
`Session`, so an error whose `toString` logs cannot loop (R77). Formatters read `text`.

In the example, `logger.error(LoadFailed("config.toml"), "Load failed")` keeps the value, and a
test or a sink can match on `LoadFailed`.

This is an Owner decision because it changes the type of a public field. Alternatives
considered:

- Keep `Option[String]` and record the difference. Rejected for this proposal: the pinned
  scenario "Error method keeps the error value" needs the value.
- Hold `Any`, so that an error ADT that is not a `Throwable` fits. Rejected: `write` already
  takes `Option[Throwable]`, an untyped field invites misuse, and a caller with an ADT can wrap
  it in an exception type of its own.
- A second field `cause` beside the text. Rejected: two fields can disagree.

The text is `String.valueOf(value)`, so the error type decides what the text holds, as the
upstream `Show` does. A plain `RuntimeException("x")` prints with its class name. A type that
wants a short text overrides `toString`.

### PFX-1. Category prefix errors hold the input and one of six rules (Call)

```scala
enum CategoryPrefixRule:
  case Empty, TooLong, LeadingDot, TrailingDot, EmptySegment
  case InvalidCharacter(codePoint: Int)

enum FilterError:
  case InvalidCategoryPrefix(input: String, rule: CategoryPrefixRule)
  def message: String
```

`CategoryPrefix.parse` returns `Result[FilterError, CategoryPrefix]` and checks in the pinned
order: empty, too long, leading dot, trailing dot, then the first bad character or empty
segment from the left. Length is counted in code points, as upstream counts characters, so a
text of 200 characters outside the Basic Multilingual Plane fails for its first character and
not for its length. `InvalidCharacter` holds a code point because one Scala `Char` cannot hold
such a character.

The message is `Invalid category prefix <input>: <reason>` with the six pinned reasons. The
input uses the `String::escape` rules and the character uses the `Char::escape` rules of the
MoonBit core library. Both live in one helper, `moonrockz.lander.core.Quoted`, which
`TimeLimitError` now uses too. `Char::escape` writes `\u{hex}` for a character that does not
print. The table of such characters is copied from `builtin/char.mbt` of the MoonBit core
library on the development machine, because the pinned repository does not hold it.

`Settings.scala` maps any prefix error to the configuration rule `invalid category prefix` and
does not change. Alternative considered: keep the three cases and add the input. Rejected:
the pinned tests name the six rules.

### LVL-1. Level order, `minLevel` and `LevelSwitch` (Call)

`Level` gets `given Ordering[Level]` and the four operators as `inline` extension methods over
`ordinal`. `LevelFilter.allows` uses them.

`logger.minLevel(level)` is `filtered(FilterRules.fromLevel(level))`. With no prefix rule the
filter gives the same answer for every category, which is the upstream `min_level`.
`LevelSwitch` holds an `AtomicRef[LevelFilter]` like `FilterSwitch`, and
`logger.minLevel(switch)` reads it at each check. Making a switch is `< Sync`, because it
allocates state.

### FAN-1. A fan-out copies its loggers (Call)

`Logger.fanOut(targets*)` keeps `targets.toVector`. A caller that passes a wrapped array and
changes it later does not change the logger. `enabled` asks each logger's `enabled`, and
`enabledFor` asks each logger's `enabledFor`.

### NUM-2. One text for a decimal number (Call)

`JsonString.formatDouble` takes the digits from `Double.toString` of the target and lays them
out as the JVM does: a decimal point with a digit on each side, and `E` with an exponent for a
magnitude below 0.001 or from 10 000 000 up. Scala.js gives `3` and `1e+21` where the JVM gives
`3.0` and `1.0E21`, so before this change one `Arg(3.0)` gave two messages.

Alternative considered: the Scala.js layout on every target, which is also what a MoonBit
`Double` prints. Rejected: `0.0` and `-0.0` already use the JVM layout by an earlier decision,
the Kyo JSON writer used for nested values gives the JVM layout on JVM and Scala.js (the
Scala Native run checks the third), and a Scala developer reads `3.0` as a `Double`. Upstream has one JSON number type. In Scala a count
is an `Int` and prints as `3`, which is the pinned fixture.

Limit: the JVM picks the nearest decimal text of two digits when one digit is enough, so
`Double.MinPositiveValue` is `4.9E-324` on the JVM and `5.0E-324` on Scala.js. This can happen
only below the smallest normal `Double`, where a `Double` has few bits. Both texts read back
as the same number. The requirement therefore states one layout and a text that reads back,
not one text. The law checks both on each target, and fixed values are asserted with one
text on each target.

Upstream has one number type, so its number 3 prints as `3`. A Scala `Double` that holds 3
prints as `3.0`. This is a difference in the mapping of types for the owner to accept. The
pinned fixtures pass with an `Int`.

### LIN-1. `Format.line` keeps its escapes (Call)

Upstream `to_line` writes the category, message and error text as they are. `Format.line`
writes a control character as `\uXXXX` and puts two spaces after a line feed, so a value cannot
forge a second log line or send an escape sequence to a terminal. The pinned scenarios and test
rows hold no control character, and their lines are the same. This is a Scala addition. The
local requirement R313 states it, and `PORTING.md` lists it.

### PAR-2. What counts as a difference in behavior (Owner)

Rule 4 of the `ported` rule in `PORTING.md` says that a difference in observable behavior keeps
a capability `partial`. This change proposes the reading that it applies to the result of a
pinned scenario or a row of a pinned test. A rule that the Scala port adds for inputs that no
pinned scenario or test row covers is a Scala addition: `PORTING.md` lists it with its reason,
the local specification states it, and a test asserts it. LIN-1, the filter outside a category
wrapper (CAT-1), lazy values and number text (NUM-2) are the additions of this slice.

This is an Owner decision because it refines the bar for every later status change.
Alternative considered: any difference at all keeps `partial`. Rejected: it would force the
port to drop protections that the Scala runtime needs, such as the escapes of LIN-1.

### NA-1. One pinned scenario has no Scala equivalent (Call)

"Interface is the same on each target" reads the interface file that the MoonBit toolchain
generates for each target. The Scala module has one source tree for the three targets
(`CrossType.Pure`), so the interfaces cannot differ and there is nothing to compare. The local
specification leaves the scenario out and `PORTING.md` lists it.

### EVD-2. One parity suite and two law suites (Call)

`LoggingParityTest` in `modules/logging/src/test` has one group per requirement (`R305` to
`R326`) and one leaf per scenario with the upstream name. Rows of the pinned tests that are not
scenarios go in leaves marked "(pinned test)" or "(pinned source)", and Scala additions in
leaves marked "(Scala only)". The test defines its own loggers (receive only, counting, level
check only), so it uses the public API the way an application does.

`LoggingParityLaws` and `LoggingCombinatorLaws` hold seven `kyo-test-prop` laws. Each compares
the code with a rule written apart from it: level order by list position, the first broken rule of a prefix, a
longest-match search, a fold that renders a template from generated parts, a number that reads
back, the last of a list of category names, and the levels that reach each logger of a fan-out.

`log_events.feature` holds five developer scenarios for the JVM. The frozen `features/tck/`
files do not change. `logging` has no pluggable contract beyond `receive`, so it gets no new
TCK module.

### API-1. Differences in API shape (Call)

All recorded in `PORTING.md`:

| Upstream | Scala | Reason |
| --- | --- | --- |
| Free functions `with_category`, `min_level`, `filter_rules`, `with_property`, `fan_out` | Methods `category`, `minLevel`, `filtered`, `withProperty`, `withProperties` and `Logger.fanOut` | Methods on the trait read in call order. |
| `log`, `enabled_for` | `receive`, `enabledFor` | Scala names. |
| Values are `Json` | `Arg(value)` with a `LogEncoder`, or `LogValue.encode` with a Kyo `Schema` | Typed values. A `LogValue` holds JSON text and display text and cannot change. |
| Values are read at the call | The template is by-name and each `Arg` is read when the write runs, only for an enabled level | Kyo effects are values. A disabled level costs nothing. |
| `error? : Error` on each method | A second form of each method with a leading `Throwable` | A default argument cannot follow `Arg*`. |
| `event.error : Error?` | `Option[LogError]` with `value` and `text` | The text is read one time under the bind guard. |
| `raise FilterError` | `Result[FilterError, CategoryPrefix]` | Typed errors as values. |
| `InvalidCharacter(Char)` | `InvalidCharacter(codePoint: Int)` | A Scala `Char` is one UTF-16 unit. |
| `Show` for `LevelFilter` | `Render[LevelFilter]` | An enum keeps its `toString`. |
| `FilterRules::new`, `from_level`, `off`, `with_rule`, `default_filter` | A case class with `default` and `categories`, and `fromLevel`, `off`, `withRule`, `rules` | Equality by value comes with the case class. |
| `LevelSwitch::new`, `FilterSwitch::new`, `get`, `set` | `LevelSwitch.init`, `FilterSwitch.init`, `get`, `set`, all `< Sync` | State is an effect. |
| `MemoryLogger::new`, `events()` gives a copy | `Logger.memory`, `events`, both `< Sync` | State is an effect. The vector cannot change. |
| `scoped(logger, pairs, body)` | `Logger.scoped(properties)(body)` with the logger from `Env[Logger]`, and `Log.withProperty` | The ambient logger is a Kyo environment value. |
| `to_line()` | `Format.line(event)` | Formatters are apart from the event. |
| Reads give copies of mutable values | Immutable `Vector`, `Property`, `LogValue` | No copy is needed. The three "does not change the event" scenarios assert that a changed copy leaves the event as it was. |

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| An application relies on the receiver's category in nested wrappers. | CAT-1 is marked Owner and named first in the proposal and the pull request. No use in this repository nests categories. |
| A caller reads `LogEvent.error` as text. | The compiler reports each one. The two in this repository are changed. |
| The table of characters that do not print is wrong for some character. | It is used only for the text of `InvalidCharacter`. `QuotedTest` asserts the first and the last character of each range and the characters on each side of it. The table was compared with the MoonBit source by reading. |
| The number layout differs for some value on some target. | The edge values around 0.001 and 10 000 000 are asserted on each target, and a law checks random bit patterns on each run. The one known limit is stated in NUM-2. |
| The owner wants a different rule for `ported`. | PAR-2 is marked Owner and stated in one place in `PORTING.md`. |

## Open Questions

None that change this slice.
