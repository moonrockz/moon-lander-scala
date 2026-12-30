# Tasks

## 1. Show the defects

- [x] 1.1 Write tests for the pairing, the order, the wait and the interrupt, and see them fail.

## 2. Give each session one owner

- [x] 2.1 Add the pure `SessionPhase` with laws, and replace the flags and the separate references.
- [x] 2.2 Run each session on its owner fiber in a scope, and turn each close into a request.
- [x] 2.3 Limit `onDisconnected` to 5 seconds and close all sessions of a stop at the same time.
- [x] 2.4 Cut a session off from the scope of the fiber that connected it.
- [x] 2.5 Let a connect handler finish when its session closes, for at most 5 seconds.
- [x] 2.6 Let the program set the time of each handler, with 5 seconds as the default.

## 3. Verify and deliver

- [x] 3.1 Add a contract case, repeat the suites under load, and update the guide and PORTING.
