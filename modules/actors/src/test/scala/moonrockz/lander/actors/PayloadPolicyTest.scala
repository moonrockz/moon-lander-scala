package moonrockz.lander.actors

import kyo.{Instant, Schema}
import kyo.test.*
import kyo.test.prop.*
import scala.compiletime.testing.typeChecks

class PayloadPolicyTest extends Test[Any]:
  final private case class Sample(amount: BigDecimal, at: Instant)
  final private case class Increment(by: Int) derives Schema
  private enum Secret:
    case Authenticate(user: User, secret: Token)
  final private case class User(value: String)
  final private case class Token(value: String)

  "R566 R567 No application publish and Wrong payload policy" in {
    assert(!typeChecks("""(hub: RuntimeEvents, event: ActorEvent) => hub.publish(event)"""))
    assert(!typeChecks("""Secret.Authenticate(Token("secret"), User("reader"))"""))
    assert(!typeChecks("""PayloadPolicy.ion[Increment]"""))
    assert(!typeChecks("""PayloadPolicy.json[() => Unit]"""))
    assert(!typeChecks("""Actors.create(0, payload = PayloadPolicy.omit)"""))
  }

  "R567 omitted and default policies accept closures without encoding" in {
    val action = () => ()
    assert(PayloadPolicy.omit(action).isEmpty && PayloadPolicy.default(action).isEmpty)
  }

  "R567 Ion preserves the scale and timestamp of a sample" in {
    given ToIon[Sample] = sample =>
      IonValue.Struct(
        Vector("amount" -> IonValue.Decimal(sample.amount), "time" -> IonValue.Timestamp(sample.at))
      )
    val sample = Sample(BigDecimal("12.340"), Instant.parse("2026-10-31T12:34:56.789Z").getOrThrow)
    assert(PayloadPolicy.ion[Sample](sample) match
      case Some(
            IonValue.Struct(
              Vector(("amount", IonValue.Decimal(d)), ("time", IonValue.Timestamp(t)))
            )
          ) =>
        d.toString == "12.340" && t.toString == "2026-10-31T12:34:56.789Z"
      case _ => false)
  }

  "R567 JSON bridges a derived Increment(3) to Ion" in
    assert(
      PayloadPolicy
        .json[Increment](Increment(3))
        .contains(IonValue.Struct(Vector("by" -> IonValue.Integer(3))))
    )

  "R567 custom disclosure runs only on application and redacts secrets" in {
    var calls = 0
    val policy = PayloadPolicy.custom[Secret] { case Secret.Authenticate(user, _) =>
      calls += 1
      IonValue.Struct(
        Vector("user" -> IonValue.Text(user.value), "secret" -> IonValue.Text("[redacted]"))
      )
    }
    assert(calls == 0)
    val result = policy(Secret.Authenticate(User("reader"), Token("do-not-log")))
    assert(
      calls == 1 && result.contains(
        IonValue.Struct(
          Vector("user" -> IonValue.Text("reader"), "secret" -> IonValue.Text("[redacted]"))
        )
      )
    )
  }

  "R572 symbol IDs distinguish zero from negative input" in {
    assert(SymbolId.from(-1).failure.contains(InvalidSymbolId(-1)))
    assert(SymbolId.from(0).exists(_.text == "$0"))
    assert(SymbolId.from(10).exists(_.text == "$10"))
  }
end PayloadPolicyTest

class SymbolIdLaws extends PropertyTest[Any]:
  override def numSamples = 150
  override def nonRandomSeed = 572L
  "R572 symbol parsing retains every index or its rejected input" - forAll(Gen.int) { n =>
    val parsed = SymbolId.from(n)
    if n < 0 then assert(parsed.failure.contains(InvalidSymbolId(n)))
    else assert(parsed.exists(_.text == "$" + n.toString))
  }
