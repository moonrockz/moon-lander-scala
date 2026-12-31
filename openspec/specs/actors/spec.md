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
