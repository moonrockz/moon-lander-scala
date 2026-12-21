# Design — Optimize Browser Adoption Cost and Measure Startup (J1.12)

See [proposal.md](proposal.md) for the user journey (`J1.12`) and measured baseline, and [specs/port-qualification/spec.md](specs/port-qualification/spec.md) for the EARS requirements (`R85`, `R86`).

## Measured Baseline (`7438021`)

Running `mise run qualify:measure` and a `SmallestModules` + `esbuild` metafile attribution pass on clean `main` (`7438021`) produced:

- **Production single-file bundle:** `12,956,267` bytes raw / `2,101,567` bytes gzip (level 9), 255k lines of linked JS, 22s `fullLinkJS`.
- **Top minified package contributions (via `SmallestModules`):**
  - `locales.cldr`: `10,780,232` B (`82.81%`, 1,541 modules — pulled by `locales-full-currencies-db_sjs1_3` in every `kyo-*_sjs1_3:1.0.0-RC7` POM)
  - `zonedb.java`: `606,280` B (`4.66%`, 281 modules — pulled by `scala-java-time-tzdb_sjs1_3` in every `kyo-*_sjs1_3:1.0.0-RC7` POM)
  - `java.lang`: `456,693` B (`3.51%`, largely Scala.js type-data tables for the 1,822 locale/tzdb classes)
  - `moonrockz.lander`: `238,968` B (`1.84%`)
  - `kyo.internal` + `kyo.Schema` + `kyo.Json`: `195,989` B (`1.51%`, plus esbuild `equals-negative-zero` warning in `kyo.internal.JsonWriter`)
  - `java.time`: `107,908` B (`0.83%`)
  - `upickle.core` + `ujson`: ~`65` KB (`0.50%`)
  - `smol-toml`: `11,273` B (`0.09%`)

A scratch exclusion of just `locales-full-currencies-db_sjs1_3` and `scala-java-time-tzdb_sjs1_3` already dropped Acme to `1,598,834` B raw / `416,316` B gzip (-87.7% raw / -80.2% gzip) with all 6 Chromium/Firefox/WebKit repair checks passing.

## Design Decisions

### D1. Scope leaked Scala.js CLDR & TZDB exclusions to Scala.js projects (`build.sbt` + `Packages.Staged.verify`)

- Define JS-only exclusions in `build.sbt`:
  - `jsLocalesDbExclusion = ExclusionRule("io.github.cquiroz", "locales-full-currencies-db_sjs1_3")`
  - `jsTzdbExclusion = ExclusionRule("io.github.cquiroz", "scala-java-time-tzdb_sjs1_3")`
- Apply them ONLY on Scala.js projects (via `kyoTestJsSettings` / `browser` / `browserExample`) by mapping `libraryDependencies` so every `io.getkyo` JS dependency carries both exclusions in published Scala.js POMs (plus `excludeDependencies ++= Seq(jsLocalesDbExclusion, jsTzdbExclusion)` on JS projects), keeping JVM and Scala Native POMs free of `_sjs1_3` `<exclusion>` tags.
- Extend `checkKyoDependencies` (`kyoJsDependencyCheckSettings`) to assert JMH exclusion on all targets and both JS DB exclusions on Scala.js projects.
- Extend `Packages.Staged.verify` (`scripts/qualification/src/main/scala/Qualification.scala`) with `Problem.ForbiddenDependency(file)` to reject any consumer `resolved.txt` containing `locales-full-currencies-db` or `scala-java-time-tzdb`, proving staged POMs actually prevent leakage in a standalone consumer.
- **Opt-in path:** Downstream Scala.js apps that want non-UTC IANA zones or CLDR locale tables simply add `scala-java-time-tzdb` or `locales-minimal-en_us-db` / `locales-full-db` to their own `build.sbt`.

### D2. Locale-free case folding (`Ascii` + `UnicodeCase` in `modules/core`)

- Add `object Ascii` (`lower`, `upper`, zero-allocation fast path when already folded) and `object UnicodeCase` (`lower(s)` with a zero-allocation ASCII fast path and `String.toLowerCase(Locale.ROOT)` fallback for non-ASCII inputs so full Unicode `SpecialCasing.txt` rules like Greek final sigma remain intact) in `modules/core`.
- Use `Ascii.lower` / `Ascii.upper` on provably ASCII sites:
  - `AppName.scala:70` (`envPrefix`)
  - `ConfigFormat.scala:54` (extension normalization)
  - `Model.scala:109` (`FormatExtension`)
  - `Canonical.scala:13` (enum names)
  - `Settings.scala:15` (Windows device stem check `CON|PRN|...`)
  - `Environment.scala:15` (ASCII env prefix match — avoids `"ß"` length-expansion corruption in `raw.drop(start.length)`)
