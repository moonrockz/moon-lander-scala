# SignalR Client on Scala.js and Its Pairs (J3.3, stage C)

## Why

Stage B (#64) runs one scenario list on the nine pairs that have the JVM on our side. The client core of `moon-lander-signalr-client` compiles for Scala.js, but it has no network transport there, so a Scala.js program cannot reach a hub and six pairs of the matrix cannot run. The source client runs on js in a browser, in Node.js and in Bun with one program source, and the source suite also runs its clients against a server that stays silent.

Stage C gives the Scala.js client its transport, runs the scenario list for it in Node.js, in Bun and in Chromium, and adds the silent server leg. It ends J3.3.

## What Changes

```mermaid
journey
    title J3.3 stage C Run the SignalR client on Scala.js in Node.js, Bun and a browser
    section Call
      j33.web Connect a Scala.js program to a hub with fetch and WebSocket: 5: Developer
    section Prove
      j33.jspairs Run the scenario list for the Scala.js client against our server and ASP.NET Core: 5: Developer
      j33.browser Run the same linked program in Chromium: 4: Developer
      j33.silent Run each client of this port against a server that stays silent: 4: Developer
    section Operate
      j33.task Run all pairs and the silent leg with one task: 5: Operator
```

- Add `FetchTransport` to `moon-lander-signalr-client` (Scala.js only): `fetch` for negotiate and the `WebSocket` global for the socket. It needs no module of Node.js and no other global.
- Change `moon-lander-signalr-compat`:
  - the client program of Scala.js, one linked file that runs in Node.js, in Bun and in a page;
  - the six pairs of the Scala.js client in Node.js and Bun, and one pair of our server with the Scala.js client in Chromium, so the suite runs sixteen pairs;
  - the hub program can serve the page of the browser pair from its own origin;
  - the silent server program and three silent checks, run for the JVM client and for the Scala.js client in Node.js and Bun.
- Change `mise run check:signalr` and the CI job `SignalR peers`: link the Scala.js client, install Chromium for Playwright, run the sixteen pairs and the silent leg.
- Change `PORTING.md`, `openspec/port.yaml` and the guides: the Scala.js transport, the pair table with sixteen rows, and what stays different from the source.

### Out of Scope

- A Scala Native transport, MessagePack, Long Polling, Server-Sent Events and automatic reconnect.
- A browser other than Chromium, and the official JavaScript client in a browser.
- The Scala.js client in a page of another origin than its hub. `moon-lander-signalr-server` sends no CORS header; a page gets the same origin through `ServerOptions.fallback`.
- The browser pair against an ASP.NET Core hub, and the two scenarios of the hub with the short timeout in the browser pair: that hub has another origin than the page.
- TLS in the fixtures, and pairs under load.
- The signal leg of the source suite (see RUN-2 of stage B).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `signalr-client`: adds the client targets (R151) and the transport of the web platform (R157). R142 gets the Scala.js transport as an example of a transport without headers; its rule does not change.
- `signalr-compatibility`: R145 gets the Scala.js client against ASP.NET Core and the skip of the browser pair; R146 lists sixteen pairs; adds the silent server leg (R158).

## Tracking

Wave J3 Slice J3.3 (#38), stage C of three. Stage A (#62) delivered R152 and R154, stage B (#64) R145 to R150, R153, R155 and R156. The source is `openspec/specs/signalr-client` ("Client targets") and the compatibility suite of `moonrockz/moon-lander` at the `PORTING.md` pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`.

## Impact

- `modules/signalr-client/.js`: new sources and tests. The JVM and Native sides do not change.
- `modules/signalr-compat`: new `.js` sources, changes to the matrix, the runner, the programs and their tests.
- `signalr-peers/js`: a pinned `playwright` package and a script that runs the page in Chromium.
- `build.sbt`, `mise-tasks/check/signalr`, `.github/workflows/ci.yml`, `scripts/ci`.
- `TransportFailure` gets the case `NotOpened`, for a WebSocket that did not open on a host that does not say why. No other public API of the JVM modules changes. `conformance/lock.json`, `conformance/reference.json`, the TCK features and `scripts/qualification/` stay untouched.
