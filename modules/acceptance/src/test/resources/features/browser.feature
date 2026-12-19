@j1.page @j1.console @R49 @R59 @R61
Feature: Inspect a configured page without exposing settings
  Scenario: Explicit inputs last for one Acme load
    When I bind hosted Acme settings with and without the supplied port
    Then the page observes 9090 from "ACME_SERVER__PORT" and 8080 from "/defaults/acme.toml"
    And the console payload exposes only the numeric setting count
