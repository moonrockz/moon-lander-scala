---
title: Tree-sitter syntax highlighting
sidebar_label: tui-treesitter
---

import Module from '@site/src/components/Module';

Add this optional JVM module when you want real AST and `highlights.scm`
Tree-sitter syntax highlighting inside `Kit.textArea`. It builds on
[moon-lander-tui](tui.md) and wraps MIT-licensed `io.github.bonede:tree-sitter`
native grammars with deterministic Kyo `Scope` resource cleanup.

<Module />

## Acquire a scoped highlighter with pure fallback

Tree-sitter handles native C heap memory (`TSLanguage`, `TSParser`, `TSQuery`,
`TSTree`, and `TSQueryCursor`). Open it inside a Kyo `Scope` via
`TreeSitterHighlighter.resource`, and compose it with
`SyntaxHighlighter.withFallback` so unsupported platforms, disabled native
access, or post-close calls degrade seamlessly to a pure scanner:

```scala
import kyo.*
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.treesitter.*

def withScalaHighlighter[A](use: SyntaxHighlighter => A < Async): A < Async =
  Scope.run {
    Abort.run[TreeSitterError](TreeSitterHighlighter.resource(TreeSitterLanguage.scala)).flatMap {
      case Result.Success(ts) =>
        use(SyntaxHighlighter.withFallback(ts, LexicalHighlighter.scala))
      case _ =>
        use(LexicalHighlighter.scala)
    }
  }
```

Pass the resulting `SyntaxHighlighter` to `Kit.textArea(..., highlighter = Some(hl))`.
Headless tests, `--plain` reports, and `--machine` runs do not need to open
`TreeSitterHighlighter` at all.

## Built-in and custom grammars

- `TreeSitterLanguage.scala` — Scala 3 grammar (`io.github.bonede:tree-sitter-scala`)
  with a vetted `highlights.scm` query covering comments, interpolated strings,
  `#match?` type predicates, definitions, annotations, keywords, and operators.
- `TreeSitterLanguage.json` — JSON grammar (`io.github.bonede:tree-sitter-json`)
  covering object property keys, strings, escape sequences, numbers, and constants.
- `TreeSitterLanguage.custom(id, createLanguage, highlightsQuery, captures)` —
  wire any additional `io.github.bonede:tree-sitter-*` grammar and custom
  `CaptureMapping`.

## Native access and platform coverage

`moon-lander-tui-treesitter` is **JVM-only** and bundles prebuilt native
libraries for Linux (`x86_64`, `aarch64`), macOS (`x86_64`, `aarch64`), and
Windows (`x86_64`).

On JDK 25, pass `--enable-native-access=ALL-UNNAMED` to your interactive JVM
launcher (automatically included by `sbt "tuiDemo/prepareTui"` in
`target/tui.args`). When native access is not granted, `TreeSitterHighlighter.open`
checks `isNativeAccessAvailable` before touching JNI and returns
`Left(TreeSitterError.NativeUnavailable(...))` without emitting JDK 25 stderr
warnings.

Try the interactive 100,000-row explorer and syntax highlighting guide:

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --explorer
```

See [Scale, virtual lists, syntax highlighting and event-driven runtime](../journeys/terminal-scale-highlighting.md)
for full usage, strategy comparisons, and theming details.
