package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

private[tck] trait CoordinationParityCases:
  self: ActorPlatformContract =>

  private def id(s: String) = must(BranchId.parse(s))
  private def rows(names: String*) = names.toVector.zipWithIndex.map((s, i) => Branch(id(s), i + 1))
  private def ok(n: Int): Result[String, Int] = Result.succeed(n)

  "R557 Portable across all targets" in check {
    for
      release <- gate
      limits <- Abort.get(QueueLimits.of(8, 4))
      limit <- Abort.get(FanOutLimit.of(4))
      workers <- platform.firstAvailable[Int, Int](size(4), limits)(_ =>
        WorkerSession(n =>
          (if n < 2 then release.get else release.completeUnitDiscard).andThen(n + 100)
        )
      )
      result <- platform.mapReduce(Vector(0, 1, 2, 3), limit)((_, n, d) =>
        Abort
          .run[WorkerError](workers.call(n, CallPriority.Interactive, d))
          .map(_.mapFailure(_ => "pool-error"))
      )(_.map(_._2))
      _ <- workers.shutdown
    yield
      assert(result.isSatisfied && result.reduced == Vector(100, 101, 102, 103))
      assert(
        result.report.entries == Vector.tabulate(4)(i =>
          BranchEntry(id(i.toString), BranchOutcome.Succeeded(i + 100))
        )
      )
  }

  "R557 Deterministic reduction order" in check {
    for
      order <- AtomicRef.init(Vector.empty[Int])
      turns <- Kyo.foreach(Vector.range(0, 4))(_ => gate)
      result <- platform.mapReduce(Vector(1, 2, 3, 4)) { (i, n, _) =>
        for
          _ <- if i == 3 then Sync.defer(()) else turns(i + 1).get
          _ <- order.updateAndGet(_ :+ n)
          _ <- turns(i).completeUnitDiscard
        yield ok(n)
      }(identity)
      finished <- order.get
    yield
      assert(finished == Vector(4, 3, 2, 1))
      assert(result.isSatisfied && result.reduced == Vector(0 -> 1, 1 -> 2, 2 -> 3, 3 -> 4))
      assert(result.report.firstSuccess.contains(id("0") -> 1))
  }

  "R557 a partial reduction keeps original indices and all typed failures" in check {
    for partial <- platform.mapReduce(Vector(10, 20, 30), two, CompletionPolicy.BestEffort) {
        (i, n, _) =>
          if i == 1 then Result.fail[String, Int]("offline") else ok(n)
      }(identity)
    yield
      assert(partial.isSatisfied && partial.reduced == Vector(0 -> 10, 2 -> 30))
      assert(
        partial.report.entries.map(_.outcome) == Vector(
          BranchOutcome.Succeeded(10),
          BranchOutcome.Failed("offline"),
          BranchOutcome.Succeeded(30)
        )
      )
  }

  "R554 Invalid configuration" in check {
    val q = must(QuorumCount.of(3))
    for
      invoked <- AtomicInt.init(0)
      failures <- Kyo.foreach(
        Vector(
          (Vector.empty[Branch[Int]], CompletionPolicy.All),
          (rows("alpha", "beta", "alpha"), CompletionPolicy.All),
          (rows("alpha", "beta"), CompletionPolicy.Quorum(q)),
          (rows("beta", "alpha", "beta", "alpha"), CompletionPolicy.All)
        )
      ) { (input, policy) =>
        Abort.run[CoordinationError](
          platform.gather(input, two, policy)((_, _) => invoked.incrementAndGet.map(ok))
        )
      }
      empty <- Abort.run[CoordinationError](
        platform.mapReduce(Vector.empty[Int])((_, _, _) => invoked.incrementAndGet.map(ok))(
          identity
        )
      )
      calls <- invoked.get
    yield
      assert(calls == 0 && empty.failure.contains(CoordinationError.EmptyBranches))
      assert(failures(0).failure.contains(CoordinationError.EmptyBranches))
      assert(failures(1).failure.contains(CoordinationError.DuplicateBranch(id("alpha"))))
      assert(failures(2).failure.contains(CoordinationError.QuorumExceedsBranches(q, 2)))
      assert(failures(3).failure.contains(CoordinationError.DuplicateBranch(id("beta"))))
    end for
  }

  "R554 Concurrency bound respected" in check {
    val branches = Vector.tabulate(6)(i => Branch(id(s"b$i"), i))
    for
      running <- AtomicInt.init(0)
      peak <- AtomicInt.init(0)
      first <- gate
      release <- gate
      result <- platform.gather(branches, two) { (b, _) =>
        Sync.ensure(running.decrementAndGet.unit) {
          for
            n <- running.incrementAndGet
            _ <- peak.updateAndGet(_.max(n))
            _ <- if n == 2 then first.completeUnitDiscard else first.get
            _ <- if b.payload % 2 == 0 then release.get else release.completeUnitDiscard
          yield ok(b.payload * 10)
        }
      }
      max <- peak.get
    yield
      assert(max == 2 && result.isSatisfied)
      assert(result.succeeded == branches.map(b => b.id -> (b.payload * 10)))
    end for
  }

  // Each release requires the other sibling to have received cancellation.
  private def siblings(external: Boolean) =
    for
      started <- AtomicInt.init(0)
      cleaned <- AtomicInt.init(0)
      signals <- Kyo.foreach(Vector(0, 1))(_ => gate)
      result <- Scope.run {
        val input = if external then rows("w1", "w2") else rows("slow-a", "fast-b", "slow-c")
        val policy = if external then CompletionPolicy.All else CompletionPolicy.FirstSuccessful
        for
          call <- Fiber.init(platform.gather(input, policy = policy) { (b, _) =>
            if !external && b.payload == 2 then await(started.get.map(_ == 2)).andThen(ok(200))
            else
              val index = if b.payload == 1 then 0 else 1
              Scope.run {
                Scope
                  .ensure(
                    signals(index).completeUnitDiscard
                      .andThen(signals(1 - index).get)
                      .andThen(cleaned.incrementAndGet.unit)
                  )
                  .andThen(started.incrementAndGet)
                  .andThen(Async.never)
              }
          })
          _ <- await(started.get.map(_ == 2))
          _ <- if external then call.interruptAwait else Sync.defer(())
          outcome <- call.getResult
          atReturn <- cleaned.get
        yield (outcome, atReturn)
        end for
      }
      atExit <- cleaned.get
    yield (result._1, result._2, atExit)

  "R555 FirstSuccessful short-circuits slow branches" in check {
    siblings(false).map { case (result, atReturn, _) =>
      val report = result.getOrElse(fail("expected a report"))
      assert(
        report.isSatisfied && atReturn == 2 && report.firstSuccess.contains(id("fast-b") -> 200)
      )
      assert(
        report.entries.map(_.outcome) == Vector(
          BranchOutcome.Cancelled,
          BranchOutcome.Succeeded(200),
          BranchOutcome.Cancelled
        )
      )
    }
  }

  "R556 Caller cancels an active scatter-gather" in check {
    siblings(true).map { case (result, _, atExit) =>
      assert(result.panic.exists(_.isInstanceOf[Interrupted]) && atExit == 2)
    }
  }

  private def failFast(quorum: Boolean) =
    val input = if quorum then rows("fail-1", "fail-2", "slow-3", "slow-4") else rows("a", "b", "c")
    val policy = if quorum then CompletionPolicy.Quorum(must(QuorumCount.of(3)))
    else CompletionPolicy.All
    for
      starts <- AtomicInt.init(0)
      stops <- AtomicInt.init(0)
      report <- platform.gather(input, policy = policy) { (b, _) =>
        if b.payload <= input.size - 2 then
          await(starts.get.map(_ == 2)).andThen(Result.fail[String, Int](if quorum then
            s"failed-${b.payload}"
          else "boom"))
        else Sync.ensure(stops.incrementAndGet.unit)(starts.incrementAndGet.andThen(Async.never))
      }
      cancelled <- stops.get
    yield (report, cancelled)
  end failFast

  "R555 Quorum settles and fails early when unreachable" in check {
    failFast(true).map { (r, count) =>
      assert(count == 2 && r.status == GatherStatus.Failed)
      assert(
        r.entries.map(_.outcome) == Vector(
          BranchOutcome.Failed("failed-1"),
          BranchOutcome.Failed("failed-2"),
          BranchOutcome.Cancelled,
          BranchOutcome.Cancelled
        )
      )
    }
  }

  "R555 All fails fast on required branch failure" in check {
    failFast(false).map { (r, count) =>
      assert(count == 2 && r.status == GatherStatus.Failed)
      assert(
        r.entries.map(_.outcome) == Vector(
          BranchOutcome.Failed("boom"),
          BranchOutcome.Cancelled,
          BranchOutcome.Cancelled
        )
      )
    }
  }

  "R555 BestEffort returns partial results at deadline" in Clock.withTimeControl { time =>
    check {
      for
        starts <- AtomicInt.init(0)
        stops <- AtomicInt.init(0)
        end <- Clock.deadline(30.millis)
        // Starting the fourth read under limit two proves both fast results have been consumed.
        run <- Fiber.init(
          platform.gather(
            rows("fast-1", "slow-2", "fast-3", "slow-4"),
            two,
            CompletionPolicy.BestEffort,
            Some(end)
          ) { (b, d) =>
            if d != Some(end) then ok(-1)
            else if b.payload % 2 == 1 then ok(b.payload * 10)
            else
              Sync.ensure(stops.incrementAndGet.unit)(starts.incrementAndGet.andThen(Async.never))
          }
        )
        _ <- await(starts.get.map(_ == 2))
        _ <- time.awaitPendingSleepers(1)
        _ <- time.advance(29.millis, Duration.Zero)
        before <- run.poll
        _ <- time.advance(1.millis, Duration.Zero)
        report <- run.get
        cancelled <- stops.get
      yield
        assert(before.isEmpty && report.isSatisfied && cancelled == 2)
        assert(
          report.entries.map(_.outcome) == Vector(
            BranchOutcome.Succeeded(10),
            BranchOutcome.Expired,
            BranchOutcome.Succeeded(30),
            BranchOutcome.Expired
          )
        )
    }
  }

  "R556 Deadline expires before remaining branches start" in Clock.withTimeControl { time =>
    check {
      for
        started <- AtomicRef.init(Set.empty[String])
        stale <- Clock.deadline(5.millis)
        _ <- time.advance(10.millis, Duration.Zero)
        old <- platform.gather(rows("first", "second"), deadline = Some(stale))((b, _) =>
          started.updateAndGet(_ + b.id.text).andThen(ok(b.payload))
        )
        calls <- started.get
        _ <- Kyo.foreachDiscard(
          Vector(
            (rows("first", "second"), FanOutLimit.one),
            (rows("first", "second", "third", "fourth"), two)
          )
        ) { (input, limit) =>
          for
            seen <- AtomicRef.init(Set.empty[String])
            end <- Clock.deadline(15.millis)
            run <- Fiber.init(platform.gather(input, limit, CompletionPolicy.BestEffort, Some(end)) {
              (b, _) =>
                seen
                  .updateAndGet(_ + b.id.text)
                  .andThen(Async.sleep(30.millis))
                  .andThen(ok(b.payload))
            })
            _ <- time.awaitPendingSleepers(limit.value + 1)
            _ <- time.advance(14.millis, Duration.Zero)
            before <- run.poll
            _ <- time.advance(1.millis, Duration.Zero)
            report <- run.get
            actual <- seen.get
          yield
            assert(
              before.isEmpty && report.isSatisfied && report.entries.forall(
                _.outcome == BranchOutcome.Expired
              )
            )
            assert(actual == input.take(limit.value).map(_.id.text).toSet)
        }
      yield assert(
        calls.isEmpty && old.status == GatherStatus.Expired && old.entries.forall(
          _.outcome == BranchOutcome.Expired
        )
      )
    }
  }
end CoordinationParityCases
