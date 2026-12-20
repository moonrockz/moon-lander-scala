Feature: Speak SignalR JSON protocol and run a typed real-time hub
  @j31.handshake @j31.frame @R110 @R111 @R112
  Scenario: Negotiate, complete JSON v1 handshake, and reject deep hostile frames
    When a client negotiates version 1, completes the JSON handshake, and sends a batched Ping and a 65-level deep frame
    Then the connection token stays redacted, the batched Pings decode in order, and the deep frame closes the connection with a depth error

  @j31.codec @R115 @R116
  Scenario: Encode and decode typed chat records with smart constructors and safe integers
    When a chat payload with camelCase fields, Base64 bytes, 100-ns timestamp, and safe integer is round-tripped and an invalid user name is decoded
    Then the valid record round-trips through JSON and the invalid argument fails at arguments[0]

  @j31.hub @R117 @R118
  Scenario: Bind a typed chat hub and route messages to others in a room
    When Alice and Bob join room1 on a typed chat hub and Alice posts a message
    Then Bob receives the typed broadcast while Alice does not, and invalid arguments keep the connection open

  @j31.stream @R113 @R114 @R119
  Scenario: Stream items, enforce sequential order, evict slow peers, and trigger virtual-time timeouts
    When a hub streams items, runs gated invocations in order, evicts a stalled peer, and advances virtual time across keep-alive and timeout deadlines
    Then streaming succeeds, invocations finish in order, the slow peer closes without delaying healthy peers, and virtual-time deadlines fire exactly at boundary
