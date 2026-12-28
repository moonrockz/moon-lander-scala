# Design

## Context

`TimeLimit` in `moon-lander-core` is an `opaque type TimeLimit = Int` with smart constructors
that return `Result[TimeLimitError, TimeLimit]`. Its parser follows the pinned upstream
`pkgs/core/time_limit.mbt` step for step: shape, then unit order, then value, with the same
`Int64` arithmetic and the same limits of 7 fraction digits and 10 whole digits. A comparison of
the two sources and of the 28 upstream tests found three observable differences and one gap in
the evidence. See [proposal.md](proposal.md) for the motivation.

| Topic | Pinned upstream | Scala today |
| --- | --- | --- |
| Whitespace that is not a space | Unicode `White_Space` (`Char::is_whitespace`) | `Char.isWhitespace`, the Java set |
| Message text | Ten fixed reasons, input and unit escaped | Five reasons worded differently, nothing escaped |
| Comparison | `<`, `<=`, `>`, `>=` on the type | `Ordering[TimeLimit]` only |
| Evidence | 28 tests | 4 of 25 scenarios asserted in full |

## Goals / Non-Goals

**Goals:**

- Every pinned scenario has a Scala test with the upstream fixture values on three targets.
- The three observable differences go away.
- `ported` has one written meaning that the next six capabilities can use.

**Non-Goals:**

- No change to the parser's algorithm, to `ofMillis`/`ofSeconds`/`fromKyo`, or to the opaque
  representation.
- No change to configuration binding errors.

## Decisions

The worked example is a developer who parses `10` and a non-breaking space and `s`, copied
from a document, and then reads the error.

### PAR-1. What `ported` means (Owner)

No capability is `ported` yet, so the manifest has no rule for the word. This change proposes
the rule and applies it to `time-limits` first. A capability is `ported` when all five hold:

1. **Coverage.** The local specification has a requirement for each requirement of the pinned
   source specification and a scenario for each source scenario, with the source scenario name
   kept.
2. **Proof.** A named Scala test asserts each scenario through the public API, with the source
   fixture values where the source gives them. The rows of the pinned source tests for the
   capability are asserted too, because they hold cases the source scenarios leave out.
3. **Every target has run.** The tests have passed on every target the module supports, and
   `PORTING.md` says where each target ran. A target that only compiled does not count.
4. **No silent difference.** `PORTING.md` lists each scenario that has no Scala equivalent
   (MoonBit toolchain or runtime only) and each difference in API shape, with the reason. A
   difference in observable behavior keeps the capability `partial` unless the owner accepts it
   in writing in `PORTING.md`.
5. **Shared kit apart.** The shared conformance kit is upstream evidence with its own score.
   A capability can be `ported` with no shared case, and a shared case does not make it `ported`.

This is an Owner decision because it sets the bar for every later status change. The
alternative, waiting for shared-kit cases for every scenario, would make `ported` depend on
upstream work that this repository cannot do, since Moon-Lander owns the kit.

For this change, rule 3 means the manifest changes last. Scala Native does not link on the
Windows ARM64 development machine, and a default pull request runs the Linux JVM slice only. The
pull request therefore carries the `ci:js` and `ci:native` labels, and the status moves to
`ported` in a commit that follows a green run of both slices.

The differences in API shape for `time-limits`, all recorded in `PORTING.md`:

| Upstream | Scala | Reason |
| --- | --- | --- |
| `millis(Int32)`, `seconds(Int32)` | `ofMillis(Long)`, `ofSeconds(Long)` | Accepts a wider count and rejects it with the same rules. A caller never truncates before the check. |
| `to_millis()` for `moonbitlang/core/async` | `millis`, `toKyoDuration`, `fromKyo` | Kyo `Duration` is the timeout type of the Scala runtime. `fromKyo` reports its input in `ns`, which is not a parse unit. |
| `Show` gives the canonical text | `canonical`, `Render[TimeLimit]` | An opaque type cannot override `toString` (TXT-2). |
| `raise TimeLimitError` | `Result[TimeLimitError, TimeLimit]` | Typed errors as values, per `CODING_STANDARDS.md`. |
| `TimeLimitError` made by the constructors | `final case class`, public | A plain record. Making one cannot make an invalid `TimeLimit`. |

### TXT-1. Whitespace is the Unicode `White_Space` set (Call)

The parser rejects any character with the `White_Space` property other than U+0020 before it
reads the shape. The set is fixed in the Unicode standard: U+0009 to U+000D, U+0020, U+0085,
U+00A0, U+1680, U+2000 to U+200A, U+2028, U+2029, U+202F, U+205F and U+3000. A private total
predicate holds the set, so the three targets cannot differ and no platform table is read.

```scala
private def isWhiteSpace(c: Char): Boolean =
  (c >= '\u0009' && c <= '\u000D') || c == ' ' || c == '\u0085' || c == '\u00A0' ||
    c == '\u1680' || (c >= '\u2000' && c <= '\u200A') || c == '\u2028' || c == '\u2029' ||
    c == '\u202F' || c == '\u205F' || c == '\u3000'
```

