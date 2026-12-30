# Run independent exports on available workers (J2.8)

Suppose two export workers are busy. One is building a large archive and the
other is finishing a small report. A third export can run on either worker.
Use `Actors.firstAvailable` to let the first finisher take it. If the exports
share state that must stay on a particular worker, use
[fixed keyed routing](actor-work.md) instead.

## Bound the backlog

This example accepts a function that writes an export and returns its location.
The pool starts sessions on demand. Each session uses its slot number to
identify the writer. The enclosing Kyo scope shuts the pool down.

```scala
import kyo.*
import moonrockz.lander.actors.*

def exports(write: (Int, String) => String < (Async & Abort[Throwable])) =
  for
    size   <- Abort.get(PoolSize.of(2))
    limits <- Abort.get(QueueLimits.of(pending = 8, waiters = 4))
    pool   <- Actors.firstAvailable[String, String](size, limits) { slot =>
                WorkerSession(name => write(slot, name))
              }
  yield pool
```

At most two jobs can run, eight can wait for a worker and four more producers
can wait for admission. Both queue limits must be positive. A call counts as
pending during session startup and stops counting when the worker claims it.
Check `pendingCount` and `waitingCount` separately.

Use `pool.call("monthly")` for immediate rejection with `WorkerError.Busy`
when the queue is full. Use `pool.submit("monthly", AdmissionPolicy.Suspend)`
when the caller can afford to wait. Producers advance in arrival order. A full
waiter list returns `Busy` even for a producer willing to wait.

## Give a preview a shorter admission budget

```scala
def preview(pool: AvailablePool[String, String]): String < (Async & Abort[WorkerError]) =
  for
    admitBy <- Clock.deadline(20.millis)
    finishBy <- Clock.deadline(60.seconds)
    path <- pool.submit("preview", AdmissionPolicy.WaitUntil(admitBy),
                        CallPriority.Interactive, deadline = Some(finishBy))
  yield path
```

The preview has 20 milliseconds to enter the queue. Once admitted it goes
ahead of waiting batch exports. It cannot interrupt an active export or skip
other producers waiting for admission. Each priority tier is FIFO. A steady
stream of previews can starve batches, so use separate pools if they need
independent capacity.

The original 60 seconds cover admission, initialization and execution. Create
both deadlines on the caller's Kyo clock. The phase determines the failure.

| WorkerError | What happened |
| --- | --- |
| `AdmissionTimedOut` | Either deadline elapsed before admission. |
| `Expired` | The admitted export ran out of time before invocation. A late initializer can serve another export. |
| `TimedOut` | Execution reached its deadline. The pool interrupts the job and retires its session. Check external side effects before retrying. |
| `Failed(cause)` | Initialization failed for the next pending export or the invocation failed. The session retires and the pool never replays the job. |
| `Stopping` | The pool is closing. Outstanding calls are released and new work is rejected. |

## Cancel or close

Cancelling a waiting export frees its place. Cancelling an active caller
detaches it. The export continues to occupy the session until completion,
request timeout or shutdown. Provide a request deadline to bound that work.
Use `pool.shutdown` to stop all sessions and wait for cleanup before leaving
the scope. Repeated shutdown is safe.

Run `mise run test:acceptance` for the four export scenarios. The public
`ActorPlatformContract` also checks dispatch, virtual deadlines and failure
recovery on JVM, Scala.js and Scala Native.
