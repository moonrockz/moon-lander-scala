@j1 @logging
Feature: Log events that read the same in each implementation
  As a Scala developer who writes log events through a logger of my choice
  I want the same event, the same category and the same messages as Moon-Lander gives
  So that code and log rules written for one implementation work in the other

  @j1.log-write @R307 @R313
  Scenario: Keep the error value of a failed load
    When I log the error "NotFound" with the message "Load failed"
    Then the log event keeps the error value
    And the log event line is:
      """
      [ERR] Load failed
        error: NotFound
      """

  @j1.log-write @R311
  Scenario: Keep an event whose template has a hole with no value
    When I log the template "From {Path} to {Target}" with the text "a"
    Then the log event message is "From a to {Target}"
    And the log event has 1 template property

  @j1.log-route @R318
  Scenario: Name an event by the category at the call site
    Given a logger with the category "morphir" that a library wraps with the category "morphir.build"
    When I log "Built" at Information
    Then the log event category is "morphir.build"

  @j1.log-route @R323
  Scenario: Reject a category prefix that holds a space
    When I parse the category prefix "morphir build"
    Then the category prefix error message is:
      """
      Invalid category prefix "morphir build": character ' ' is not allowed in a category prefix
      """

  @j1.log-route @R324
  Scenario: Raise and lower verbosity without a new logger
    Given a logger behind a level switch at Warning
    When I log "First debug dropped" at Debug
    And I set the level switch to Debug
    And I log "Second debug kept" at Debug
    And I set the level switch to Off
    And I log "Muted critical" at Critical
    Then the kept log messages are "Second debug kept"
