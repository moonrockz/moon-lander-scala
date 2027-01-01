# Name actors and compose typed directories (J2.13)

Give a scoped actor a checked, case-sensitive `ActorName`, hand read-only
`Directory[M]` values to consumers without a process-global registry, detect
name collisions explicitly across scopes, and reuse a name after cleanup while
stale references remain permanently bound to the closed actor's exact address.

## Name and discover a counter

```scala
// example:discover-named-counter
enum Counter:
  case Increment
  case Read(reply: Reply[Int])
  case Halt

def handleCounter(count: Int, msg: Counter): Next[Int] < (Async & Abort[Throwable]) =
  msg match
    case Counter.Increment => Next.Continue(count + 1)
    case Counter.Read(reply) => reply.send(count).andThen(Next.Continue(count))
    case Counter.Halt => Next.Stop

def discoverCounter(
    runtime: ScopeRuntime
): Int < (Async & Abort[InvalidActorName | StartError | ActorError | Throwable]) =
  runtime.scope { scope =>
    for
      name <- Abort.get(ActorName.parse("counter"))
      counter <- scope.start(0, name = Some(name))(handleCounter)
      counters = Directory.of(counter.ref)
      _ <- counters.lookup(name) match
        case Lookup.Found(ref) => ref.send(Counter.Increment)
        case Lookup.Missing() => Kyo.unit
        case Lookup.Ambiguous(_) => Kyo.unit
      total <- counters.resolve(counter.address).get.ask(Counter.Read.apply)
    yield total
  }
```

`ActorName.parse` accepts 1 through 128 ASCII characters starting with an ASCII
letter followed by ASCII letters, digits, `_`, `-`, or `.`. Names are case
sensitive and are never trimmed or normalized: `Counter` and `counter` are
distinct names. Invalid inputs return `InvalidActorName` with the original text
and the first broken `NameRule` (`Empty`, `TooLong`, `FirstNotLetter`, or
`InvalidCharacter`).

Anonymous actors (`Actors.start`, `Actors.startReceive`) remain available
without opening an `ActorScope` or creating a directory. To trace named actors
through `RuntimeEvents`, open scopes from `events.runtime.scope` or
`events.runtime.openScope`: `RuntimeEvents.runtime` exposes
`ActorRuntime & ReceiveRuntime & ScopeRuntime`.

## Compose directories and handle explicit conflicts

```scala
// example:compose-directories
def composeDirectories(
    runtime: ScopeRuntime
): (ActorCount, ActorCount, Boolean) <
  (Async & Abort[InvalidActorName | StartError | Throwable]) =
  runtime.scope { scope =>
    for
      counterName <- Abort.get(ActorName.parse("counter"))
      counter <- scope.start(0, name = Some(counterName))(handleCounter)
      other <- scope.start(0)(handleCounter)
      extra <- scope.start(0)(handleCounter)
      dir1 = Directory.of(counter.ref)
      dir2 = Directory.of(other.ref)
      combined = dir1 + dir2
      extended = combined.add(extra.ref)
      restricted = extended.remove(counter.ref)
      difference = extended - dir2
      singleton = extended - Directory.of(extra.ref)
    yield (
      combined.size,
      extended.size,
      restricted == (dir2 + Directory.of(extra.ref)) &&
        difference == dir1.add(extra.ref) &&
        singleton == combined
    )
  }
```

`Directory[M]` is an immutable finite set of `ActorRef[M]` values keyed by exact
`ActorAddress`:

- Use named methods `union`, `add`, `remove`, and `difference`, or same-type
  operators `+` (union) and `-` (difference).
- Wrap a single reference with `Directory.of(ref)` to participate in `+` or `-`;
  heterogeneous `dir + ref` and cross-protocol directory unions are rejected at
  compile time.
- Combining two scopes that both start `worker` preserves both members:
  `lookup(worker)` returns `Lookup.Ambiguous(conflict)` with both distinct
  references (`conflict.refs`), while `resolve(address)` locates each member
  individually and `remove(oneRef)` clears the conflict.
- Directory operations change only discovery membership. They never start, stop,
  cancel, drain, rename, or reparent actors, and a saved directory remains
  inspectable after its members' owner scopes exit.

## Reserve atomically, clean up, and reuse a name

```scala
// example:replace-named-actor
def replaceCounter(
    runtime: ScopeRuntime
): (Boolean, Admission, Int) <
  (Async & Abort[InvalidActorName | StartError | ActorError | Throwable]) =
  runtime.scope { scope =>
    for
      name <- Abort.get(ActorName.parse("counter"))
      first <- scope.start(0, name = Some(name))(handleCounter)
      oldDir = Directory.of(first.ref)
      _ <- first.ref.send(Counter.Halt)
      _ <- first.join
      second <- scope.start(10, name = Some(name))(handleCounter)
      newDir = oldDir.remove(first.ref).add(second.ref)
      staleSend <- oldDir.resolve(first.address).get.trySend(Counter.Increment)
      freshTotal <- newDir.resolve(second.address).get.ask(Counter.Read.apply)
    yield (first.address != second.address, staleSend, freshTotal)
  }
```

- `ActorScope.start`, `startReceive`, `beginWith`, and `startWith` reserve the
  name atomically before any initializer runs. A duplicate name in the same live
  scope fails with `StartError.NameInUse(name)` even for a different protocol,
  and an escaped closed scope fails with `StartError.ScopeClosed`.
- For asynchronous startup with resource cleanup, use `scope.beginWith` (or
  `scope.startWith`) and register resources through `setup.acquireRelease` or
  `setup.onStop`. Registered cleanup runs once in reverse order (LIFO) bounded
  by `cleanupLimit` (5 seconds by default).
- To cancel an in-flight initialization and wait until cleanup finishes and the
  name reservation is released before reusing the name, call
  `pending.cancel` on the `PendingStart[M]` returned by `scope.beginWith`.
- Closing, draining, or cancelling a named actor keeps its name reserved until
  processing and cleanup finish; once `join` returns, the name can be reused
  with a fresh `ActorAddress` while old references still report `Closed`.

Extend `moonrockz.lander.actors.tck.DirectoryContract` with a
`ScopeRuntime & ActorPlatform`. Run the built-in implementation with
`sbt "actorsTckJVM/testFull; actorsTckJS/testFull; actorsTckNative/testFull"`.
