# signalr-authentication Specification

## Purpose

Let a program decide who a SignalR connection belongs to, and which hub methods that identity can call, without a built-in identity provider. The program gives an authenticator; the hub uses the identity for user addressing and policies, and no token ever reaches a log, an event, or an error text.

```text
token (bearer header, or access_token in the query)
  -> authenticator (program code) -> Identity { user ID, claims } or refusal
  -> connection identity -> Clients.user(id), hub policy, method policies
```

## ADDED Requirements

### Requirement: R131 Credentials from the request

When a negotiate request or a WebSocket upgrade arrives, the server SHALL read the access token from its `Authorization: Bearer` header, and from the `access_token` query value when the header is absent. If both are present, then the header SHALL win. The token SHALL be a value whose text is exposed only to the authenticator. If the token text is not a valid token value, then the server SHALL reply `401 Unauthorized` without calling the authenticator.

#### Scenario: @j32.guard @R131 Token in the query
- **WHEN** a WebSocket request has `?access_token=abc` and no header
- **THEN** the authenticator gets the token `abc`

#### Scenario: @j32.guard @R131 Header and query
- **WHEN** a request has the header token `h` and the query token `q`
- **THEN** the authenticator gets the token `h`

#### Scenario: @j32.guard @R131 Header that is not a bearer token
- **WHEN** a request has `Authorization: Basic abc` and no query token
- **THEN** the authenticator gets credentials with no token

#### Scenario: @j32.guard @R131 Token text that is not valid
- **WHEN** a server has an authenticator and a request has an `access_token` query value that holds a control character
- **THEN** the server replies `401 Unauthorized` and does not call the authenticator

### Requirement: R132 Injected authenticator

Where the program gives an authenticator, the server SHALL call it with the credentials of each negotiate request and of each WebSocket upgrade that has no `id`, and SHALL bind the identity it gives to the connection. If it refuses, then the server SHALL reply `401 Unauthorized` and make no connection. If it fails in another way, then the server SHALL reply `500 Internal Server Error` with no detail. Where the program gives no authenticator, each connection SHALL be anonymous.

#### Scenario: @j32.guard @R132 Refused token at negotiate
- **WHEN** the authenticator refuses the token of a negotiate request
- **THEN** the server replies `401 Unauthorized` and makes no connection

#### Scenario: @j32.guard @R132 Refused token at a WebSocket upgrade
- **WHEN** the authenticator refuses the token of a WebSocket upgrade with no `id`
- **THEN** the server replies `401 Unauthorized`, does not upgrade, and makes no connection

#### Scenario: @j32.guard @R132 Identity of a negotiated connection
- **WHEN** a client negotiates with a token that the authenticator accepts for the user `ana` and then opens the WebSocket with the connection token and no access token
- **THEN** the attached connection has the user ID `ana`, and the authenticator ran once

#### Scenario: @j32.guard @R132 No authenticator
- **WHEN** a server has no authenticator and a client connects
- **THEN** the connection is anonymous and has no user ID

#### Scenario: @j32.guard @R132 Authenticator that fails
- **WHEN** the authenticator fails with an unexpected error whose text holds the token
- **THEN** the server replies `500 Internal Server Error` with no detail, makes no connection, and the event holds the reason with the token replaced

### Requirement: R133 Identity and user addressing

An identity SHALL hold an optional user ID and the claims that the authenticator gives, and a user ID SHALL be a parsed value. When a hub sends to a user, the server SHALL deliver the message to each attached connection whose identity has that user ID.

#### Scenario: @j32.guard @R133 Two connections of one user
- **WHEN** two attached connections have identities with the user ID `ana`, a third has `bob`, and the hub sends to the user `ana`
- **THEN** the two connections of `ana` receive the message and the connection of `bob` does not

#### Scenario: @j32.guard @R133 Empty user ID
- **WHEN** an authenticator parses an empty text as a user ID
- **THEN** the parse returns a typed error that names the empty text

### Requirement: R134 Hub and method policies

Where the program gives a hub policy, the server SHALL call it with the identity of each new connection. If the hub policy refuses, then the server SHALL reply `403 Forbidden` and make no connection. If the policy of a hub method refuses the identity of the caller, then the server SHALL NOT run the handler and SHALL complete the invocation with an error that says the call is not authorized.

#### Scenario: @j32.guard @R134 Hub policy refuses a negotiate request
- **WHEN** the hub policy needs a user ID and an anonymous client negotiates
- **THEN** the server replies `403 Forbidden` and makes no connection

#### Scenario: @j32.guard @R134 Hub policy refuses a WebSocket upgrade
- **WHEN** the hub policy needs a user ID and an anonymous client opens a WebSocket with no `id`
- **THEN** the server replies `403 Forbidden`, does not upgrade, and makes no connection

#### Scenario: @j32.guard @R134 Refused method over the network
- **WHEN** a caller without the claim that a method policy needs invokes that method on an attached connection
- **THEN** the caller gets a Completion error that says the call is not authorized, the handler does not run, and the connection stays open

### Requirement: R135 Token redaction

The server and the client SHALL NOT write an access token or a connection token to a log, an event, an error text, or a debug representation. When a request target or a hub URL is shown, each query value whose percent-decoded key is `id` or `access_token` in any letter case SHALL be `[REDACTED]`. When a free text is reported, the server and the client SHALL replace each token value of that request or connection in it.

#### Scenario: @j32.guard @R135 Request target in an event
- **WHEN** the server reports the request `/chat?id=t1&access_token=abc&room=7`
- **THEN** the event shows `/chat?id=[REDACTED]&access_token=[REDACTED]&room=7`

#### Scenario: @j32.guard @R135 Encoded, mixed-case, and repeated keys
- **WHEN** the server reports the request `/chat?%69d=t1&Access_Token=abc&id=t2`
- **THEN** the shown target holds none of `t1`, `abc`, and `t2`

#### Scenario: @j32.guard @R135 Authenticator refusal
- **WHEN** an authenticator refuses a token with a reason that holds the token text and the server reports the refusal
- **THEN** the event does not hold the token text

#### Scenario: @j32.guard @R135 Debug text of a request and a response
- **WHEN** a program prints a request that has a bearer header and a response whose body holds a connection token
- **THEN** the request text shows the header value as `[REDACTED]`, and the response text shows only the status and the body length

#### Scenario: @j32.guard @R135 Client result that does not decode
- **WHEN** a client answers a call of the hub with a value that does not decode and that holds a token of its request
- **THEN** the codec error that the hub handler gets holds `[REDACTED]` in place of the token

#### Scenario: @j32.connect @R135 Client failure text
- **WHEN** a client start fails at the WebSocket step with an access token and a connection token in its URL, and the transport reports a text that holds both
- **THEN** the typed failure and its text hold neither token
