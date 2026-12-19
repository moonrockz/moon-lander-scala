---
sidebar_position: 8
---

# Evaluate configuration and logging

Acme is a small browser application that reads a hosted TOML file, binds a
typed server port and logs a structured count. Use this path for an
explicitly mounted TOML project with Scala.js console output. Budget for
the production download below before adopting it on a constrained network.
If you need mixed-format workspaces or identical sink behavior across
platforms, review the gaps first.

## Run it yourself

These commands are **manual only**. They have no role in CI, hooks, merges
or release preparation. The [browser journey](browser.md) has its own
existing checks. No qualification results are needed to build these docs.

Use a clean checkout with the pinned mise tools, a supported Playwright
host and the normal JVM, Node and Native prerequisites including clang.
Install both browser dependencies from the root. The second installation
belongs only to this exercise.

```sh
mise install
mise exec -- npm ci --prefix browser-tests
(cd scripts/qualification/driver && mise exec -- npm ci && mise exec -- npx playwright install --with-deps chromium firefox webkit)
mise run qualify:test
mise run qualify:consumer
mise run qualify:source -- ../moon-lander
mise run qualify:report
mise run qualify:measure
mise run qualify:measure -- --baseline target/qualification/measure.json
```

Only the source check needs a Moon-Lander clone containing the pinned
commit. It reads Git objects without changing the working tree. The report
uses the reviewed inventory offline. The consumer still needs access to
third-party dependencies or their caches. Set `PLAYWRIGHT_BROWSERS_PATH`
if the browser builds are installed outside Playwright's usual location.
Check free space in the system temporary directory before running alongside
a full Native build. If a quota error interrupts a run, free space or use a
larger temporary filesystem and rerun the same command.
Run one evidence command at a time and leave the checkout unchanged.

### Install and repair Acme

