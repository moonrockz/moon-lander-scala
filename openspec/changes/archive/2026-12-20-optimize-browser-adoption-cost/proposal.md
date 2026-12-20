# Optimize Browser Adoption Cost and Measure Startup (J1.12)

## Why

J1.9 qualification (`website/docs/journeys/qualification.md`, Priority 3) measured the standalone Acme Scala.js browser bundle at **12,903,075 bytes raw / 2,091,815 bytes gzip** (rising to **12,956,267 bytes raw / 2,101,567 bytes gzip** at `7438021`) and identified browser adoption cost and separate startup measurement as the final open priority for J1 qualification.

Profiling Acme with Scala.js `SmallestModules` and `esbuild` metafile attribution on `7438021` revealed why the bundle was ~13 MB:

1. **Transitive Kyo 1.0.0-RC7 Scala.js database leaks (87.5% of the bundle — 11.39 MB):** Every `io.getkyo:kyo-*_sjs1_3:1.0.0-RC7` POM publishes `io.github.cquiroz:locales-full-currencies-db_sjs1_3` (**10,780,232 bytes**, 82.81%) and `io.github.cquiroz:scala-java-time-tzdb_sjs1_3` (**606,280 bytes**, 4.66%) at compile scope, and Scala.js links their static provider registrations directly into `main.js`.
2. **Unnecessary `java.time.Instant.toString` and `java.util.Locale.ROOT` calls in core/config/diagnostics/logging:** `LogRecord.utc` formats UTC timestamps via `timestamp.toJava.toString` (`DateTimeFormatter`), and ASCII case-folding calls `Locale.ROOT`, pulling `java.time.format` and `scala-java-locales` into every browser bundle.
3. **Primitive `LogEncoder`s and string quoting pulling `kyo.Schema` / `kyo.internal.JsonWriter` (~196 KB + esbuild `-0` warning):** `LogEncoder` for `String`, `Int`, `Long`, `Boolean`, `Double`, and `redacted` delegates to `Schema[A]` + `PropertyJson`, and `ConsolePayload` / `Format` call `kyo.Json.encode` solely to escape JSON strings, pulling ~196 KB of `kyo.Schema` / `kyo.internal` into apps that never encode `Schema`-derived records and emitting the esbuild `equals-negative-zero` warning.
4. **Missing attribution & cold startup measurements in `scripts/qualification/`:** `mise run qualify:measure` reports total raw/gzip bytes and steady-state operation latencies, but does not yet report reproducible per-package bundle attribution or separate cold page startup time.

## User Journey

```mermaid
journey
    title J1.12 — Measure and reduce browser adoption cost
    section Inspect cost
      Attribute linked dependency bytes in Acme production bundle: 5: Maintainer
      Measure cold browser startup separately from steady-state loops: 5: Maintainer
    section Slim the library
      Exclude transitive JS CLDR and TZDB databases from published POMs: 5: Developer
      Replace UTC formatting, ASCII casing, and primitive JSON quoting with lean code: 5: Developer
    section Verify adoption
      Re-run Acme consumer, attribution, startup, and steady-state measurements: 5: Maintainer
      Document before-and-after adoption cost without touching CI or hooks: 5: Developer
```

Stable step keys: `@j1.bundle`, `@j1.startup`, `@j1.adopt`.

## What Changes

- **Exclude leaked JS locale/TZDB databases in `build.sbt`:**
  - Scope exclusions for `io.github.cquiroz:locales-full-currencies-db_sjs1_3` and `io.github.cquiroz:scala-java-time-tzdb_sjs1_3` to Scala.js projects (`jsSettings` / `browser`) so published Scala.js POMs never force 11.4 MB of locale/TZDB tables onto downstream consumers while keeping JVM and Scala Native POMs clean. Enforce in `checkKyoDependencies` and verify in `Packages.Staged.verify` (`scripts/qualification/`).
- **Eliminate unnecessary `java.time.format`, `java.util.Locale`, and `kyo.Schema` reachability on hot/browser paths:**
  - Add pure `Ascii.lower` / `Ascii.upper` and `UnicodeCase.lower` (`Character.toLowerCase`, zero `java.util.Locale` dependency) in `modules/core`, replacing `Locale.ROOT` across `core`, `config`, `diagnostics`, and `logging` while preserving non-ASCII case-folding in `RedactionPolicy` and `Environment`.
  - Replace `LogRecord.utc`'s `timestamp.toJava.toString` with pure integer UTC formatting (`UtcFormat.formatEpochSecond(ji.getEpochSecond, ji.getNano / 1_000_000)`), verified against `java.time.Instant` via `kyo-test-prop` across negative, leap-year, and extreme-year boundaries.
  - Add pure RFC 8259 `JsonString.quote` (escaping control characters and unpaired UTF-16 surrogates) in `modules/logging` for `Format` and `ConsolePayload`, and implement direct primitive `LogEncoder` instances (`String` with `null` guard, `Int`, `Long`, `Boolean`, `Double` without `== -0.0`, `redacted`) while preserving `LogValue.encode[A: Schema]` and `LogEncoder.derived[A: Schema]` unchanged.
- **Extend manual-only `scripts/qualification/` measurement & attribution (`R85`, `R86`):**
  - Add reproducible per-package bundle attribution (`size.attribution`) via a separate `SmallestModules` + `esbuild` metafile pass (leaving the single-file production `linked/main.js` measurement exact and unmodified) and separate cold browser startup measurement (`startup`: fresh Chromium context load + module evaluation + first `runAcme` completion) in `scripts/qualification/driver/measure.mjs`, `page.mjs`, `samples.mjs`, and `Measurements.scala`.
  - Update `scripts/qualification/driver/samples.test.mjs` and `scripts/qualification/src/test/` unit tests to validate attribution and startup invariants.
- **Document measured before/after adoption cost:**
  - Record exact before/after raw & gzip bytes, per-package breakdown, cold startup median/p95, steady-state latencies, and optional locale/TZDB opt-in guidance in `website/docs/journeys/qualification.md`, `website/docs/journeys/browser.md`, `website/docs/journeys/roadmap.md`, `scripts/qualification/README.md`, and `PORTING.md`.

## Out of Scope

- Wiring `scripts/qualification/` or `mise run qualify:*` into CI, git hooks, or release preparation (`R68` manual-only isolation remains strictly enforced).
- Modifying `conformance/lock.json`, `conformance/reference.json`, or `modules/acceptance/src/test/resources/features/tck/`.
- Removing `ujson` from `moon-lander-config` or splitting `moon-lander-browser` into finer micro-artifacts.
- Benchmarking non-Chromium mobile hardware (this slice records reproducible headless Chromium cold startup on the documented host and notes device-specific caveats honestly).

## Capabilities

### New Capabilities

- None.

### Modified Capabilities

- `port-qualification` (adds `R85` for reproducible linked dependency attribution and `R86` for separate cold startup measurement and POM bloat prevention).

## Impact

- **Modules & targets:** `build.sbt`, `moon-lander-core`, `moon-lander-config`, `moon-lander-diagnostics`, `moon-lander-logging`, `moon-lander-browser` (JVM, Scala.js, Scala Native), plus manual-only `scripts/qualification/` and Docusaurus docs.
- **Public API:** Source- and behavior-compatible across all existing public types; downstream Scala.js apps that rely on `moon-lander-*` transitively supplying full CLDR locales or IANA timezone rules must declare `locales-full-currencies-db` or `scala-java-time-tzdb` directly (documented in `browser.md` and `qualification.md`).
- **Dependencies:** Zero new dependencies added; two leaked Scala.js compile-scope databases removed from published POMs.
