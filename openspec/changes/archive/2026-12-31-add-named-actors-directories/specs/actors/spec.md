# actors Specification Delta

## ADDED Requirements

### Requirement: R590 Optional named discovery

When an application starts a message or receive actor inside an `ActorScope`, it SHALL be able to supply an optional checked `ActorName` and collect typed `ActorRef[M]` values in immutable `Directory[M]` values without dynamic casts. Anonymous actors SHALL remain available through `ActorRuntime` and `ReceiveRuntime` without directory or scope setup. `RuntimeEvents.runtime` SHALL also open actor scopes and emit lifecycle events for named addresses.

#### Scenario: @j213.discover @R590 Discover a named actor

- **WHEN** a counter actor starts as `counter`, its reference is placed in `Directory.of(counter.ref)`, and another component looks up `counter`
- **THEN** lookup yields `Lookup.Found` with a counter reference that accepts `Increment` messages without exposing actor state or lifecycle control

#### Scenario: @j213.discover @R590 Wrong discovery protocol

- **WHEN** consumer code uses the result of a `Directory[CounterMessage]` lookup as an `ActorRef` for an unrelated protocol
- **THEN** the compiler rejects the consumer

#### Scenario: @j213.discover @R590 Observed named actor lifecycle

- **WHEN** a subscriber attaches to `RuntimeEvents` before a counter starts as `counter` inside `events.runtime.scope` and closes normally
- **THEN** the subscriber observes one `Started` followed by one `Ended(Completed)` for `counter.address` with `address.name == Some(counter)`

### Requirement: R591 Actor name rules

When parsing an actor name, `ActorName.parse` SHALL accept only 1 to 128 ASCII characters starting with an ASCII letter followed by ASCII letters, digits, `_`, `-`, or `.`. Names SHALL be case sensitive without trimming or normalization. Invalid inputs SHALL fail with `InvalidActorName` holding the input and the first broken `NameRule` (`Empty`, `TooLong`, `FirstNotLetter`, `InvalidCharacter`). Public construction MUST NOT bypass `ActorName.parse` or fabricate invalid diagnostics.

#### Scenario: @j213.name @R591 Valid names and boundaries

- **WHEN** a caller parses `"a"`, `"worker-17"`, `"counter.total"`, `"Snake_case"`, and a string of 128 ASCII letters
- **THEN** all parses succeed and preserve their exact input spelling

#### Scenario: @j213.name @R591 Invalid names

- **WHEN** a caller parses `""`, `"9counter"`, `"counter/total"`, `"zähler"`, `"two words"`, a 129-character string of ASCII letters, a 129-character string starting with `'9'`, and a name containing a supplementary Unicode code point
- **THEN** each parse fails with its exact input and typed rule (`Empty`, `FirstNotLetter('9')`, `InvalidCharacter('/')`, `InvalidCharacter('ä')`, `InvalidCharacter(' ')`, `TooLong`, `TooLong`, and `InvalidCharacter` with the supplementary code point), and fabricated `InvalidActorName` or `InvalidCodePoint` construction fails to compile

#### Scenario: @j213.name @R591 Case-sensitive lookup

- **WHEN** `Counter` is registered in a directory and a caller looks up `counter`
- **THEN** the lookup returns `Lookup.Missing()` unless `counter` has its own registration, and one owner scope can reserve `Counter` and `counter` concurrently

### Requirement: R592 Directory isolation

When looking up or resolving entries, a `Directory[M]` SHALL inspect only the references supplied to its constructors and value operations. Lookup MUST NOT search parent scopes, sibling scopes, or any process-global registry. References from separate scopes SHALL be combinable when their protocol `M` agrees. Directory membership MUST NOT confer actor ownership or lifecycle control.

#### Scenario: @j213.discover @R592 Same name in separate directories

- **WHEN** two separate actor scopes each start an actor named `worker` and each reference is placed in a separate directory
- **THEN** each directory's lookup finds only the actor explicitly included in that directory

### Requirement: R593 Actor lifetime addressing

Every actor SHALL receive an opaque, immutable, process-unique `ActorAddress` carrying its optional `ActorName`. Handles (`Actor`, `ReceiveActor`) and references (`ActorRef`) SHALL expose that address, and copies SHALL compare equal. Distinct actors, including replacements and same-order actors in separate scopes, SHALL have distinct addresses. `ActorAddress` SHALL have no public or subpackage constructor, authority, or inverse parser, and its text SHALL be diagnostic.

#### Scenario: @j213.discover @R593 Anonymous actor identity

- **WHEN** an anonymous actor exposes an owner handle and several copied send references
- **THEN** all addresses compare equal with `name == None` and diagnostic text `actor#<id>`, and direct `ActorAddress` construction fails to compile from both consumer and TCK packages

#### Scenario: @j213.discover @R593 Distinct scopes

- **WHEN** separate actor scopes start actors with identical names and identical local creation order
- **THEN** their addresses differ and each address carries `Some(name)` and diagnostic text `actor#<id>(<name>)`

### Requirement: R594 Atomic name reservation

