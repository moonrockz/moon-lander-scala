# actors Specification

## Purpose

Run a private state machine behind a typed local mailbox with explicit admission, request and lifetime outcomes.

## Requirements

### Requirement: R76 Scoped typed state

When a caller starts an actor with initial state and an async handler in a Kyo scope, the runtime SHALL return a handle and a send-only typed reference with a shared unique lifetime address and process admitted messages once in FIFO order, passing each continued state to the next handler after completion unless work is discarded on stop, close, cancellation or failure.

#### Scenario: @j22.start @R76 Increment before reading
- **WHEN** a counter suspends during an increment and another caller queues a read
- **THEN** the read observes the increment and a different actor can run independently

### Requirement: R77 Mailbox admission

When a producer tries to send, the reference SHALL distinguish Accepted, Full and Closed, counting only queued messages against a default bound of 128, a checked positive Int capacity or an explicit unbounded policy. When full, waiting send SHALL suspend until admission or closure and cancellation before admission SHALL leave no message.

#### Scenario: @j22.send @R77 Backpressure
- **WHEN** one handler is busy and one message waits in a capacity-one mailbox
- **THEN** another try returns Full and cancelling a blocked producer leaves only the queued message

### Requirement: R78 One-shot replies

When a caller asks with a typed message constructor, the reference SHALL accept only the first reply to that request, report expired for duplicate or abandoned replies and preserve admitted work on caller cancellation or timeout. When a finite wait expires, ask SHALL fail with a typed timeout covering admission and response together, defaulting to 30 seconds with a core TimeLimit override or explicit indefinite wait. Only timeout SHALL give an empty tryAsk.

#### Scenario: @j22.ask @R78 Late answer
- **WHEN** an admitted read reaches its deadline
- **THEN** the late reply expires and another read can still succeed

### Requirement: R79 Shutdown

When closed, a live actor SHALL reject sends, release blocked senders, return one immediate immutable FIFO snapshot even if empty, fail discarded asks and preserve in-flight replies. Drain SHALL seal admission even if its waiter leaves and await cleanup, processing queued work unless stop, failure, cancellation or close intervenes. On explicit cancellation or normal scope exit the runtime SHALL discard queued work and request cooperative interruption.

#### Scenario: @j22.stop @R79 Keep admitted increments
- **WHEN** the operator drains a counter with queued increments
- **THEN** the increments finish, the drain completes and later sends report closed

### Requirement: R80 Termination and observation

When a handler stops, fails or the actor shuts down, the runtime SHALL wake outstanding asks with closed or the original failure cause, run synchronous cleanup once, publish a stable terminal status and allow multiple independent joins. Cancelling a join SHALL leave processing and other waiters intact.

#### Scenario: @j22.stop @R80 Failed counter
- **WHEN** a handler fails with a pending read
- **THEN** the read and both joins observe the same cause and later admission is closed

### Requirement: R581 Receive actors and results

When an owner starts an immutable typed receive, the runtime SHALL give its execution exclusive access to the mailbox, permit asynchronous work between reads and expose the final value after termination. The observed runtime SHALL support the same launch and publish lifecycle events for its address. Only the runtime and test runners SHALL interpret the description. A reference, handle or actor context SHALL expose no read operation.

#### Scenario: @j212.join @R581 Finite actor

- **WHEN** a receive totals three messages and the owner sends 1, 2 and 3
- **THEN** joining gives 6 and sending 4 reports closed

#### Scenario: @j212.join @R581 Observe a finite receive

- **WHEN** a subscriber attaches before the owner starts the finite receive through the event runtime and joins for 6
- **THEN** the subscriber observes one Started followed by one Ended(Completed), both for the address of the receive's reference

#### Scenario: @j212.join @R581 No receive outside a receive value

- **WHEN** consumer code tries to read from an actor context, reference or handle
- **THEN** the compiler rejects each read

#### Scenario: @j212.compose @R581 Async work between receives

- **WHEN** a receive consumes the first message, awaits asynchronous work and reads the next message
- **THEN** it combines the two messages in admission order after the work finishes

### Requirement: R582 Receive combinators

