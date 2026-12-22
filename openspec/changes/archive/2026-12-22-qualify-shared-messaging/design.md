# Design

## Context

MoonSpec runs the committed kit against a separately pinned implementation. Cucumber reads the identical feature bytes. Both produce observations keyed by stable ID. This extends the existing audit so a missing case can never look like agreement.

## Goals / Non-Goals

Qualify representative public results across all eleven J2 capabilities. Keep target-specific contracts and uncovered behavior visible. Leave production code, upstream requirements and J1 coverage scores alone.

## Decisions

### Q1. Owner — upstream owns examples

Use a companion test-only change to the upstream kit. Export the pinned packages and reuse the pinned order fixture for the shipment. Only generated feature bytes, inventory and reference evidence cross repositories. Review both commits independently.

### Q2. Call — assert observable results

For example, handlers one and three fail. Each binding records the attempted deliveries and the ordered failure positions from its real aggregate. Concurrent completion order is free. Validate against the Gherkin literals in each language. Exercise typed state, routing, coordination, schedule and projection boundaries using deterministic signals or pure policies. Observe shipment state, causal IDs, checkpoint and graceful completion without comparing runner internals.

### Q3. Call — keep the existing public TCK boundary

Use immutable Scala observations, the existing MediatorError enum and ActorEnd outcomes. Only step classes hold scenario-local mutable state. Run computations of type `A < (Async & Scope & Abort[Any])` with a bounded Cucumber adapter, and handle expected typed failures explicitly with Abort.run. Unexpected failures fail the case. Reuse the public cross-platform TCKs and their laws for deeper local coverage. No runtime discovery or cost on production paths.

### Q4. Call — prove inventory and scope

The lock binds the feature digest and report bytes. Require the complete sorted IDs, matching names and passing outcomes from a fresh JVM run. Keep the 33 baseline IDs and distinguish J2 cases by namespace. Check the JVM qualification report against the reviewed inventory instead of trusting a count alone. Audit storage and work scale linearly in case bytes plus ID sorting. One command compares the kit offline from a clean Scala checkout.

## Risks / Trade-offs

A passing sample cannot qualify an entire capability. Publish the remaining differences per capability and require complete applicable requirement coverage, explained exclusions and passing target evidence before promotion. Exercise a changed expected result and a missing ID. A kit revision must be reproducible from upstream before adoption.

### Q5. Call — close review gaps

Keep reviewed J1 and J2 ID lists outside the exported kit. Reject omissions and substitutions even in an internally consistent replacement export. Preserve the J1-only view in the consumer report. For shipment use the pinned domain with the hosted reactor pattern. Check persisted metadata against the order event and the checkpoint and stop of the reactor that dispatched to the actor. An unrelated summary projection cannot prove fulfillment.

### Q6. Call — qualify the exact operation

MoonSpec 0.13 registers synchronous callbacks. Each messaging world records
the bound actions and assertions by case ID. The async test checks step
counts, awaits each action under a hang guard and prints the observation
only after every assertion succeeds. A two-way rendezvous prevents serial
delivery in either direction from passing the concurrent case. Both publish
examples use the async topic. The hosted reactor must save exactly the first
position after one order. Compare the shipment cause to the stored order ID.