When starting a named actor in an `ActorScope`, the scope SHALL reserve the name and launch ownership atomically before initialization runs. A duplicate name in the same live scope SHALL fail with `StartError.NameInUse(name)` without running its initializer, even across protocols, and a closed scope SHALL fail with `StartError.ScopeClosed`. A handle SHALL be returned only after startup succeeds. Failed or cancelled startup SHALL run cleanup once and release the reservation before returning.

#### Scenario: @j213.reserve @R594 Concurrent duplicate starts

- **WHEN** two creators concurrently start a `startWith` actor under the same name in one live `ActorScope`
- **THEN** only one initializer runs and the other creator fails with `StartError.NameInUse(name)`

#### Scenario: @j213.reserve @R594 Initialization still running

- **WHEN** an actor has reserved a name in an `ActorScope` while its initializer is still suspended
- **THEN** startup has not returned a usable handle and another start under that name in the same scope — including with a different message protocol — fails with `StartError.NameInUse(name)` without running its initializer

#### Scenario: @j213.reserve @R594 Failed initialization

- **WHEN** a named initializer acquires resources via `ActorSetup.acquireRelease` or registers `ActorSetup.onStop` cleanup and either fails with an application error or is cancelled via `PendingStart.cancel`
- **THEN** no usable handle is returned, no `Started` or `Ended` event is emitted, registered cleanup runs once in reverse order (without skipping remaining steps if one cleanup fails) before the error or `PendingStart.cancel` returns, and a subsequent start under the same name in the same live scope succeeds immediately

#### Scenario: @j213.reserve @R594 Escaped actor scope

- **WHEN** a caller retains an `ActorScope` handle after its enclosing scope exits and attempts to start an actor
- **THEN** the start fails immediately with `StartError.ScopeClosed` without running any initializer

### Requirement: R595 Name reuse and stale references

When a named actor closes, drains, fails, or is cancelled, its owner scope SHALL keep the name reserved until processing, cleanup, and terminal publication finish. Release SHALL drop only its own address's reservation before joiners wake while keeping scope exit waiting until terminal publication completes. A later actor in the same live scope SHALL be able to reuse the name with a fresh address. Old references MUST stay bound to the old actor, and existing directories SHALL keep their members.

#### Scenario: @j213.replace @R595 Replacement with the same name

- **WHEN** actor A ends and actor B starts under the same owner-scope name
- **THEN** their addresses differ, an old directory still finds closed actor A, and a directory made by removing A and adding B finds B

#### Scenario: @j213.replace @R595 Closing actor still owns resources

- **WHEN** a named actor closes while its async cleanup waits on a resource gate
- **THEN** another start under that name in the same scope fails with `StartError.NameInUse(name)` and existing directory membership does not change until cleanup ends, terminal completion is published, and join completes

### Requirement: R596 Exact address resolution

When resolving an address, `Directory.resolve(address)` SHALL return `Some(ref)` only for the exact member with that address, including a closed member, and `None` for any absent address. `lookup` and `resolve` SHALL inspect only structural directory membership without polling actor liveness. A directory SHALL remain usable after its members' owner scopes exit, and sending to a closed member SHALL follow ordinary closed-actor admission rules.

#### Scenario: @j213.replace @R596 Resolve an old address after reuse

- **WHEN** actor B replaces actor A under the same name and a caller resolves A's address in an old directory
- **THEN** resolution returns A's closed reference and never B, while a directory containing only B returns `None` for A's address

#### Scenario: @j213.replace @R596 Close after lookup

- **WHEN** a caller gets a reference from `Directory.lookup` and its actor then closes before a send
- **THEN** `trySend` reports `Admission.Closed` and `send` fails with `ActorError.Closed`

#### Scenario: @j213.lifetime @R596 Escaped directory

- **WHEN** a saved directory is used after its members' owner scopes exit
- **THEN** `lookup` and `resolve` still identify its members and sends to those members report closed

### Requirement: R597 Immutable directory values

A `Directory[M]` SHALL be an immutable finite set of typed send references keyed by `ActorAddress` with `Directory.empty[M]` and `Directory.of(ref)` constructors, accepting both named and anonymous references. `add`, `remove`, `union` (`+`), and `difference` (`-`) SHALL return new values without mutating their inputs. Public APIs MUST NOT expose mutable collections for directory membership.

#### Scenario: @j213.compose @R597 Preserve an earlier directory

- **WHEN** a caller adds B to a directory containing only A and removes A from the result
- **THEN** the original still contains only A, the intermediate contains A and B, and the final value contains only B

#### Scenario: @j213.compose @R597 Anonymous member

- **WHEN** an anonymous actor reference is added to `Directory.empty`
- **THEN** `resolve(ref.address)` returns that reference in the new directory even though it has no name

### Requirement: R598 Directory union laws

`Directory.union` (`+`) SHALL be total, associative, commutative, and idempotent under exact-address membership equality, with `Directory.empty` as its left and right identity. Combining duplicate copies of the same actor reference SHALL yield one member without creating name ambiguity. Enumeration order SHALL NOT affect directory equality. Combining directories of different protocol types SHALL fail at compile time.

