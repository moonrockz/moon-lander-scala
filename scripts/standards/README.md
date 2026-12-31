# Coding standards check

`mise run lint:standards` finds mutable boolean state in the main sources under `modules/`: atomic
flags and boolean fields. A `var` inside a method is not state, and the check ignores it.

A flag passes in one of two ways:

- A `// two-state: <reason>` comment on its line or just above it says why two states are all there
  are. A reviewer checks the claim.
- `known-flags.txt` lists it. That file held the flags that existed before the check. It is empty now.
  Do not add to it.

The check reads text, not types. It cannot see two fields that contradict each other, so the review
rule in [CODING_STANDARDS.md](../../CODING_STANDARDS.md#state-over-time) still applies.
