@j1 @logging-configuration
Feature: Logging settings that bind the same in each implementation
  As an operator who configures logging in layered files and environment variables
  I want the same settings and the same failure paths as Moon-Lander gives
  So that a configuration written for one implementation works in the other

  @j1.settings-bind @R327
  Scenario: Start with the standard settings when there is no logging section
    Given no logging configuration
    When I bind the logging settings below "/srv/acme"
    Then the console writes to stderr from Information
    And the queue holds 1024 events
    And there are no log files

  @j1.settings-bind @R328
  Scenario: Layer a file, an environment variable and an override
    Given the logging file "base.toml":
      """
      [logging]
      level = "Information"

      [logging.categories]
      "morphir.build" = "debug"

      [logging.console]
      stream = "stdout"
      """
    And the logging file "prod.toml":
      """
      [logging.console]
      color = "never"
      """
    And the environment variable "ACME_LOGGING__LEVEL" is " WARNING"
    When I bind the logging settings below "/srv/acme"
    Then the console writes to stdout from Warning
    And the console allows "morphir.build" at Debug
    And the console does not allow "acme.http" at Information

  @j1.settings-bind @R329
  Scenario: Resolve a relative log directory below an explicit base
    Given the logging file "base.toml":
      """
      [logging.files.main]
      directory = "./logs//diag/"
      format = "jsonl"
      """
    When I bind the logging settings below "C:\srv\acme"
    Then the log file "file.main" is in "C:/srv/acme/logs/diag" with the stem "main"

  @j1.settings-blame @R330
  Scenario: Read the path and the source of a key that is not known
    Given the logging file "prod.toml":
      """
      [logging.console]
      colour = "always"
      """
    When I bind the logging settings below "/srv/acme"
    Then the logging settings fail with "unknown key" at:
      | path                   | source         |
      | logging.console.colour | file prod.toml |

  @j1.settings-blame @R330
  Scenario: Read both keys of a queue limit conflict
    Given the logging file "base.toml":
      """
      [logging.queue]
      max_bytes = 100
      """
    And the logging file "prod.toml":
      """
      [logging.queue]
      max_record_bytes = 200
      """
    When I bind the logging settings below "/srv/acme"
    Then the logging settings fail with "invalid record byte limit: it must not be more than the queue byte limit" at:
      | path                           | source         |
      | logging.queue.max_record_bytes | file prod.toml |
      | logging.queue.max_bytes        | file base.toml |

  @j1.settings-blame @R330
  Scenario: Allow one extra key without turning the check off
    Given the logging file "base.toml":
      """
      [logging.console]
      colour = "always"

      [logging.queue]
      colour = "always"
      """
    When I bind the logging settings below "/srv/acme" and accept the key "console.colour"
    Then the logging settings fail with "unknown key" at:
      | path                 | source         |
      | logging.queue.colour | file base.toml |

  @j1.settings-blame @R332
  Scenario: Keep a configured value out of the failure
    Given the logging file "base.toml":
      """
      [logging]
      level = "hunter2"
      """
    When I bind the logging settings below "/srv/acme"
    Then the logging settings fail with "invalid log level: expected Trace, Debug, Information, Warning, Error, Critical, or Off" at:
      | path          | source         |
      | logging.level | file base.toml |
    And the logging failure does not hold "hunter2"
