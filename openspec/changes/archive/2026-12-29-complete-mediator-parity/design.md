# Design

## Context

A shipment topic has subscribers one, two and three. Subscriber two fails.
The caller needs the original 2-of-3 position before adding audit, then a nested
report at position one alongside any audit failure at position two.

## Decisions

### Owner — Portable contracts and Scala bindings

Follow Suite ML-2 and the five PORTING rules. Preserve source names and fixtures.
Wasm and WasmGC driver scenarios remain named source-only boundaries.
No owner waiver for observable differences is assumed. Keep any affected status
partial. Shared comparison covers MoonBit JS and Scala JVM only.

### Call — Resolve one handler

Use a typed `Handler[C,Q,R,E]` with `handle(C,Q): Dispatch[E,R]`.
An inline contextual bind selects a given at compile time, then builds an ordinary
sender. A missing or ambiguous given is a compiler error. Existing function
factories stay available. No registry, proxy, scan or reflection. The sender
stores a function, never the context from a call.

### Call — Wrap before extending

`wrapSender` uses the original send as one handler, so new middleware encloses
the old pipeline. `wrapTopic` returns a distinct immutable Topic implementation
holding only the original and new middleware. Both operations delegate to the
original sequential publish until add. On first add, build a normal topic with
that publish in slot one, retain the outer pipeline and append the new slot.
Subsequent adds append. Existing topics never change. Append uses persistent
vectors, first extension takes linear work in outer layers. Sequential and
concurrent delivery cost linear work and space in slots plus handler cost.

### Call — Validate once and expose immutable evidence

Keep the closed MediatorError sum and pattern matching. Restrict raw construction,
preserve factory calls with validated TimeLimit and derived PublishReport, and let
adapters supply one optional error per slot. Derive both count and failures from
one traversal. Use Vector and lift for immutable snapshots and safe access.
`Dispatch[E,R] = R < (Async & Abort[E | MediatorError])` encloses suspension.
Caller interruption remains Kyo interruption. No new synchronous evaluator.

### Call — Public compatibility kit

Extend the reusable mediatorTck contract against a supplied Mediator. Exercise
the two group shapes, error identity, middleware and cancellation with signals,
controlled time, and a JS Promise test on Scala.js. Add compiler checks, generated
laws, and an acceptance journey. Check the unchanged shared report separately.
Record unsupported runtime-only scenarios and differences in PORTING.md.

## Risks

A second aggregate before add or parallelization of the original group would
change error recovery. Test both delivery modes and reuse the original after
extension. Compiler checks cover construction boundaries. No Native Image claim.
