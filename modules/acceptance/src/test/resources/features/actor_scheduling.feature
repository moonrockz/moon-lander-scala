Feature: Poll a session on a controlled clock

  @j211.send @j211.plan @j211.clock @R574 @R577 @R578
  Scenario: Stop polling at the agreed count
    When a session schedules three one-second polls and ten seconds pass
    Then the session receives exactly three polls

  @j211.keys @j211.clock @j211.send @R573 @R575 @R576 @R579
  Scenario: Extend a busy session before it reads the expiry
    When a busy session replaces its queued expiry and keeps a scheduled notification
    Then the session reads the notification and only the renewed expiry
