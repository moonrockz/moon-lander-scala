---
sidebar_position: 1
---

# Design Principles

`moon-lander-scala` is **functionally equivalent** and **contractually/API equivalent where it
matters** to `moonrockz/moon-lander`, while embracing the full power of Scala 3 and Kyo:

1. **Algebraic Data Types (ADTs):** Closed choices use Scala 3 `enum` sum types with exhaustive
   pattern matching; product types use immutable `final case class`es.
2. **Domain Modeling Made Functional:** Parse, do not validate. Invariants live in smart
   constructors returning `kyo.Result[E, A]` (pure core) or `A < Abort[E]` (Kyo shell), wrapped in
   zero-allocation `opaque type`s.
3. **Immutability with Performance:** Public APIs expose immutable collections (`Chunk`, `Vector`,
   `Map`, `List`). Hot-path loops stay allocation-lean while preserving referential transparency.
4. **Explicit Kyo Effects:** Core domain packages stay pure and I/O-free; effectful capabilities
   use `Abort`, `Env`, `Emit`, `Clock`, `Resource`, `Async`, and `Channel`.
5. **Ergonomics First:** Leverage Scala 3 extension methods, `given`/`using` type classes, and
   clean fluent builders so the framework feels native to Scala developers.