- Use `UnicodeCase.lower` on sites that accept Unicode characters:
  - `Model.scala:178,202` (`RedactionPolicy.isSensitive` and `RedactionPolicy.create` — preserves non-ASCII secret redaction such as `"Schlüssel"` matching `"API_SCHLÜSSEL"` and deduplication of `"Clé"`/`"clé"`)
  - `Environment.scala:16` (env key lowering, preserving Unicode `KeyPath` letters such as `ACME_CAFÉ` -> `café`)

### D3. Pure UTC ISO-8601 millisecond formatting in `LogRecord.utc` (`modules/logging`)

- Replace `timestamp.toJava.toString` in `modules/logging/.../Format.scala` with `UtcFormat.format(timestamp: Instant): String`:
  - Extract signed `(epochSecond, milliOfSecond)` via `val ji = timestamp.toJava; formatEpochSecond(ji.getEpochSecond, ji.getNano / 1_000_000)`. `java.time.Instant.getEpochSecond` and `getNano` are plain field getters that never touch `DateTimeFormatter`, `ZoneId`, or `Locale`, and preserve exact floor-truncation for negative (pre-1970) sub-millisecond instants (`-1ns` -> `1969-12-31T23:59:59.999Z`).
  - Expose `private[logging] def formatEpochSecond(epochSec: Long, milliOfSec: Int): String` using `Math.floorDiv(epochSec, 86400L)` / `Math.floorMod(epochSec, 86400L)` and Howard Hinnant's `civilFromDays`.
  - Match `DateTimeFormatter.ISO_INSTANT` (`SignStyle.EXCEEDS_PAD`) for years: `< 0` (`-` + at least 4 zero-padded digits), `0..9999` (4 zero-padded digits, no sign), `> 9999` (`+` + digits).
  - Leave `modules/browser-example/.../Feasibility.scala:79` untouched so existing browser feasibility assertions stay unchanged.

### D4. Pure RFC 8259 JSON string escaping & direct primitive `LogEncoder`s (`modules/logging`)