When composing receives, an author SHALL be able to return, map, join in sequence, discard or use a previous value, handle closure, bound a wait, poll, recover ordinary step errors and process messages until closure, a positive count or a loop stop. Recovery SHALL apply only inside its operand and SHALL never catch cancellation.

#### Scenario: @j212.compose @R582 Two independent steps

- **WHEN** a receive selects the first Hello and then the first Credentials and joins them
- **THEN** both values contribute to the result and unrelated mail retains its order

#### Scenario: @j212.loop @R582 State loop

- **WHEN** a loop adds messages until it consumes a stop message
- **THEN** it gives the state accumulated before the stop and leaves later messages untouched

#### Scenario: @j212.end @R582 Recover from a step error

- **WHEN** a step fails on 1 inside recovery and recovery doubles the next message 21
- **THEN** the result is 42 and the owner scope remains live

#### Scenario: @j212.loop @R582 Count and closure

- **WHEN** a handler has a checked positive count or handles all messages
- **THEN** it handles each message once in order until that count or closure, whichever applies first, and a state loop closed before a stop gives its last state

#### Scenario: @j212.end @R582 Recovery has a boundary

- **WHEN** a recovery completes successfully and a later step fails outside it
- **THEN** that recovery does not handle the later failure and the original cause reaches the caller

### Requirement: R583 Receive test runner

When given a fixed sequence, the runner SHALL interpret a fresh execution without creating an actor, task group or clock. It SHALL return the ordered remaining messages with a finished value, waiting outcome or mailbox closure. At exhaustion it SHALL wait by default, expire the nearest active limit on request or treat the input as sealed on request. An unhandled error SHALL propagate.

#### Scenario: @j212.replay @R583 Unit test of a protocol

- **WHEN** a login runs against Noise("x"), Credentials(7), Hello("ann") and Noise("y")
- **THEN** the result is "ann:7" and Noise("x") then Noise("y") remain

#### Scenario: @j212.replay @R583 Reuse a description

- **WHEN** the same login runs on Noise("x") and Hello("ann") with the default policy, then on Hello("ann") with expiry
- **THEN** the first run reports waiting with only Noise("x") left and the second gives "timed out" with no mail left

### Requirement: R584 Stack-safe receives

When a receive runs, its call stack SHALL remain bounded as the number of steps, loops, joins or recovery frames increases on JVM, Scala.js and Scala Native.

#### Scenario: @j212.loop @R584 Long loops

- **WHEN** a forward accumulator and a receive adding on the way back each read 100,000 ones in a fixed run and a live actor
- **THEN** all runs return 100,000

#### Scenario: @j212.loop @R584 Deep composition

- **WHEN** a fixed run joins 100,000 reads of one with and without recovery around every accumulated prefix
- **THEN** each run returns 100,000 without invoking recovery or overflowing the stack

### Requirement: R585 FIFO receive and polling

When reading, a receive SHALL take the oldest admitted message or wait on an open empty mailbox. A poll SHALL immediately use its empty branch on open empty input. On closed empty input both operations SHALL use the nearest closure branch or end as closed. A timed wait SHALL use its timeout branch at expiry and leave later arrivals available.

#### Scenario: @j212.join @R585 Receive order

- **WHEN** A, B and C are admitted in that order
- **THEN** three ordinary reads give A then B then C

#### Scenario: @j212.time @R585 Timeout preserves the mailbox

- **WHEN** a read expires after 10 ms waiting on empty input and "message" arrives afterward
- **THEN** the timeout gives "expired" and the next read gives "message"

#### Scenario: @j212.end @R585 Poll after close

- **WHEN** a poll runs on closed empty input with both empty and closed branches
- **THEN** it chooses only the closed branch

### Requirement: R586 Selective receive

When a synchronous selector yields a value, the receive SHALL consume only the oldest matching entry and return its projection. Skipped entries SHALL retain order and capacity cost while the reader awaits new admissions. Expiry or a selector error SHALL remove no entry. A selector error SHALL reach ordinary recovery.

#### Scenario: @j212.select @R586 Skip an earlier message

- **WHEN** a selector chooses B from A, B and C
- **THEN** the result is B and the next two reads give A and C

#### Scenario: @j212.select @R586 Match after waiting

