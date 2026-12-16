@tck
Feature: Preserve diagnostic identifiers and structured log values

  @j1.diagnose @R27 @case.diagnostics.namespace
  Scenario: Match a diagnostic namespace at a separator
    When I parse diagnostic code "server.bind-port"
    Then the code matches "server.bind" but excludes "server.bin"

  @j1.diagnose @R27 @case.diagnostics.invalid
  Scenario: Reject consecutive code separators
    When I parse diagnostic code "server..port"
    Then diagnostic code parsing fails

  @j1.record @R30 @case.logging.context
  Scenario: Keep context separate from a bound property
    When I log a build for "wasm" in the "linux" context
    Then the build message is "Building wasm"
    And the ordered targets are "linux" and "wasm"

  @j1.record @R30 @case.logging.template
  Scenario: Preserve an unbound hole and escaped braces
    When I log the template "Count {{n}} {Count} {Missing}" with number 3
    Then the build message is "Count {n} 3 {Missing}"
    And the single property is the number 3
