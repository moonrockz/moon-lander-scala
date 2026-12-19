---
sidebar_position: 7
---

# Configure a Scala.js page (J1.8)

From the repository root, run the [Acme example](https://github.com/moonrockz/moon-lander-scala/blob/main/modules/browser-example/src/main/scala/example/Acme.scala).

```bash
mise exec -- sbt browserExample/fastLinkJS
cd browser-tests
npm ci
npm run build
node server.mjs
```

Open http://127.0.0.1:4179/ and use DevTools.

```js
await runAcme(true)  // {port: 9090, origin: "ACME_SERVER__PORT"}
await runAcme(false) // {port: 8080, origin: "/defaults/acme.toml"}
```

The app supplies its variables on each call. The log line reads
`Loaded 1 settings` with a second argument containing a numeric `Count`.
Inspect the return value to see the port. The logger receives only the count.

## Use the adapter

In this checkout depend on the `browser` sbt project from a Scala.js project.
Set the Scala.js linker module kind to `ModuleKind.ESModule`. Install
`npm install --save-exact smol-toml@1.9.1` alongside the app and bundle the
linked module for a browser, as in the example. The parser uses BigInt for
signed integers, including values outside JavaScript's safe number range.
Existing JVM, Native and Scala.js core consumers need no browser dependencies.

```scala
val binding = Binding[Server](serverKey)
for
  mount <- Abort.get(Hosted.create("/defaults", base, Vector("acme.toml")))
  settings <- mount.bind(app, binding, variables)
  _ <- BrowserConsole.logger().info("Loaded {Count} settings", Arg(settings.origins.size))
yield settings
```

Supply an HTTP or HTTPS directory URL ending in a slash. Use `Abort.run[LoadFailure]`
to handle failures and `BrowserRuntime.run` to expose the resulting Kyo program
as a JavaScript Promise. The example uses an explicit manifest and no process
environment. For the automated run install Playwright's Chromium, Firefox and
WebKit builds in `browser-tests` and run `npm test` with the manual server stopped.

## Grant access to files

A version 1 manifest declares relative files and optional empty directories.
For example, `Hosted.create("/defaults", base, Vector("acme.toml", "other/x.toml"), Vector("empty"))`
authorizes only those files. Child listings use exact spelling. Dot segments,
duplicate entries and overlapping virtual roots fail before any read. A percent
sign in a name is literal. Reads omit credentials and refuse redirects.

Each load allows 4096 entries including inferred directories, 8192 requests and
8 MiB of decoded transport bytes by default. Use `Budgets.create` to set positive
limits. A denied response fails the load. Only HTTP 404 counts as missing.
Pass an AbortSignal to cancel pending work. The next load starts with a fresh
snapshot.