- **WHEN** a selector waits with only nonmatches queued and a matching message arrives
- **THEN** it selects the new arrival and retains the earlier messages in order

#### Scenario: @j212.select @R586 Select timeout

- **WHEN** "skip" fills a capacity-one mailbox while a 20 ms select waits for "match"
- **THEN** an immediate attempt to send "match" reports full, expiry gives "expired" and ordinary reads give "skip" then the blocked sender's "match"

#### Scenario: @j212.select @R586 Count skipped mail before dequeue

- **WHEN** Plain("A") fills a capacity-one mailbox, an immediate send of Wanted("B") reports full, a waiting send of B blocks and a 30 ms select for a wanted message expires
- **THEN** the timeout gives "timed out", the public queued count is 1 before the next read, that read gives "A" and a subsequent select gives "B"

#### Scenario: @j212.select @R586 Failed projection

- **WHEN** a selector fails on "bad" before "next" and recovery reads the oldest message
- **THEN** recovery reads "bad" and "next" remains queued

### Requirement: R587 Wait budgets

While a receive waits for input, elapsed waiting time SHALL count against every enclosing limit at the clock's full precision. The earliest exhausted limit SHALL choose its fallback, with the outermost winning ties. An arrival at or after a parked read's deadline SHALL remain available to a later read even if the timer callback is delayed. Handlers, selector evaluation and asynchronous work SHALL cost no wait budget. Completing a limited receive SHALL remove its limit.

#### Scenario: @j212.time @R587 Nested budget

- **WHEN** a 12 ms outer receive waits 10 ms for an inner timeout whose fallback starts another 5 ms wait
- **THEN** the outer fallback runs after 2 ms more and the 5 ms fallback never runs

#### Scenario: @j212.time @R587 Equal budgets

- **WHEN** inner and outer waits both expire after 5 ms
- **THEN** only the outer fallback runs

#### Scenario: @j212.time @R587 Fractional wait remaining

- **WHEN** a nonmatching message wakes a 10 ms select after 9.5 ms of waiting and the select parks again
- **THEN** the select has exactly 0.5 ms of waiting left and expires after 10 ms of total waiting with the nonmatch still queued

#### Scenario: @j212.time @R587 Delayed expiry callback

- **WHEN** a message arrives at or after a parked read's deadline while the expiry callback is held back
- **THEN** the parked read times out, the next read receives the message once and releasing the old callback cannot affect another read

#### Scenario: @j212.time @R587 Work between waits

- **WHEN** a receive joins "a" and "b" under a 30 ms limit with 60 ms of work between them and less than 30 ms total waiting
- **THEN** it finishes with "ab"

### Requirement: R588 Scripted time

When a script delivers messages and advances virtual time, consecutive deliveries SHALL be available together before the receive resumes. Registered work on a shared clock SHALL remain pending across partial advances until ready. The script SHALL report waiting if it runs out of input or time, propagate unhandled errors, skip later steps on completion or failure and release outstanding work on exit. The runner SHALL use no wall-clock delays.

#### Scenario: @j212.time @R588 Login deadline

- **WHEN** Hello("ann") starts a five-second wait and the script advances 4,999 ms
- **THEN** ending there reports waiting, delivering Credentials(7) there gives "ann:7", and advancing the last millisecond instead gives "timed out"

#### Scenario: @j212.replay @R588 Batch before poll

- **WHEN** a read followed by a poll receives "a" and "b" together or separated by a 1 ms advance
- **THEN** the first run gives "a" and "b" and the second gives "a" and "nothing"

#### Scenario: @j212.time @R588 Shared clock

- **WHEN** a step asks a silent actor on the script clock with a three-second limit and the script advances three seconds after registration
- **THEN** the step observes no reply and completes without real waiting

#### Scenario: @j212.time @R588 Split advance for a silent actor

- **WHEN** a three-second ask of a silent actor registers on a fresh clock and the script advances two seconds followed by one second
- **THEN** the same ask is pending with one alarm at two seconds and finishes with no reply and zero alarms at three seconds

#### Scenario: @j212.time @R588 Exhaustion during a shared wait

