---
sidebar_position: 14
---

# Distinguish mediator exits (J2.6)

You publish an order. Subscriber one fails and subscriber two is waiting.
If the caller cancels now, should subscriber three run? Should the caller
receive an aggregate of the errors collected so far?

**Neither happens.** In the shared `cancel-publish` example, the first
failure precedes entry into the second subscriber. The caller cancels only
after that entry. The trace ends with handler cleanup followed by middleware
cleanup. The caller observes cancellation.

| What ends the operation? | What the caller can observe | Example |
| --- | --- | --- |
| A single subscriber runs out of time | The next subscriber runs. The aggregate retains position 1 and the original 50 ms limit. | `local-limit` |
| The enclosing send runs out of time | The handler stops, cleanup runs once and the error retains the 50 ms limit. | `call-limit` |
| The caller interrupts a send | The handler stops, cleanup runs once and the success hook is skipped. | `cancel-send` |
| The caller interrupts ordered publication | Later subscribers stay unstarted. Cancellation takes precedence over earlier failures. | `cancel-publish` |

## Reproduce the observation

From a clean checkout run `mise run tck:compare`. Find `@case.j2.cancel-publish`
in both reports under `target/tck/`. The reports contain the ID, title and
outcome. The [suite feature](https://github.com/moonrockz/moon-lander-suite/blob/d55936432beeacdf5d67e75aaa917d6f35f085a6/conformance/kit/messaging.feature)
contains the expected trace. Both runners check it independently. The Scala
binding uses a promise to establish entry. For deadlines the Scala TCK
advances virtual time to 49 ms, checks that work remains pending, then
advances 1 ms. MoonSpec JS checks the reported limit using its runtime
clock. The pair makes no assertion about elapsed wall time.

Two more examples test composition. In `nested` the outer layer enters first
and transforms the reply last. In `immediate` the topic middleware observes
a single report for positions 1 and 3 after all three subscribers run. Its
public message contains neither the event nor the private failure reason.
Recovery completes the publication.

## Read the evidence

The rows below follow the headings in the pinned MoonBit specifications.
Shared IDs omit `@case.j2.` and cover MoonBit JS and Scala JVM. Local R69–75
and R256 checks refer to the public `MediatorContract` on JVM, Scala.js and
Scala Native. Construction checks live in `MediatorUnitTest`. `MiddlewareLaws`
and `PublishLaws` test generated layer orders and failure positions.
[Run the complete comparison](messaging-parity.md) for the other J2 capabilities.

### [mediator](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/mediator/spec.md)

| Pinned requirement | Evidence and limits |
| --- | --- |
| Typed sender registration | Local R69 rejects incompatible request and reply types at compile time. |
| Send gives the one handler reply | Shared `reply` observes one call and its reply. R69 checks sender isolation. |
| Handler errors pass through send | Local R69 preserves a typed application failure through middleware. |
| Publish calls each handler in order | Shared `immediate` records 1, 2, 3 despite two failures. |
| Middleware wraps send and publish | Shared `nested`, `reject` and `immediate` exercise transformation, bypass and recovery. |
| Middleware order is fixed | Shared `nested` and local R255 check first-attached outermost order. |
| The context value passes unchanged | Shared `nested` checks the context value. R70 uses the same trace object through suspension. |
| Same behavior on all targets | Local nonempty TCK runs cover the three Scala targets. No paired Wasm evidence. |
| No runtime handler lookup | Source inspection of `Mediator.sender` shows direct typed binding. No scan, registry or proxy is needed. |
| A publish runs every handler and reports every failure | Shared `immediate` checks both failures. Local R71–72 check original causes. |
| The publish failure text holds no event values | Shared `immediate` checks the entire message. Local R72 also checks generated failures. |
| Topic middleware gets the combined publish error | Shared `immediate` checks one middleware recovery. R70 checks whole-topic wrapping. |
| Mediator errors are valid by construction | R512 uses private enum constructors and public factories. A timeout requires a validated TimeLimit and an aggregate requires a derived report. BindingTest checks raw construction fails. |
| Publish failure reports cannot change | Local R72 checks immutable Vector positions and safe indexed access. The upstream array-copy interface differs. |

### [mediator-async](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/mediator-async/spec.md)

| Pinned requirement | Evidence and limits |
| --- | --- |
| Typed async sender registration | Scala binds suspended and immediate handlers with one typed sender. Local R69 and R73 exercise both. |
| Async send passes a handler error out unchanged | Local R69 and R74 preserve the failure object through a deadline and cleanup. R515 also waits before raising the original error. |
| Sequential publish runs every handler and reports every failure | Shared `publish` checks delivery and failure order. R73 waits for the previous subscriber. |
| Concurrent publish runs every handler at the same time | Shared `concurrent` checks overlap and ordered failure reports. Scala permits variable start order only for concurrent delivery. R516 checks sequential delivery in registration order. |
| No publish returns before its handlers end | Local R73 holds the last successful handler behind a gate. Cancellation tests await cleanup separately. |
| Caller cancellation stops the call and passes out unchanged | Shared `cancel-send` and `cancel-publish` check interruption. R74 also interrupts concurrent delivery locally. |
| A timeout inside a handler is an ordinary failure | Shared `local-limit` and R256 exercise a real inner deadline and continuation to the next slot. |
| The timeout middleware ends a slow call | Shared `call-limit` checks the error and cleanup. Local R75 checks the boundary and topic expiry. |
| Async middleware wraps send and publish | Local R70 and R73 enclose a suspended request and both delivery modes. |
| The finally hook runs on every outcome | Shared `call-limit` and both cancellation cases check cleanup. Local R74 covers success, failure and a defective hook. |
| The context value passes unchanged | Local R69–70 observe one shared trace before and after suspension. Retention after return is unmeasured. |
| Core senders and topics work as async ones | Local R71 and R73 compose an existing publish as one slot. A single Scala dispatch type serves both modes. |
| Same async behavior on wasm, js and native | Local JVM, JS and Native tests do not establish Wasm or WasmGC behavior. |
| Core wrapping uses a typed alternative | R527 preserves the original failure until add and then nests it at position one. |
| Event-loop-free embedded async composition | MoonBit-only embedded Wasm host. No equivalent Scala target. |
| Real asynchronous completion remains enclosed | R529 checks a real JavaScript Promise on Scala.js and suspended failure, cancellation and expiry on all three targets. |
| Timeout and topic operations run on wasm-gc without an event loop | MoonBit-only WasmGC host. No Scala claim for event-loop-free execution. |
| Timeout and topic operations wait under a driver on wasm-gc | MoonBit-only WasmGC driver. No Scala claim for driver-backed execution. |

[J2.7](mediator-composition.md) documents the two accepted differences for
concurrent starts and external interruption. It also shows how to receive a
cleanup error through cooperative cancellation. Explicit wiring in MoonBit and typed
composition in Scala are implementation choices. The portable rule is to
resolve a typed handler before dispatch. Compile-time generation can preserve
that rule. These checks provide no GraalVM Native Image or performance result.
