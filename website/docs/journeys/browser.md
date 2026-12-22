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
Published Scala.js POMs exclude `locales-full-currencies-db_sjs1_3` and
`scala-java-time-tzdb_sjs1_3` so browser apps do not inherit ~11.4 MB of
unused locale and timezone tables by default (see [qualification](qualification.md#what-acme-costs)).
If your browser app formats localized dates or non-UTC IANA zones via `java.time`,
declare `locales-minimal-en_us-db` (or `locales-full-db`) and/or `scala-java-time-tzdb`
explicitly in your own `build.sbt`.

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

## Discover a project

Pair each selected `File` with a relative virtual path in
`Selected.create("/workspace", files)`. The page owns the input element and
the mapping. For an already granted directory, use
`Directory.create("/workspace", handle)`. No picker is required. The test
uses a real origin-private directory for portability across engines.

Pass mounts to `BrowserConfig.discover` with an optional working directory
and search boundary. The search checks the primary and hidden application
paths at each level, stops at the grant, and applies enabled profile files,
then local and user overrides. Use `before` to layer hosted defaults underneath
the discovered project. For explicitly ordered files on both sides of a
primary, use `BrowserConfig.load` with a `ProjectPlan`. Caller-supplied
variables follow the files and `overrides` wins last.

The returned settings preserve the mounted working directory and the optional
`ProjectPlatform` you supply. Without an explicit directory, discovery starts
at the first mount root. It never infers a platform from the page. Backend
failures identify the operation and virtual path. If a file disappears after
listing, the loader treats it as missing and continues only for optional layers.

When upgrading exhaustive matches, add `Origin.Explicit` for a caller override
(source label `none`) and `ConfigError.Ambiguous(paths)` for competing
workspace candidates. Report only the virtual paths to the user.

## Save and reopen

```scala
for
  store <- Store.open("preferences", "/state")
  path <- Abort.get(RelativePath.parse("acme.toml"))
  _ <- store.writeText(path, "server.port=8080")
  reopened <- Store.open("preferences", "/restored")
  settings <- BrowserConfig.discover(app, Vector(reopened.mount))
yield settings
```

Only explicit writes and removals change the files. A successful save has
closed its writer. Handles opened in the same JavaScript realm share a queue
per namespace, even at different virtual roots. Other tabs are independent.
On quota failure, check the leftover flag before retrying a first save.
Inspect the exact file and remove it only if it is safe to discard. Failed
replacements preserve earlier contents. `store.remove(path)` returns false
for absent files and directories. The adapter cannot request access for you.

## Log to the console

`BrowserConsole.logger()` defaults to Information. Calls run synchronously
inside Kyo Sync. Add `context = true` to include scoped properties. Template
values remain inspectable in the second console argument. Context is omitted
by default. Avoid passing sensitive values as arguments.

```scala
for
  live <- FilterSwitch.init(FilterRules())
  log = BrowserConsole.logger(live = Some(live)).category("app")
  _ <- log.debug("hidden")
  _ <- live.set(FilterRules(LevelFilter.AtLeast(Level.Debug)))
  _ <- log.debug("visible")
yield ()
```

For bounded delivery, open a session inside a scope.

```scala
Scope.run {
  for
    session <- Session.open(Vector(BrowserConsole.destination()))
    _ <- session.logger.info("Loaded {Count} settings", Arg(1))
    _ <- session.drain
    report <- session.close
  yield report
}
```

The record budget includes UTF-8 text and JSON metadata. Inspect `report`
for oversized records, full queues and delivery failures. Run `logDirect()`
and `await logQueued()` in the example to compare the same eight events.
The error-level messages in this demonstration are intentional.