- **WHEN** the script ends after only two seconds of the registered three-second ask
- **THEN** the runner returns Waiting at two seconds after releasing the ask and its alarm

#### Scenario: @j212.time @R588 Stop the script

- **WHEN** a script delivers the final input before a 60-second advance on a shared clock
- **THEN** the script returns with the clock unchanged and a scheduled 60-second send still pending

### Requirement: R589 Receive termination in Scala

When a live execution ends, all joins SHALL agree on its value, unhandled closure, cancellation or failure after cleanup. Cancelling a join SHALL leave the actor and other joins intact. An uncaught step error SHALL retain its cause under the existing actor-local failure policy. Cancellation SHALL bypass error recovery and release any pending wait.

#### Scenario: @j212.end @R589 Interrupted work

- **WHEN** scope exit cancels a receive blocked inside a recovering asynchronous step
- **THEN** recovery does not run and the joined outcome is cancelled

#### Scenario: @j212.join @R589 Join waits for cleanup

- **WHEN** the receive has produced a value, cleanup is gated and one of several joiners is interrupted
- **THEN** no join publishes the value early and the other joiners get the same value after successful cleanup

#### Scenario: @j212.end @R589 Unhandled step error

- **WHEN** an unhandled step error terminates an actor with a live sibling
- **THEN** its joins report the same cause and the sibling remains usable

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


### Requirement: R603 Automatic request responder

When an `ActorScope` starts a `RequestActor[Req, Res]` with one async handler, the runtime SHALL send each handler return value to its requester automatically without protocol enums or reply plumbing. An uncaught handler failure SHALL end the responder, fail its owner scope, and wake pending callers with the cause. A domain rejection in `Res` MUST NOT end the responder, and `close` MUST NOT expose internal requests.

#### Scenario: @j214.respond @R603 No explicit reply plumbing

- **WHEN** an application starts a doubling responder and asks it for `21`
- **THEN** `ask(21)` returns `42` and `tryAsk(4)` returns `Present(8)` without defining a message enum or sending an explicit reply

#### Scenario: @j214.respond @R603 Expected rejection

- **WHEN** a responder returns `Result.fail("negative")` inside its `Res` type for `-1` and `Result.succeed(5)` for `5`
- **THEN** the first caller receives the error value, the responder remains `Running`, and the next valid request succeeds

#### Scenario: @j214.respond @R603 Responder handler failure wakes pending callers

- **WHEN** a responder's handler raises an uncaught error while another request is queued
- **THEN** the responder ends, its owner scope fails with that cause, and both the in-flight and queued callers observe `ActorError.Failed(cause)`

### Requirement: R604 Serialized service invocation

When an application starts a `ServiceRef[S]` inside an `ActorScope`, the runtime SHALL execute submitted closures sequentially on one actor task. `ask` SHALL support heterogeneous return types per call, return the closure's value or typed error to its caller, keep prior state mutations, and leave the service running after an ask error. `tell` SHALL wait only for admission; an uncaught `tell` error SHALL end the service, run cleanup, and fail the owner scope.

#### Scenario: @j214.service @R604 Heterogeneous return types

- **WHEN** a caller asks one service for an `Int` result and then a `String` result
- **THEN** both calls return statically typed values without a message enum, dynamic cast, or service registry

#### Scenario: @j214.service @R604 Ask error permits later calls

- **WHEN** an `ask` closure mutates service state and fails with a typed error
- **THEN** the caller receives that error, the service remains `Running`, and the next call observes the mutated state

#### Scenario: @j214.service @R604 Tell failure reaches owner

- **WHEN** an admitted `tell` closure fails with an uncaught error
- **THEN** the service ends, its cleanup runs once, and the owner scope fails with that error

### Requirement: R605 Service lifecycle operations

A `ServiceRef[S]` SHALL expose `address`, `status`, `close`, `drain`, `cancel`, and `join` with the same lifetime and admission rules as message actors. `close` SHALL reject new calls, let the in-flight call finish, and wake queued callers with `ActorError.Closed` without returning queued closures or exposing private service state.

#### Scenario: @j214.service @R605 Close a service with queued calls

- **WHEN** a service is closed with one `ask` running and another `ask` queued
- **THEN** the queued caller wakes with `ActorError.Closed`, the running call completes normally, `close` returns `Unit` without exposing closures or state, and `join` finishes with `Completed`

