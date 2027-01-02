# Scale supervised worker pools, route services, and extend worker sessions (J2.15–J2.16)

Use `ManagedPool` and `ProgressivePool` (via `ManagedWorkerPlatform`, mixed into
`Actors`) to run supervised worker sessions with per-slot restart budgets,
elastic scaling driven by portable unsigned 64-bit rendezvous placement, safe
membership handoffs with key fencing, bounded admission and request deadlines,
isolated named routing through `ServiceDirectory`, optional coalescing of
waiting reads, ordered progressive partial replies, opt-in idempotent retries,
and optional idle session heartbeats.

## Elastic keyed pools, restart budgets, and rendezvous placement

```scala
// example:elastic-keyed-pool
final case class KeyedSummary(
    selectedSlot: SlotId,
    atlasAnswer: String,
    lunaAnswer: String,
    metrics: PoolMetrics
)

def runElasticKeyedPool(
    platform: ManagedWorkerPlatform
): KeyedSummary < (Async & Scope & Abort[Any]) =
  for
    minSlots <- Abort.get(PoolSize.of(1))
    maxSlots <- Abort.get(PoolSize.of(2))
    threshold <- Abort.get(TimeLimit.ofMillis(10))
    cooldown <- Abort.get(TimeLimit.ofMillis(20))
    idle <- Abort.get(TimeLimit.ofMillis(30_000))
    elastic <- Abort.get(ElasticPolicy.of(minSlots, maxSlots, threshold, cooldown, idle))
    limits <- Abort.get(QueueLimits.of(pending = 4, waiters = 2))
    restarts <- Abort.get(RestartCount.of(3))
    window <- Abort.get(TimeLimit.ofMillis(60_000))
    backoff <- Abort.get(TimeLimit.ofMillis(50))
    budget <- Abort.get(RestartBudget.of(restarts, window, Vector(backoff)))
    spec = WorkerSpec.default
      .withRestartPolicy(RestartPolicy.Transient)
      .withRestartBudget(budget)
    dispatch = DispatchPolicy.Keyed[String](
      hash = key => KeyHash.fnv1a64(key),
      sameKey = _ == _
    )
    slot0 <- Abort.get(SlotId.of(0))
    slot1 <- Abort.get(SlotId.of(1))
    membership <- Abort.get(Membership.of(Vector(slot0, slot1)))
    selected = membership.select(KeyHash.fnv1a64("atlas"))
    pool <- platform.managedPool[String, String](
      sizing = PoolSizing.Elastic(elastic),
      dispatch = dispatch,
      limits = limits,
      spec = spec
    ) { slot =>
      ManagedSession.inMemory[String, String]((_, key) => s"${slot.value}:$key")
    }
    atlas <- pool.call("atlas", priority = CallPriority.Interactive)
    luna <- pool.call("luna", priority = CallPriority.Batch)
    snap <- pool.metrics
    _ <- pool.shutdown
  yield KeyedSummary(selected, atlas, luna, snap)
```

- `ElasticPolicy.of` validates `1 <= minimum <= maximum <= 64` alongside positive
  `threshold`, `cooldown`, and `idle` `TimeLimit` bounds before a pool can start.
- `Membership` and `Rendezvous.score` compute portable unsigned 64-bit SplitMix64
  scores across JVM, Scala.js, and Scala Native with lowest-`SlotId` tie-breaking,
  moving only keys that map to the added or removed slot.
- During membership changes, **key fencing** keeps queued work for a key waiting
  until any in-flight call for that same key on its old owner settles, preventing
  duplicate concurrent execution for one key.
- Per-slot `WorkerSupervisor` enforces `RestartPolicy` (`Permanent`, `Transient`,
  `Temporary`), sliding-window `RestartBudget` exhaustion and age-out recovery,
  `callTimeout` handshake and invocation bounds, `idleTimeout` retirement without
  spending restart budget, and `stopGrace` kill fallback.

## First-available credits, bounded admission, and deadlines

