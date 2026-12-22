@j1 @object-json-properties
Feature: Named log properties that read the same in each implementation
  As a maintainer who reads JSON Lines log records
  I want each property at its name, with the history of each repeated name, as Moon-Lander gives
  So that a reader written for one implementation works in the other

  @j1.named-read @R333
  Scenario: Read a property named level beside the record level
    When I write the log template "{path} {level}" with the values:
      | "/repo/morphir.toml" | "event value" |
    And I format the log record with named properties
    Then the log record has schema version 2
    And the log record level is "Information"
    And the log record properties are:
      """
      {"path":"/repo/morphir.toml","level":"event value"}
      """
    And the log record has no history

  @j1.named-read @R333
  Scenario: Keep the ordered array when no policy is set
    When I write the log template "{path} {level}" with the values:
      | "/repo/morphir.toml" | "event value" |
    And I format the log record with no property policy
    Then the log record has schema version 1
    And the log record properties are:
      """
      [{"name":"path","value":"/repo/morphir.toml"},{"name":"level","value":"event value"}]
      """
    And the log record has no history

  @j1.named-history @R334
  Scenario: Read each value of a repeated name in its order
    When I write the log template "{path} {user} {command} {path} {count} {command} {path}" with the values:
      | "/a" | "ada" | "build" | "/b" | 2 | "test" | "/c" |
    And I format the log record with named properties
    Then the log record properties are:
      """
      {"path":"/c","user":"ada","command":"test","count":2}
      """
    And the log record history is:
      """
      {"path":["/a","/b","/c"],"command":["build","test"]}
      """

  @j1.named-history @R334 @R335
  Scenario: Tell one array value from a history of two values
    When I write the log template "{value} {value} {onlyArray}" with the values:
      | 1 | null | [1,null] |
    And I format the log record with named properties
    Then the log record properties are:
      """
      {"value":null,"onlyArray":[1,null]}
      """
    And the log record history is:
      """
      {"value":[1,null]}
      """
    And the log record is one line

  @j1.named-history @R337
  Scenario: Read the scope that set a context property last
    Given a log scope with the property "Target" set to "native"
    And a log scope with the property "level" set to "custom"
    And a log scope with the property "Target" set to "js"
    When I write the log template "Building {Target}" with the values:
      | "wasm" |
    And I format the log record with named properties
    Then the log record level is "Information"
    And the log record properties are:
      """
      {"Target":"wasm","level":"custom"}
      """
    And the log record history is:
      """
      {"Target":["native","js","wasm"]}
      """

  @j1.named-roll @R336
  Scenario: Decode each record of each rolled file after a restart
    Given the rolling log files:
      """
      [logging.files.array]
      directory = "."
      format = "jsonl"
      rolling = "size"
      max_bytes = 1
      retain_files = "all"

      [logging.files.named]
      directory = "."
      format = "jsonl"
      json_properties = "named_object"
      rolling = "size"
      max_bytes = 1
      retain_files = "all"
      """
    When a log session writes these events and closes:
      | template                 | values                      |
      | {path} {command} {path}  | "/a"; "build"; "/b"         |
      | {flag} {nothing} {array} | true; null; [1,null]        |
    And a log session writes these events and closes:
      | template                 | values                      |
      | {path} {command} {path}  | "/a"; "build"; "/b"         |
      | {flag} {nothing} {array} | true; null; [1,null]        |
    Then the log file set "named" has 4 files of one record with schema version 2
    And the log file set "array" has 4 files of one record with schema version 1
    And record 3 of the log file set "named" has the properties:
      """
      {"path":"/b","command":"build"}
      """
    And record 3 of the log file set "named" has the history:
      """
      {"path":["/a","/b"]}
      """
    And record 4 of the log file set "named" has the properties:
      """
      {"flag":true,"nothing":null,"array":[1,null]}
      """
    And record 4 of the log file set "named" has no history
    And record 3 of the log file set "array" has the properties:
      """
      [{"name":"path","value":"/a"},{"name":"command","value":"build"},{"name":"path","value":"/b"}]
      """
