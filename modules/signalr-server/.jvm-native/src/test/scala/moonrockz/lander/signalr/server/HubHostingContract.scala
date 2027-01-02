package moonrockz.lander.signalr.server

import java.util.concurrent.atomic.AtomicInteger
import kyo.{Hub as _, *}
import kyo.test.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec
import moonrockz.lander.signalr.testkit.{Limits, Names}
import moonrockz.lander.signalr.wire.WebSocketWire
import moonrockz.lander.testkit.{OwnThread, must}

/** The hub server as a hosted service (`R144`), on real loopback sockets, on the JVM and on Scala
  * Native.
  */
abstract class HubHostingContract extends Test[Async]:
  // These cases block on sockets, so they run one at a time.
  override def config: RunConfig = super.config.sequential

  private val app: AppName = must(AppName.parse("chat"))
  private val name: ServiceName = must(ServiceName.parse("chat-hub"))
  private val loopback: BindAddress = must(BindAddress.of("127.0.0.1", 0))
  private val chat: EndpointPath = Names.path("/chat")
  private val fiveSeconds: TimeLimit = Limits.seconds(5)
  private val Record = "\u001e"

  private val add: HubMethod[(Int, Int), Int] =
    HubMethod.call(Names.method("add"), Arguments.args2(Codec.int, Codec.int), Codec.int)

  /** A hub that counts its disconnects in `gone`. */
  private def hubOf(gone: AtomicInteger): Hub = must(
    for
      contract <- HubContract.create(Names.hub("chat")).server(add)
      bound <- Hub.bind(contract).on(add)((_, numbers) => numbers._1 + numbers._2)
      built <- bound.onDisconnected((_, _) => Sync.defer(gone.incrementAndGet()).unit).build
    yield built
  )

  private def plan(service: Service[Unit]): ServicePlan[Unit] =
    must(ServicePlan.empty[Unit].add(service))

  /** Connect, upgrade at `/chat`, and complete the hub handshake. */
  private def attach(port: Int): RawClient =
    val client = RawClient.connect(port)
    val upgraded = client.upgrade("/chat")
    if upgraded.status != 101 then
      throw new IllegalStateException(s"The upgrade got ${upgraded.status}.")
    client.sendText(s"""{"protocol":"json","version":1}$Record""")
    val handshake = client.readText()
    if handshake != s"{}$Record" then
      throw new IllegalStateException(s"The handshake got $handshake.")
    client

  /** Read frames up to the Close frame of the server. Gives the texts before it. */
  private def textsToClose(client: RawClient): Vector[String] =
    var texts = Vector.empty[String]
    var closed = false
    while !closed do
      val frame = client.readFrame()
      if frame.opcode == WebSocketWire.Close then closed = true
      else if frame.opcode == WebSocketWire.Text then
        texts = texts :+ new String(frame.payload.toArray, java.nio.charset.StandardCharsets.UTF_8)
    texts

  /** The cases that need a listener. A target declares them on each system that has one. */
  protected def overTheNetwork(): Unit =
    "R144 a stop request sends each connected client a Close message, runs each disconnect handler, and the host stops as requested" in {
      val gone = new AtomicInteger(0)
      val invocation = s"""{"type":1,"invocationId":"1","target":"add","arguments":[1,2]}$Record"""
      Scope.run {
        for
          bound <- Fiber.Promise.init[HubServer, Any]
          reports <- AtomicRef.init(Vector.empty[DrainReport])
          service = HubHosting.service[Unit](
            name,
            loopback,
            hubOf(gone),
            ServerOptions(chat),
            fiveSeconds,
            started = server => bound.completeDiscard(Result.succeed(server)),
            drained = report => reports.updateAndGet(_ :+ report).unit
          )
          connected <- Fiber.Promise
            .init[Result[Throwable, (Vector[RawClient], Vector[String])], Any]
          // The command connects two clients and asks the host to stop. The host drains the hub after
          // the command, so the test reads the Close messages from outside the run.
          run <- Fiber.init(plan(service).run(app, ())(_ => ()) { ctx =>
            for
              server <- bound.get
              clients <- Abort.run[Throwable](OwnThread.run {
                val clients = Vector(attach(server.address.port), attach(server.address.port))
                clients.foreach(_.sendText(invocation))
                (clients, clients.map(_.readText()))
              })
              _ <- connected.completeDiscard(Result.succeed(clients))
              _ <- ctx.requestStop
            yield ()
          })
          (clients, answers) <- connected.get.map(
            must[Throwable, (Vector[RawClient], Vector[String])]
          )
          closing <- OwnThread.run(clients.map(textsToClose))
          outcome <- run.get
          _ <- Sync.defer(clients.foreach(_.close()))
          drained <- reports.get
          disconnects <- Sync.defer(gone.get())
        yield
          val close = s"""{"type":7,"allowReconnect":true}$Record"""
          assert(answers == Vector.fill(2)(s"""{"type":3,"invocationId":"1","result":3}$Record"""))
          assert(closing == Vector.fill(2)(Vector(close)))
          assert(drained == Vector(DrainReport(connections = 2, cancelled = 0)))
          assert(disconnects == 2)
          assert(outcome.reason == StopReason.Requested)
          assert(outcome.faults.isEmpty && outcome.status == 0)
      }
    }

    "R144 a bind address in use fails the host start with a fault that names the service, and an event names the address" in
      Scope.run {
        for
          first <- Abort.run[ServerError](
            HubServer.bind(loopback, hubOf(new AtomicInteger(0)), ServerOptions(chat))
          )
          taken = must(first).address
          events <- AtomicRef.init(Vector.empty[ServerEvent])
          ran <- AtomicBoolean.init(false)
          started <- AtomicBoolean.init(false)
          service = HubHosting.service[Unit](
            name,
            taken,
            hubOf(new AtomicInteger(0)),
            ServerOptions(chat, onEvent = event => events.updateAndGet(_ :+ event).unit),
            fiveSeconds,
            started = _ => started.set(true)
          )
          outcome <- plan(service).run(app, ())(_ => ())(_ => ran.set(true))
          seen <- events.get
          commandRan <- ran.get
          serverStarted <- started.get
        yield
          assert(outcome.reason == StopReason.StartFailed(Fault.Hook(name, Phase.Start)))
          assert(outcome.status == 1)
          assert(seen.length == 1)
          assert(seen.headOption.exists {
            case ServerEvent.BindFailed(address, detail) => address == taken && detail.nonEmpty
            case _ => false
          })
          assert(seen.headOption.exists(_.toString.contains(taken.toString)))
          assert(!commandRan && !serverStarted)
      }

    "R144 an event handler that fails does not change the start fault of a failed bind" in
      Scope.run {
        for
          first <- Abort.run[ServerError](
            HubServer.bind(loopback, hubOf(new AtomicInteger(0)), ServerOptions(chat))
          )
          taken = must(first).address
          service = HubHosting.service[Unit](
            name,
            taken,
            hubOf(new AtomicInteger(0)),
            ServerOptions(
              chat,
              onEvent = _ => throw new IllegalStateException("The event handler failed.")
            ),
            fiveSeconds
          )
          outcome <- plan(service).run(app, ())(_ => ())(_ => ())
        yield assert(outcome.reason == StopReason.StartFailed(Fault.Hook(name, Phase.Start)))
      }
  end overTheNetwork
end HubHostingContract
