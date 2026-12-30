package moonrockz.lander.signalr.tck

import kyo.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.server.*
import moonrockz.lander.signalr.testkit.{Names, Users}

/** Random sources whose identifiers a test can predict. */
private[tck] object Entropies:
  /** The sixteen bytes `fill`. */
  def block(fill: Int): Chunk[Byte] = Chunk.from(Array.fill[Byte](16)(fill.toByte))

  /** Block 1, block 2, and so on: sixty-four different identifiers, then the same ones again. */
  def counted: Entropy = Entropy.fixed((1 to 64).map(block)*)

/** The sample authenticator of the contracts, and the tokens that it knows. */
private[tck] object SampleTokens:
  val Ana = "ana-token-0123456789"
  val Bob = "bob-token-0123456789"

  /** The token of the user `root`, who has the claim `role = admin`. */
  val Admin = "admin-token-0123456789"

  /** The authenticator throws for this one. */
  val Broken = "broken-token-0123456789"

  /** The authenticator refuses this one, as it does each token that is not above. */
  val Unknown = "unknown-token-0123456789"

  /** An authenticator that records the token text of each call. It takes a request with no token as
    * anonymous, and it refuses an unknown token with a reason that holds the token text.
    */
  def authenticator(calls: AtomicRef[Vector[Option[String]]]): Authenticator =
    credentials =>
      val token = credentials.token.map(_.expose)
      calls.updateAndGet(_ :+ token).andThen {
        token match
          case Some(Ana) => Identity.user(Users.ana)
          case Some(Bob) => Identity.user(Users.bob)
          case Some(Admin) => Identity.user(Names.user("root"), Vector("role" -> "admin"))
          case Some(Broken) =>
            throw new IllegalStateException(s"The directory is down for $Broken")
          case Some(other) => Abort.fail(AuthRefused(s"The token $other is unknown."))
          case None => Identity.Anonymous
      }
end SampleTokens
