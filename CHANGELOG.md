# Changelog

All notable changes to `moonrockz/moon-lander-scala` are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.1.0] - 2026-12-30

First public release of Moon-Lander for Scala, built with Scala 3.9.0 and Kyo 1.0.0-RC7.

### Added

- Typed configuration, application hosting, diagnostics and structured logging for JVM,
  Scala.js and Scala Native applications.
- Optional terminal views with scoped styles, custom table themes, editable grids and tree
  reports. The interactive JLine driver runs on the JVM.
- Actors, mediator and eventing modules, SignalR clients and servers, and modules for
  authentication, OpenRPC and notebooks.
- Browser storage and navigation for Scala.js, plus test kits for checking implementations
  against the framework contracts.

### Getting started

Add `"io.github.moonrockz" %% "moon-lander-core" % "0.1.0"` to your JVM dependencies.
For an interactive application add `"io.github.moonrockz" %% "moon-lander-tui-terminal" % "0.1.0"`.
See the [terminal demo](https://github.com/moonrockz/moon-lander-scala/blob/v0.1.0/website/docs/journeys/terminal-progress.md)
for a simulated toolchain and task board.
