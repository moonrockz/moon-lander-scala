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
paths and digests. A missing core jar fails even after warming the cache.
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