#### Scenario: @j214.service @R605 Service drain and cancel

- **WHEN** one service drains after admitted `tell` calls and another service is cancelled
- **THEN** drain executes admitted calls and rejects later calls with `ActorError.Closed`, while cancel terminates the second service with `ActorEnd.Cancelled`

### Requirement: R606 Typed message destinations

`Destination[-M]` SHALL adapt `ActorRef[M]`, `Reply[M]`, Kyo `Channel[M]`, and custom `send`/`trySend` functions (`SendOutcome`) to one send-only destination. `contramap` SHALL adapt messages before admission without another queue or fiber. `Destination.ask` and `tryAsk` SHALL preserve actor request identity and termination observation across actor references, forwarding references, and `contramap`, and report `ActorError.DestinationClosed` on closed external destinations.

#### Scenario: @j214.destination @R606 Map an event to a protocol

- **WHEN** a `Destination[Int]` is created via `ref.toDestination.contramap(...)` for a bounded actor
- **THEN** messages enter the same mailbox directly, respect its exact capacity without an intermediate queue, and are observed alongside direct actor sends

#### Scenario: @j214.destination @R606 Ask a custom destination

- **WHEN** a caller asks a custom `Destination` that answers the supplied `Reply[A]`, a silent custom destination with a deadline covering admission and response, and a refusing custom destination returning `SendOutcome.Rejected`
- **THEN** the answering destination returns the typed reply, the silent destination returns `Absent` on `tryAsk` (and expires the reply port on `ActorError.TimedOut`), and the refusing destination fails with `ActorError.DestinationClosed`

#### Scenario: @j214.destination @R606 Adapt replies, channels, and actor references

- **WHEN** callers send or ask through `Destination.fromReply`, `Destination.fromChannel`, `ActorRef.toDestination`, a forwarding `ActorRef`, and `contramap`
- **THEN** replies deliver once before `DestinationClosed`, channels follow capacity/closure with `DestinationClosed`, and actor-backed or forwarding destinations reject discarded queued asks on `close` and observe `ActorError.Failed` on actor failure

### Requirement: R607 Scoped publish and subscribe

A typed `Topic[M]` SHALL deliver each event to a snapshot of subscribers in subscription order through their `Destination[M]` values, waiting for admission rather than processing. `ActorScope.subscribe` SHALL bind a `TopicSubscription` to the subscriber's scope so unsubscribe or scope exit removes it without leaving orphan entries. Closed destinations SHALL be pruned while delivery continues. `Topic.close` SHALL release all subscriptions and reject later calls with `TopicError.TopicClosed`.

#### Scenario: @j214.topic @R607 Fan-out to actors

- **WHEN** two actor destinations subscribe to a `Topic[Int]` and one event is published while one actor's handler is blocked
- **THEN** each actor receives one event in its mailbox and `publish` returns once both admissions succeed without waiting for the blocked handler

#### Scenario: @j214.topic @R607 Scope removes subscriptions

- **WHEN** a subscriber registers in an inner `ActorScope` and that inner scope exits before a later publication
- **THEN** `subscriberCount` drops to exclude it and later publications do not deliver to it

#### Scenario: @j214.topic @R607 Subscriber backpressure and partial delivery

- **WHEN** `publish` admits to the first subscriber, suspends waiting on a full bounded second subscriber, and the publication fiber is cancelled
- **THEN** the first admission remains, the blocked second admission leaves no message, and a third subscriber is not called

#### Scenario: @j214.topic @R607 Snapshot stability, closed pruning, and topic close

- **WHEN** a subscriber joins or leaves during an in-flight publish, a closed actor destination is encountered during publish, a custom destination raises an error, or `topic.close` is called
- **THEN** in-flight publish uses its starting snapshot, closed destinations are pruned while live ones still receive the event, a custom destination error stops later deliveries after earlier admissions, and `topic.close` drops `subscriberCount` to zero and rejects subsequent `publish` and `subscribe` with `TopicError.TopicClosed`

### Requirement: R608 Structured actor ownership

