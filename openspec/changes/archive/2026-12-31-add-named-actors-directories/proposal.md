# Proposal

## Why

An application can run anonymous typed actors and composable receive programs today,
but components cannot give actors checked names within an owner scope or share
immutable typed directories of send references without introducing a process-global
registry, dynamic casts, or silent overwrites when two scopes use the same name.
For example, a workspace should start a counter named `counter`, hand a read-only
`Directory[CounterMessage]` to consumers, detect collisions explicitly when two
scopes each run a `worker`, and reuse a name after cleanup while old directories
keep pointing to the closed actor's exact address.

## What Changes

- Add checked, case-sensitive `ActorName` values (1–128 ASCII characters, letter
  first, then letters, digits, `_`, `-`, `.`) with typed rule diagnostics that
  retain the rejected input and offending code point.
- Upgrade `ActorAddress` to a private-constructor, process-unique monotonic
  lifetime identity carrying an optional `ActorName` and diagnostic text
  (`actor#<id>` or `actor#<id>(<name>)`) without granting send or lifecycle
  authority.
- Add explicit `ActorScope` (via `ScopeRuntime.openScope` and `ScopeRuntime.scope`,
  supported on `Actors` and `RuntimeEvents.runtime`) providing atomic per-scope
  name reservation before initialization, `ActorSetup` reverse-order cleanup on
  failed or cancelled startup, release only after cleanup ends, and typed
  `StartError` (`ScopeClosed`, `NameInUse`) while keeping anonymous actors
  available without scope or directory setup.
- Add immutable, exact-address-keyed `Directory[M]` values with `empty`, `of`,
  `add`, `remove`, `union`/`+`, `difference`/`-`, `resolve`, `lookup` returning
  `Lookup[M]` (`Missing`, `Found`, `Ambiguous(NameConflict[M])`), and pure
  value-level operations that never start, stop, cancel, drain, rename, or reparent
  actors.

```mermaid
journey
    title J2.13 Name actors and compose typed directories
    section Name
      j213.name Parse checked case-sensitive actor names: 5: Author
      j213.reserve Reserve a name atomically in an owner scope: 5: Owner
    section Discover
      j213.discover Look up a named actor in a typed directory: 5: Consumer
      j213.compose Combine and subtract directories by exact address: 5: Consumer
      j213.conflict Handle explicit name ambiguity across scopes: 4: Consumer
    section Evolve
      j213.replace Reuse a name after cleanup without redirecting stale refs: 5: Owner
      j213.lifetime Keep directory edits separate from actor ownership: 5: Owner
```

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `actors` gains optional named discovery, checked actor name rules, directory
  isolation, monotonic lifetime addressing, atomic owner-scope name reservation,
  name reuse with stale-reference safety, exact address resolution, immutable
  directory values, directory union/removal/difference laws, explicit name
  conflicts, lifetime preservation across directory operations, and typed Scala
  directory operator forms. The source is
  `moonrockz/moon-lander/openspec/specs/actors/spec.md` (requirements 2–14) at
  `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` as pinned in `PORTING.md`.

## Tracking

Wave J2.13 in moonrockz/moon-lander-scala#37. Mission Control stream
`add-named-actors-directories`, Strict verification.

## Impact

- `moon-lander-actors` and `moon-lander-actors-tck` on JVM, Scala.js, and Scala
  Native. The JVM `acceptance` project exercises the journey with Cucumber-Scala.
  Pure domain types (`ActorName`, `CodePoint`, `Directory`, `Lookup`, `NameConflict`,
  and pure scope-reservation / initialization state machines) stay free of I/O.
  Uses existing Kyo and `moon-lander-core` dependencies; no new Kyo module is
  needed (any future addition must go through `kyo(...)`).
- `RuntimeEvents.runtime` widens to `ActorRuntime & ReceiveRuntime & ScopeRuntime`
  so observed runtimes support named scopes without casts; custom `RuntimeEvents`
  providers will implement `ScopeRuntime`.
- The journey guide (`website/docs/journeys/`), sidebar, roadmap, `CONTEXT.md`,
  `PORTING.md`, and `openspec/port.yaml` will record J2.13 coverage while keeping
  `actors` marked `partial` until remaining base requirements (services, responders,
  destinations, scoped topics, and owner-scope failure semantics) are closed.
- Out of scope are automatic request responders, serialized service actors, typed
  message destinations, scoped pub/sub topics, named service pools in
  `actor-workers` (unblocked for J2.15), changes to the existing actor-local
  sibling failure policy, and edits to the frozen 50-case shared conformance kit.
