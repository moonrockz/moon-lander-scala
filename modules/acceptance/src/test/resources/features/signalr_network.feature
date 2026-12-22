Feature: Serve a hub over HTTP and connect a typed client
  @j32.endpoint @R120 @R121 @R127 @R128 @R129
  Scenario: Serve a page and a chat hub at one loopback address
    When a program binds the chat hub with a fallback page and sends page, negotiate, and misrouted requests
    Then the page is served for GET and for HEAD, and negotiate gives a connection ID and a different token
    And another path is 404, another method at the negotiate URL is 405, and a second server at the address fails with an error that names it

  @j32.attach @R122 @R123 @R124
  Scenario: Attach a WebSocket once, and refuse unknown, expired, and oversized input
    When clients attach with a fresh token, the same token again, an unknown token, and a token older than the negotiate time limit
    Then only the first WebSocket is upgraded, and the others get 409, 404, and 404 with no upgrade
    And a hub message over the size limit closes its connection with an error that names the limit

  @j32.guard @R126 @R130 @R131 @R132 @R133 @R134 @R135
  Scenario: Admit, authenticate, and authorize connections without showing a token
    When Ana and Bob connect with bearer tokens, and a stranger, an anonymous client, a denied origin, and a silent socket try
    Then Ana and Bob are known by their user IDs, and the message of Ana for Bob reaches only Bob
    And the stranger gets 401, the anonymous client and the denied origin get 403, and the silent socket is closed
    And no client failure and no server event holds a token

  @j32.connect @R136 @R137 @R142
  Scenario: Start a typed client with negotiation, without it, and through a redirect
    When clients start with negotiation, with negotiation skipped, and at a URL that redirects with an access token
    Then each client invokes the hub as Ana, and only the negotiated ones have a connection ID
    And the access token reaches the hub as a bearer header and in no URL

  @j32.call @R138 @R139 @R140 @R143
  Scenario: Invoke, send, stream, cancel, and answer the calls of the hub
    When a client invokes, sends, streams, cancels a stream, and handles a message and a call of the hub
    Then each call gives its typed result, the hub cancels the stream handler, and the client handlers get the calls of the hub
    And a message over the client size limit closes the connection with an error that names the limit

  @j32.drain @R125 @R141 @R144
  Scenario: Drain a hosted hub server on a stop request
    When a host runs the hub server as a service and gets a stop request while a client waits for a held invocation
    Then new requests get 503 during the drain, the held invocation completes, and the client gets a Close with the reconnect hint
    And the host stops as requested and reports one drained connection