On normal `ScopeRuntime.scope` exit, `ActorScope` SHALL stop accepting starts and subscriptions, cancel live actors, and join cleanup before returning. Parent actor exit SHALL cancel and join `ActorContext.scope` children before parent `join` returns. An uncaught actor failure SHALL cancel siblings, interrupt the scope body, run cleanups, and fail `ScopeRuntime.scope`; nested scopes SHALL act as failure boundaries and `Receive.recover` SHALL keep the scope live.

#### Scenario: @j214.ownership @R608 Idle actor on normal scope exit

- **WHEN** a `ScopeRuntime.scope` body returns while a state actor and a receive actor wait forever on empty mailboxes
- **THEN** the scope cancels both actors, runs their cleanup before returning, and both actors report `ActorEnd.Cancelled`

#### Scenario: @j214.ownership @R608 Parent completes normally

- **WHEN** a parent receive actor started via `scope.startReceiveWith` starts a child actor in `context.scope` and finishes with `Receive.done(42)`
- **THEN** the child and its descendants are cancelled and cleaned up before `parent.join` returns `42`

#### Scenario: @j214.ownership @R608 Failure cancels siblings

- **WHEN** an actor started in `ScopeRuntime.scope` fails with an uncaught error while a sibling actor waits
- **THEN** the sibling is cancelled, its cleanup runs before the scope exits, and `ScopeRuntime.scope` fails with the uncaught error

#### Scenario: @j214.ownership @R608 Recovered receive

- **WHEN** a receive step raises an error caught by `Receive.recover` inside `ScopeRuntime.scope`
- **THEN** the owner scope stays live and the actor processes subsequent messages normally

#### Scenario: @j214.ownership @R608 Escaped scope handle

- **WHEN** a caller saves an `ActorScope` handle past scope exit and attempts to start an actor, responder, service, or topic subscription
- **THEN** the operation fails with a typed closed-scope error (`StartError.ScopeClosed` or `TopicError.ScopeClosed`) without launching work

#### Scenario: @j214.ownership @R608 Nested scope as failure boundary

- **WHEN** an inner `ScopeRuntime.scope` fails due to an uncaught child actor error and the outer scope handles it with `Abort.run[Throwable]`
- **THEN** the outer scope and its own live sibling actors remain running and usable

### Requirement: R609 Initialization and cleanup bounds

When a `startWith`/`beginWith` initializer fails, its cause (wrapped with any cleanup failure or timeout) SHALL go to the creator after cleanup runs once and MUST NOT fail the owner scope. When a running actor's cleanup in `ActorScope` fails or exceeds its cumulative `TimeLimit` (default 5 seconds), the runtime SHALL wrap any primary cause in `CleanupFailed` or `CleanupTimedOut`, record it as the terminal outcome, still release acquired resources, and fail `ScopeRuntime.scope`.

#### Scenario: @j214.cleanup @R609 Initialization failure

- **WHEN** a `startWith` initializer registers cleanup via `ActorSetup` and fails (with succeeding or failing cleanup) while a sibling actor runs in the same `ActorScope`
- **THEN** the creator receives the initializer or combined cleanup failure, cleanup runs once, and the owner scope and sibling actor remain live

#### Scenario: @j214.cleanup @R609 Cleanup exceeds its budget

- **WHEN** an actor's async cleanup suspends past `limit` or two sequential stop hooks exceed the shared cumulative `limit` on virtual time during normal scope exit or after a primary error
- **THEN** cleanup times out at `limit`, any remaining acquired resource releases still run, the actor ends with `CleanupTimedOut(limit, primary)`, and `ScopeRuntime.scope` fails with that `CleanupTimedOut`

#### Scenario: @j214.cleanup @R609 Cleanup failure preserves primary cause

- **WHEN** an actor in `ActorScope` fails with primary error `P` and its cleanup throws `C`
- **THEN** the actor terminates with `CleanupFailed(C, Some(P))` and `ScopeRuntime.scope` fails with `CleanupFailed(C, Some(P))`

### Requirement: R610 Ask termination before cleanup and mailbox-closed status

