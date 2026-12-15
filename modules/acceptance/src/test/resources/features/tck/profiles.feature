@tck
Feature: Production and feature profiles for one project
  @case.profiles.group @j1.select @R24 @R25
  Scenario: Included names keep their last position and a missing group file stays active
    When the Production project uses "production,common" over "development"
    Then active profiles are "production,metrics,common" and the winner is "metrics"

  @case.profiles.trim @j1.inspect @R19 @R22
  Scenario: The winning variable is trimmed
    When the Production project uses "unspecified" over " common , metrics "
    Then active profiles are "common,metrics" and the winner is "metrics"

  @case.profiles.mask @j1.select @R22
  Scenario: Explicit roots mask a malformed variable
    When the Production project uses "marker" over "common,,metrics"
    Then active profiles are "common,marker" and the winner is "Production"

  @case.profiles.disable @j1.enable @R20 @R22
  Scenario: Disabling profiles preserves the deployment environment
    When the Production project uses "disabled" over "metrics"
    Then active profiles are "none" and the winner is "Production"

  @case.profiles.malformed @j1.retry @R22
  Scenario: A winning malformed variable fails
    When the Production project uses "unspecified" over "common,,metrics"
    Then profile selection fails for "empty element"

  @case.profiles.invalid @j1.retry @R23
  Scenario: An explicit selector cannot mask an invalid base control
    When the Production project uses "invalid base" over "development"
    Then profile selection fails for "expected list"
