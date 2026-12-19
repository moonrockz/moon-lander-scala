# Tasks

## 1. Ask for a greeting

- [x] 1.1 Wire mediator and mediatorTck with test count guards, write the Gherkin journey and public factory contract, and send a greeting through JVM acceptance (R69).
- [x] 1.2 Document typed send and ordered policy in the guide and verify compile-time boundaries, context, logging, transformations and short circuits with unit and TCK tests (R69–70).

## 2. Notify subscribers

- [x] 2.1 Derive immutable reports and verify generated slot, position and redaction laws in PublishLaws (R72).
- [x] 2.2 Document both publish modes and verify recovery, ordering, overlap, completion and failures with subscriber traces and promises in the TCK and Gherkin (R71–73).

## 3. Bound active work

- [x] 3.1 Enclose async dispatch, document limits and prove cancellation and cleanup on send and both publish modes through public fibers in the TCK (R74).
- [x] 3.2 Verify handler expiry and middleware deadlines with controlled time and check the user-facing timeout in Cucumber (R75).

## 4. Verify the integrated journey

- [x] 4.1 Link the roadmap and record evidence limits in PORTING.md. Pass mise run check including nonzero testFull on all targets, browser tests and the documentation build.

## Workflow follow-up

- Sync and archive, update the two manifest entries against the new main specs, validate the pin and open a PR against main. Leave merging to the owner.