When actor processing ends, the mailbox SHALL commit `ProcessingEnded` before descendant teardown and actor cleanup start so active, queued, blocked-on-full-mailbox, and subsequent `ask` callers wake immediately with `ActorError.Failed(cause)` or `ActorError.Closed` while plain `send` reports `ActorError.Closed`. When a receive actor ends on an unhandled closed mailbox, `status` SHALL report `ActorStatus.Ended(ActorEnd.MailboxClosed)`.

#### Scenario: @j214.ownership @R610 Ask blocked on full mailbox observes actor failure

- **WHEN** a capacity-1 actor has one message in flight, one queued, and an `ask` suspended waiting for mailbox space when the handler fails with `Boom` while cleanup is gated
- **THEN** active, queued, and blocked asks wake with `ActorError.Failed(Boom)` before cleanup completes

#### Scenario: @j214.ownership @R610 Ask to already failed actor observes failure

- **WHEN** an actor has terminated due to handler error `Boom` and a caller invokes `ask`
- **THEN** `ask` fails with `ActorError.Failed(Boom)` while `trySend` reports `Admission.Closed`

#### Scenario: @j214.parity @R610 Receive mailbox-closed status

- **WHEN** a receive actor encounters a closed mailbox with no `onClosed` fallback and ends
- **THEN** `join` reports `ReceiveEnd.MailboxClosed` and `status` reports `ActorStatus.Ended(ActorEnd.MailboxClosed)`

### Requirement: R611 Pinned core admission, self-messaging, and request parity

`moon-lander-actors` SHALL provide explicit named public TCK verification for every pinned core state-actor, mailbox-admission, self-reenqueue, and request-reply scenario across JVM, Scala.js, and Scala Native so all pinned behavioral scenarios are directly traceable by source name.

#### Scenario: @j214.parity @R611 Counter with default settings

- **WHEN** a scope starts an anonymous counter with default mailbox policy, sends increments, and asks for the total
- **THEN** the total matches the admitted increments without naming or directory configuration

#### Scenario: @j214.parity @R611 Wrong message type

- **WHEN** consumer code sends an unrelated message type to a typed `ActorRef[CounterMessage]`
- **THEN** the Scala compiler rejects the call

#### Scenario: @j214.parity @R611 Concurrent producers

- **WHEN** multiple concurrent producers send increments to one state actor
- **THEN** the final state reflects every admitted increment in serialized order without lost updates

#### Scenario: @j214.parity @R611 Independent actors

- **WHEN** one actor suspends in its handler while a second actor receives requests
- **THEN** the second actor answers without waiting for the first actor

#### Scenario: @j214.parity @R611 Full mailbox

- **WHEN** a bounded capacity-1 actor has one message in flight and one queued
- **THEN** a waiting `send` suspends until space opens and `trySend` reports `Admission.Full`

#### Scenario: @j214.parity @R611 Non-matches still occupy capacity

- **WHEN** a selective receive skips a queued message in a capacity-1 mailbox
- **THEN** the skipped message stays counted toward capacity and a second `trySend` reports `Admission.Full`

#### Scenario: @j214.parity @R611 Unbounded opt-in

- **WHEN** an actor starts with `MailboxPolicy.Unbounded`
- **THEN** burst `trySend` calls above the default 128 bound succeed with `Admission.Accepted`

#### Scenario: @j214.parity @R611 Cancel a blocked producer

- **WHEN** a producer waiting on a full bounded mailbox is cancelled before space opens
- **THEN** no message is admitted for the cancelled producer and queued count stays unchanged

#### Scenario: @j214.parity @R611 Cancel after admission

- **WHEN** a producer cancels after `send` has already admitted its message
- **THEN** the admitted message remains queued and is processed by the actor

#### Scenario: @j214.parity @R611 Non-waiting send on full and closed

- **WHEN** a caller invokes `trySend` on a full live mailbox and then on a closed mailbox
- **THEN** `trySend` returns `Admission.Full` and `Admission.Closed` respectively without suspending

#### Scenario: @j214.parity @R611 Reenqueue keeps FIFO order

- **WHEN** a handler calls `context.reenqueue` while another message is already queued
- **THEN** the previously queued message runs before the reenqueued message in FIFO order

#### Scenario: @j214.parity @R611 Full self mailbox

