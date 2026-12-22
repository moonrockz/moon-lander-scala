@j1 @logging-sinks
Feature: A pure plan for the next log file
  As an operator who keeps rolling log files
  I want the file name, the roll and the files to delete decided by one value with no I/O
  So that each platform writes the same files as Moon-Lander gives

  @j1.roll-name @R338
  Scenario: Refuse a stem that another file set could own
    When I plan with the log file stem "acme"
    Then the planned stem is "acme"
    When I plan with the log file stem "acme_001"
    Then the planned stem fails with:
      """
      Invalid log file stem "acme_001": the text must not end with _ or - and digits, because the file names of another stem have that form
      """
    When I plan with the log file stem "Com1"
    Then the planned stem fails with:
      """
      Invalid log file stem "Com1": the text is a reserved Windows device name
      """
    When I plan with the log file stem "a.b"
    Then the planned stem fails with:
      """
      Invalid log file stem "a.b": the character "." is not an ASCII letter, an ASCII digit, _ or -
      """

  @j1.roll-name @R339
  Scenario: Tell an owned file name from a similar name
    Given a planned file set "acme" in the text format that rolls by day and at 100 bytes
    Then the planned file set owns these names:
      | name                   | day   | sequence |
      | acme-20261027.log      | 20753 | 0        |
      | acme-20261027_001.log  | 20753 | 1        |
      | acme-20261027_1000.log | 20753 | 1000     |
      | acme-19700101.log      | 0     | 0        |
    And the planned file set does not own these names:
      | acme-old.log          |
      | acme-20261027.log.bak |
      | acme-20261027_01.log  |
      | acme-20261027_000.log |
      | acme-20260231.log     |
      | acme-20261027.jsonl   |
      | acme.log              |
      | acme.log.lock         |
    And the ownership marker of the planned file set is "acme.log.lock"

  @j1.roll-plan @R340
  Scenario: Roll at the size limit and at a new UTC day, and stay when the clock moves back
    Given a planned file set "acme" in the text format that rolls by day and at 100 bytes
    When the rolling writer plans these records:
      | time                     | bytes |
      | 2026-10-27T00:00:00Z     | 60    |
      | 2026-10-27T10:00:00Z     | 40    |
      | 2026-10-27T23:59:59.999Z | 1     |
      | 2026-10-28T00:00:00Z     | 5     |
      | 2026-10-27T12:00:00Z     | 5     |
    Then the rolling plans are:
      | open acme-20261027.log at 0 |
      | append acme-20261027.log    |
      | roll acme-20261027_001.log  |
      | roll acme-20261028.log      |
      | append acme-20261028.log    |

  @j1.roll-plan @R340
  Scenario: Continue the files of an earlier run after a restart
    Given a planned file set "acme" in the jsonl format that rolls at 100 bytes
    And the listed log directory holds:
      | name           | bytes | kind |
      | acme.jsonl     | 100   | file |
      | acme_001.jsonl | 60    | file |
      | acme-old.jsonl | 1     | file |
      | acme_001.log   | 1     | file |
    When the rolling writer plans these records:
      | time                 | bytes |
      | 2026-10-27T00:00:00Z | 40    |
      | 2026-10-27T00:00:01Z | 1     |
    Then the rolling plans are:
      | open acme_001.jsonl at 60 |
      | roll acme_002.jsonl       |

  @j1.roll-plan @R340
  Scenario: Never append to a directory or a link with an owned name
    Given a planned file set "acme" in the text format that rolls at 100 bytes
    And the listed log directory holds:
      | name         | bytes | kind      |
      | acme.log     | 1     | file      |
      | acme_001.log | 0     | directory |
    When the rolling writer plans these records:
      | time                 | bytes |
      | 2026-10-27T00:00:00Z | 1     |
    Then the rolling plans are:
      | open acme_002.log at 0 |

  @j1.roll-retain @R341
  Scenario: Delete only old owned files and never the active file
    Given a planned file set "acme" in the text format that rolls by day
    And the listed log directory holds:
      | name                  | bytes | kind      |
      | acme-20261028.log     | 1     | file      |
      | acme-20261025.log     | 1     | file      |
      | acme-20261027.log     | 1     | file      |
      | acme-20261026.log     | 1     | file      |
      | acme-20261024.log     | 0     | directory |
      | acme-20261026.log.bak | 1     | file      |
      | acme-old.log          | 1     | file      |
      | acme.log.lock         | 0     | file      |
    When retention keeps the newest 2 files while "acme-20261027.log" is active
    Then retention plans to delete:
      | acme-20261025.log |
      | acme-20261026.log |
    When retention keeps all files while "acme-20261027.log" is active
    Then retention plans to delete nothing
