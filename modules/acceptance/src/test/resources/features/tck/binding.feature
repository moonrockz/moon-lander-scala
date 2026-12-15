@tck
Feature: Bind a typed section from check.toml

  @case.binding.record @j1.bind @R11
  Scenario: An extra key is ignored
    When I load typed settings "ir.layout='tree'|ir.strict_mode=false|ir.extra=1" with "no override"
    Then the IR settings are tree and false

  @case.binding.default @j1.declare @R12
  Scenario: The missing layout keeps the typed default
    When I load typed settings "ir.strict_mode=false" with "no override"
    Then the IR defaults tree and true become tree and false

  @case.binding.wrong @j1.diagnose @R11
  Scenario: Text cannot supply a port
    When I load typed settings "server.port='8081'" with "no override"
    Then the port fails decoding from "check.toml"

  @case.binding.null-base @j1.override @R10
  Scenario: A null port leaves the file values and their sources intact
    When I load typed settings "server.port=8081|server.min_workers=2" with "null port"
    Then the port is 8081 and the minimum is 2 from the file

  @case.binding.null-missing @j1.override @R10
  Scenario: A null port adds no field
    When I load typed settings "server.min_workers=2" with "null port"
    Then the port is absent and the minimum is 2 from the file

  @case.binding.table @j1.diagnose @R11
  Scenario: File and environment both contribute to an invalid port
    When I load typed settings "server.port.a=1" with "port b"
    Then the port fails decoding from "check.toml,CHECK_SERVER__PORT__B"

  @case.binding.replaced @j1.diagnose @R11
  Scenario: The environment replaces the last file leaf
    When I load typed settings "server.port.a=1" with "port a and b"
    Then the port fails decoding from "CHECK_SERVER__PORT__A,CHECK_SERVER__PORT__B"

  @case.binding.timeout @j1.bind @R13
  Scenario: Decode a compound deadline
    When I load typed settings "server.shutdown_timeout='1m 30s'" with "no override"
    Then the bound shutdown timeout is 90000 milliseconds

  @case.binding.validation @j1.diagnose @R14
  Scenario: Report both violations and all three paths
    When I load typed settings "server.port=0|server.min_workers=8" with "maximum four"
    Then port and worker validation fails with all three sources