```scala
// example:first-available-deadlines
final case class AvailableSummary(
    interactive: Int,
    batch: Int,
    expiredPhase: Option[ExpiryPhase]
)

def runFirstAvailableWithDeadlines(
    platform: ManagedWorkerPlatform
): AvailableSummary < (Async & Scope & Abort[Any]) =
  for
    size <- Abort.get(PoolSize.of(2))
    limits <- Abort.get(QueueLimits.of(pending = 4, waiters = 2))
    pool <- platform.managedPool[Int, Int](
      sizing = PoolSizing.Fixed(size),
      dispatch = DispatchPolicy.FirstAvailable,
      limits = limits
    ) { _ =>
      ManagedSession.inMemory[Int, Int]((_, n) => n * 10)
    }
    cutoff <- Clock.deadline(5.seconds)
    budget <- Clock.deadline(10.seconds)
    fast <- pool.call(
      2,
      priority = CallPriority.Interactive,
      admission = AdmissionPolicy.WaitUntil(cutoff),
      deadline = Some(budget)
    )
    normal <- pool.call(4, priority = CallPriority.Batch)
    alreadyPast <- Clock.deadline(Duration.Zero)
    expired <- Abort.run[ManagedPoolError](pool.call(9, deadline = Some(alreadyPast)))
    _ <- pool.shutdown
    phase = expired.failure.toOption.collect { case ManagedPoolError.Expired(p) => p }
  yield AvailableSummary(fast, normal, phase)
```

- `DispatchPolicy.FirstAvailable` tracks single-use ready credits in longest-idle
  order and supports both fixed and elastic pools (`PoolSizing.Elastic` grows on
  sustained independent demand when all active slots are busy).
- Separate `QueueLimits(pending, waiters)` bound queued work and blocked producers
  independently, promoting blocked producers strictly in FIFO order as pending
  permits open.
- Request deadlines use a single-authority `Clock.Deadline` across `Admission`,
  `Queued` (including membership handoff), and `Execution` phases; cancelling a
  running caller detaches it without interrupting the worker while retaining the
  original deadline, and simultaneous deadline expiry beats a late reply.

## Isolated named service directories

```scala
// example:named-service-directory
final case class DirectorySummary(
    services: Vector[ServiceName],
    searchReply: String,
    renderReply: String,
    unknownMissing: Boolean
)

def runNamedServiceDirectory(
    platform: ManagedWorkerPlatform
): DirectorySummary < (Async & Scope & Abort[Any]) =
  for
    size <- Abort.get(PoolSize.of(1))
    limits <- Abort.get(QueueLimits.of(pending = 2, waiters = 1))
    searchPool <- platform.managedPool[String, String](
      PoolSizing.Fixed(size),
      DispatchPolicy.FirstAvailable,
      limits
    )(_ => ManagedSession.inMemory[String, String]((_, q) => s"search:$q"))
    renderPool <- platform.managedPool[String, String](
      PoolSizing.Fixed(size),
      DispatchPolicy.FirstAvailable,
      limits
    )(_ => ManagedSession.inMemory[String, String]((_, q) => s"render:$q"))
    searchName <- Abort.get(ServiceName.parse("search"))
    renderName <- Abort.get(ServiceName.parse("render"))
    missingName <- Abort.get(ServiceName.parse("billing"))
    directory <- Abort.get(
      ServiceDirectory.of(Vector(searchName -> searchPool, renderName -> renderPool))
    )
    searchReply <- directory.call(searchName, "actors")
    renderReply <- directory.call(renderName, "report")
    missing <- Abort.run[ServiceCallError](directory.call(missingName, "invoice"))
    names = directory.services
    _ <- directory.shutdown
  yield DirectorySummary(
    services = names,
    searchReply = searchReply,
    renderReply = renderReply,
    unknownMissing = missing.failure.contains(ServiceCallError.UnknownService(missingName))
  )
```

