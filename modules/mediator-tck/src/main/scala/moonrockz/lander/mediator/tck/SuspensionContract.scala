package moonrockz.lander.mediator.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.mediator.*
import moonrockz.lander.testkit.must

/** Control the scheduler at public boundaries. Never infer a completed handler from elapsed wall
  * time.
  */
abstract class SuspensionContract extends Test[Async]:
  /** Factory for the implementation under test. */
  def mediator: Mediator

  private type Trace = AtomicRef[Vector[String]]
  private def trace = AtomicRef.init(Vector.empty[String])
  private def note(t: Trace, s: String) = t.updateAndGet(_ :+ s).unit
  private def budget(ms: Int)(using Frame) = must(TimeLimit.ofMillis(ms))
  final private case class Ping(text: String)
  final private case class Closed(text: String)
  final private case class Services(greeting: String, events: Trace)

  // Give a follow-up dispatch its own clock. The previous timeout may still be
  // retiring when that dispatch starts and must not count as its pending sleep.
  // Nested withTimeControl reuses the active clock, so reset the binding first.
  private def isolatedClock[A, S](f: Clock.TimeControl => A < S): A < (Sync & S) =
    Clock.let(Clock.live)(Clock.withTimeControl(f))

  private def ping(wait: Duration) = mediator.sender[Services, Ping, String, Closed] { (ctx, q) =>
    note(ctx.events, "ping start")
      .andThen(Async.sleep(wait))
      .andThen(note(ctx.events, "ping end"))
      .andThen(ctx.greeting + ": " + q.text)
  }
  private def layer(label: String): Middleware[Services, Ping, String, Closed] =
    (ctx, q, next) =>
      note(ctx.events, label + " in")
        .andThen(next(q))
        .map(r => note(ctx.events, label + " out").andThen(r))

  "j27.wrap R514 R521 R522 R524 R526 suspended ping uses the caller's greeting under two layers" in Clock
    .withTimeControl { time =>
      Scope.run {
        val sender =
          ping(10.millis).use(layer("A")).use(layer("B")).use(Middleware.timeout(budget(1000)))
        for
          t <- trace
          call <- Fiber.init(sender.send(Services("Pong", t), Ping("Hello")))
          _ <- time.awaitPendingSleepers(2)
          before <- t.get
          _ <- time.advance(10.millis, Duration.Zero)
          answer <- call.getResult
          done <- t.get
          greeting <- isolatedClock { fresh =>
            for
              ann <- Fiber.init(ping(1.millis).send(Services("Hello", t), Ping("Ann")))
              _ <- fresh.awaitPendingSleepers(1)
              _ <- fresh.advance(1.millis, Duration.Zero)
              greeting <- ann.getResult
            yield greeting
          }
        yield
          assert(before == Vector("A in", "B in", "ping start"))
          assert(answer == Result.succeed("Pong: Hello"))
          assert(done == before ++ Vector("ping end", "B out", "A out"))
          assert(greeting == Result.succeed("Hello: Ann"))
        end for
      }
    }

  "j27.exit R521 R523 R529 R531 a 1000 ms wait stops at the original 1 or 50 ms deadline" in
    Kyo.foreachDiscard(Vector(1, 50)) { ms =>
      Clock.withTimeControl { time =>
        Scope.run {
          val limit = budget(ms)
          for
            t <- trace
            released <- Fiber.Promise.init[Unit, Any]
            slow = ping(1000.millis)
              .use(Middleware.timeout(limit))
              .use(
                Middleware.ensuring((ctx, _) =>
                  note(ctx.events, "finally").andThen(released.completeUnitDiscard)
                )
              )
              .use(Middleware.after((ctx, _, _) => note(ctx.events, "unexpected")))
              .use(Middleware.ensuring((ctx, _) => note(ctx.events, "ping stopped")))
            start <- Clock.now
            call <- Fiber.init(slow.send(Services("Pong", t), Ping("Hello")))
            _ <- time.awaitPendingSleepers(2)
            _ <- time.advance((ms - 1).millis, Duration.Zero)
            before <- call.poll
            _ <- time.advance(1.millis, Duration.Zero)
            out <- call.getResult
            end <- Clock.now
            _ <- released.get
            _ <- time.advance(1000.millis, Duration.Zero)
            seen <- t.get
          yield
            assert(before.isEmpty && out == Result.fail(MediatorError.TimedOut(limit)))
            assert(end == start + ms.millis)
            assert(seen == Vector("ping start", "ping stopped", "finally"))
          end for
        }
      }
    }

  "j27.exit R515 R520 R529 own deadline is an ordinary error on send and in the first slot" in Clock
    .withTimeControl { time =>
      Scope.run {
        val closed = Closed("own limit")
        val limited = mediator
          .sender[Trace, String, Unit, Closed] { (_, _) =>
            Async.timeoutWithError[Closed, Unit, Any](10.millis, Result.Failure(closed))(
              Async.sleep(1000.millis)
            )
          }
          .use(Middleware.timeout(budget(Int.MaxValue)))
        val topic = mediator
          .topic[Trace, String, Closed](limited.send)
          .add((t, who) => note(t, "two start " + who).andThen(note(t, "two end " + who)))
        for
          t <- trace
          send <- Fiber.init(limited.send(t, "a"))
          _ <- time.awaitPendingSleepers(3)
          _ <- time.advance(10.millis, Duration.Zero)
          local <- send.getResult
          result <- isolatedClock { fresh =>
            for
              call <- Fiber.init(topic.publish(t, "Ann"))
              _ <- fresh.awaitPendingSleepers(3)
              _ <- fresh.advance(10.millis, Duration.Zero)
              result <- call.getResult
            yield result
          }
          log <- t.get
        yield
          assert(local == Result.fail(closed))
          assert(log == Vector("two start Ann", "two end Ann"))
          result match
            case Result.Failure(MediatorError.PublishFailed(r)) =>
              assert(r.handlers == 2 && r.failures.map(_.position) == Vector(1))
              assert(r.failures.head.cause == Result.fail(closed))
            case _ => fail("subscriber deadline replaced the publication")
        end for
      }
    }

  "j27.exit R519 R523 R529 cancellation bypasses error recovery, stops the wait and skips after" in Clock
    .withTimeControl { time =>
      Scope.run {
        val sender = ping(1000.millis)
          .use((ctx, q, next) =>
            Abort.run[Closed | MediatorError](next(q)).map { result =>
              if result.isSuccess then Abort.get(result)
              else note(ctx.events, "caught").andThen("caught")
            }
          )
          .use(Middleware.ensuring((ctx, _) => note(ctx.events, "finally")))
          .use(Middleware.after((ctx, _, _) => note(ctx.events, "after")))
          .use(Middleware.ensuring((ctx, _) => note(ctx.events, "ping stopped")))
        for
          t <- trace
          call <- Fiber.init(sender.send(Services("Pong", t), Ping("Hello")))
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(50.millis, Duration.Zero)
          _ <- call.interruptAwait
          out <- call.getResult
          _ <- time.advance(1000.millis, Duration.Zero)
          seen <- t.get
        yield
          assert(out.panic.exists(_.isInstanceOf[Interrupted]))
          assert(seen == Vector("ping start", "ping stopped", "finally"))
      }
    }

  "j27.publish R517 R518 R524 R531 overlapping subscribers finish at the last virtual deadline" in
    Kyo.foreachDiscard(Vector((200, 10), (100, 10), (10, 10), (100, 5))) { (slow, fast) =>
      Clock.withTimeControl { time =>
        Scope.run {
          for
            t <- trace
            finished <- Fiber.Promise.init[Unit, Any]
            topic = mediator
              .topic[Services, String, Closed]((c, _) =>
                Async.sleep(slow.millis).andThen(note(c.events, "one " + c.greeting))
              )
              .add((c, _) =>
                Async
                  .sleep(fast.millis)
                  .andThen(note(c.events, "two " + c.greeting))
                  .andThen(finished.completeUnitDiscard)
              )
            start <- Clock.now
            call <- Fiber.init(topic.publishConcurrent(Services("Hi", t), "Ann"))
            _ <- time.awaitPendingSleepers(2)
            pending <- call.poll
            _ <- time.advance(fast.millis, Duration.Zero)
            _ <- finished.get
            early <- t.get
            _ <- time.advance((slow - fast).millis, Duration.Zero)
            out <- call.getResult
            end <- Clock.now
            log <- t.get
          yield
            assert(pending.isEmpty && out.isSuccess)
            if fast < slow then assert(early == Vector("two Hi"))
            assert(end == start + slow.millis)
            assert(log.sorted == Vector("one Hi", "two Hi"))
        }
      }
    }

  "j27.publish R517 R531 the third failure arrives first but its position stays third" in
    Kyo.foreachDiscard(Vector((200, 100, 10), (100, 50, 10), (10, 5, 5))) { (last, middle, first) =>
      Clock.withTimeControl { time =>
        Scope.run {
          for
            t <- trace
            three <- Fiber.Promise.init[Unit, Any]
            two <- Fiber.Promise.init[Unit, Any]
            topic = mediator
              .topic[Trace, String, Closed]((ctx, s) =>
                Async
                  .sleep(last.millis)
                  .andThen(note(ctx, "one end " + s))
                  .andThen(Abort.fail(Closed("one")))
              )
              .add((ctx, s) =>
                Async
                  .sleep(middle.millis)
                  .andThen(note(ctx, "two end " + s))
                  .andThen(two.completeUnitDiscard)
              )
              .add((ctx, s) =>
                Sync.ensure(three.completeUnitDiscard) {
                  Async
                    .sleep(first.millis)
                    .andThen(note(ctx, "three end " + s))
                    .andThen(Abort.fail(Closed("three")))
                }
              )
            call <- Fiber.init(topic.publishConcurrent(t, "Ann"))
            _ <- time.awaitPendingSleepers(3)
            _ <- time.advance(first.millis, Duration.Zero)
            _ <- three.get
            _ <- time.advance((middle - first).millis, Duration.Zero)
            _ <- two.get
            before <- call.poll
            _ <- time.advance((last - middle).millis, Duration.Zero)
            out <- call.getResult
            seen <- t.get
          yield
            assert(before.isEmpty && seen.last == "one end Ann")
            if first < middle then
              assert(seen == Vector("three end Ann", "two end Ann", "one end Ann"))
            out match
              case Result.Failure(MediatorError.PublishFailed(r)) =>
                assert(r.handlers == 3 && r.failures.map(_.position) == Vector(1, 3))
                assert(
                  r.failures.map(_.cause.failureOrPanic) == Vector(Closed("one"), Closed("three"))
                )
              case _ => fail("expected two failures")
        }
      }
    }

  "j27.exit R514 R515 R523 R529 suspended application errors keep identity through the longest deadline" in Clock
    .withTimeControl { time =>
      Scope.run {
        val closed = Closed("closed")
        val fails = mediator
          .sender[Trace, Ping, String, Closed] { (t, _) =>
            Async.sleep(10.millis).andThen(note(t, "handler failed")).andThen(Abort.fail(closed))
          }
          .use(Middleware.timeout(budget(Int.MaxValue)))
          .use(Middleware.ensuring((t, _) => note(t, "finally")))
          .use(Middleware.after((t, _, _) => note(t, "unexpected")))
        for
          t <- trace
          call <- Fiber.init(fails.send(t, Ping("Hello")))
          _ <- time.awaitPendingSleepers(2)
          _ <- time.advance(10.millis, Duration.Zero)
          result <- call.getResult
          seen <- t.get
          typed <- isolatedClock { fresh =>
            for
              valid <- Fiber.init(ping(10.millis).send(Services("Pong", t), Ping("typed")))
              _ <- fresh.awaitPendingSleepers(1)
              _ <- fresh.advance(10.millis, Duration.Zero)
              typed <- valid.getResult
            yield typed
          }
        yield
          assert(result.failure.exists { case e: Closed => e eq closed; case _ => false })
          assert(seen == Vector("handler failed", "finally"))
          assert(typed == Result.succeed("Pong: typed"))
        end for
      }
    }

  "j27.exit R519 R523 failing subscriber cleanup cannot restart sequential or mask concurrent cancellation" in
    Kyo.foreachDiscard(Vector(false, true)) { concurrent =>
      Clock.withTimeControl { time =>
        Scope.run {
          for
            t <- trace
            left <- Fiber.Promise.init[Unit, Any]
            right <- Fiber.Promise.init[Unit, Any]
            cleanup = (signal: Fiber.Promise[Unit, Any]) =>
              Middleware.ensuring[Trace, String, Unit, Closed]((ctx, _) =>
                note(ctx, "cleanup stopped")
                  .andThen(signal.completeUnitDiscard)
                  .andThen(Sync.defer(throw new RuntimeException("cleanup")))
              )
            slow = mediator.sender[Trace, String, Unit, Closed]((ctx, _) =>
              note(ctx, "cleanup start")
                .andThen(Async.sleep(1000.millis))
                .andThen(note(ctx, "unexpected"))
            )
            first = mediator.topic[Trace, String, Closed](slow.use(cleanup(left)).send)
            topic =
              if concurrent then first.add(slow.use(cleanup(right)).send)
              else first.add((ctx, _) => note(ctx, "next start"))
            call <- Fiber.init(if concurrent then topic.publishConcurrent(t, "a")
            else topic.publish(t, "a"))
            n = if concurrent then 2 else 1
            _ <- time.awaitPendingSleepers(n)
            _ <- time.advance(50.millis, Duration.Zero)
            _ <- call.interruptAwait
            _ <- left.get
            _ <- if concurrent then right.get else Sync.defer(())
            result <- call.getResult
            _ <- time.advance(1000.millis, Duration.Zero)
            seen <- t.get
          yield
            assert(result.panic.exists(_.isInstanceOf[Interrupted]))
            assert(seen == Vector.fill(n)("cleanup start") ++ Vector.fill(n)("cleanup stopped"))
        }
      }
    }

  "j27.exit R515 R519 send preserves the handler's own cleanup error just like direct invocation" in Scope
    .run {
      val cleanup = Closed("cleanup")
      // Like a cooperative cancellation token, the context lets the handler
      // observe cancellation without interrupting the dispatch fiber itself.
      def observe(send: Boolean) = Scope.run {
        for
          entered <- Fiber.Promise.init[Unit, Any]
          cancellation <- Fiber.Promise.init[Unit, Any]
          handler = (signal: Fiber[Unit, Any], _: String) =>
            entered.completeUnitDiscard.andThen(signal.getResult).map { exit =>
              if exit.panic.exists(_.isInstanceOf[Interrupted]) then Abort.fail(cleanup)
              else ()
            }
          sender = mediator.sender[Fiber[Unit, Any], String, Unit, Closed](handler)
          running <- Fiber.init(if send then sender.send(cancellation, "a")
          else handler(cancellation, "a"))
          _ <- entered.get
          _ <- cancellation.interruptAwait
          result <- running.getResult
        yield result
      }
      for
        direct <- observe(false)
        sent <- observe(true)
      yield
        assert(direct == Result.fail(cleanup))
        assert(sent == direct)
    }

  "j27.exit R519 R523 interrupting the sending fiber wins even if its cleanup fails" in Scope.run {
    for
      t <- trace
      entered <- Fiber.Promise.init[Unit, Any]
      sender = mediator
        .sender[Trace, String, Unit, Closed]((ctx, key) =>
          note(ctx, "start " + key).andThen(entered.completeUnitDiscard).andThen(Async.never[Unit])
        )
        .use(
          Middleware.ensuring((ctx, key) =>
            note(ctx, "stopped " + key).andThen(Sync.defer(throw new RuntimeException("cleanup")))
          )
        )
      send <- Fiber.init(sender.send(t, "a"))
      _ <- entered.get
      _ <- send.interruptAwait
      result <- send.getResult
      log <- t.get
    yield
      assert(result.panic.exists(_.isInstanceOf[Interrupted]))
      assert(log == Vector("start a", "stopped a"))
  }

  "j27.exit R519 sequential cancellation at the second wait cannot admit a third job" in Clock
    .withTimeControl { time =>
      Scope.run {
        def job(name: String, wait: Duration): (Trace, String) => Dispatch[Closed, Unit] =
          (ctx, key) =>
            Sync.ensure(note(ctx, s"$name stopped $key")) {
              note(ctx, s"$name start $key")
                .andThen(Async.sleep(wait))
                .andThen(note(ctx, s"$name end $key"))
                .andThen(if name == "one" then Abort.fail(Closed(name)) else ())
            }
        val topic = mediator
          .topic[Trace, String, Closed](job("one", 10.millis))
          .add(job("two", 1000.millis))
          .add(job("three", 10.millis))
        for
          t <- trace
          call <- Fiber.init(topic.publish(t, "a"))
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(10.millis, Duration.Zero)
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(90.millis, Duration.Zero)
          _ <- call.interruptAwait
          out <- call.getResult
          _ <- time.advance(1000.millis, Duration.Zero)
          seen <- t.get
        yield
          assert(out.panic.exists(_.isInstanceOf[Interrupted]))
          assert(
            seen == Vector(
              "one start a",
              "one end a",
              "one stopped a",
              "two start a",
              "two stopped a"
            )
          )
        end for
      }
    }
end SuspensionContract
