# Coding standards check

`mise run lint:standards` finds mutable boolean state in the main sources under `modules/`: atomic
flags and boolean fields. A `var` inside a method is not state, and the check ignores it.

A flag passes in one of two ways:

- A `// two-state: <reason>` comment on its line or just above it says why two states are all there
  are. A reviewer checks the claim.
- `known-flags.txt` lists it. That file holds the flags that existed before the check. Do not add to
  it. When a flag is gone or explained, the check asks for the removal of its line.

The check reads text, not types. It cannot see two fields that contradict each other, so the review
rule in [CODING_STANDARDS.md](../../CODING_STANDARDS.md#state-over-time) still applies.
