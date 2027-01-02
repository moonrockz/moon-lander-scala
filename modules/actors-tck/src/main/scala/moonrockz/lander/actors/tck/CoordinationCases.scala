package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

private[tck] trait CoordinationCases:
  self: ActorPlatformContract =>

  "R90 R93 R100 R102 board rows retain input order across independent slots" in check {
    for
      gate1 <- gate
      workers <- platform.pool[Int, Int](size(2), routing = Routing.Keyed(_.toLong)) { slot =>
        WorkerSession(n =>
          if slot == 0 then gate1.get.andThen(n * 2) else gate1.completeUnitDiscard.andThen(n * 2)
        )
      }
      board <- platform.mapReduce(Vector(2, 1, 4), two)((_, n, d) =>
        Abort.run[WorkerError](workers.call(n, deadline = d))
      )(rows => rows.map(_._2))
    yield assert(board.reduced == Vector(4, 2, 8) && board.report.status == GatherStatus.Satisfied)
  }

  private def branches(n: Int): Vector[Branch[Int]] = Vector.tabulate(n) { i =>
    Branch(must(BranchId.parse(s"row$i")), i)
  }
  private def quorum(n: Int) =
    CompletionPolicy.Quorum(must(QuorumCount.of(n)))
  private def ok(n: Int): Result[String, Int] = Result.succeed(n)

  "R90 invalid scatter plans fail before invocation" in check {
    val branch = branches(1).head
    for
      started <- AtomicInt.init(0)
      errors <- Kyo.foreach(
        Vector(
          (Vector.empty[Branch[Int]], CompletionPolicy.All),
          (Vector(branch, branch), CompletionPolicy.All),
          (Vector(branch), quorum(2))
        )
      ) { (input, policy) =>
        Abort.run[CoordinationError](
          platform.gather(input, two, policy)((_, _) => started.incrementAndGet.map(ok))
        )
      }
      count <- started.get
    yield
      assert(errors.forall(_.isFailure) && count == 0)
      assert(errors.head.failure.contains(CoordinationError.EmptyBranches))
      assert(errors(1).failure.contains(CoordinationError.DuplicateBranch(branch.id)))
    end for
  }

  "R90 R93 six branches never exceed two and reduce by original index" in check {
    for
      busy <- AtomicInt.init(0)
      peak <- AtomicInt.init(0)
      started <- gate
      releases <- Kyo.foreach(Vector(0, 1, 2))(_ => gate)
      out <- platform.mapReduce((0 until 6).toVector, two) { (i, n, _) =>
        Sync.ensure(busy.decrementAndGet.unit) {
          for
            concurrent <- busy.incrementAndGet
            _ <- peak.updateAndGet(_.max(concurrent))
            _ <- if concurrent == 2 then started.completeUnitDiscard else started.get
            _ <- if i % 2 == 0 then releases(i / 2).get else releases(i / 2).completeUnitDiscard
          yield ok(n * 10)
        }
      }(identity)
      max <- peak.get
    yield
      assert(max == 2)
      assert(out.reduced == Vector.tabulate(6)(i => i -> (i * 10)))
  }

  "R91 first success cancels active and pending siblings" in check {
    for
      entered <- gate
      released <- gate
      invoked <- AtomicRef.init(Set.empty[Int])
      result <- platform.gather(branches(4), two, CompletionPolicy.FirstSuccessful) { (b, _) =>
        invoked.updateAndGet(_ + b.payload).andThen {
          if b.payload == 0 then
            Sync.ensure(released.completeUnitDiscard)(
              entered.completeUnitDiscard.andThen(Async.never)
            )
          else entered.get.andThen(ok(b.payload))
        }
      }
      _ <- released.get
      calls <- invoked.get
    yield
      assert(calls == Set(0, 1) && result.status == GatherStatus.Satisfied)
      assert(
        result.entries.map(_.outcome) == Vector(
          BranchOutcome.Cancelled,
          BranchOutcome.Succeeded(1),
          BranchOutcome.Cancelled,
          BranchOutcome.Cancelled
        )
      )
  }

  "R91 impossible quorum and All stop on required failure, BestEffort retains typed errors" in check {
    for reports <- Kyo.foreach(
        Vector(CompletionPolicy.All, quorum(3), CompletionPolicy.BestEffort, quorum(1))
      ) { policy =>
        platform.gather(branches(4), FanOutLimit.one, policy) { (b, _) =>
          if b.payload < 2 then Result.fail[String, Int]("offline") else ok(b.payload)
        }
      }
    yield
      assert(reports.take(2).forall(_.status == GatherStatus.Failed))
      assert(reports.head.entries.tail.forall(_.outcome == BranchOutcome.Cancelled))
      assert(
        reports(1).entries.map(_.outcome) == Vector(
          BranchOutcome.Failed("offline"),
          BranchOutcome.Failed("offline"),
          BranchOutcome.Cancelled,
          BranchOutcome.Cancelled
        )
      )
      assert(
        reports(2).succeeded.map(_._2) == Vector(2, 3) && reports(
          2
        ).status == GatherStatus.Satisfied
      )
      assert(
        reports(3).succeeded.map(_._2) == Vector(2) && reports(3).status == GatherStatus.Satisfied
      )
  }

  "R92 cancellation releases each active branch and never starts the backlog" in check {
    for
      starts <- AtomicInt.init(0)
      cleanup <- Kyo.foreach(Vector(0, 1))(_ => gate)
      call <- Fiber.init(platform.gather[Int, String, Int](branches(4), two) { (b, _) =>
        Sync.ensure(cleanup(b.payload).completeUnitDiscard)(
          starts.incrementAndGet.andThen(Async.never)
        )
      })
      _ <- await(starts.get.map(_ == 2))
      _ <- call.interruptAwait
      _ <- Kyo.foreachDiscard(cleanup)(_.get)
      started <- starts.get
      result <- call.getResult
    yield assert(started == 2 && result.panic.exists(_.isInstanceOf[Interrupted]))
  }

  "R92 zero budget and simultaneous completion expire without launching the next row" in Clock
    .withTimeControl { time =>
      check {
        for
          deadline <- Clock.deadline(10.millis)
          invoked <- AtomicInt.init(0)
          call <- Fiber.init(
            platform.gather(branches(3), FanOutLimit.one, deadline = Some(deadline)) { (b, d) =>
              if d != Some(deadline) then ok(-1)
              else invoked.incrementAndGet.andThen(Async.sleep(10.millis)).andThen(ok(b.payload))
            }
          )
          _ <- time.awaitPendingSleepers(2)
          _ <- time.advance(9.millis, Duration.Zero)
          before <- call.poll
          _ <- time.advance(1.millis, Duration.Zero)
          result <- call.get
          expired <- platform.gather(branches(3), two, deadline = Some(deadline))((_, _) =>
            invoked.incrementAndGet.map(ok)
          )
          count <- invoked.get
        yield
          assert(before.isEmpty && count == 1)
          assert(
            result.status == GatherStatus.Expired && result.entries.forall(
              _.outcome == BranchOutcome.Expired
            )
          )
          assert(
            expired.status == GatherStatus.Expired && expired.entries.forall(
              _.outcome == BranchOutcome.Expired
            )
          )
      }
    }

  "R91 R92 R103 a worker and BestEffort share the same deadline" in Clock.withTimeControl { time =>
    check {
      for
        deadline <- Clock.deadline(10.millis)
        workers <- platform.pool[Int, Int](size(1))(_ =>
          WorkerSession(n => if n == 0 then n else Async.sleep(10.millis).andThen(n))
        )
        call <- Fiber.init(
          platform.mapReduce(
            Vector(0, 1, 2),
            FanOutLimit.one,
            CompletionPolicy.BestEffort,
            Some(deadline)
          )((_, n, d) => Abort.run[WorkerError](workers.call(n, deadline = d)))(_.map(_._2))
        )
        _ <- time.awaitPendingSleepers(3)
        _ <- time.advance(10.millis, Duration.Zero)
        report <- call.get
      yield
        assert(report.reduced == Vector(0) && report.report.status == GatherStatus.Satisfied)
        assert(report.report.entries.tail.forall(_.outcome == BranchOutcome.Expired))
    }
  }

  "R91 defects preserve their cause and do not lose other BestEffort replies" in check {
    val cause = new RuntimeException("defect")
    for result <- platform.gather(branches(2), two, CompletionPolicy.BestEffort) { (branch, _) =>
        if branch.payload == 0 then throw cause else ok(1)
      }
    yield assert(
      result.entries.map(_.outcome) == Vector(
        BranchOutcome.Defect(cause),
        BranchOutcome.Succeeded(1)
      )
    )
  }
end CoordinationCases