In the example, `10\u00A0s` now fails with `UnexpectedSpace`, as upstream does, in place of
`UnknownUnit("\u00A0s")`. Alternative considered: keep `Char.isWhitespace` and record the
difference. Rejected, because the message "the unit is not known" sends the operator to the
wrong fix. All the characters are in the Basic Multilingual Plane, so a scan by UTF-16 unit
finds the same characters as upstream's scan by code point.

### MSG-1. Messages use the pinned text and escape the input (Call)

`TimeLimitError.message` returns `Invalid time limit <input>: <reason>` with the ten reasons of
`time_limit.mbt` lines 52 to 66, word for word:

| Rule | Reason |
| --- | --- |
| `Empty` | `the text is empty` |
| `UnexpectedSpace` | `use at most one space, and only between a number and its unit or between parts` |
| `NotANumber` | `each part must start with a number such as 10 or 1.5` |
| `MissingUnit` | `each number needs a unit, such as ms, s, m or h` |
| `UnknownUnit(unit)` | `the unit <unit> is not known; use ms, s, m or h, or millisecond(s), second(s), minute(s) or hour(s)` |
| `UnitsOutOfOrder` | `the parts must go from the largest unit to the smallest` |
| `RepeatedUnit` | `each unit can occur only one time` |
| `NotWholeMilliseconds` | `each part must be a whole number of milliseconds` |
| `NotPositive` | `the value must be greater than zero` |
| `AboveLargest` | `the value must not be more than 2147483647 milliseconds (596h31m23s647ms)` |

The input and the unit of `UnknownUnit` go through one private escape function with the rules
of MoonBit `String::escape`: wrap in double quotes; `"` and `\` get a backslash; newline,
carriage return, backspace and tab become `\n`, `\r`, `\b` and `\t`; any other character below
U+0020 becomes `\u{hh}` with two lower-case hex digits. A character from U+007F upward stays as
it is, as upstream leaves it. `TimeLimitError` stays a `final case class(input, rule)`, so
callers that match on the rule do not change.

The upstream tests pin three of the ten messages and no escape. The other seven reasons and the
escape rule come from the upstream source at the pin.

Alternative considered: keep the Scala wording. Rejected: the wording is part of what a user
sees across the two implementations, and an unescaped input can put a character below U+0020
in a terminal. Configuration binding keeps its own shorter text (see proposal, Out of Scope).

### CMP-1. Comparison operators as extension methods (Call)

`TimeLimit` gets `<`, `<=`, `>` and `>=` as `inline` extension methods on the opaque type. Inside
the companion a `TimeLimit` is an `Int`, so each body is the `Int` operator and cannot call
itself. They compile to `Int` comparisons with no allocation. `Ordering[TimeLimit]` stays for
collections and for `compare`. Alternative considered: ask callers to import `Ordering.Implicits`. Rejected as
poor ergonomics for a value used in deadline arithmetic.

### TXT-2. `canonical` is the text form, with a `Render` instance (Call)

Upstream implements `Show`, so `to_string` gives the canonical text. A Scala opaque type cannot
override `toString`, and `TimeLimit` stays opaque for zero allocation. The text form remains the
`canonical` extension method. A `given kyo.Render[TimeLimit]` gives the same text to Kyo's
rendering. This is a difference in API shape only and goes in `PORTING.md`. Alternative
considered: a `final case class` with `toString`. Rejected: it allocates and changes equality
for every current caller.

### EVD-1. One parity suite, named by requirement and scenario (Call)

`TimeLimitParityTest` in `modules/core/src/test` has one group per requirement (`R300` to
`R304`) and one leaf per scenario with the upstream name, so a reader can match the spec, the
test report and the upstream spec by heading. Fixture rows from the upstream tests that are not
scenarios go in extra leaves of the same group. `CoreTypesLaws` gains five laws: the order
agrees with the millisecond count; a descending compound text parses to the sum of its parts;
`parse` is total and its error holds the input; any text with a non-space `White_Space`
character fails with `UnexpectedSpace`; a message never holds a character below U+0020 and its
quoted part decodes back to the input. `time-limits` has no pluggable contract, so it gets no TCK module. A new
JVM feature, `time_limit_text.feature`, tagged `@j1`, holds the developer scenarios. The frozen
`features/tck/` files do not change.

The operators cannot fail a test before they exist, because a missing `<` is a compile error.
The suite is written first with every leaf except the comparison, and the comparison leaf is
added with the operators.

### NUM-1. Requirement numbers start at R300 (Call)

Open branches hold R110 to R119 and R250 to R253. The campaign takes R300 upward. R3 to R5
stay, because the frozen shared cases carry those tags.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| A caller depends on the old message text. | No test or source in the repository reads `TimeLimitError.message`. The change is noted as a behavior change in the proposal and the pull request. |
| A 200 000-digit input is slow or overflows the stack on Scala.js or Scala Native. | Scanning is `@tailrec` and linear. The suite parses the upstream 5 000-digit and 200 000-digit inputs on all three targets. |
| The owner wants a stricter or looser rule for `ported`. | PAR-1 is marked Owner and stated in one place in `PORTING.md`. Changing it changes a status word, not code. |

## Open Questions

None that change this slice.
