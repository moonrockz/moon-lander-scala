# Collect a workspace board (J2.9)

Four workspaces supply rows to a board. The first two reads can be slow.
Let any ready worker handle the next read, then display the rows in the
order the viewer selected. The same coordinator works on JVM, Scala.js
and Scala Native.

## Choose the stopping rule

Use `Actors.gather` with a `Vector[Branch[Q]]` when workspaces have their
own identities. Parse each name with `BranchId.parse`. An empty list,
a repeated ID or an impossible starting quorum fails before any read starts.
A limit from `FanOutLimit.of(2)` lets two reads run together. Omitting the
limit allows every branch to start.

| If you need | Choose | When work stops |
| --- | --- | --- |
| Every row | `CompletionPolicy.All` | The first failure or the last success |
| Any healthy replica | `CompletionPolicy.FirstSuccessful` | One success or every replica failed |
| Three confirmations | `CompletionPolicy.Quorum(k)` with `k` from `QuorumCount.of(3)` | Three successes or too few remaining candidates |
| A useful partial board | `CompletionPolicy.BestEffort` | All branches finish or the budget runs out |

Inspect `report.entries` to distinguish a typed failure, a defect, cancellation
and expiry. `report.isSatisfied` answers the policy question. A satisfied
BestEffort report can have no successful rows. `report.firstSuccess` picks the
first successful row in input order.

## Reduce four partitions

When input positions are enough, `mapReduce` supplies zero-based indices.
Here a [first-available pool](available-workers.md) returns the workspace
number plus 100. The pure reducer receives only successful pairs in index
order. For inputs 0 through 3, a successful board contains
`Vector(100, 101, 102, 103)` even when the last two reads finish first.

```scala
import kyo.*
import moonrockz.lander.actors.*

def board =
  for
    size   <- Abort.get(PoolSize.of(4))
    limits <- Abort.get(QueueLimits.of(pending = 8, waiters = 4))
    pool   <- Actors.firstAvailable[Int, Int](size, limits)(_ =>
                WorkerSession(n => n + 100))
    end    <- Clock.deadline(2.seconds)
    result <- Actors.mapReduce(Vector(0, 1, 2, 3), deadline = Some(end)) {
                (_, item, budget) =>
                  Abort.run[WorkerError](pool.call(item, CallPriority.Interactive, budget))
              }(_.map(_._2))
  yield result
```

Run this inside a Kyo scope. Check `result.isSatisfied` as well as
`result.reduced` before publishing a board that requires every row.
Forward the same deadline to the worker so that admission, startup and
execution consume the original budget. An expired budget prevents new reads.

## Inspect decisions without running workers

`GatherState.create[String, Int](ids, policy, limit)` checks the plan.
Call `step(GatherEvent.Start)` to obtain a new immutable state and ordered
launch actions. Always step the returned state. For three active replicas
under FirstSuccessful, a success from the second replica emits
`CancelActive` for the first and third, then `Complete(Satisfied)`.
A late reply emits no further action. Check `isSettled` before treating a
snapshot as final. An unfinished snapshot projects missing rows as cancelled.

## Wait for cleanup

The live coordinator requests interruption of outstanding branches before
joining them. A normal return includes branch cleanup. For an externally
interrupted gather started with `Fiber.init`, leave the enclosing `Scope.run`
before inspecting cleanup effects. An interrupted fiber result alone can
arrive sooner. A worker session belongs to its own pool. A cancelled branch
can detach from an already running export, so use a request deadline or
close the pool to bound that work.

Run `mise run test:acceptance` for the four board scenarios. The public
`ActorPlatformContract` also exercises virtual time and interdependent
branch releases on all three targets.
