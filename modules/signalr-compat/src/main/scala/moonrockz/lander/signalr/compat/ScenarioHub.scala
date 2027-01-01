package moonrockz.lander.signalr.compat

import kyo.{Hub as _, *}
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec

/** A level of the sample payload. It is a number on the wire: `Low` is 0. */
enum Priority derives CanEqual:
  case Low, Normal, High

/** The typed payload of the suite: a record with camelCase properties, an enum, bytes, a timestamp,
  * a 64-bit integer in the safe range, and a nested array.
  */
final case class Sample(
    userName: String,
    priority: Priority,
    data: Chunk[Byte],
    sentAt: Timestamp,
    total: Long,
    grid: Vector[Vector[Int]]
) derives CanEqual

object Sample:
  val codec: Codec[Sample] = Codec.record6(
    Sample.apply,
    Codec.field("userName", Codec.string, _.userName),
    Codec.field("priority", Codec.enumeration(Priority.values.toVector), _.priority),
    Codec.field("data", Codec.bytes, _.data),
    Codec.field("sentAt", Codec.timestamp, _.sentAt),
    Codec.field("total", Codec.int64, _.total),
    Codec.field("grid", Codec.vector(Codec.vector(Codec.int)), _.grid)
  )

  /** The value that every side of the suite sends. The .NET and JavaScript fixtures hold the same
    * one.
    */
  val standard: Sample = Sample(
    "ana é 😀",
    Priority.High,
    Chunk[Byte](0x00, 0x01, 0xfe.toByte, 0xff.toByte),
    Timestamp
      .parse("2026-12-01T10:15:00.1234567Z")
      .getOrElse(sys.error("The sample timestamp is not valid.")),
    9007199254740991L,
    Vector(Vector(1, 2), Vector.empty, Vector(-3))
  )
end Sample

/** What the hub of this port remembers between calls: the texts it saw, and a request to stop. */
final class HubMemory private (
    seen: AtomicRef[Set[String]],
    stopRequested: Fiber.Promise[Unit, Any]
):
  def record(text: String): Unit < Sync = seen.updateAndGet(_ + text).unit
  def wasSeen(text: String): Boolean < Sync = seen.get.map(_.contains(text))

  /** Ask the program that serves the hub to stop. */
  def requestStop: Unit < Sync = stopRequested.completeUnitDiscard

  /** Wait for a request to stop. An interrupt of the wait leaves the request for another waiter. */
  def awaitStop: Unit < Async = stopRequested.uninterruptible.map(_.get)

object HubMemory:
  def init: HubMemory < Sync =
    for
      seen <- AtomicRef.init(Set.empty[String])
      stop <- Fiber.Promise.init[Unit, Any]
    yield new HubMemory(seen, stop)

/** The hub that every pair of the compatibility suite runs: its contract, and its handlers for the
  * server of this port. The ASP.NET Core fixture has the same methods under the same names.
  */
