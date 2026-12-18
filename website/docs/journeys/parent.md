---
sidebar_position: 6
---

# Embed and control a host (J1.7)

A parent can shut down its child without exiting the process. Try the JVM
[Parent example](https://github.com/moonrockz/moon-lander-scala/blob/main/modules/lander/src/main/scala/moonrockz/lander/Parent.scala)
from the repository root.

```bash
mise exec -- sbt "lander/prepareParent"
mise exec -- java @target/parent.args
```

```text
Stopping Embedder
First Embedder 7
Stopping Completed
Second Completed 0
Parent alive
```

Call `plan.enclosing().start` inside a Kyo scope. In a Start hook, hand
`ctx.control` to the owner. Wait for a separate command-ready promise if
the command must run before shutdown. In the example, the first child waits
indefinitely until the parent calls `control.stopFromEmbedder(Some(seven))`,
where `seven` is a checked `ExitCode`. Await the execution for its immutable
outcome and selected code. Use `plan.enclosing().run` for a single wait.

## Who closed the host?

Add `StopReason.Embedder` to exhaustive matches. A request from application
code yields Requested. The first terminal reason survives cleanup even if
a later signal changes the selected status. Only the first stop request can
supply a code. Omission consumes that opportunity and preserves any previous
application code. A request after completion or failure cannot supply one.

In the enclosing entry, `ctx.exit(three)` followed by a request for four
selects four. A cleanup write of five then wins, even if a second request
supplies nine. The older `ServicePlan.run` keeps its first application write.
A signal takes precedence over usage or configuration errors, then other
failures, then the application code (zero by default).

Hand observers only `val token: StopToken = control.token`. In a Kyo
computation use `token.stopRequested`. A foreign callback can use
`token.stopRequestedNow()` synchronously. The owner can capture
`control.callbacks` for synchronous requests. Discard these handles when
the child returns. Their observations freeze and stale calls cannot affect
another run.
