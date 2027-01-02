# Spec Delta

## MODIFIED Requirements

### Requirement: R330 Queue limits and strict validation with blame

The binder SHALL read `queue` with `max_events`, `max_bytes`, `max_record_bytes` and `drain_limit`, a time limit. It SHALL reject an unknown key unless the caller's policy accepts it. It SHALL report each invalid value, path, option text, category prefix and duplicate file set as a `ConfigError` with the path of the key and its sources. A record limit above the queue limit SHALL name each of the two keys that the configuration sets.

#### Scenario: @j1.settings-blame @R330 Unknown key fails with config path blame

- **WHEN** `acme.toml` contains `logging.console.colour = "always"`
- **THEN** binding fails at `logging.console.colour` with the source `acme.toml`

#### Scenario: @j1.settings-blame @R330 Invalid rolling or queue limit reports exact key blame

- **WHEN** `acme.toml` sets `queue.max_bytes = 100` and `queue.max_record_bytes = 200`, or sets `files.main` with `directory = "logs"` and `stem = "CON"`
- **THEN** the first failure names `logging.queue.max_record_bytes` first, the second names `logging.files.main.stem`, each holds the source `acme.toml`, and no file opens

#### Scenario: @j1.settings-blame @R330 Duplicate enabled file sets are rejected at bind time

- **WHEN** `files.a` has `directory = "logs"` and `stem = "shared"`, `files.b` has `directory = "/srv/acme/logs"` and `stem = "shared"`, and the base is `/srv/acme`
- **THEN** binding fails at `logging.files.b`

#### Scenario: @j1.settings-blame @R330 Two directories with one handle are one file set (Scala only)

- **WHEN** the caller gives one handle for `/srv/acme/logs` and `/srv/acme/Logs`, as a Windows `Path` does, or gives a new handle that equals no other one for each of two files in `/srv/acme/logs`
- **THEN** binding fails at the second file

#### Scenario: @j1.settings-bind @R330 Queue settings bind limits and a drain limit (pinned test)

- **WHEN** the section sets `queue.max_events = 256`, `queue.max_bytes = 65536`, `queue.max_record_bytes = 4096` and `queue.drain_limit = "12s"`
- **THEN** the limits are 256 events, 65536 bytes, 4096 record bytes and 12000 ms

#### Scenario: @j1.settings-blame @R330 Equivalent relative and absolute directories are duplicates (pinned test)

- **WHEN** `files.a` has `directory = "logs"`, `files.b` has `directory = "/srv/acme/./logs/"`, both have `stem = "shared"`, and the base is `/srv/acme`
- **THEN** binding fails at `logging.files.b`

#### Scenario: @j1.settings-blame @R330 Exception paths are relative to the section (pinned test)

- **WHEN** a section has `console.colour` and the policy accepts `console.colour`, then accepts only `colour`, and a section has `queue.colour` and the policy accepts `console.colour`
- **THEN** the first binding succeeds, the second fails at `logging.console.colour`, and the third fails at `logging.queue.colour`

#### Scenario: @j1.settings-blame @R330 Queue limit failure names one key or both (pinned test)

- **WHEN** a section sets only `queue.max_bytes = 100`, and another sets `queue.max_bytes = 100` and `queue.max_record_bytes = 200`
- **THEN** the first failure names only `logging.queue.max_bytes`, and the second names `logging.queue.max_record_bytes` and then `logging.queue.max_bytes`

#### Scenario: @j1.settings-blame @R330 Queue conflict across two layers names each source (pinned source)

- **WHEN** `base.toml` sets `queue.max_bytes = 100` and `prod.toml` sets `queue.max_record_bytes = 200`
- **THEN** the failure names `logging.queue.max_record_bytes` with the source `prod.toml` and then `logging.queue.max_bytes` with the source `base.toml`

#### Scenario: @j1.settings-blame @R330 Only the record limit above the default queue limit (pinned source)

- **WHEN** a section sets only `queue.max_record_bytes = 16777216`
- **THEN** the failure names only `logging.queue.max_record_bytes`

#### Scenario: @j1.settings-blame @R330 Unknown key policy (pinned source)

- **WHEN** a section has the unknown keys `extra.depth.key` and `files.main.alias`, and `files.main.directory = "logs"`
- **THEN** the policy `Allow` binds it, the policy that accepts `extra` and `files.main.alias` binds it, the policy that accepts only `extra.depth` fails at `logging.files.main.alias`, and the policy that accepts only `files.main.alias` fails at `logging.extra`

#### Scenario: @j1.settings-blame @R330 Table above an exception path is checked against the paths (pinned source)

- **WHEN** a section has the unknown table `extra` with the keys `depth` and `other`, and the policy accepts `extra.depth`
- **THEN** binding fails at `logging.extra.other`

#### Scenario: @j1.settings-blame @R330 Each table must be a table (pinned source)

- **WHEN** the section, `console`, `queue`, `files`, `files.main` or `categories` is a text
- **THEN** each binding fails at the path of that key with the rule `expected table`

#### Scenario: @j1.settings-blame @R330 Invalid counts, limits and prefixes fail at their keys (pinned source)

- **WHEN** a section sets `queue.max_events = 0`, `queue.max_bytes = 0`, `queue.max_record_bytes = 0`, `queue.drain_limit = "soon"`, `categories."a..b" = "Debug"`, or in `files.main` with a directory sets `max_bytes = 0`, `retain_files = 0` or `retain_files = "some"`
- **THEN** each binding fails at the path of that key, and the path of the prefix is `logging.categories."a..b"`

#### Scenario: @j1.settings-blame @R330 First failure follows the order of the checks (pinned source)

- **WHEN** a section has `level = "bad"` and `queue.colour`, another has `console.colour` and a file `main` with a directory and `stem = "CON"`, another has `console.level = "bad"` and the console category `a..b`, and another has that file `main` and `queue.max_events = 0`
- **THEN** the failures are at `logging.level`, `logging.console.colour`, `logging.console.level` and `logging.files.main.stem`

#### Scenario: @j1.settings-blame @R330 Failure path starts with the section path (pinned test)

- **WHEN** the section at `services."worker.a".logging` has `console.colour`, bound with that path
- **THEN** the failure path is `services."worker.a".logging.console.colour`
