# Proposal

## Why

A Scala.js app can run Moon-Lander code in Node today, but a page cannot yet bind hosted settings and inspect a structured event in DevTools. Give the app control over which files it may read and which settings it explicitly saves.

## What Changes

- Load layered configuration in a browser through explicit, bounded mounts. Support hosted manifests, selected files, supplied directory handles and an opt-in origin private file system (OPFS) store.
- **BREAKING** Add `Origin.Explicit` (source label `none`) for explicit value overlays and `ConfigError.Ambiguous` for competing workspace candidates. Existing exhaustive matches need corresponding cases.
- Send escaped text and inspectable values to the browser console through a direct logger or a bounded logging session.
- Ship a small browser example, reusable contracts and a real-engine check. Demonstrate the example with a typed port and an explicit override, without printing configuration contents.

### J1.8 — Configure a browser app and log to its console

```mermaid
journey
    title Run a configured Scala.js page
    section Start
      j1.page Open the page without Node: 5: Developer
      j1.mount Authorize the sources: 5: Developer
      j1.load Bind settings and inspect their origins: 5: Developer
    section Operate
      j1.console Inspect the event in DevTools: 5: Operator
      j1.save Save and reload a named preference: 5: Operator
      j1.recover Handle cancellation or denied access: 4: Developer
```

Out of scope are a UI framework, automatic pickers, implicit permission requests, a new JVM file loader, MoonBit-specific WasmGC imports and generated glue, and the broader performance and ergonomics review in J1.9. No new repository or shared case IDs.

## Capabilities

### New Capabilities

At [the PORTING.md pin](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs) in `moonrockz/moon-lander`, use these contracts.

- `browser-configuration` — explicit browser inputs, mounts, discovery, cancellation, persistence and execution evidence.
- `browser-console-logging` — direct and queued DevTools output, levels, escaping and structured metadata.

### Modified Capabilities

None. Preserve the existing configuration precedence, binding, filtering and session contracts. Extend their implementations additively where the browser needs new inputs.

## Tracking

[Journey roadmap](https://github.com/moonrockz/moon-lander-scala/blob/main/website/docs/journeys/roadmap.md) J1.8, after J1.7 and before J1.9. Track progress in this change. Keep both manifest entries conservative until evidence is recorded.

## Impact

- `config`, `logging`, `configTck` and `loggingTck` stay cross-built for JVM, Scala.js and Native. Pure domain logic stays free of I/O. Existing consumers need no browser tooling.
- Add an optional Scala.js-only `browser` project and a non-published Scala.js `browserExample`. Keep browser APIs, TOML integration and Promise effects at this boundary. Use existing Kyo modules via `kyo(...)` and Kyo Test for Scala verification.
- JVM `acceptance` exercises the shared journey with Cucumber-Scala. A locked development harness drives the actual linked example in Chromium, Firefox and WebKit. Update sbt aggregation, mise tasks, CI selection and release validation, Docusaurus and port evidence.
