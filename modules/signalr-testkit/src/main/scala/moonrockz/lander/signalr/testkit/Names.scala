package moonrockz.lander.signalr.testkit

import kyo.*
import moonrockz.lander.signalr.*
import moonrockz.lander.testkit.must

/** Names and identifiers from the text that a test chooses. A text that breaks the rule of its type
  * throws, with the place of the test.
  */
object Names:
  def hub(text: String)(using Frame): HubName = must(HubName.parse(text))
  def method(text: String)(using Frame): MethodName = must(MethodName.parse(text))
  def connection(text: String)(using Frame): ConnectionId = must(ConnectionId.parse(text))
  def user(text: String)(using Frame): UserId = must(UserId.parse(text))
  def group(text: String)(using Frame): GroupName = must(GroupName.parse(text))
  def invocation(text: String)(using Frame): InvocationId = must(InvocationId.parse(text))
  def stream(text: String)(using Frame): StreamId = must(StreamId.parse(text))
  def path(text: String)(using Frame): EndpointPath = must(EndpointPath.parse(text))
  def url(text: String)(using Frame): HubUrl = must(HubUrl.parse(text))

/** The people of the test stories. */
object Users:
  val ana: UserId = Names.user("ana")
  val bob: UserId = Names.user("bob")

/** Access tokens and the ways a client gets them. */
object Tokens:
  def access(text: String)(using Frame): AccessToken = must(AccessToken.parse(text))

  def connection(text: String)(using Frame): ConnectionToken = must(ConnectionToken.parse(text))

  /** The token function of a client that always has the same token. */
  def always(token: AccessToken): Option[() => Option[AccessToken] < Async] =
    Some(() => Option(token))
