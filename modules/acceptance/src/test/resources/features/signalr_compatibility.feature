Feature: Judge the SignalR compatibility run of each pair
  @j33.scenarios @R145 @R146
  Scenario: List the pairs of the matrix and what each one runs
    When the suite lists its pairs and its scenarios
    Then thirty pairs can run, and each of them runs at least one scenario of the one list
    And our client does not run regular cancel with the ASP.NET Core .NET 10 hub, and the report says that .NET 10 does not support it

  @j33.browser @R145
  Scenario: Leave out the hub with the short timeout for the page of Chromium
    When the suite lists its pairs and its scenarios
    Then the page of Chromium runs seventeen scenarios, and its report says that the hub with the short client timeout has another origin than the page

  @j33.silent @R158
  Scenario: Fail a silent run that gave no result for a check
    When the Scala.js client in Bun ends with no result for the cancel check of a silent run
    Then the silent run fails, and its report names the client and the check
    And the suite has four silent runs, each with the three silent checks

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

  @j34.signal @R159
  Scenario: List the eight signal runs and what each one asks of its client
    When the suite lists its signal runs
    Then it has SIGINT and SIGTERM for the hub program of this port on the JVM and on Scala Native and for each of the two ASP.NET Core hubs, eight runs in all
    And a run against our program asks for a reconnect after a close, and a run against ASP.NET Core for a reconnect after a lost connection

  @j34.signal @R159
  Scenario: Fail a signal run whose client reconnects for the other cause
    When the client of the SIGTERM run against our program reports a reconnect after a lost connection
    Then the signal run fails, and its report names the check that the client did not pass and the one that it reported

  @j34.signal @R159
  Scenario: Report each signal run as not run on a system with no signals of the suite
    When the suite runs on FreeBSD with every pair and every silent run passed
    Then it lists each of the eight signal runs as not run with the reason, and its summary counts no signal run as passed
    And the task ends with the exit code 0, and with a nonzero exit code when only signal runs were asked for

  @j34.signal @R159
  Scenario: Fail the task when the runner reads another system than the task
    When the suite runs with --require-runs linux on a runner that reads macOS
    Then the task ends with a nonzero exit code, and its report names each signal run as a failure with both systems

  @j35.signal @R169
  Scenario: Run each signal run on macOS with the signals of Linux
    When the suite plans its signal runs on macOS
    Then each of the six runs with a server that is not the Scala Native program sends its signal with kill to a server that Perl started with default signals

  @j35.signal @R169
  Scenario: Send Ctrl+C on Windows and report the terminate runs as not run
    When the suite runs on Windows with --require-runs windows and every run that ran passed
    Then the three interrupt runs send Ctrl+C through the console program that hosts their server
    And it lists the three terminate runs of the other servers as not run with the reason, counts three signal runs as passed, and the task ends with the exit code 0

  @j36.report @R614
  Scenario: Report the runs of the Scala Native program as not run on Windows
    When the suite runs on Windows with --require-runs windows and every run that ran passed
    Then it lists the fourteen pairs, the silent run and the two signal runs of the Scala Native program as not run with the reason
    And its summary counts sixteen pairs and three silent runs as passed, and the task ends with the exit code 0

  @j36.report @R614
  Scenario: Report the runs of the Scala Native program as not run on macOS
    When the suite runs on macOS with --require-runs macos and every run that ran passed
    Then it lists the fourteen pairs, the silent run and the two signal runs of the Scala Native program as not run with the Kyo issue that blocks them
    And its summary counts sixteen pairs and three silent runs as passed, and the task ends with the exit code 0

  @j36.report @R614
  Scenario: Fail each run of the Scala Native program when the runner reads another system than the task
    When the suite runs with --require-runs linux on a runner that reads Windows
    Then its report names each run of the Scala Native program as a failure with both systems, and the task ends with a nonzero exit code
