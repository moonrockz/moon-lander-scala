# Write a time limit

A `TimeLimit` is a whole number of milliseconds from 1 to 2 147 483 647,
about 24.8 days. Use it for a timeout, a shutdown budget or a deadline. This
is journey J1.13. The Scala type accepts and rejects the same text as
Moon-Lander for MoonBit, with the same rule and the same message.

## Make a limit in code

Each constructor returns a `kyo.Result`, so an invalid count is a value to
handle, not an exception.

```scala
import kyo.Result
import moonrockz.lander.core.{TimeLimit, TimeLimitError, TimeLimitRule}

val shutdown = TimeLimit.ofSeconds(30)
assert(shutdown.map(_.millis) == Result.succeed(30000))

assert(TimeLimit.ofMillis(0) == Result.fail(TimeLimitError("0ms", TimeLimitRule.NotPositive)))
```

A limit converts to a Kyo `Duration` with `toKyoDuration` and back with
`TimeLimit.fromKyo`. Limits compare with `<`, `<=`, `>` and `>=`, and an
`Ordering[TimeLimit]` is available for collections.

```scala
for
  short <- TimeLimit.parse("1.5s")
  long <- TimeLimit.ofSeconds(2)
yield assert(short < long)
```

## Write a limit as text

`TimeLimit.parse` reads one or more parts. A part is a decimal number, an
optional space and a unit. Parts go from the largest unit to the smallest,
with an optional space between them.

| Text | Milliseconds |
| --- | --- |
| `9ms`, `9 ms` | 9 |
| `10 seconds` | 10 000 |
| `1.5s` | 1 500 |
| `0.25 hours` | 900 000 |
| `2m30s` | 150 000 |
| `1h 2m 3s 4ms` | 3 723 004 |

The units are `ms`, `s`, `m` and `h`, and the lower-case words
`millisecond`, `second`, `minute` and `hour`, each also with a final `s`.

The `canonical` method gives the text form with short units, no spaces and
no zero parts: `1s500ms` for 1 500 milliseconds. Parsing that text gives an
equal limit. `Render[TimeLimit]` gives the same text to Kyo.

## Read a rejection

A failed parse holds the input and one case of `TimeLimitRule`. Match on the
rule in code. Show `message` to a person.

```scala
val error = TimeLimit.parse("30d")
assert(error == Result.fail(TimeLimitError("30d", TimeLimitRule.UnknownUnit("d"))))
// Invalid time limit "30d": the unit "d" is not known; use ms, s, m or h,
// or millisecond(s), second(s), minute(s) or hour(s)
```

| Rule | Example | Reason in the message |
| --- | --- | --- |
| `Empty` | empty text | the text is empty |
| `UnexpectedSpace` | `10  s`, `10s` and a newline | use at most one space, and only between a number and its unit or between parts |
| `NotANumber` | `-1s`, `.5s` | each part must start with a number such as 10 or 1.5 |
| `MissingUnit` | `5000` | each number needs a unit, such as ms, s, m or h |
| `UnknownUnit` | `10 secs`, `10 Seconds` | the unit "secs" is not known; use ms, s, m or h, or millisecond(s), second(s), minute(s) or hour(s) |
| `UnitsOutOfOrder` | `30s 1m` | the parts must go from the largest unit to the smallest |
| `RepeatedUnit` | `1m 1m` | each unit can occur only one time |
| `NotWholeMilliseconds` | `0.5ms`, `1.0005s` | each part must be a whole number of milliseconds |
| `NotPositive` | `0s` | the value must be greater than zero |
| `AboveLargest` | `597h` | the value must not be more than 2147483647 milliseconds (596h31m23s647ms) |

The parser checks the shape of every part first, then the order of the
units, then the value. So `30s 1x` reports the unknown unit `x`, and
`0.5ms 1s` reports the order.

Any whitespace other than one plain space is `UnexpectedSpace`. That
includes a tab, a newline and a non-breaking space (U+00A0), which often
arrives when text is copied from a document. The message puts the input in
double quotes and escapes `"`, `\` and each character below U+0020, as
Moon-Lander does. Other characters, such as U+0085 or U+2028, appear as they
are.

Configuration binding reports a shorter text that names the rule and the
source but never the value, for example
`server.shutdown_timeout: invalid time limit: unknown unit [environment CHECK_SERVER__SHUTDOWN_TIMEOUT]`.
See [Check typed server settings](check.md).

## Parity with Moon-Lander

`time-limits` is the first capability with every requirement of the
[pinned specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/time-limits/spec.md)
covered: 5 requirements and 25 scenarios, plus each row of the 28 upstream
tests. `TimeLimitParityTest` names each test after the upstream scenario.
`CoreTypesLaws` adds generated checks for round trips, ordering, compound
texts, whitespace and message escaping. Both suites are portable sources for
the JVM, Scala.js and Scala Native, and each target reports the same 56
tests in `core`. `PORTING.md` names the CI run. `openspec/port.yaml` marks
`time-limits` as `ported`.

The API differs in shape only. Constructors return `Result` and take a
`Long`, so a wide count is checked before it is narrowed. The text form is
`canonical`, because an opaque type cannot override `toString`. See
[PORTING.md](https://github.com/moonrockz/moon-lander-scala/blob/main/PORTING.md)
for the full list and for what `ported` means in this repository.
