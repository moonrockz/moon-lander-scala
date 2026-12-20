Feature: Refresh a workspace board

  @j23.schedule @j23.observe @j23.route @j23.gather @R90 @R93 @R94 @R98 @R100 @R102
  Scenario: Collect an ordered board on a scheduled refresh
    When a scheduled board refresh reads three workspaces on two local workers
    Then the board shows "6,2,4" in workspace order
    And the refresh actor starts and ends once at the same address

  @j23.gather @j23.stop @R91 @R92 @R103
  Scenario: Keep useful results when a worker runs out of time
    When a slow workspace misses the shared board deadline
    Then the board keeps the ready value and marks the slow workspace expired

  @j23.observe @j23.stop @R95 @R96
  Scenario: A stalled observer cannot block shutdown
    When a refresh finishes while one observer has no space
    Then the live observer sees the rejected refresh and the stalled observer counts two drops
