# Moon-Lander for Scala

<p align="center">
  <img src="docs/assets/moon-lander-scala-badge.png" alt="The pink Moonrockz bunny piloting a gold lunar lander bearing the crimson Scala emblem above the moon-lander SCALA wordmark" width="360" />
</p>

<p align="center">
  <a href="https://central.sonatype.com/artifact/io.github.moonrockz/moon-lander-core_3"><img src="https://img.shields.io/maven-central/v/io.github.moonrockz/moon-lander-core_3?label=Maven%20Central" alt="Moon-Lander Core on Maven Central" /></a>
  <a href="https://index.scala-lang.org/moonrockz/moon-lander-scala"><img src="https://img.shields.io/badge/Scaladex-Scala%203-dc322f?logo=scala&amp;logoColor=white" alt="Moon-Lander for Scala 3 on Scaladex" /></a>
  <a href="https://github.com/moonrockz/moon-lander-scala/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/moonrockz/moon-lander-scala/ci.yml?branch=main&amp;label=GitHub%20Actions" alt="GitHub Actions CI status on main" /></a>
  <a href="https://github.com/moonrockz/moon-lander-scala/releases/latest"><img src="https://img.shields.io/github/v/release/moonrockz/moon-lander-scala?label=GitHub%20Release" alt="Latest GitHub release" /></a>
</p>

