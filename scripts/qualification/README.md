# Manual port qualification

The standalone Acme check follows the portable scenario in
[browser.feature](../../modules/acceptance/src/test/resources/features/browser.feature).
It first repairs malformed TOML and a boolean port, then checks 9090 from
the variable and 8080 from the file. Expect one `Loaded 1 settings` event
with numeric `Count = 1` for each success and no success event on failure.

From the checkout with the pinned mise tools, run `mise run qualify:test`.
Install the Playwright builds once with
`cd scripts/qualification/driver && npm ci && npx playwright install --with-deps chromium firefox webkit`.
Return to the root and run `mise run qualify:consumer`. The command builds
a separate temporary sbt 2 app, runs it on loopback and removes the directory.
Use a supported Linux distribution or set PLAYWRIGHT_BROWSERS_PATH to a
compatible installation. You need a JDK, sbt, Scala CLI, Node, npm,
Git and network access for third-party package caches. No MoonBit build,
local publication, credentials or upstream checkout is required here.

For the setup in your own build see [build.sbt](consumer/build.sbt),
[plugins.sbt](consumer/project/plugins.sbt) and [Acme](consumer/src/main/scala/Acme.scala).
Use `%%` with this sbt 2 plugin. The artifact has the `_sjs1_3` suffix.
The temporary repo contains the same unique version of core, config,
diagnostics, logging and browser. The resolved jars must match the staged
paths and digests, and must not pull `locales-full-currencies-db` or
`scala-java-time-tzdb`. A missing core jar fails even after warming the cache.
Rebuild all five together if an artifact is missing. Use ES modules,
`fullLinkJS`, then bundle the module with smol-toml 1.9.1. The app serves
only its production module and TOML. No source sharing with the test project
is needed.

**Incomplete sample** from the standalone Acme trial against the J1.8 library

| Case | Target | Observation |
| --- | --- | --- |
| [R63 and R64](driver/consumer.mjs) | Chromium | After two typed errors, 9090 came from ACME_SERVER__PORT and 8080 from /defaults/acme.toml. |
| [R59 and R61](driver/consumer.mjs) | Chromium | Direct delivery produced a single info event per success with numeric Count and no configured values. |

The first production bundle was 12,903,380 bytes (2,092,148 gzip level 9).
This sample covers two paths only. The report command collects fresh evidence.

## Source review

Run `mise run qualify:source -- ../moon-lander` with a Git clone containing
the commit in [port.yaml](../../openspec/port.yaml). Fetch missing history
if Git cannot resolve an object. The command reconstructs each row from
the pinned Git blob even with a dirty upstream checkout. The reviewed
[inventory](inventory.tsv) lists capability, exact heading, blob ID and
SHA-256 from that heading up to the next heading or EOF. Repinning requires
reviewing the new rows, counts, digest and mappings together. Only the
manual report needs this register offline. It checks the pin, all ten
totals, identities and digest without reading an upstream working tree.

## Reading a comparison

On a clean commit with the browser prerequisites installed, run
`mise run qualify:report`. It runs the portable configuration TCK with
[additional profile cases](probes/ProfileTest.scala) loaded only for this
sbt session, the logging tests and TCK, the full existing browser suite,
isolated overlay checks and the packaged consumer. No edits to Acme or
the library are needed. Repair errors in the served TOML before retrying in
the same page. Keep settings and backend URLs out of error messages.

In `target/qualification/`, version 1 of `local.json` contains the
revision, source pin, production size, passing observations and 214 source
rows. Join a row's target and keys to the evidence at that revision.
The [mapping](src/main/scala/Mappings.scala) names exact tests. Both
`repair-direct` and `repair-queued` exercise R63 and R64. The browser
Console case exercises filtering, level order, metadata, drain and close.
JVM, Node and Native replay typed documents for R58. Only a real browser
counts here for the page adapter. The MoonBit wasm-gc import ABI is excluded.

Partial rows carry remaining work. Unverified rows need a specific test.
Excluded rows give a reason. A verified row requires a separate review
of every obligation. This first mapping makes no whole-requirement claims.
Only a successful `mise run tck:compare` produces `report.json` with the
33 J1 case IDs and kit revision. The comparison verifies the entire kit,
including the 11 J2 cases, before selecting that subset. For individual outcomes see
`target/tck/{scala,reference}.json`. A missing or failed comparison leaves
`local.json` with no shared claim. Rerun after restoring the pinned inputs.
All outputs are local and disposable.

## Measure locally

Run `mise run qualify:measure` on a clean commit. It records
`target/qualification/measure.json` and leaves that first baseline intact
on later runs. Repeat with the same command or supply an explicit file
with `mise run qualify:measure -- --baseline target/qualification/measure.json`.
Keep the original file when comparing revisions. Move it aside to calibrate
a new baseline. Compare only reports with matching conditions and multipliers.
Valid repetitions have unique names, including incompatible runs, which exit
with a diagnostic. Invalid samples never replace a good run.

Only the production link with the runAcme export contributes to `size.raw` and
`size.gzip`. It uses `fullLinkJS`, ES modules, esbuild browser bundling and
minification with no splitting or source maps, then Node gzip level 9. A separate
`SmallestModules` link (`attribution/`) runs before copying `Bench.scala` to
record `size.attribution` (per-package minified bytes and shares) without
altering the production bundle. Cold startup (`startup`) runs 2 warm-up and 10
recorded trials in fresh Chromium `BrowserContext`s against the production bundle
with `Cache-Control: no-store`, measuring `loadMs` (module import/parse/eval),
`firstRunMs` (first `runAcme(false, false)`), and `totalMs`. The benchmark link
resets to default `FewestModules` and adds a benchmark-only mount observer and
logging loops. No benchmark code or workspace test export enters the production
or attribution bundles. Format 2 reports identify legacy format 1 baselines as
incompatible (`format`) without overwriting the baseline.

A unit is 50 fresh load snapshots at depth 0, 4 or 16 against one selected
File, or 1,000 iterations of a no-log Kyo loop, filtered debug, direct info
or bounded info. The no-log loop verifies a checksum. The others check
lazy evaluation, numeric metadata and count with a counting console.
Each load must have one root file read and depth + 1 lists. Timings include
validation inside the loop. The bounded path reserves up to 64,000 events
with 512 bytes per event and measures admission and drain separately.
Opening and closing are outside the timed interval. No production timeout
or virtual-clock test depends on measurement duration.

Run five warm-up units. Calibrate using three consecutive intervals,
doubling up to 4,096 units with a safety margin on the first run. Frozen
multipliers must still cover both 20 ticks and 5 ms. The 30 raw intervals
per workload include operation counts. Durations and per-operation summaries
are in milliseconds. Timings vary with host load and JIT optimization.
