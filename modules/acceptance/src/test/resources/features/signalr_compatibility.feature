Feature: Judge the SignalR compatibility run of each pair
  @j33.scenarios @R145 @R146
  Scenario: List the pairs of the matrix and what each one runs
    When the suite lists its pairs and its scenarios
    Then sixteen pairs can run, and each of them runs at least one scenario of the one list
    And our client does not run regular cancel with the ASP.NET Core .NET 10 hub, and the report says that .NET 10 does not support it

  @j33.scenarios @R146 @R149
  Scenario: Fail a pair that ran nothing, gave no result, or had a failed scenario
    When a pair runs no scenario, a client ends with no result for the group scenario, and the group scenario fails for the .NET 11 client
    Then each run fails, and its report names the pair, the scenario, and the reason that the client gave
    And the task ends with a nonzero exit code

  @j33.task @R149
  Scenario: Pass a run in which every expected scenario passed
    When every expected scenario of every pair passes
    Then the task ends with the exit code 0, and lists each scenario that a pair did not run with the reason

  @j33.peers @R147
  Scenario: Fail a .NET program that runs on a runtime of another major version
    When the net10.0 client reports the runtime 11.0.1
    Then the run fails, and its report names the pair and the runtime

  @j33.peers @R147
  Scenario: Fail an official JavaScript client that loaded a package of another major version
    When the official client 10 in Node.js reports the package 11.0.0
    Then the run fails, and its report names the pair and the package

  @j33.payloads @R148
  Scenario: Keep the sample record equal through its wire text
    When the sample record is written as JSON and read back
    Then the text is the one that the .NET fixture writes, and the record that was read equals the sample

  @j33.pins @R150
  Scenario: Fail the task when the SDK pins differ
    When global.json names another SDK than the mise pin
    Then the pin check fails and names both versions
    And global.json and the mise pin of this repository name the same SDK
