@j1 @logging-sinks
Feature: Rolled log files from one writer that owns its file set
  As an operator who keeps rolling log files
  I want one writer to own a file set, roll it by the plan and report each failure with its file
  So that a restart, a second process or a full directory never damages the files that I keep

  @j1.file-own @R345
  Scenario: Create nothing before the first event
    Given a new log directory for the file writer
    And the file writer uses the text file set "acme" with a size limit of 1024 bytes
    When a log session of the file writer opens and closes with no event
    Then the file writer log directory does not exist
    When the file writer "first" writes the record "one"
    Then the last write of the file writer "first" succeeded
    And the file writer log directory holds only the entries:
      | acme.log      |
      | acme.log.lock |

  @j1.file-own @R344 @R345
  Scenario: Refuse a second writer while the first writer owns the file set
    Given a new log directory for the file writer
    And the file writer uses the text file set "acme" with a size limit of 1024 bytes
    When the file writer "first" writes the record "first"
    And the file writer "second" writes the record "second"
    Then the last write of the file writer "second" failed with the message:
      """
      logging: acquire ownership failed for files <marker> (<marker>): another writer has the lock
      """
    And the log file "acme.log" of the file writer holds the lines:
      | first |
    When the file writer "first" closes
    And the file writer "third" writes the record "third"
    Then the last write of the file writer "third" succeeded
    And the log file "acme.log" of the file writer holds the lines:
      | first |
      | third |
    And the file writer log directory holds only the entries:
      | acme.log      |
      | acme.log.lock |

  @j1.file-roll @R346
  Scenario: Roll at the size limit and continue the newest file after a restart
    Given a new log directory for the file writer
    And the file writer uses the text file set "acme" with a size limit of 8 bytes
    When the file writer "first" writes the record "aaaa"
    And the file writer "first" writes the record "bbbb"
    And the file writer "first" closes
    And the file writer "second" writes the record "cc"
    And the file writer "second" writes the record "dddd"
    Then the log file "acme.log" of the file writer holds the lines:
      | aaaa |
    And the log file "acme_001.log" of the file writer holds the lines:
      | bbbb |
      | cc   |
    And the log file "acme_002.log" of the file writer holds the lines:
      | dddd |

  @j1.file-roll @R346
  Scenario: Leave a JSON Lines file with a broken last line as it is
    Given a new log directory for the file writer
    And the file writer uses the jsonl file set "audit" with a size limit of 1024 bytes
    And the file writer log directory holds the file "audit.jsonl" with the text "{\"schema"
    When the file writer "first" writes the record "{\"a\":1}"
    And the file writer "first" writes the record "{\"a\":2}"
    Then the last write of the file writer "first" succeeded
    And the log file "audit.jsonl" of the file writer holds the text "{\"schema"
    And the log file "audit_001.jsonl" of the file writer holds the lines:
      | {"a":1} |
      | {"a":2} |

  @j1.file-retain @R347
  Scenario: Keep the open file and the newest other file of the set
    Given a new log directory for the file writer
    And the file writer uses the text file set "acme" with a size limit of 4 bytes
    And the file writer keeps the newest 2 files
    And the file writer log directory holds the file "acme.log" with the text "old0\n"
    And the file writer log directory holds the directory "acme_001.log"
    And the file writer log directory holds the file "acme_002.log" with the text "old2\n"
    And the file writer log directory holds the file "acme_003.log" with the text "old3\n"
    And the file writer log directory holds the file "acme-old.log" with the text "keep\n"
    And the file writer log directory holds the file "acme_04.log" with the text "keep\n"
    When the file writer "first" writes the record "new"
    Then the last write of the file writer "first" succeeded
    And the file writer log directory holds only the entries:
      | acme-old.log  |
      | acme.log.lock |
      | acme_001.log  |
      | acme_003.log  |
      | acme_004.log  |
      | acme_04.log   |
    And the log file "acme_003.log" of the file writer holds the lines:
      | old3 |
    And the log file "acme_004.log" of the file writer holds the lines:
      | new |

  @j1.file-fail @R344 @R348
  Scenario: Report a failed open with its file and delete nothing
    Given a new log directory for the file writer
    And the file writer uses the text file set "acme" with a size limit of 4 bytes
    And the file writer keeps the newest 1 files
    When the file writer "first" writes the record "aaaa"
    And the file writer log directory holds the directory "acme_001.log"
    And the file writer "first" writes the record "bbbb"
    Then the last write of the file writer "first" failed with the message:
      """
      logging: open file failed for files <marker> (acme_001.log): not a regular log file
      """
    And the log file "acme.log" of the file writer holds the lines:
      | aaaa |
    And the file writer log directory holds only the entries:
      | acme.log      |
      | acme.log.lock |
      | acme_001.log  |