- Add `private[logging] object JsonString` with `quote(s: String): String`:
  - Emits `"..."`, escaping `"`, `\`, `\b`, `\f`, `\n`, `\r`, `\t`, control chars `c < 0x20` as lowercase `\u00xx`, and unpaired UTF-16 surrogates (`0xD800..0xDFFF`) as lowercase `\udxxx` so UTF-8 encoding and `ConsolePayload`'s `\u0000` delimiter / JSONL single-line guarantees can never break.
  - Use `JsonString.quote` in `Format.scala` and `ConsolePayload.scala` (replacing `kyo.Json.encode`).
- Add package-private `LogValue.raw(json: String, text: String): LogValue` and implement direct primitive `LogEncoder` givens in `Event.scala`:
  - `LogEncoder[String]`: `s => if s == null then LogValue.empty else LogValue.raw(JsonString.quote(s), s)`
  - `LogEncoder[Int]`: `i => val s = i.toString; LogValue.raw(s, s)`
  - `LogEncoder[Long]`: `l => val s = l.toString; LogValue.raw(s, s)`
  - `LogEncoder[Boolean]`: `b => if b then LogValue.trueVal else LogValue.falseVal`
  - `LogEncoder[Double]`: `d => if !d.isFinite then LogValue.empty else val s = formatDouble(d); LogValue.raw(s, s)` where `formatDouble(d)` avoids `d == -0.0` (so esbuild emits zero `equals-negative-zero` warnings) by normalizing zero via `if d == 0.0 then if (1.0 / d) < 0.0 then "-0.0" else "0.0" else d.toString` and emitting consistent finite JSON numbers across JVM, JS, and Native.
  - `LogEncoder.redacted[A]`: `_ => LogValue.redactedVal` (`"\"[redacted]\""`, `"[redacted]"`)
- Keep `LogValue.encode[A: Schema]` and `LogEncoder.derived[A: Schema]` **100% intact**.

### D5. Manual-only attribution & cold startup measurement (`scripts/qualification/`)

- **Keep `R68` untouched:** No changes to `.github/workflows/`, `lefthook.yml`, `mise run format`, `mise run check`, or release tasks. Format `scripts/qualification` manually with `scala-cli fmt scripts/qualification --scalafmt-conf .scalafmt.conf`.
- **Isolated `SmallestModules` attribution pass (`Measurements.scala` + `page.mjs`):**
  - Run the attribution `fullLinkJS` **before** copying `Bench.scala`, using fully qualified `org.scalajs.linker.interface.ModuleSplitStyle.SmallestModules` into `dir / "attribution"`.
  - Explicitly reset `ModuleSplitStyle.FewestModules` (via `reload` or `set`) before copying `Bench.scala` and linking `benchmark/main.js` so persistent `sbt --server` state never leaks into `benchmark/`.
  - `page.mjs` `bundle(entry, exports)` returns `{ size, code, warnings: result.warnings.length }`, keeping `consumer.mjs` / `Evidence.scala` (`Size(raw, gzip)`) unchanged.
  - `page.mjs` `attribute(entry, exports)` asserts `file.exports == ['runAcme']`, filters `bytesInOutput > 0`, buckets deterministically (`node_modules/(@[^/]+/[^/]+|[^/]+)` -> `node_modules/<pkg>`, `internal-*.js` -> `scalajs.internal`, `main.js` / root-package modules -> `acme`, single-segment or Scala.js class-mangled 2nd segment starting with `-`/`$`/`_` -> first segment, otherwise top 2 dot-segments), computes `share = bytes / totalRaw`, and sorts by `bytes` descending then `name` ascending.
- **Dedicated cold startup measurement (`measureStartup` in `page.mjs` + `measure.mjs`):**
  - Serves bare `<!doctype html><link rel="icon" href="data:,">` at `/`, `prodCode` at `/app.js`, and `'server.port=8080\n'` at `/private/acme.toml`, all with `Cache-Control: no-store`.
  - Runs 2 warm-up + 10 recorded trials, each creating and closing a fresh `browser.newContext()` inside `try/finally` with `pageerror` attached before `page.goto(url)`.
  - Inside each fresh page, measures `loadMs` around `await import('/app.js')`, `firstRunMs` around `await api.runAcme(false, false)`, sets `totalMs = loadMs + firstRunMs`, and verifies `port === 8080`, `origin === '/defaults/acme.toml'`, zero `pageerror`s, and positive finite durations.
  - Adds a shared `percentiles(values)` helper in `samples.mjs` (used by `summary` after dividing by `operations` and by `startupSummary` directly on raw ms values).
  - Includes `'page.mjs'` and `'src/main/scala/Acme.scala'` in `workloadSha256` and bumps `conditions.workload` to `v2`.
- **Format-2 baseline compatibility (`R66` + `R86`):**
  - Bump `report.format` to `2`. `validate(report)` strictly enforces `format === 2` with message `incompatible report format: expected 2, got ...`.
  - `parseBaseline(text)` accepts valid legacy `format === 1` reports (validated against the format-1 shape) and returns them as-is; `measure.mjs` skips freezing `baseline.runs[name].units` when `baseline.format !== 2`, completes the full format-2 measurement, writes the valid format-2 raw report to `measurement.json` (`repeat-*.json`), and `differences(baseline, report)` reports `'format'` in `incompatible.txt` so `Measurements.scala` preserves the original `measure.json` and exits with `Incompatible conditions: format`.

## Verification Plan

- **Unit & property tests:**
  - `modules/core`: `Ascii` & `UnicodeCase` tests (including Turkish `I`/`i` immunity and non-ASCII `Schlüssel` / `Clé` / `café`).
  - `modules/config`: non-ASCII `RedactionPolicy` (`Schlüssel` vs `API_SCHLÜSSEL`) and `Environment` (`ACME_CAFÉ`) regression tests.
  - `modules/logging`: cross-target (JVM, Scala.js, Scala Native) `kyo-test-prop` law in `TextEncodingTest.scala` proving `UtcFormat.formatEpochSecond` and `UtcFormat.format(kyo.Instant)` match `java.time.Instant.toString` truncation across negative/sub-ms/leap-year/extreme-year boundaries, plus `JsonString.quote` (including control chars, quotes, surrogates, NUL-free, newline-free) and primitive `LogEncoder`s (`null: String`, `Double` edge cases).
  - `scripts/qualification`: `samples.test.mjs` (attribution, cold startup, invalid samples, format-1 vs format-2 baseline compatibility) and `PackageTest.scala` (`ForbiddenDependency` rejection).
- **Manual qualification verification:** `mise run qualify:test`, `mise run qualify:consumer`, `mise run qualify:measure` + repeat with `--baseline`.
- **Full `Strict` gate:** `mise run format`, `PLAYWRIGHT_BROWSERS_PATH=... mise run check`, `mise run tck:compare`, `mise run factory:converge`.