The [standalone project](https://github.com/moonrockz/moon-lander-scala/tree/main/scripts/qualification/consumer)
uses sbt 2, Scala.js ES modules and one browser dependency. No source edits
are needed. The driver generates a unique version, stages five jars and
POMs in a temporary Maven repository and checks the classpath. A missing
core jar fails even with a warm cache. Rebuild all five together if the
driver names a missing or substituted package. No package is published.
Use `%%` with this sbt plugin and bundle the linked module with smol-toml.

The driver changes the served file in one page session. To reproduce the
repair by hand, use the sequence below in your own hosted copy.

| Input | Expected observation |
| --- | --- |
| `server.port=]` | Syntax error with a virtual file, line and column |
| `server.port=true` | Binding error at `server.port` with the same virtual file |
| `server.port=8080` and `ACME_SERVER__PORT=9090` | Port 9090 from the variable |
| Remove the variable | Port 8080 from `/defaults/acme.toml` |

The failures expose neither the sentinel data nor the backend URL.
Each successful load emits one info event with numeric `Count = 1`.
Direct and bounded delivery each repeat the sequence in Chromium, Firefox
and WebKit. Bounded delivery drains and closes before returning.

## What the report proves

On `2549c3e`, all 214 pinned headings across ten capabilities
have a record on each target. This accounts for 1,284 combinations. No
whole requirement has been marked verified. The counts below describe
the cases selected for this audit. Unverified rows can include behavior
already implemented elsewhere.

| Target | Successful tests run | Partial | Unverified | Excluded |
| --- | --- | ---: | ---: | ---: |
| JVM | 23 config TCK, 7 logging, 10 logging TCK | 12 | 184 | 18 |
| Scala.js on Node | 23 config TCK, 7 logging, 10 logging TCK | 12 | 184 | 18 |
| Native | 23 config TCK, 7 logging, 10 logging TCK | 12 | 184 | 18 |
| Chromium | 12 browser, 2 repair paths, 1 overlay | 14 | 199 | 1 |
| Firefox | 12 browser, 2 repair paths, 1 overlay | 14 | 199 | 1 |
| WebKit | 12 browser, 2 repair paths, 1 overlay | 14 | 199 | 1 |

The portable tests replay typed documents. Only the page checks here
exercise browser TOML parsing. All six targets reject a profile selector
in a later layer when profiles are enabled. With selection disabled the
ordinary port survives. Browser console tests also check that filtering
avoids evaluating the argument, metadata retains duplicate history and
queued events arrive in order before close.

Use `target/qualification/report.json` to inspect a requirement by exact
source heading. Follow its target and case keys into the evidence for that
revision. A partial entry identifies the remaining work. An unverified
entry supplies a next test. Exclusions explain a target boundary, including
the MoonBit wasm-gc import ABI. None of these count as full parity.

The [shared comparison](../architecture/testing-and-tcks.md#reference-comparison)
covers 33 JVM cases against pinned MoonSpec evidence. It does not certify
the other five targets. A failed comparison removes the combined report
and keeps successful independent observations in `local.json`.

## What Acme costs

The production module on `58d1300` measured **12,903,075 bytes**
and **2,091,815 bytes with gzip** on both runs. esbuild warns
about a comparison with negative zero in the generated Scala.js runtime.
The port fixtures use integers and do not establish signed-zero behavior.

The table gives **median / p95 in microseconds per operation**. Multiply
the units by 50 for loads or 1,000 for logging attempts to get the number
of operations in each interval.

| Workload | Units | Run 1 | Run 2 |
| --- | ---: | ---: | ---: |
| Discovery at root | 1 | 369.000 / 488.000 | 354.000 / 538.000 |
| Discovery at depth 4 | 1 | 393.000 / 436.000 | 2826.000 / 3246.000 |
| Discovery at depth 16 | 1 | 648.000 / 4810.000 | 850.000 / 1288.000 |
| Kyo checksum loop | 16 | 1.000 / 1.094 | 1.038 / 1.275 |
| Filtered | 32 | 0.516 / 0.531 | 3.795 / 4.353 |
| Direct | 1 | 12.700 / 19.000 | 13.800 / 20.600 |
| Bounded admission | 1 | 29.450 / 32.400 | 59.950 / 276.600 |
| Bounded through drain | 1 | 30.300 / 34.200 | 62.950 / 280.100 |

Measured on Intel(R) Core(TM) i9-9980HK CPU @ 2.40GHz, linux 7.2.15-arch1-1-t2 x64, headless
Chromium 160.0.8195.19 with Playwright 1.66.0.
Observed timer increments were 0.100 and 0.100 ms.
The builds used Scala 3.9.0, Scala.js 1.22.0,
sbt 2.1.2, Java 25.0.5.1+2-LTS, Node v24.14.1,
esbuild 0.28.2 and smol-toml 1.9.1.
The host was shared with other builds. The median for depth 4 rose from
393 to 2,826 microseconds while depth 16 stayed below 900 microseconds.
Repeat on an idle host before drawing conclusions about depth or latency. The checksum loop performs different work
from filtering and cannot be subtracted to isolate logging overhead.

The production size includes the minified esbuild browser ESM bundle after
`fullLinkJS` with smol-toml. It excludes maps, HTML, TOML and the separate
instrumented link. Gzip uses level 9. A missing import, extra chunk or
unexpected export invalidates this single-file build.

Each discovery unit creates 50 fresh load snapshots against a selected
browser File containing `server.port=8080`. A counting wrapper observes
one directory listing per level including the root and exactly one file
read per load. Every load must recover the value and root origin.
The clock includes the lookup, parsing and validation with the mount
already selected. It excludes network time and user interaction.

Each logging unit makes 1,000 attempts. The no-log Kyo loop computes a
checked checksum. Filtered debug calls must evaluate no properties.
Direct and bounded info calls must deliver every numeric Count to the
counting console. Timing starts immediately before the loop and stops
after direct delivery or bounded admission and again after drain.
Queue construction and close are outside the interval. Real DevTools
forwarding is tested separately. Deterministic deadline tests use Kyo
virtual time.

Chromium's monotonic clock measures elapsed time. After five warm-up
units, calibration doubles each workload until three trials span at
least 20 ticks and 5 ms. Both bounded intervals must qualify. Each run
records 30 positive intervals per workload. The original multipliers are
frozen on repeat. Medians and nearest-rank p95 use the measured operation
counts. Keep the raw samples in `target/qualification/measure.json`
and `repeat-*.json`. Invalid samples fail without replacing a baseline.
Different host, engine, mode or workload settings prevent comparison.
These numbers describe one machine and carry no latency threshold.

## Priorities for the next comparison

1. **Configuration correctness (hardened in J1.11).** Portable YAML 1.2
   (`Default`/`Strict`), JSON/JSON5, and TOML parsers, mixed-format merge
   precedence (including scalar-over-object and object-over-scalar
   replacement with exact provenance), display redaction, secret-reference
   isolation, ordered `FormatLayers`, nested product/collection/map/root
   binding, and Kyo `Schema` interop (`SchemaConfig`) are now verified in
   `moon-lander-config`, `moon-lander-config-tck`, and `mixed_config.feature`.
   Amazon Ion, external secret resolvers, and browser multi-format loading
   remain outside this slice.
2. **Delivery under pressure (hardened in J1.10).** J1.10 hardened multi-sink
   bounded overload, failed-sink byte relief, reentrancy/observer isolation,
   and immediate post-timeout `drain` across JVM, Scala.js, and Scala Native
   (`logging-tck` and `logging_overload.feature`), compared independently
   against the pinned upstream `logging-hosting-async/session` suite (20/20
   JS tests; see `PORTING.md`). Adding shared-kit reference cases to
   `conformance/` and non-JVM OS rolling file sinks remain open.
3. **Browser adoption cost (next — Priority 3).** Inspect the linked
   dependency contributions and repeat the same Acme measurements before
   recommending a smaller build. Measure startup separately on a
   representative device.