- **WHEN** a handler calls `context.reenqueue` while its bounded mailbox is already full
- **THEN** `reenqueue` returns `Admission.Full` immediately without deadlocking

#### Scenario: @j214.parity @R611 Concurrent requests

- **WHEN** several callers concurrently `ask` one actor with distinct inputs
- **THEN** each caller receives its own matching reply

#### Scenario: @j214.parity @R611 Duplicate or late reply

- **WHEN** a handler sends a second reply on the same `Reply[A]` or replies after the ask expired
- **THEN** the first delivered reply returns `ReplyOutcome.Delivered` and duplicate or late sends return `ReplyOutcome.Expired`

#### Scenario: @j214.parity @R611 Different replies in one protocol

- **WHEN** one protocol enum carries request cases with different `Reply[A]` types (`Int` and `String`)
- **THEN** each `ask` returns its statically typed reply without casts

#### Scenario: @j214.parity @R611 Admission consumes the deadline

- **WHEN** an `ask` waits on a full bounded mailbox under a finite `WaitPolicy.Within(limit)`
- **THEN** time spent waiting for admission counts toward `limit` and expires with `ActorError.TimedOut(limit)`

#### Scenario: @j214.parity @R611 Actor fails before replying

- **WHEN** an actor fails before answering an in-flight or queued `ask`
- **THEN** every affected caller fails with `ActorError.Failed(cause)`

#### Scenario: @j214.parity @R611 Cancel a caller

- **WHEN** a caller's `ask` fiber is cancelled after admission while the handler is running
- **THEN** the admitted handler finishes its state change, its late reply returns `ReplyOutcome.Expired`, and the actor keeps running

#### Scenario: @j214.parity @R611 Explicit indefinite wait

- **WHEN** an `ask` uses `WaitPolicy.UntilStopped` against an actor that closes or stops without replying
- **THEN** the ask does not time out and wakes with `ActorError.Closed` when processing ends

### Requirement: R612 Pinned shutdown, policy, and target matrix parity

`moon-lander-actors` SHALL provide explicit named public TCK verification for every pinned shutdown, drain, cancel, join, checked-policy, and cross-target matrix scenario on JVM, Scala.js, and Scala Native so `actors` satisfies all parity rules.

#### Scenario: @j214.parity @R612 Close with work in flight

- **WHEN** message A is in flight, B and C are queued, and the owner calls `close`
- **THEN** `close` returns `Present(Vector(B, C))` immediately without waiting for A, rejects new sends, allows A to reply, and `join` waits for A and cleanup

#### Scenario: @j214.parity @R612 Repeated close

- **WHEN** two callers invoke `close` on the same actor
- **THEN** only the first receives the pending-message snapshot, the second receives `Absent`, and cleanup runs once

#### Scenario: @j214.parity @R612 Drain processes admitted work

- **WHEN** an actor has A in flight and B queued and the owner calls `drain`
- **THEN** both A and B execute, later sends report `Admission.Closed`, and `drain` returns after cleanup

#### Scenario: @j214.parity @R612 Cancel during a wait

- **WHEN** an actor is cancelled while its handler suspends on an async wait with another `ask` queued
- **THEN** the handler is cancelled, queued work does not run, the queued `ask` wakes with `ActorError.Closed`, and `status` ends `Cancelled`

#### Scenario: @j214.parity @R612 Independent joiners

- **WHEN** two callers join one actor and one joiner is cancelled before the actor finishes
- **THEN** the actor keeps running and the remaining joiner receives the terminal result

#### Scenario: @j214.parity @R612 Capacity and count boundaries

- **WHEN** callers construct `MailboxCapacity` and `MessageCount` with `0`, `-1`, `1`, and `Int.MaxValue`
- **THEN** `0` and `-1` fail with typed input diagnostics while `1` and `Int.MaxValue` succeed

#### Scenario: @j214.parity @R612 Runtime acceptance matrix

- **WHEN** the actor verification gate runs across JVM, Scala.js, and Scala Native
- **THEN** all three targets pass nonzero `actors` and `actorsTck` `testFull` counts, and MoonBit-only `wasm-gc` scenarios are documented as excluded in `PORTING.md` and `openspec/port.yaml`
