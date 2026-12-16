# Tasks

## 1. Check a project in one deployment environment

- [x] 1.1 Start with failing Cucumber-Scala cases in `modules/acceptance` for @j1.select @R20 and @j1.inspect @R19. Run check with a base, Production file and variable, and assert typed values and trace origins.
- [x] 1.2 Add the ordered snapshot provider contract to `config-tck`. Implement R19 merging, exact origins, section replacement and one environment option. Exercise the same typed binding and hello regressions.
- [x] 1.3 Wire the JVM check through the Kyo launcher. Run a forked process in a clean directory, confirm the success line and one R6 lifetime and publish the working initial example in Docusaurus.

## 2. Select profiles safely and independently

- [x] 2.1 Write R20, R22 and R23 boundary tests in `src/test/scala` before adding checked names and typed selections. Cover 1, 64 and 65 characters, case, separators, empty lists, missing selectors, blank variables and fallback.
- [x] 2.2 Add R26 cases to `hosting-tck`. Implement one parse for repeated and comma-separated options, equals forms, disable, help, ignored registration and conflicts. Assert usage errors, help and an invalid environment variable beside malformed TOML make zero file requests.
- [x] 2.3 Preserve literal control shapes in the TOML adapter. Test variable trimming and empty elements with and without an explicit selection, authority, unknown keys, bad list members, disabled stripping, reserved variable paths and invalid controls masked by higher selections. Keep the off path compatible.
- [x] 2.4 Implement R24 registry validation and last-occurrence expansion. Test overridden definitions, inactive cycles, diamonds and each exact limit and its successor. Verify reported paths and origins.
- [x] 2.5 Add `ProfileResolutionLaws` with `kyo-test-prop` comparing small acyclic graphs to a simple ordered expansion, varying map insertion order. Verify bounded visits on a heavily shared graph across JVM, JS and Native.

## 3. Inspect layers and recover

- [x] 3.1 Extend the provider TCK for R21 and R25. Implement staged requests, candidate records, immutable membership and selected-only reads. Resume two successive Need requests with one profile expansion and the same output as a complete snapshot. Assert a mismatched reply fails, unknown contents yield Need, missing profiles remain active and inaccessible files fail.
- [x] 3.2 Add JVM filesystem cases for a standard explicit primary in another directory, a custom filename, no base, case mismatch, bad syntax and inactive malformed files. Confirm files parse once and no later overlay can activate a profile.
- [x] 3.3 Run the complete worked example with an inherited conflicting variable, then disable profiles, inject a bad selector and retry. Verify @j1.enable, @j1.select, @j1.inspect and @j1.retry, exit statuses, value-free diagnostics and no premature events. Extend the guide and run its commands.
- [x] 3.4 Add shared tagged fixtures for independent selectors, winning and masked malformed variable lists, includes, group order, a missing marker, an invalid control and final file origins. Bind through the public Scala API and pinned MoonSpec conventions. Verify both runners execute all old and new IDs and detect a deliberately wrong expected winner in a disposable copy.

## 4. Verify the supported subset

- [x] 4.1 Sync the four deltas. Update the parity manifest, capability purposes and coverage guide while keeping all four statuses partial. Run the pinned source check.
- [x] 4.2 Run `mise run format`, `mise run check` and the separate MoonBit harness. Record nonzero project test counts, shared IDs and walkthrough evidence.

## Workflow follow-up

- Follow the review and delivery checkpoints. Include JS, Native and TCK slices on publication. Exercise the exact-name case on a case-insensitive filesystem. Archive after landing.

## Proposal review

The independent adversarial review (`profiles_review`) checked proposal
`36c6894c`, design `0653a2fe`, tasks `18bbd76c` and the four deltas against
Scala `c8ba9235` and MoonBit `1b9e87dd`. The revised plan addresses the
three findings. Implementation evidence follows below.

| Finding | Correction | Verification |
| --- | --- | --- |
| P1 Environment validation order | R20 and IO-1 resolve the environment before the primary | 2.2 checks zero requests even beside malformed TOML |
| P2 Variable list syntax and masking | R22 and CFG-1 define winning selector parsing | 2.3 and 3.4 compare trimmed, malformed and masked lists |
| P2 Incomplete file snapshots | IO-1 carries immutable resume state in Need | 3.1 and 3.2 check repeated requests, one expansion and one parse per file |

## Implementation verification

The implementation based on `da58b65` passed `mise run format` and
`CHECK_SERVER__PORT=0 mise run check` on Linux. The checked Git tree before
updating this task record was `2802ada1f73e0f1b0a1b1159a081ffb458c6ab4f`.
All 17 projects reported nonzero counts with no failures or skips.

| Project | JVM | Scala.js | Scala Native |
| --- | ---: | ---: | ---: |
| Core | 7 | 7 | 7 |
| Config | 20 | 20 | 20 |
| Hosting | 1 | 1 | 1 |
| Config TCK | 18 | 18 | 18 |
| Hosting TCK | 7 | 7 | 7 |
| Lander | 7 | JVM only | JVM only |
| Acceptance | 6 | JVM only | JVM only |

Cucumber-Scala ran 37 scenarios, including all 29 required shared IDs.
`bash scripts/tck/check-moonbit.sh ../moon-lander` matched the same 29 IDs
at `1b9e87dd`. Both runners failed `@case.profiles.group` when the expected
winner changed to Production in a disposable copy. The pinned source check
passed with all four affected capabilities partial.

The Docusaurus guide built and its shell examples ran in a fresh directory.
Production supplied the port and metrics supplied the timeout. Disabling
profiles restored the base timeout. A malformed list returned 2 and the
corrected run traced the ordinary port override. The initial environment
scenario failed on the previous host with usage status 2.

| Review finding | Closure evidence |
| --- | --- |
| Environment validation order and diagnostic | SelectorContract, DiscoveryTest and the forked retry scenario check zero requests or events, safe source and rule, usage and status 2 beside malformed TOML. |
| Selector syntax and masking | ProfileTest and the shared trim, malformed and mask cases cover winning and masked variable lists. |
| Incomplete file snapshots | DiscoveryContract checks matching replies, retained resolution, missing markers and identical source order. DiscoveryTest counts selected reads. |
| Reserved defaults | ProfileTest verifies rejection with a source and path, stripping when disabled and preservation when off. |
| Active limit origin | ProfileResolutionLaws checks that the first excess name after deduplication identifies its supplying file. |

The JVM adapter ran on case-insensitive Jimfs with Windows path rules.
Native Windows and macOS runners were outside this local verification.
