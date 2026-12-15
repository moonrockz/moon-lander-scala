# Design

## Context

The [proposal](proposal.md) builds on `Config.resolve`, `Bound[A]` and
`Host.execute`. J1.1 retains declared leaves only. In `Config.scala`, a
table becomes an empty marker. `Environment.scala` and `TomlConfig.scala`
discard boolean and integer payloads. A binder working from those markers
cannot recover a record or distinguish a missing section from a scalar
that replaced it.

## Goals / Non-Goals

Let the record describe the keys once. A developer can supply an explicit
typed default, enforce independent and cross-field rules, and pass a
checked value to a Kyo command. Keep schema derivation separate from I/O.
Support named flat products with scalar fields. Let a developer encode a
record to an immutable value in memory. Leave formatting and persistence
to later adapters. Use the existing public
time-limit parser and the existing single-command lifecycle.

## Decisions

### APP-1. Check settings before starting work (Call)

Use a separate `check` JVM example with `check.toml`, the existing
`--config` flag and `CHECK_` prefix. A separate command keeps the hello
example small and preserves its output. The example opens no socket.

```toml
[server]
port = 8081
min_workers = 8
shutdown_timeout = "1m 30s"
```

The typed defaults are port 8080, one to sixteen workers and 30 seconds.
With this file and `CHECK_SERVER__MAX_WORKERS=12`, print exactly
`Server settings valid` and exit 0. The Kyo observer can report each source,
including the binding default. Assert the actual record through the public
API. The console intentionally omits values. Port 0 and maximum 4 together
give two violations. Fix both and retry. The [binding flow](#binding-flow)
keeps errors out of the command lifetime.

#### Binding flow

```mermaid
flowchart LR
  S[Select and load once] --> R[Resolve inputs]
  R --> D[Overlay typed defaults and decode]
  D --> V[Check all rules]
  V --> C[Run with validated settings]
  R -->|Load error| F[Safe stderr and exit 2]
  D -->|Decode error| F
  V -->|Violations| F
```

### CFG-1. Retain a typed view while resolving (Call)

Use a section request derived from the record, including the parent and
its declared leaves. Reuse the existing source ordering and merge once.
Track section presence, table contributors and winning leaves. A scalar
overwrites the whole table, including its origins. When a later table
replaces a scalar, start fresh. An empty table or one containing only
unrecognized keys is still present. Keep source metadata for such a table.
Ignore null members recursively in JSON objects before merging. This
preserves a lower-priority leaf and its source or leaves the key absent.
Keep paths and origins for undeclared descendants through the last overlay.
Then compute each table's distinct surviving leaf origins in source order,
breaking ties by first occurrence, and discard unrelated payloads.

Add a typed projection alongside the J1.1 kind-only view. Keep
`Config.lookup`, `Config.text`, `Value.Integer`, `Value.Bool` and the existing
`TomlConfig.parse` contract working for legacy callers. Share adapter decoding
and derive the old view from typed input. Never infer an integer from a
kind marker. Use an additive provider interface for typed sections so
existing `ConfigProvider` implementations remain valid.

```scala
enum ConfigValue:
  case Text(value: String)
  case Flag(value: Boolean)
  case Whole(value: Long)
  case Record(fields: Map[String, ConfigValue])

enum Field:
  case Leaf(value: Located[ConfigValue])
  case Unsupported(origin: Origin)
  case Table(sources: Vector[Origin])

enum Section:
  case Absent
  case Incompatible(origin: Origin)
  case Record(fields: Map[KeyPath, Field], sources: Vector[Origin])
```

Preserve TOML integers directly as Long and parse signed decimal environment
text with range checks. For JSON objects use a parser path that sees numeric
tokens before conversion to Double. The existing ujson number tree alone
loses precision. Check the pinned parser's visitor on all targets before
adopting it. Treat invalid JSON as text under R9, and valid fractions or
out-of-range JSON integers as incompatible integer inputs. Preserve JSON
strings as strings, including quoted digits. The conservative exact integer
policy for parent JSON is a Scala choice. Do not claim MoonBit JSON parity
above its verified range.

### API-1. Keep each direction usable on its own (Owner)

Use pure Scala type classes. Reading a section requires only decoders.
Encoding a record requires only encoders. A codec supplies both operations.
These proposed signatures use Kyo `Result` for checked construction.

```scala
trait ConfigDecoder[A]:
  def decode(node: ConfigNode): Result[DecodeError, A]
  def map[B](f: A => B): ConfigDecoder[B]
  def emap[B](f: A => Result[DecodeError, B]): ConfigDecoder[B]

trait ConfigEncoder[A]:
  def encode(value: A): ConfigValue
  def contramap[B](f: B => A): ConfigEncoder[B]

trait ConfigCodec[A] extends ConfigDecoder[A] with ConfigEncoder[A]:
  def imap[B](read: A => B)(write: B => A): ConfigCodec[B]
```

Provide composition once in the library so a user supplies only the
conversion functions. Use `imap` for total, reversible conversions. For a
checked opaque type, pair a fallible decoder with a total encoder.

```scala
// Port.from returns Result[DecodeError, Port] with a safe rule code.
given ConfigDecoder[Port] = ConfigDecoder[Int].emap(Port.from)
given ConfigEncoder[Port] = ConfigEncoder[Int].contramap(_.value)

final case class Endpoint(port: Port) derives ConfigCodec
```

A `ConfigNode` presents a read-only view of a resolved field or an
in-memory `ConfigValue`. Provide `ConfigNode.fromValue` for direct reads
without a fabricated origin. Keep the distinction between an unsupported
input, a missing field and a table in the resolved view. A decoder reports
a relative path and safe reason. Binding attaches the section path and
looks up origins in the original snapshot. A custom decoder can reject a
port during decoding. The check example decodes the raw port as an Int
so it can collect several violations during validation.

### API-2. Share the derivation plan and keep binding separate (Call)

Derive each direction with Scala 3 `Mirror.ProductOf` for flat products
without JVM reflection. Prepare one checked mapping of constructor labels
to keys. Default to exact labels and use explicit aliases for `min_workers`,
`max_workers` and `shutdown_timeout` in the server example. Reject invalid
and duplicate names before use. Cache field positions, keys and the
instances required by the requested direction. A derived codec accepts
a pair of field instances or a single field codec.

Encode text, booleans and signed integers directly. Use unit-bearing text
for time limits, for example `90000ms` for `1m 30s`. Omit a missing optional
time-limit field and decode an absent optional field as None when there
is no typed default. Encode only declared fields of the record. The
result carries no file paths, origins or extra keys from the source.
Traversal is linear in the field count. Only explicit encoding builds
the output record. Binding reads through the node view and uses typed
defaults directly without serializing them.

MoonBit's `pkgs/config/bind.mbt` uses both `ToJson` and `FromJson` for
`bind_or`. Scala uses the prepared product mapping to select a typed
default for a missing field. This preserves override behavior and lets
decode-only applications supply defaults. The in-memory encoder and its
laws are Scala API commitments.

Proposed API shapes, subject to compilation, are

```scala
final case class ServerFields(port: Int, minWorkers: Int, maxWorkers: Int,
                              shutdownTimeout: TimeLimit)
final case class ServerConfig(port: Port, workers: WorkerRange, shutdownTimeout: TimeLimit)

trait Binding[A]:
  def bind(section: Section, default: Option[A]): Result[ConfigError, Bound[A]]

def validate[A, B](input: Bound[A], rules: Rules[A, B]): Result[ConfigError, Bound[B]]
def load(selection: Selection): Bound[ServerConfig] < (Sync & Abort[ConfigError])
```

Prepare the binding with a checked, nonempty section path. Provide a
separate optional entry point that returns no record for an absent section
without a default. An explicit default fills missing fields only after
source resolution. Use the immutable product's own typed fields directly.
A supplied scalar in place of the section is an error, including for an
optional target. Keep an absent optional time limit distinct from a malformed
one. Associate a binding default with a distinct source label
`binding-default` in the bound metadata. The existing defaults source keeps
the label `defaults`. Extend the origin ADT and update exhaustive matches.

### ERR-1. Separate decoding from validation (Call)

Decode in declaration order. Report the first incompatible field with
its full path. Give the winning origin for a scalar and all surviving
leaf origins for a table. A fully overwritten file drops out of the
report. For a missing required member of a present record use the
section path, missing member name and contributing origins. Report an absent required section as unset. Do not invent an
origin for it. Use the existing `ConfigError` ADT for decode and validation
cases so the host's exit mapping stays unchanged.

A decoded `ServerFields` is an input record. Only checked constructors
produce `Port` (1 through 65535) and `WorkerRange` (positive bounds, minimum
at most maximum). Evaluate independent rules in stable order. A reversed
range reports both paths and their individual origins in one violation.
Return a nonempty set of violations in declaration order on failure. On
success give the command a `ServerConfig` and retain the original source
map. No-rule bindings succeed after decoding.

Use closed reason codes and safe templates. Keep raw exceptions, rejected
numbers and time-limit text out of public failures, logs and events.
`TimeLimitError.message` includes input and `UnknownUnit` carries a token.
Project the rule to a safe category before constructing a binding error.
The pinned MoonBit `pkgs/config/from_config.mbt` includes parser details,
so compare the rule and source across languages and test stricter
redaction in Scala.

### TCK-1. Check each claim at its public boundary (Call)

Extend `config-tck` with a typed provider contract across JVM, Scala.js and
Native. Use the existing Gherkin inventory and MoonSpec harness for the
portable cases. Bind actual inputs via MoonBit `bind`, `bind_or`, `bind_with`
and `validated` from the pinned config module. Exercise the upstream
`ir` record, a time limit and rules on explicitly supplied fields. Compare
normalized public observations including paths, origins and failure classes.
Do not assume `validated` can recover bind-default provenance from the
source snapshot. Keep that check Scala-specific.

Add a reusable Scala `config-tck` contract for R16–R18. Exercise each
direction with independent fixtures so matching mistakes in two directions
cannot cancel out. Compile examples with just one direction available.
For every generated supported value `a`, check that decoding
`ConfigNode.fromValue(codec.encode(a))` yields success with `a`.
Include opaque types, aliases, optional fields and integer boundaries.
Compare decoded values for normalized time limits. Keep Scala derivation
and encoding checks separate from the shared MoonSpec cases.

Keep process status, exact stderr safety, trace order, derivation and
lossless large JSON numbers in Scala tests. Emit no source or lifetime
events on binding failure. Before injecting fixture overrides, strip
inherited `CHECK_` names case-insensitively in the child environment along
with the existing hello and trace cleanup. The existing hello cases remain
mandatory.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Default hides a malformed parent | Keep the section state separately from its leaves and test scalar replacement. |
| Numeric precision differs across targets | Check the integer token path before adopting it, including 2^53 + 1, bounds and fractional tokens. |
| Two views disagree | Derive both from one decoded snapshot and rerun the 14 existing shared cases. |
| An application rule exposes input | Test sentinel values at the typed error, stderr and observer boundaries. |

## Migration Plan

Keep the existing API entry points. Document new cases of public enums
for downstream exhaustive matches. Maintain the partial parity entries.
The separate settings example and its typed provider can be removed
together without a configuration file migration.