- `ServiceName.parse` enforces case-sensitive 1..128 ASCII letter-first service
  identifiers (`[A-Za-z][A-Za-z0-9_.-]*`) with typed `InvalidServiceName` rules.
- `ServiceDirectory.of` rejects both duplicate service names
  (`ServiceError.DuplicateService`) and distinct service names aliasing the same
  `ManagedPool` instance (`ServiceError.DuplicatePool`), guaranteeing unconditional
  queue and admission isolation between registered services.
- `directory.shutdown` shuts down every registered pool cleanly.

## Opt-in coalescing of waiting reads and idempotent retries (J2.16)

```scala
// example:coalescing-and-retry
final case class CoalesceAndRetrySummary(
    sharedReplyA: String,
    sharedReplyB: String,
    sharedInvocations: Int,
    recoveredReply: String
)

def runCoalescingAndRetry(
    platform: ManagedWorkerPlatform
): CoalesceAndRetrySummary < (Async & Scope & Abort[Any]) =
  for
    size <- Abort.get(PoolSize.of(1))
    limits <- Abort.get(QueueLimits.of(pending = 4, waiters = 1))
    maxRetries <- Abort.get(RetryCount.of(2))
    delay <- Abort.get(TimeLimit.ofMillis(10))
    budget <- Abort.get(RetryBudget.of(maxRetries, Vector(delay)))
    holdStarted <- Fiber.Promise.init[Unit, Any]
    holdRelease <- Fiber.Promise.init[Unit, Any]
    profileRuns <- AtomicInt.init(0)
    retryAttempts <- AtomicInt.init(0)
    retryPolicy = WorkerRetryPolicy.Idempotent(
      budget = budget,
      retryable = {
        case ManagedPoolError.Failed(_) => true
        case _ => false
      }
    )
    pool <- platform.managedPoolWithCoalescing[String, String](
      sizing = PoolSizing.Fixed(size),
      dispatch = DispatchPolicy.FirstAvailable,
      limits = limits,
      coalesce = (a, b) => a == b,
      spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
    ) { _ =>
      ManagedSession.inMemory[String, String]((_, req) =>
        req match
          case "hold" =>
            holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("held")
          case "tenant-a:profile" =>
            profileRuns.incrementAndGet.andThen(s"ok:$req")
          case "flaky-read" =>
            retryAttempts.incrementAndGet.map { n =>
              if n == 1 then Abort.fail(new RuntimeException("transient")) else s"ok:$req"
            }
          case other => s"ok:$other"
      )
    }
    active <- Fiber.init(pool.call("hold"))
    _ <- holdStarted.get
    fa <- Fiber.init(pool.call("tenant-a:profile"))
    fb <- Fiber.init(pool.call("tenant-a:profile"))
    _ <- moonrockz.lander.testkit.Waits.eventually(pool.metrics)(_.pending.value == 2)
    _ <- holdRelease.completeUnitDiscard
    _ <- active.get
    a <- fa.get
    b <- fb.get
    runs <- profileRuns.get
    recovered <- pool.callWithRetry("flaky-read", retryPolicy)
    _ <- pool.shutdown
  yield CoalesceAndRetrySummary(a, b, runs, recovered)
  end for
end runCoalescingAndRetry
```

- `managedPoolWithCoalescing` keeps coalescing off by default (`managedPool`
  never merges waiting calls) and only merges waiting requests of the same
  priority tier and routing owner when the caller-supplied `coalesce` predicate
  declares them fully interchangeable (including caller authorization and
  freshness context). Each caller keeps its own pending permit, `Clock.Deadline`,
  and independent cancellation.
- `WorkerRetryPolicy.NoRetry` remains the default on every `ManagedPool`,
  `ProgressivePool`, and `ServiceDirectory`. Opting in via `callWithRetry` with
  `WorkerRetryPolicy.Idempotent(budget, retryable)` retries only failures accepted by
  the classifier within `maxRetries` and the caller's original absolute
  `Clock.Deadline` and never replays worker `Abort.panic` defects. Built-in
  pools wake waiting retries immediately on pool shutdown; custom external
  `ManagedPool` implementations using the default `callWithRetry` fallback stop
  on the next attempt boundary.

