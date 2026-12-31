---
sidebar_position: 2
---

# Run a configured greeting

![The Moonrockz bunny waves hello to Earth from a golden lunar lander.](./img/greeting.webp)

From the repository root, prepare the JVM example once. The generated Java
argument file contains absolute paths. Run it from the directory where your
configuration lives. Rebuild the argument file after changing Scala sources.

```bash
mise exec -- sbt "lander/prepareHello"
hello="$PWD/target/hello.args"
java_bin="$(mise which java)"
cd "$(mktemp -d)"
"$java_bin" "@$hello"
# Hello, world!
```

## Change the greeting

In the same temporary directory, set a project default and then override it
for a single run.

```bash
printf '[greeting]\nname = "Grace"\n' > hello.toml
MOON_LANDER_TRACE=1 "$java_bin" "@$hello"
# Hello, Grace!
HELLO_GREETING__NAME=Ada MOON_LANDER_TRACE=1 "$java_bin" "@$hello"
# Hello, Ada!
```

The greeting goes to stdout. The second run writes these four lines to stderr.

```text
hello greeting.name environment HELLO_GREETING__NAME
hello Started
hello Stopping
hello Stopped
```

Without tracing, a successful run writes only the greeting. The final name must
be text. For example, the environment value `true` is a boolean and fails
binding. This example uses strict typed binding. MoonBit's convenience
`get_text` can also stringify non-text values.

## Recover from a missing file

`--config` replaces the implicit `hello.toml`. It selects a file, so the
environment can still override individual fields. Paths are relative to the
directory where you run the command.

```bash
"$java_bin" "@$hello" --config other.toml
# Configuration file other.toml (Missing)
echo "$?"
# 2
printf '[greeting]\nname = "Grace"\n' > other.toml
"$java_bin" "@$hello" --config=other.toml
# Hello, Grace!
```

Use `-h` or `--help` alone for usage. Unknown options, repeated options and
missing paths fail before loading. The launcher returns 0 for success or help,
1 for a command failure and 2 for usage or configuration errors. Only a
successfully configured command starts the host lifetime.

## How the example works

The JVM adapter parses TOML once. The shared resolver overlays defaults,
file fields and prefixed variables in that order. The binder reads
`greeting.name` and retains its origin alongside the typed greeting.
`Host.execute` takes a loader and a command. Kyo's `Abort` carries typed
failures and `Emit[HostEvent]` lets callers observe the lifetime independently
of the greeting. See the [shared contract tests](../architecture/testing-and-tcks.md).

This first part of J1 covers a single command. Profiles, additional file
formats, hosted services, general logging and signal handling remain open.
