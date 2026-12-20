# Tasks

## 1. Exclude Leaked Scala.js Databases and Slim Hot-Path Formatting/Encoding

- [ ] 1.1 Update `build.sbt` so Scala.js projects (`jsSettings` / `browser`) exclude `io.github.cquiroz:locales-full-currencies-db_sjs1_3` and `io.github.cquiroz:scala-java-time-tzdb_sjs1_3` on `io.getkyo` dependencies (keeping JVM and Scala Native POMs clean), enforced by `checkKyoDependencies`. Verify with `sbt checkKyoDependencies`.
- [ ] 1.2 Add `Ascii` (`lower`, `upper`) and `UnicodeCase` (`lower`) in `modules/core` and replace `java.util.Locale.ROOT` across `modules/core`, `modules/config`, `modules/diagnostics`, and `modules/logging` (using `UnicodeCase.lower` for `RedactionPolicy` and `Environment` keys to preserve non-ASCII redaction/keys). Add unit tests in `core` and `config` covering ASCII immunity and non-ASCII redaction/env keys.
- [ ] 1.3 Replace `LogRecord.utc`'s `timestamp.toJava.toString` with pure integer `UtcFormat` (`formatEpochSecond(ji.getEpochSecond, ji.getNano / 1_000_000)`) in `modules/logging`, replace `kyo.Json.encode` string quoting in `Format.scala` and `ConsolePayload.scala` with pure RFC 8259 `JsonString.quote` (escaping control chars and unpaired surrogates), and implement direct primitive `LogEncoder` givens in `Event.scala` (with `null: String` guard and warning-free `Double` formatting, retaining `LogValue.encode[A: Schema]` and `LogEncoder.derived[A: Schema]`). Add `kyo-test-prop` laws verifying `UtcFormat` against `java.time.Instant` (JVM) and `JsonString.quote` + primitive `LogEncoder`s across JVM, Scala.js, and Scala Native.

## 2. Extend Manual-Only Qualification Attribution and Cold Startup Measurement

- [ ] 2.1 Extend `scripts/qualification/src/main/scala/Qualification.scala` (`Packages.Staged.verify` rejecting leaked `locales-full-currencies-db` / `scala-java-time-tzdb` JARs), `Measurements.scala` (isolated `SmallestModules` attribution pass before copying `Bench.scala`, resetting `FewestModules` before `benchmark`), and `scripts/qualification/driver/{page,measure,samples}.mjs` (`attribute`, `measureStartup` with `Cache-Control: no-store` and fresh `BrowserContext`s, `workloadSha256` including `page.mjs` and `Acme.scala`, `format: 2` with legacy `format: 1` incompatibility reporting), preserving `R68` manual-only isolation.
- [ ] 2.2 Extend `scripts/qualification/driver/samples.test.mjs` and `scripts/qualification/src/test/scala/PackageTest.scala` to verify attribution bucketing/validation, cold startup validation, format-1 vs format-2 compatibility, and forbidden dependency rejection. Format `scripts/qualification` manually via `scala-cli fmt scripts/qualification --scalafmt-conf .scalafmt.conf` and verify with `mise run qualify:test`.

## 3. Run Before/After Measurements and Document Adoption Cost

- [ ] 3.1 Run `mise run qualify:consumer` and `mise run qualify:measure` (plus repeat run with `--baseline`) on clean commits, verifying raw/gzip bundle reduction, zero esbuild `-0` warnings, deterministic per-package attribution, and reproducible cold startup + steady-state metrics.
- [ ] 3.2 Update `website/docs/journeys/qualification.md`, `website/docs/journeys/browser.md`, `website/docs/journeys/roadmap.md`, `scripts/qualification/README.md`, and `PORTING.md` with exact before/after bundle bytes, per-package breakdown, cold startup and steady-state numbers, and opt-in guidance for downstream Scala.js apps that need full locales or TZDB.

## 4. Strict Verification, Code Review, and Delivery

- [ ] 4.1 Run independent read-only code review of the full diff, fix any confirmed findings, pass full `Strict` verification (`mise run format`, `mise run check` including JVM, JS, Native, Chromium/Firefox/WebKit browser suites, and Docusaurus build), confirm `.github/workflows/`, `lefthook.yml`, and `conformance/` remain untouched, sync specs, archive `optimize-browser-adoption-cost`, commit, run `mise run tck:compare` + `mise run factory:converge`, push, and open a PR against `main` without merging.