#### Scenario: @j213.compose @R598 Composition laws

- **WHEN** directories A, B, and C with overlapping member sets are combined
- **THEN** `empty + A == A`, `A + empty == A`, `A + B == B + A`, `(A + B) + C == A + (B + C)`, and `A + A == A`

#### Scenario: @j213.compose @R598 Same reference through both inputs

- **WHEN** two directories contain copies of the same named actor reference and are combined
- **THEN** the result has size 1 for that address and `lookup` yields `Lookup.Found` with no ambiguity

#### Scenario: @j213.compose @R598 Different protocol union

- **WHEN** consumer code combines a `Directory[CounterMessage]` with a directory for an unrelated message protocol
- **THEN** the compiler rejects the combination

### Requirement: R599 Directory reference removal

`Directory.add(ref)` SHALL equal `union(Directory.of(ref))`. `Directory.remove(ref)` SHALL exclude only that exact actor address, leaving other actors with the same name intact. `Directory.difference` (`-`) SHALL exclude all addresses present in the right-hand directory and distribute over union (`(A + B) - C == (A - C) + (B - C)`). Removing an absent reference SHALL leave membership unchanged, and repeated addition or removal of the same reference SHALL be idempotent.

#### Scenario: @j213.replace @R599 Remove an old lifetime

- **WHEN** a directory contains both an old actor and its same-named replacement and the old reference is removed
- **THEN** only the replacement remains under that name and `lookup` yields `Lookup.Found` for the replacement

#### Scenario: @j213.compose @R599 Repeated and absent removal

- **WHEN** a reference is removed twice or an absent reference is removed from a directory
- **THEN** no error occurs and membership is unchanged

#### Scenario: @j213.compose @R599 Directory difference

- **WHEN** A contains actors one and two, and B contains actors two and three
- **THEN** `A - B == Directory.of(one)`, `A - empty == A`, and `A - A == empty`

### Requirement: R600 Explicit directory name conflicts

When looking up a name, `Directory.lookup(name)` SHALL return `Lookup.Missing()`, `Lookup.Found(ref)`, or `Lookup.Ambiguous(conflict)` holding all distinct matching members. Union SHALL preserve distinct actors that share a name and MUST NOT pick a winner by merge order or actor liveness. `NameConflict[M]` SHALL be immutable, constructible only through checked derivation with at least two distinct matching references, and not directly constructible outside its companion.

#### Scenario: @j213.conflict @R600 Same name from separate scopes

- **WHEN** two scopes each start an actor named `worker` and their singleton directories are combined in either order
- **THEN** both combinations compare equal, `lookup(worker)` returns `Lookup.Ambiguous` containing both distinct addresses, `resolve` finds each member individually, and direct `NameConflict` construction fails to compile from both consumer and TCK packages

#### Scenario: @j213.conflict @R600 Remove a conflict member

- **WHEN** a two-member name conflict exists in a directory and one of those references is removed
- **THEN** `lookup` on the resulting directory returns `Lookup.Found` for the remaining reference without ambiguity

### Requirement: R601 Directory operations preserve actor lifetimes

Directory operations SHALL modify only discovery membership and MUST NOT start, stop, cancel, drain, rename, or reparent actors. Retaining a `Directory` MUST NOT extend any actor scope's lifetime. Removing a reference from a directory MUST NOT revoke other copies of that reference, cancel admitted work, or release the actor's owner-scope name reservation.

#### Scenario: @j213.lifetime @R601 Remove a live actor

- **WHEN** a live actor is removed from a directory while another component holds a copy of its reference
- **THEN** the other reference can still send and ask and admitted work completes normally

#### Scenario: @j213.lifetime @R601 Removal preserves the name reservation

- **WHEN** a live named actor is removed from every directory and its owner scope attempts another start under the same name
- **THEN** the second start still fails with `StartError.NameInUse(name)` until the original actor and its cleanup end

#### Scenario: @j213.lifetime @R601 Compose across owner scopes

- **WHEN** a directory combines actors from scopes A and B and scope A exits
- **THEN** scope A's actor stops and reports closed, scope B's actor remains running under B, and the directory retains both exact members

### Requirement: R602 Directory operator forms

The Scala API SHALL expose named `union`, `add`, `remove`, and `difference` methods on `Directory[M]`, same-type `+` (union) and `-` (difference) operators, and `Directory.of` singleton conversion so a single reference participates in same-type operators without heterogeneous operator overloading. Published guide examples MUST be verified against cross-compiled Scala fixtures on JVM, Scala.js, and Scala Native and MUST NOT promise unsupported heterogeneous or cross-protocol operator forms.

#### Scenario: @j213.compose @R602 Supported composition example

- **WHEN** a consumer combines two directories with `+`, subtracts a singleton directory with `- Directory.of(extra)`, and adds or removes references through `add` and `remove`
- **THEN** the published guide example matches the cross-compiled fixture on JVM, Scala.js, and Scala Native with exact set semantics, while cross-protocol or heterogeneous `dir + ref` forms fail to compile
