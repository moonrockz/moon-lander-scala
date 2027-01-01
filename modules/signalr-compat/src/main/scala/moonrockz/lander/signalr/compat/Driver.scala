package moonrockz.lander.signalr.compat

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec
import moonrockz.lander.signalr.client.*

/** Where a client program finds its hubs, and what tells its run apart from another one. */
final case class Target(hub: HubUrl, shortHub: HubUrl, peer: PeerProfile, runKey: RunKey)

/** A text that is new for each run of a pair, so users, groups and notes of two runs on one server
  * never meet. It holds letters, digits and `-` only.
  */
final case class RunKey private (text: String) derives CanEqual

object RunKey:
  def parse(text: String): Option[RunKey] =
    val allowed = text.nonEmpty && text.length <= 40 &&
      text.forall(c => (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')
    if allowed then Some(RunKey(text)) else None

/** The scenarios as the client of this port runs them. One source for the JVM and for Scala.js.
  *
  * Each scenario does what the .NET and JavaScript fixtures do for the same name. A wait here is a
  * real time on the clock of the machine, because the peer is a real process.
  */
object Driver:
  /** Most time for one scenario, on the clock of the machine. */
  val ScenarioLimit: Duration = 15.seconds

  /** A check that did not hold. */
  final private case class Unmet(detail: String)

  private type Effects = Async & Abort[ClientError] & Abort[Unmet]
  private type Body = Unit < (Scope & Effects)

  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The driver has a value that is not valid: $result"))

  private def method(text: String): MethodName = must(MethodName.parse(text))

  /** `add` with a text where the hub wants a number. */
  private val addText: HubMethod[(String, Int), Int] =
    HubMethod.call(method("add"), Arguments.args2(Codec.string, Codec.int), Codec.int)

  /** A method that no hub of the suite has. */
  private val missing: HubMethod[Unit, Unit] =
    HubMethod.call(method("missing"), Arguments.args0, Codec.unit)

  private def unmet(detail: String): Nothing < Abort[Unmet] = Abort.fail(Unmet(detail))

  private def groupOf(text: String): GroupName < Abort[Unmet] =
    GroupName.parse(text) match
      case Result.Success(group) => group
      case _ => unmet(s"'$text' is no group name")

  private def userOf(text: String): UserId < Abort[Unmet] =
    UserId.parse(text) match
      case Result.Success(user) => user
      case _ => unmet(s"'$text' is no user ID")

  private def expect(holds: Boolean, detail: => String): Unit < Abort[Unmet] =
    if holds then () else unmet(detail)

  /** Try `check` every 10 milliseconds, 200 times at most. */
  private def poll[S](check: => Boolean < S, tries: Int = 200): Boolean < (S & Async) =
    check.map {
      case true => true
      case false =>
        if tries <= 1 then false else Async.sleep(10.millis).andThen(poll(check, tries - 1))
    }

  private def connect(
      target: Target,
      user: Option[String] = None,
      handlers: ClientHandlers = ClientHandlers.empty,
      short: Boolean = false,
      tune: ClientOptions => ClientOptions = identity
  )(using ClientTransport): HubConnection < (Scope & Async & Abort[ClientError]) =
    val token = user.map(text => must(AccessToken.parse(text)))
    val options = tune(
      ClientOptions(
        server = target.peer,
        accessToken = token.map(value => () => Some(value))
      )
    )
    HubConnection.connect(if short then target.shortHub else target.hub, handlers, options)
  end connect

  private def expectSeen(connection: HubConnection, text: String): Unit < Effects =
    poll(connection.invoke(ScenarioHub.wasSeen, text)).map(seen =>
      expect(seen, s"the server did not see $text")
    )

  /** The call fails with an error of the hub whose text names the method, and the connection stays
    * open.
    */
  private def expectHubError[A](connection: HubConnection, name: String)(
      call: => A < (Async & Abort[ClientError])
  ): Unit < Effects =
    Abort.run[ClientError](call).map {
      case Result.Failure(ClientError.HubError(text)) if text.contains(name) =>
        connection
          .invoke(ScenarioHub.add, (1, 1))
          .map(sum => expect(sum == 2, s"add(1, 1) gave $sum"))
      case Result.Failure(other) => unmet(s"the call failed with ${other.message}")
      case _ => unmet("the call completed with no error")
    }

  /** One connection of a user with the notes it got. */
  final private case class Member(connection: HubConnection, notes: AtomicRef[Vector[String]])

  /** Two connections of one user and one connection of another user. */
  private def withThree(target: Target)(body: (Member, Member, Member) => Unit < Effects)(using
      ClientTransport
  ): Body =
    def open(user: String): Member < (Scope & Async & Abort[ClientError]) =
      for
        notes <- AtomicRef.init(Vector.empty[String])
        handlers = ClientHandlers.empty.on(ScenarioHub.note)(text =>
          notes.updateAndGet(_ :+ text).unit
        )
        connection <- connect(target, Some(s"$user-${target.runKey.text}"), handlers)
        // The connect handler of the server ran before this call.
        _ <- connection.invoke(ScenarioHub.add, (0, 0))
      yield Member(connection, notes)
    for
      a <- open("ana")
      b <- open("ana")
      c <- open("bob")
      _ <- body(a, b, c)
    yield ()
  end withThree

  private def expectNotes(expected: (Member, Vector[String])*): Unit < Effects =
    val arrived = Kyo
      .foreach(expected) { case (member, notes) => member.notes.get.map(_.length >= notes.length) }
      .map(_.forall(identity))
    poll(arrived)
      // A note for the wrong connection has the time to arrive.
      .andThen(Async.sleep(100.millis))
      .andThen(Kyo.foreachDiscard(expected) { case (member, notes) =>
        member.notes.get.map(found => expect(found == notes, s"found $found, expected $notes"))
      })

  /** Open a connection, run `body`, and give how the connection ended. */
  private def closeInfo(
      target: Target,
      short: Boolean,
      tune: ClientOptions => ClientOptions = identity
  )(body: HubConnection => Unit < (Async & Abort[ClientError]))(using
      ClientTransport
  ): CloseInfo < (Scope & Async & Abort[ClientError]) =
    connect(target, short = short, tune = tune).map(connection =>
      body(connection).andThen(connection.closed)
    )

  private def limit(millis: Long): TimeLimit = must(TimeLimit.ofMillis(millis))

  private def check(scenario: Scenario, target: Target)(using ClientTransport): Body =
    val key = target.runKey.text
    scenario match
      case Scenario.Invoke =>
        connect(target).map { connection =>
          connection
            .invoke(ScenarioHub.add, (2, 3))
            .map(sum => expect(sum == 5, s"add(2, 3) gave $sum"))
        }
      case Scenario.Send =>
        connect(target).map { connection =>
          connection.send(ScenarioHub.log, s"log-$key").andThen(expectSeen(connection, s"log-$key"))
        }
      case Scenario.ServerStream =>
        connect(target).map { connection =>
          connection.stream(ScenarioHub.counter, 200).run.map { items =>
            expect(items == Chunk.from(1 to 200), s"the stream gave ${items.length} items")
          }
        }
      case Scenario.UploadStream =>
        connect(target).map { connection =>
          connection
            .invoke(ScenarioHub.sum, 5, Stream.init(1 to 200))
            .map(total => expect(total == 20105, s"sum gave $total"))
        }
      case Scenario.StreamCancel =>
        connect(target).map { connection =>
          connection.stream(ScenarioHub.endless, s"stream-$key").take(3).run.map { items =>
            expect(items.length == 3, s"the stream gave ${items.length} items")
              .andThen(expectSeen(connection, s"stream-$key"))
          }
        }
      case Scenario.RegularCancel =>
        // The hub runs the calls of one connection in turn, so another connection asks whether the
        // call runs.
        connect(target).map { connection =>
          connect(target).map { watcher =>
            val text = s"call-$key"
            Fiber.init(Abort.run[ClientError](connection.invoke(ScenarioHub.slow, text))).map {
              calling =>
                expectSeen(watcher, ScenarioHub.started(text))
                  .andThen(calling.interrupt)
                  .andThen(expectSeen(connection, text))
            }
          }
        }
      case Scenario.Others =>
        withThree(target) { (a, b, c) =>
          a.connection
            .invoke(ScenarioHub.toOthers, "hi")
            .andThen(expectNotes(a -> Vector.empty, b -> Vector("hi"), c -> Vector("hi")))
        }
      case Scenario.Group =>
        withThree(target) { (a, b, c) =>
          groupOf(s"group-$key").map { group =>
            a.connection
              .invoke(ScenarioHub.join, group)
              .andThen(b.connection.invoke(ScenarioHub.join, group))
              .andThen(c.connection.invoke(ScenarioHub.toGroup, (group, "hi")))
              .andThen(expectNotes(a -> Vector("hi"), b -> Vector("hi"), c -> Vector.empty))
          }
        }
      case Scenario.OthersInGroup =>
        withThree(target) { (a, b, c) =>
          groupOf(s"room-$key").map { group =>
            a.connection
              .invoke(ScenarioHub.join, group)
              .andThen(b.connection.invoke(ScenarioHub.join, group))
              .andThen(a.connection.invoke(ScenarioHub.toOthersInGroup, (group, "hi")))
              .andThen(expectNotes(a -> Vector.empty, b -> Vector("hi"), c -> Vector.empty))
          }
        }
      case Scenario.User =>
        withThree(target) { (a, b, c) =>
          userOf(s"ana-$key").map { user =>
            c.connection
              .invoke(ScenarioHub.toUser, (user, "hi"))
              .andThen(expectNotes(a -> Vector("hi"), b -> Vector("hi"), c -> Vector.empty))
          }
        }
      case Scenario.ClientResult =>
        val handlers = ClientHandlers.empty.onCall(ScenarioHub.confirm)(_ => true)
        connect(target, handlers = handlers).map { connection =>
          connection.invoke(ScenarioHub.ask, ()).map(answer => expect(answer, "ask gave false"))
        }
      case Scenario.PayloadRoundTrip =>
        connect(target).map { connection =>
          connection.invoke(ScenarioHub.echo, Sample.standard).map { echoed =>
            expect(echoed == Sample.standard, s"echo gave $echoed")
          }
        }
      case Scenario.PayloadFromServer =>
        AtomicRef.init(Vector.empty[Sample]).map { received =>
          val handlers =
            ClientHandlers.empty
              .on(ScenarioHub.receiveSample)(sample => received.updateAndGet(_ :+ sample).unit)
          connect(target, handlers = handlers).map { connection =>
            connection
              .invoke(ScenarioHub.sendSample, Sample.standard)
              .andThen(poll(received.get.map(_.nonEmpty)))
              .andThen(received.get)
              .map(found => expect(found == Vector(Sample.standard), s"the client got $found"))
          }
        }
      case Scenario.InvalidArguments =>
        connect(target).map { connection =>
          expectHubError(connection, "add")(connection.invoke(addText, ("x", 1)))
        }
      case Scenario.UnknownMethod =>
        connect(target).map { connection =>
          expectHubError(connection, "missing")(connection.invoke(missing, ()))
        }
      case Scenario.Fragments =>
        // ASP.NET Core sends a message of this size in more than one WebSocket frame.
        val text = "ana é 😀 " * 1000
        connect(target).map { connection =>
          connection.invoke(ScenarioHub.echoText, text).map { echoed =>
            expect(echoed == text, s"echoText gave ${echoed.length} characters of ${text.length}")
          }
        }
      case Scenario.KeepAliveTimeout =>
        // The server sends no Ping, so the client ends the connection after its server timeout.
        closeInfo(
          target,
          short = true,
          _.copy(keepAliveInterval = limit(300), serverTimeout = limit(1000))
        )(_ => ()).map(info =>
          expect(info.cause == CloseCause.TimedOut, s"the connection ended with $info")
        )
      case Scenario.CloseReconnect =>
        // The client sends its Pings too late, so the server ends the connection after its client
        // timeout and permits a reconnect.
        closeInfo(target, short = true, _.copy(keepAliveInterval = limit(5000)))(_ => ()).map {
          info =>
            expect(info.error.isDefined && info.allowReconnect, s"the connection ended with $info")
        }
      case Scenario.ServerStop =>
        closeInfo(target, short = false)(_.send(ScenarioHub.shutdown, ())).map { info =>
          expect(info.error.isEmpty && info.allowReconnect, s"the connection ended with $info")
        }
    end match
  end check

  /** Run one scenario and give its result line. Each failure becomes a line: a failed check, a
    * client error, a defect, and a scenario that passes its time limit.
    */
  def run(scenario: Scenario, target: Target)(using ClientTransport): ReportLine < Async =
    judged(scenario, Scope.run(check(scenario, target)))

  /** The result line of `scenario` for the work that proves it. */
  private def judged(scenario: RunCheck, proof: Unit < Effects): ReportLine < Async =
    val work = Abort.run[Unmet](Abort.run[ClientError](proof))
    Abort.run[Timeout](Async.timeout(ScenarioLimit)(work)).map {
      case Result.Success(Result.Success(Result.Success(_))) => ReportLine.Passed(scenario)
      case Result.Success(Result.Success(Result.Failure(error))) =>
        ReportLine.Failed(scenario, error.message)
      case Result.Success(Result.Failure(unmet)) => ReportLine.Failed(scenario, unmet.detail)
      case Result.Success(Result.Success(Result.Panic(error))) =>
        ReportLine.Failed(scenario, s"defect ${error.getClass.getName}")
      case Result.Success(Result.Panic(error)) =>
        ReportLine.Failed(scenario, s"defect ${error.getClass.getName}")
      case Result.Failure(_) =>
        ReportLine.Failed(scenario, s"no result within ${ScenarioLimit.toSeconds} seconds")
      case Result.Panic(error) => ReportLine.Failed(scenario, s"defect ${error.getClass.getName}")
    }
  end judged

  /** Run the scenarios one after another, and give each line to `report` as it comes. */
  def runAll(scenarios: Vector[Scenario], target: Target)(
      report: ReportLine => Unit < Sync
  )(using ClientTransport): Vector[ReportLine] < Async =
    Kyo
      .foreach(scenarios)(scenario => run(scenario, target).map(line => report(line).andThen(line)))
      .map(_.toVector)

  // ---- the silent leg -----------------------------------------------------------------------------

  /** The handshake timeout and the server timeout of a client in a silent check. */
  val SilentTimeout: Duration = 2.seconds

  /** Most time from the start of a silent check to its end. A check that ends later than this did
    * not end at its timeout.
    */
  val SilentWindow: Duration = 6.seconds

  /** How long the program waits before it cancels the invocation that gets no answer. */
  val CancelAfter: Duration = 300.millis

  /** Most time for a cancelled invocation to end. */
  val CancelWindow: Duration = 1.seconds

  private def silentOptions(tune: ClientOptions => ClientOptions): ClientOptions =
    // The silent server answers no negotiate request: the checks are about its WebSocket.
    tune(ClientOptions(skipNegotiation = true))

  /** The time that `work` took on the clock, with its result. */
  private def timed[A, S](work: A < S): (A, Duration) < (S & Sync) =
    Clock.now.map(start =>
      work.map(result =>
        Clock.now.map(end => (result, (end.toJava.toEpochMilli - start.toJava.toEpochMilli).millis))
      )
    )

  /** True when a silent check that took `took` ended at its timeout: not before it, and within the
    * window.
    */
  def endedAtTimeout(took: Duration): Boolean = took >= SilentTimeout && took <= SilentWindow

  private def inWindow(took: Duration, what: String): Unit < Abort[Unmet] =
    expect(
      endedAtTimeout(took),
      s"$what after ${took.toMillis} milliseconds, with a timeout of ${SilentTimeout.toMillis}"
    )

  private def silentCheck(check: SilentCheck, mute: MuteServer, quiet: QuietServer)(using
      ClientTransport
  ): Unit < Effects =
    val timeout = limit(SilentTimeout.toMillis)
    check match
      case SilentCheck.MuteStart =>
        val options = silentOptions(_.copy(handshakeTimeout = timeout))
        timed(
          Abort.run[ClientError](
            Scope.run(HubConnection.connect(mute.url, ClientHandlers.empty, options).unit)
          )
        ).map {
          case (Result.Failure(ClientError.HandshakeFailed(_)), took) =>
            inWindow(took, "the start failed")
          case (other, _) => unmet(s"the start ended with $other")
        }
      case SilentCheck.QuietTimeout =>
        // The handshake timeout is short too, so a server that answers no handshake fails the
        // check at once and not at the limit of a scenario.
        val options = silentOptions(
          _.copy(
            serverTimeout = timeout,
            handshakeTimeout = timeout,
            keepAliveInterval = limit(500)
          )
        )
        timed(
          Scope.run(HubConnection.connect(quiet.url, ClientHandlers.empty, options).map(_.closed))
        ).map { (info, took) =>
          expect(info.cause == CloseCause.TimedOut, s"the connection ended with $info")
            .andThen(inWindow(took, "the connection ended"))
        }
      case SilentCheck.QuietCancel =>
        val options = silentOptions(_.copy(handshakeTimeout = timeout))
        timed(
          Scope.run(
            HubConnection.connect(quiet.url, ClientHandlers.empty, options).map { connection =>
              for
                call <- Fiber.init(
                  Abort.run[ClientError](connection.invoke(ScenarioHub.wasSeen, "silent"))
                )
                watch <- Fiber.init(connection.closed)
                _ <- Async.sleep(CancelAfter)
                // The server answers nothing, so the invocation still waits: the cancel is what
                // ends it, and not a failure that came before.
                waited <- call.done.map(!_)
                (ended, took) <- timed(call.interruptAwait.andThen(call.getResult))
                // A close that the cancel asked for would come a moment later, so the look at
                // the connection waits as long as the cancel did.
                _ <- Async.sleep(CancelAfter)
                open <- watch.done.map(!_)
              yield (waited, ended.isPanic, took, open)
            }
          )
        ).map { case ((waited, cancelled, cancel, open), whole) =>
          expect(waited, "the invocation ended before the cancel")
            .andThen(expect(cancelled, "the invocation did not end by its cancel"))
            .andThen(
              expect(cancel <= CancelWindow, s"the cancel took ${cancel.toMillis} milliseconds")
            )
            .andThen(expect(open, "the connection ended with the cancel"))
            // The end of the scope stopped the connection.
            .andThen(expect(whole <= SilentWindow, s"the stop took ${whole.toMillis} milliseconds"))
        }
    end match
  end silentCheck

  /** Run the silent checks one after another, and give each line to `report` as it comes. */
  def runSilent(checks: Vector[SilentCheck], mute: MuteServer, quiet: QuietServer)(
      report: ReportLine => Unit < Sync
  )(using ClientTransport): Vector[ReportLine] < Async =
    Kyo
      .foreach(checks) { check =>
        judged(check, silentCheck(check, mute, quiet)).map(line => report(line).andThen(line))
      }
      .map(_.toVector)
end Driver