object ScenarioHub:
  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The scenario hub is not valid: $result"))

  private def method(text: String): MethodName = must(MethodName.parse(text))

  /** Endpoint path of the hub. */
  val endpoint: EndpointPath = must(EndpointPath.parse("/scenarios"))

  /** `add(a, b)` gives the sum. */
  val add: HubMethod[(Int, Int), Int] =
    HubMethod.call(method("add"), Arguments.args2(Codec.int, Codec.int), Codec.int)

  /** `log(text)` remembers the text. */
  val log: HubMethod[String, Unit] =
    HubMethod.call(method("log"), Arguments.args1(Codec.string), Codec.unit)

  /** `wasSeen(text)` says whether the hub remembers the text. */
  val wasSeen: HubMethod[String, Boolean] =
    HubMethod.call(method("wasSeen"), Arguments.args1(Codec.string), Codec.bool)

  /** `counter(count)` streams 1 to `count`. */
  val counter: HubMethod[Int, Int] =
    HubMethod.stream(method("counter"), Arguments.args1(Codec.int), Codec.int)

  /** `sum(first)` with an upload stream of numbers gives `first` plus their sum. */
  val sum: UploadMethod[Int, Int, Int] =
    UploadMethod.call(method("sum"), Arguments.args1(Codec.int), Codec.int, Codec.int)

  /** `endless(text)` streams a number every 10 milliseconds, and remembers the text when it ends.
    */
  val endless: HubMethod[String, Int] =
    HubMethod.stream(method("endless"), Arguments.args1(Codec.string), Codec.int)

  /** `slow(text)` remembers `started(text)`, waits for a minute, and remembers the text when it
    * ends.
    */
  val slow: HubMethod[String, Unit] =
    HubMethod.call(method("slow"), Arguments.args1(Codec.string), Codec.unit)

  /** What `slow(text)` remembers when it starts. A cancel before that ends a call that never ran,
    * and such a call remembers nothing.
    */
  def started(text: String): String = s"started-$text"

  /** A group name on the wire is a text, and only a valid one decodes. */
  private val groupName: Codec[GroupName] =
    Codec.string.parse(GroupName.parse, _.value)(using _.message)

  /** A user ID on the wire is a text, and only a valid one decodes. */
  private val userId: Codec[UserId] =
    Codec.string.parse(UserId.parse, _.value)(using _.message)

  /** `join(group)` puts the caller in the group. */
  val join: HubMethod[GroupName, Unit] =
    HubMethod.call(method("join"), Arguments.args1(groupName), Codec.unit)

  /** `toOthers(text)` sends `note(text)` to every connection but the caller. */
  val toOthers: HubMethod[String, Unit] =
    HubMethod.call(method("toOthers"), Arguments.args1(Codec.string), Codec.unit)

  /** `toGroup(group, text)` sends `note(text)` to the group. */
  val toGroup: HubMethod[(GroupName, String), Unit] =
    HubMethod.call(method("toGroup"), Arguments.args2(groupName, Codec.string), Codec.unit)

  /** `toOthersInGroup(group, text)` sends `note(text)` to the group but the caller. */
  val toOthersInGroup: HubMethod[(GroupName, String), Unit] =
    HubMethod.call(
      method("toOthersInGroup"),
      Arguments.args2(groupName, Codec.string),
      Codec.unit
    )

  /** `toUser(user, text)` sends `note(text)` to each connection of the user. */
  val toUser: HubMethod[(UserId, String), Unit] =
    HubMethod.call(method("toUser"), Arguments.args2(userId, Codec.string), Codec.unit)

  /** `ask()` invokes the client call `confirm()` on the caller and gives its answer. */
  val ask: HubMethod[Unit, Boolean] =
    HubMethod.call(method("ask"), Arguments.args0, Codec.bool)

  /** `echo(sample)` gives the sample back. */
  val echo: HubMethod[Sample, Sample] =
    HubMethod.call(method("echo"), Arguments.args1(Sample.codec), Sample.codec)

  /** `sendSample(sample)` sends `receiveSample(sample)` to the caller. */
  val sendSample: HubMethod[Sample, Unit] =
    HubMethod.call(method("sendSample"), Arguments.args1(Sample.codec), Codec.unit)

  /** `echoText(text)` gives the text back. */
  val echoText: HubMethod[String, String] =
    HubMethod.call(method("echoText"), Arguments.args1(Codec.string), Codec.string)

  /** `shutdown()` asks the server to stop. Only the server of this port has it. */
  val shutdown: HubMethod[Unit, Unit] =
    HubMethod.call(method("shutdown"), Arguments.args0, Codec.unit)

  /** Client method `note(text)`. */
  val note: ClientMethod[String] = ClientMethod(method("note"), Arguments.args1(Codec.string))

  /** Client method `receiveSample(sample)`. */
  val receiveSample: ClientMethod[Sample] =
    ClientMethod(method("receiveSample"), Arguments.args1(Sample.codec))

  /** Client call `confirm()` with a boolean answer. */
  val confirm: ClientCall[Unit, Boolean] =
    ClientCall(method("confirm"), Arguments.args0, Codec.bool)

  /** Contract of the hub. */
  val contract: HubContract = must(
    for
      c1 <- HubContract.create(must(HubName.parse("scenarios"))).server(add)
      c2 <- c1.server(log)
      c3 <- c2.server(wasSeen)
      c4 <- c3.server(counter)
      c5 <- c4.server(sum.method)
      c6 <- c5.server(endless)
      c7 <- c6.server(slow)
      c8 <- c7.server(join)
      c9 <- c8.server(toOthers)
      c10 <- c9.server(toGroup)
      c11 <- c10.server(toOthersInGroup)
      c12 <- c11.server(toUser)
      c13 <- c12.server(ask)
      c14 <- c13.server(echo)
      c15 <- c14.server(sendSample)
      c16 <- c15.server(echoText)
      c17 <- c16.server(shutdown)
      c18 <- c17.client(note)
      c19 <- c18.client(receiveSample)
      c20 <- c19.clientCall(confirm)
    yield c20
  )

  private def refuse(text: String): Nothing < Abort[HubFailure] =
    Abort.fail(HubFailure.HubError(text))

  /** The hub with its handlers, which keep what they must remember in `memory`. */
  def hub(memory: HubMemory): Hub = must(
    for
      b1 <- Hub.bind(contract).on(add)((_, numbers) => numbers._1 + numbers._2)
      b2 <- b1.on(log)((_, text) => memory.record(text))
      b3 <- b2.on(wasSeen)((_, text) => memory.wasSeen(text))
      b4 <- b3.onStream(counter) { (_, count, emit) =>
        def next(number: Int): Unit < (Async & Abort[HubFailure]) =
          if number > count then () else emit(number).andThen(next(number + 1))
        next(1)
      }
      b5 <- b4.on(sum.method) { (context, first) =>
        context.uploads.headOption match
          case None => refuse("The call has no upload stream.")
          case Some(stream) =>
            def read(total: Int): Int < (Async & Abort[HubFailure]) =
              context.readUpload(stream, Codec.int).map {
                case Some(number) => read(total + number)
                case None => total
              }
            read(first)
      }
      b6 <- b5.onStream(endless) { (_, text, emit) =>
        def next(number: Int): Unit < (Async & Abort[HubFailure]) =
          emit(number).andThen(Async.sleep(10.millis)).andThen(next(number + 1))
        // The text is remembered when the stream ends, which only a cancel does.
        Sync.ensure(memory.record(text))(next(1))
      }
      b7 <- b6.on(slow) { (_, text) =>
        Sync.ensure(memory.record(text)) {
          memory.record(started(text)).andThen(Async.sleep(60.seconds))
        }
      }
      b8 <- b7.on(join)((context, group) => context.groups.add(context.connectionId, group))
      b9 <- b8.on(toOthers)((context, text) => context.clients.others.send(note, text))
      b10 <- b9.on(toGroup) { case (context, (group, text)) =>
        context.clients.group(group).send(note, text)
      }
      b11 <- b10.on(toOthersInGroup) { case (context, (group, text)) =>
        context.clients.othersInGroup(group).send(note, text)
      }
      b12 <- b11.on(toUser) { case (context, (user, text)) =>
        context.clients.user(user).send(note, text)
      }
      b13 <- b12.on(ask) { (context, _) =>
        Abort.run[ClientCallError](context.clients.caller.invoke(confirm, ())).map {
          case Result.Success(answer) => answer
          case Result.Failure(_) => refuse("The client gave no answer to confirm.")
          case Result.Panic(_) => Abort.fail(HubFailure.Unexpected("confirm failed"))
        }
      }
      b14 <- b13.on(echo)((_, sample) => sample)
      b15 <- b14.on(sendSample)((context, sample) =>
        context.clients.caller.send(receiveSample, sample)
      )
      b16 <- b15.on(echoText)((_, text) => text)
      b17 <- b16.on(shutdown)((_, _) => memory.requestStop)
      built <- b17.build
    yield built
  )
end ScenarioHub
