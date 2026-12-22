Feature: J4.1 Authorize report access across application boundaries

  @J4.1.verify @J4.1.model @J4.1.decide @R130 @R131 @R132 @R134 @R135 @R136 @R137
  Scenario: A report manager inherits access from North to Atlas with equivalent providers
    When a verified report manager checks access to Atlas through equivalent JWT and opaque providers
    Then both providers produce the same allowed decision with North as the single grant witness
    And sign-in alone without an access token is refused with MissingCredential
    And the manager cannot use unrelated grants to manage reports in South or read without required scopes

  @J4.1.delegate @J4.1.decide @R132 @R133 @R137
  Scenario: An unattended agent uses a delegated grant without inheriting grantor rights
    When a person grants an unattended agent edit access on Atlas while holding activate access personally
    Then the agent is allowed to edit Atlas with both actor and grantor recorded in audit evidence
    And the agent is refused activate on Atlas and edit on sibling project Beta

  @J4.1.enforce @R136 @R137 @R138
  Scenario: One policy decision guards hosted commands, mediator senders, actors, and streams
    When the same authorization policy guards a hosted command, a mediator sender, a queued worker actor, and a virtual-time stream
    Then unauthorized target requests and revoked queued work execute zero protected effects
    And an unavailable authority reports Indeterminate with zero protected effects
    And mid-stream token expiry halts the stream before emitting the next item while an unguarded sender still runs
