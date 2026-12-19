# Browser qualification

Use the pinned Node and sbt from mise. Run `npm ci` and `npx playwright install --with-deps chromium firefox webkit` here on a supported host. From the project root run `sbt browserExample/fastLinkJS`, then run `npm run build` and `npm test -- feasibility` here. The fixture serves the linked ES module on loopback. No Node globals or shims are injected into the page.

The browser library imports `parse` from `smol-toml@1.9.1` (BSD-3-Clause). Install that exact package in the consuming app and bundle the linked module for the browser. Its BigInt mode preserves integer tokens. The adapter checks the signed Long range before binding. The test harness uses Playwright 1.66.0 and esbuild 0.28.2.

WEB-1 passed locally on Chromium 160.0.8195.19, Firefox 162.0 and WebKit 27.2. The Linux WebKit run used the matching Playwright build with Ubuntu compatibility libraries. The first bridge passed rejected futures into Kyo as panics. The regression test checks that rejection and an aborted in-flight response become typed failures instead. The engine runs check synchronous delivery, UTC, JSON, scoped queue drain, signed integer bounds, key spelling, profile arrays, duplicates and malformed input. BrowserDocumentTest checks the JVM observations and tomlj position independently.

From the repo root `mise run test:browser` runs the PR matrix and
`mise run test:browser:full` includes WebKit. The latter is required for
Strict and release preparation. Run the installation above after a lockfile
change. If a browser fails at launch, check the Playwright build and shared
libraries on a supported host. Missing engines, empty results and skipped cases
fail the qualification reporter. Uncaught page exceptions and unexpected console
errors fail each case, including cases that use temporary storage profiles.
A missing module export indicates that the
example needs relinking before bundling.
