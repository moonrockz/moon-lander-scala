# Design

## CHT-1. A declared option is a typed name and a key

`OverrideOption.parse` refuses each name that a host reads itself, so `--config` can never become a
configuration value. A declaration is a `Map[OverrideOption, KeyPath]`: an option with two keys cannot be
written. Two options may set one key, and the later one on the command line wins.

**Rejected:** the mapping actions of the pinned host (flag, count, list). No open scenario of
`logging-sinks` needs them, and they come with the command line model of `host-lifecycle`.

## CHT-2. The text rules of a variable

A value of the command line becomes a value as the text of a variable does, so `--port 8080` is a whole
number. The pinned host gives a text unless the mapping has a parser. Scala decoders do not read a
number from a text, so each numeric option would need a parser.

## CHT-3. The values travel in `DiscoveryOptions`

Each loader gets these options today, so the JVM loader needed no change, and a loader cannot forget the
values. The layer comes after the variables, and the rule for the reserved `profiles` key holds for it.

## CHT-4. `kyo.Path` and not a new file port

The module `kyo-system` has one file API for the three targets. A configuration needs only a whole file and
a directory listing. The log writer keeps its own port, because it needs locks and handles.

The bytes go through a strict UTF-8 decoder. Node.js replaces malformed bytes without a word, and a changed
value is worse than a refused file.

## CHT-5. The JVM keeps its parser

The JVM loader uses tomlj and the portable one uses `TomlFormat`. The shared host takes the loader as an
argument, so this slice changes no result of a JVM program.

## CHT-6. A run that is refused is still a run

It goes through the same launch as before. An early signal, the finalizer and the completion
function work for it, and the completion function gets no report of a session.