An application framework for **Scala 3** powered by [Kyo](https://github.com/getkyo/kyo), ported
incrementally from [moonrockz/moon-lander](https://github.com/moonrockz/moon-lander) through
end-to-end user journeys.

Build an application once with algebraic data types, immutable domain models, and explicit Kyo
effects, then land it cleanly on the JVM, Scala.js, or Scala Native.

[Read the documentation](https://moonrockz.github.io/moon-lander-scala/)

## Principles

- **Functional & contractual equivalence where it matters:** Preserves behavioral contracts, wire
  formats, precedence rules, and TCK invariants from `moonrockz/moon-lander`.
- **Idiomatic Scala 3 & Domain Modeling Made Functional:** Uses `opaque type`s, sealed `enum`s,
  smart constructors, typed errors, immutability, and Kyo effects (`Abort`, `Env`, `Emit`, `Clock`,
  `Resource`, `Async`, `Channel`).
- **Performance & ergonomics:** Zero-allocation wrappers, immutable `Chunk`s, and clean Scala 3
  ergonomics without sacrificing type safety.
- **Testing & Conformance:** `kyo-test` and `kyo-test-prop` for effectful tests and algebraic laws
  across JVM/JS/Native, `cucumber-scala` for JVM user-journey BDD specifications, and reusable
  black-box Technology Compatibility Kits (TCKs).

## Use the library

Browse the [module guides and searchable API reference](https://moonrockz.github.io/moon-lander-scala/docs/modules)
for dependencies, examples and signatures by platform.

For a Scala 3.9.0 JVM project, choose the modules you need in `build.sbt`.

```scala
libraryDependencies ++= Seq(
  "io.github.moonrockz" %% "moon-lander-core" % "0.1.0",
  "io.github.moonrockz" %% "moon-lander-tui-terminal" % "0.1.0"
)
```

The optional JVM terminal driver brings in `moon-lander-tui`. For pure views and reports
on Scala.js or Scala Native, use `"io.github.moonrockz" %%% "moon-lander-tui" % "0.1.0"`
with the corresponding sbt platform plugin.

## Quick start

With [mise](https://mise.jdx.dev/) installed:

```sh
mise trust
mise install
mise run hooks:install
(cd website && mise exec -- npm ci)
(cd browser-tests && mise exec -- npm ci && mise exec -- npx playwright install chromium firefox webkit)
mise run check
```

See the [browser journey](website/docs/journeys/browser.md) for the Scala.js example.
Use a [supported Playwright host](browser-tests/README.md) for full local checks.

Try the [configured greeting](website/docs/journeys/hello.md) from the repository root.

```sh
mise exec -- sbt "lander/prepareHello"
mise exec -- java @target/hello.args
HELLO_GREETING__NAME=Ada mise exec -- java @target/hello.args
```

Try the optional [terminal UI](website/docs/journeys/terminal-progress.md)
with a simulated toolchain. Use the arrow keys to move, Enter to inspect,
Tab to focus the activity log, `g` to edit the task grid, `/` for commands
and `q` to quit.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args
```

[![Simulated toolchain resolution showing the failed sbt checksum in the activity log.](website/docs/journeys/img/tui-progress.png)](website/docs/journeys/img/tui-progress.png "Open full-size screenshot")

Add `--gallery` to explore the [interactive component gallery](website/docs/journeys/terminal-gallery.md).
Press `/` to find a control, `t` to change themes and `q` to quit.

Add `--workspace` to the Java command for a [keyboard-driven file review](website/docs/journeys/terminal-workspaces.md).
The example uses simulated changes. Press `?` for help.

The [terminal module guide](modules/tui/README.md) covers dependencies,
headless tests and output modes. See the website guides to
[compose an application](website/docs/journeys/terminal-apps.md),
[add keyboard menus](website/docs/journeys/terminal-menus.md),
[skin a two-pane file browser](website/docs/journeys/terminal-skins.md),
[style a report](website/docs/journeys/terminal-themes.md),
[render a tree](website/docs/journeys/terminal-trees.md) or
[build an editable grid](website/docs/journeys/terminal-grids.md).

The [settings check](website/docs/journeys/check.md) binds a typed record,
traces deployment and profile overrides, reports validation failures and demonstrates in-memory Scala codecs.

Run `mise run tck:compare` from a clean checkout to compare fresh JVM results
with the [pinned MoonSpec evidence](website/docs/architecture/testing-and-tcks.md).
The Scala checkout needs no MoonBit installation.

## Scala Native on Linux and macOS

`mise run test:native:protocols` links the network client of SignalR, which
needs Clang and the OpenSSL headers. On Linux `mise run check:signalr` links it
too. Install `libssl-dev` on Debian and Ubuntu, or `openssl@3` with Homebrew on
macOS. Set `OPENSSL_PREFIX` when OpenSSL is in another directory. The build adds
`-luring` by itself when `/usr/include/liburing.h` is there.

On macOS that client refuses each connection, because the published `kyo-net`
1.0.0-RC7 opens none there
([getkyo/kyo#2283](https://github.com/getkyo/kyo/issues/2283)). Its tests check
the refusal.

## Scala Native on Windows

Use the [repository toolchain](AGENTS.md#toolchain-and-tasks) and PowerShell 7.
Install Visual Studio 2022 Build Tools with Desktop development with C++,
the MSVC v143 **x64** libraries and a Windows 11 SDK. Install standalone LLVM
with `clang.exe`, `clang++.exe` and `llvm-lib.exe` in the same directory.
Each MSVC release needs a minimum Clang version: MSVC 14.52 of Visual Studio
2026 refuses a Clang before 22. CI uses Visual Studio 2022 on `windows-2022`.
For example, with Scoop use `scoop install llvm` on x64 or
`scoop install llvm-arm64` on ARM64. Restart sbt after changing tools.

```powershell
where.exe clang
clang --version
sbt shutdown
mise run test:windows-native:hosting
mise run test:windows-native:protocols
```

The build targets `x86_64-pc-windows-msvc` even with ARM64 Clang. Windows 11
on ARM runs the resulting programs under x64 emulation. Native Windows ARM64
support [arrived in Scala Native 0.5.13](https://scala-native.org/en/latest/changelog/0.5.x/0.5.13.html).
The repository pins 0.5.12. Kyo RC7's scheduler calls `pthread_self` on Windows.
The build compiles a [thread ID adapter](project/windows/pthread_self.c) into
`target/windows/` and links it locally. It supplies only the ID that Kyo
needs. These suites need neither vcpkg nor OpenSSL.

To run a single project use `sbt --server "coreNative/testFull"`. Keep sbt in
the foreground because Native test programs inherit its output handles. In
the background a long suite can block when the output pipe fills. Check the
`[test-counts]` and `[error]` lines even if the client exits successfully.
A Scala Native program on Windows commits 1/16 of its largest heap when it
starts, and the default of that heap is the memory of the machine. sbt starts
one test program for each processor, so the tasks set `GC_MAXIMUM_HEAP_SIZE` to
`4G` unless you set it. Set it too when you call sbt yourself on a busy machine.
The Windows tasks run the same projects as the Linux tasks, without
`signalrNetNative`, `signalrServerNetNative`, `signalrClientNetNative` and
`signalrCompatNative`, because `kyo-net` has no Scala Native backend for Windows. A developer
without the right to create a symbolic link needs the Developer Mode of
Windows for the tests of `loggingTckNative` and `loggingSinksNative`.

## CI slices

A code PR runs Linux JVM tests and Cucumber acceptance by default. Lint, OpenSpec,
Mission Control validation and the Docusaurus build run on every PR. Add labels
before pushing, or change labels and choose **Re-run all jobs** to refresh the
selection. Changing a label alone does not start another run.

| PR label | Manual `slices` value | Coverage |
| --- | --- | --- |
| `ci:linux` | `linux` | Default Linux JVM and acceptance suites |
| `ci:windows` | `windows` | Windows JVM and acceptance suites |
| `ci:macos` | `macos` | macOS JVM and acceptance suites |
| `ci:js` | `js` | Scala.js on Linux |
| `ci:native` | `native` | Scala Native on Linux, as two parallel jobs that must both pass |
| `ci:windows-native` | `windows-native` | [Scala Native on Windows x64](#scala-native-on-windows), both halves |
| `ci:tck` | `tck` | Fresh JVM acceptance against pinned MoonSpec JS results |
| `ci:browser` | `browser` | Chromium and Firefox on PRs. Manual runs also require WebKit. |
| `ci:signalr` | `signalr` | SignalR on Linux against real ASP.NET Core hubs, .NET clients and official JavaScript clients |
| `ci:signalr-macos` | `signalr-macos` | The same SignalR suite on macOS |
| `ci:signalr-windows` | `signalr-windows` | The same SignalR suite on Windows |
| `ci:full` | `full` | All eleven slices |

PRs automatically select browser checks for browser modules and tests, core,
configuration, diagnostics, logging, their contracts, build inputs and CI
selection. Renames and deletions count. An uncertain comparison runs the
browser job without reuse. A manual browser run always starts fresh and
cannot consume a two-engine PR pass.

PRs automatically select the SignalR peers for a change of a SignalR module, of
`modules/hubs`, of `signalr-peers/`, of the task that runs them, or of
`browser-tests/package.json`, whose Playwright pin the suite compares with its own.
That selection is Linux only. macOS and Windows send other signals, so a change of the
signal runs or of the host signals needs `ci:signalr-macos` and `ci:signalr-windows`.
Without the labels the nightly run finds such a fault after the merge.

Selections add to Linux. For example, **Run workflow** with `js,native` runs
all three Scala targets. Manual runs start fresh. Main pushes run Linux,
Scala Native on Linux and the SignalR peers on Linux, and merge groups run Linux. Each
night `main` runs Linux and the SignalR peers on macOS and Windows. A verified PR or push diff confined to
`openspec/specs/`, `openspec/changes/` and `openspec/ears.yaml` skips all code
slices. Changes to the upstream pin, schemas, build or CI configuration still
trigger code checks.

**ci-ok** is the only check to require on
`main`. It fails if any required job fails, is cancelled or unexpectedly skips.
On a same-repository PR, each successful slice gets a separate pass record even
when another slice fails. A rerun reuses exact matches for the PR number and Git
tree hash excluding requirements. Forks always run selected slices without pass
reuse. A failed live label lookup fails the gate.

Linking takes most of the time of a Scala Native run. On Linux each push to `main` links
every native test program from scratch and saves the programs. A PR restores the
newest save and links only the projects whose classes, dependencies or settings
differ from it, then runs every test. PRs and manual runs never save programs, and
manual runs never restore them.

Run `mise run lint:ci` for workflow syntax, [Scala CLI fixtures](scripts/ci/README.md)
and Kyo property tests. Run `mise run test:acceptance` for the Cucumber-Scala
label, cancellation and rerun scenarios. Both use local Git fixtures and
require no GitHub credentials. The full local
`mise run check` still runs all three Scala targets. The [MoonBit comparison](website/docs/architecture/testing-and-tcks.md)
is a separate command.

## Documentation

The [documentation site](https://moonrockz.github.io/moon-lander-scala/) uses
Docusaurus. To work on it locally, install dependencies in [`website/`](website/)
as shown in [Quick start](#quick-start), then run these commands from the repository root.

```sh
mise run dev:docs     # local live preview
mise run check:docs   # typecheck, build and check the API links
```

Both commands run `sbt apiDocs` to generate Scaladoc for the published targets
from this checkout. After Scala edits, rerun `mise exec -- sbt apiDocs` to refresh
the local reference. When adding a module, register it in
[`website/modules.ts`](website/modules.ts) and add its [guide](website/docs/modules/).
The production build checks the directory and guides against the generated packages
and search indexes.

Use `scala` as the language on fenced examples. The site's [Prism rules](website/src/prism/scala.mjs)
use syntax and naming conventions to distinguish types, calls and bindings. Run
`npm --prefix website test` to check the highlighting and color contrast in both themes.

On a push to `main`, CI publishes the checked `website/build` to GitHub Pages
after `ci-ok` passes. Pull requests only build and check the site. A run skips
publication if its commit is no longer the tip of `main`.

To republish, open [Actions → CI](https://github.com/moonrockz/moon-lander-scala/actions/workflows/ci.yml),
choose **Run workflow** on `main`, and check **Publish the documentation after CI passes**.
This starts a fresh build. Leave the checkbox clear to run CI alone.
In **Settings → Pages**, keep the source set to **GitHub Actions** and restrict
the `github-pages` environment to `main` under **Settings → Environments**.

## Software factory & porting

- [PORTING.md](PORTING.md) & [openspec/port.yaml](openspec/port.yaml) — pinned upstream
  `moonrockz/moon-lander` commit and user-journey parity roadmap.
- [CODING_STANDARDS.md](CODING_STANDARDS.md) — Scala 3, Kyo, DMMF, and TCK rules.
- [SOFTWARE_FACTORY.md](SOFTWARE_FACTORY.md) — Mission Control factory setup and delivery flows.
- [AGENTS.md](AGENTS.md) — entry point for coding agents and progressive disclosure map.

License: [Apache-2.0](LICENSE).