## Progressive partial replies and opt-in session heartbeats (J2.16)

```scala
// example:progressive-and-heartbeats
final case class ProgressiveHeartbeatSummary(
    partials: Vector[String],
    finalReply: String,
    probedReply: Int,
    probeObserved: Boolean
)

def runProgressiveAndHeartbeats(
    platform: ManagedWorkerPlatform
): ProgressiveHeartbeatSummary < (Async & Scope & Abort[Any]) =
  val partials = scala.collection.mutable.ArrayBuffer.empty[String]
  for
    size <- Abort.get(PoolSize.of(1))
    limits <- Abort.get(QueueLimits.of(pending = 2, waiters = 1))
    interval <- Abort.get(TimeLimit.ofMillis(10))
    maxMissed <- Abort.get(MissedProbeLimit.of(2))
    heartbeat = HeartbeatSpec.of(interval, maxMissed)
    probeSeen <- Fiber.Promise.init[Unit, Any]
    progPool <- platform.progressivePool[String, String, String](
      sizing = PoolSizing.Fixed(size),
      dispatch = DispatchPolicy.FirstAvailable,
      limits = limits
    ) { _ =>
      ProgressiveSession.inMemory[String, String, String]((_, req, emit) =>
        Sync.defer {
          emit(s"$req:parsed")
          emit(s"$req:compiled")
          s"$req:ready"
        }
      )
    }
    finalReply <- progPool.call(
      "module-a",
      onPartial = p => partials.synchronized { val _ = partials += p }
    )
    _ <- progPool.shutdown
    probedPool <- platform.managedPool[Int, Int](
      sizing = PoolSizing.Fixed(size),
      dispatch = DispatchPolicy.FirstAvailable,
      limits = limits,
      spec = WorkerSpec.default.withHeartbeat(heartbeat)
    ) { _ =>
      ManagedSession
        .inMemory[Int, Int]((_, n) => n * 2)
        .map(_.withProbe(() => probeSeen.completeUnitDiscard))
    }
    probedReply <- probedPool.call(21)
    _ <- probeSeen.get
    _ <- probedPool.shutdown
  yield ProgressiveHeartbeatSummary(partials.toVector, finalReply, probedReply, true)
  end for
end runProgressiveAndHeartbeats
```

- `ProgressivePool` and `ProgressiveSession` stream ordered typed partial
  updates `P` to `onPartial` before the final reply `A`. Once a call settles,
  times out, cancels, fails, exits naturally, or the pool shuts down, its
  emission gate closes before settlement is published so late post-terminal
  updates are dropped.
- Heartbeats are disabled by default (`WorkerSpec.default.heartbeat == None`),
  skipping heartbeat scheduling and probes for local in-process workers.
  Configuring both `WorkerSpec.withHeartbeat(HeartbeatSpec.of(interval, maxMissed))`
  and `ManagedSession.withProbe` (or `ProgressiveSession.withProbe`) runs
  liveness probes only while the slot is idle (`Ready`), resets consecutive
  misses on a healthy probe, fences probes before incoming calls or teardown
  touch the session adapter, and kills unresponsive sessions strictly before
  emitting `WorkerEvent.UnexpectedExit`.

Extend `moonrockz.lander.actors.tck.ElasticWorkerContract`,
`moonrockz.lander.actors.tck.RendezvousAndPolicyContract`,
`moonrockz.lander.actors.tck.ServiceDirectoryContract`,
`moonrockz.lander.actors.tck.CoalescingAndRetryContract`, and
`moonrockz.lander.actors.tck.ProgressiveAndHeartbeatContract` with a
`ManagedWorkerPlatform`. Run the built-in implementation across all three targets
with `sbt "actorsTckJVM/testFull; actorsTckJS/testFull; actorsTckNative/testFull"`.
