Feature: Harden mixed-format configuration and nested binding

  @j1.parse @j1.discover-mixed @R79 @R84
  Scenario: Ordered JSON5, YAML, and TOML layers merge deterministically
    When I discover ordered JSON5, YAML, and TOML layers for "acme"
    Then TOML wins shared keys while YAML and JSON5 retain their own origins

  @j1.precedence @R80
  Scenario: Scalar replaces object and clears stale descendant origins
    When a YAML object section is overridden by a JSON5 scalar
    Then the section resolves to the scalar from JSON5 with no stale child origins

  @j1.bind-nested @R82
  Scenario: Bind nested products, collections, maps, and Kyo Schema ADTs
    When I bind mixed YAML and TOML layers into nested settings with defaults
    Then nested fields, collections, maps, and Kyo Schema ADTs retain exact per-leaf origins

  @j1.redact @j1.diagnose-deep @R81 @R83
  Scenario: Redact sensitive keys, isolate secret references, and report indexed decode errors
    When I inspect redacted output, secret references, and an invalid appended target entry
    Then sensitive keys are redacted, secret references never resolve on bind, and "targets[1].level" blames both layers without leaking values
