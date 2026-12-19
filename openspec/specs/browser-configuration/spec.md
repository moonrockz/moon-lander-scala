# browser-configuration Specification

## Purpose

Let a Scala.js page bind typed settings from explicitly authorized sources and explain which virtual source supplied each value. A page can combine hosted defaults with files chosen by the user without granting general filesystem access.

The portable Scala resolver and Scala.js adapters cover TOML. The mixed-format reference fixture remains outside this projection. See the pinned revision in `openspec/port.yaml`.

## Requirements

### Requirement: R49 Run a configured page independently

When a page supplies configuration inputs, the browser adapter SHALL load and bind them without Node or Bun modules, globals, shims or a framework UI. Consumers without the adapter SHALL require neither browser APIs nor adapter tooling.

#### Scenario: @j1.page @R49 Start with a known override

- **WHEN** the page loads a hosted TOML integer `server.port = 8080` and explicitly supplies `ACME_SERVER__PORT=9090` for application `acme`
- **THEN** the bound port is 9090 with the variable as its origin
- **AND** a second run without the variable binds 8080 from `/defaults/acme.toml` with no ambient inputs

#### Scenario: @j1.page @R49 Isolated consumers

- **WHEN** the page runs without process, require or Bun and an independent core consumer builds without the browser package
- **THEN** both succeed without dependencies on the other environment

### Requirement: R50 Validate the virtual namespace before I/O

When constructing a load, the adapter SHALL require one or more non-overlapping canonical absolute mount roots, exact case-sensitive slash-separated paths and unambiguous entries. It SHALL reject invalid declarations before backend access and reject unmapped requests before touching that path.

#### Scenario: @j1.mount @R50 Distinct roots

- **WHEN** roots are `/work` and `/work2`
- **THEN** each serves only its own subtree and `/outside/a.toml` fails as outside all mounts without a backend call

#### Scenario: @j1.mount @R50 Reject ambiguous authority

- **WHEN** roots are empty, identical or nested, or relative entries repeat, conflict with directories or contain dot, parent, empty, drive-prefixed, NUL or backslash components
- **THEN** construction fails without a backend call
- **AND** an absolute entry or relative root also fails

### Requirement: R51 Use explicit inputs and ordered, bounded discovery

When loading, the adapter SHALL preserve supplied variables, platform, source order and canonical mounted working directory, defaulting to empty variables, no inferred platform and the first root. It SHALL ignore ambient page parameters, process state and storage. Workspace discovery SHALL stop at its authorized root, respect narrower boundaries and omit system, user-config and application-home directories.

#### Scenario: @j1.load @R51 Combine sources without escaping

- **WHEN** the developer orders defaults at `/defaults` before a project at `/work`, starts in `/work/src` and supplies external home variables
- **THEN** the project and its local override contribute in convention order with exact virtual origins, without listing parents above `/work` or using home directories
- **AND** an invalid or unmounted working directory fails before I/O

#### Scenario: @j1.load @R51 Direct overrides and exact workspace reports

- **WHEN** Acme loads hosted defaults, selected project, local and user files, then applies an explicit value overlay
- **THEN** unchanged leaves keep their file origins, local beats project, user beats local, and the explicit value wins with source label `none`
- **AND** reports retain ordered virtual sources and the explicit overlay, without exposing their contents

#### Scenario: @j1.load @R51 Resolve overlays once

- **WHEN** the same inputs select an environment and ordered profile group in mounted and equivalent portable runs
- **THEN** values, winning origins, profile order, candidate reports and representative typed failures agree
- **AND** disabled or unused profiles cause no overlay read, and ambiguous primary candidates report the competing virtual paths

### Requirement: R52 Cache one asynchronous snapshot per load

When a provider requests file data or direct children, the adapter SHALL cache the exact answer including absence for that load, avoid unrelated content reads and reject a provider that cannot advance after answered requests. A failure SHALL yield no partial configuration.

#### Scenario: @j1.load @R52 Do only requested work

- **WHEN** a provider reads the same file twice and requests a child of a known missing directory
- **THEN** it observes one file read, no descendant I/O and no unrelated content
- **AND** a fresh run can see edited bytes without changing the prior snapshot

#### Scenario: @j1.recover @R52 No progress

- **WHEN** a provider repeatedly returns only requests already answered without advancing
- **THEN** the load fails with a protocol error instead of looping

### Requirement: R53 Honor the hosted manifest

When given a URL mount, the adapter SHALL require an HTTP(S) directory base ending in slash without credentials, query or fragment, and a version-1 manifest containing only a files array and optional directories array of relative paths. It SHALL derive listings locally, encode each requested segment under that base, omit credentials and reject redirects.

#### Scenario: @j1.mount @R53 No implicit network authority

- **WHEN** the base lacks its directory slash, the manifest is malformed or unsupported, or an entry supplies its own URL
- **THEN** construction fails before fetching and no slash is appended

#### Scenario: @j1.load @R53 Authorized names only

- **WHEN** a manifest lists a file with a space and literal percent and declares an empty directory
- **THEN** only the requested file is fetched under the original base with those characters encoded
- **AND** the directory lists as empty and unlisted paths are absent without probes

#### Scenario: @j1.recover @R53 Separate absence from denial

- **WHEN** a listed file returns 404
- **THEN** it is absent and requiring it produces the core missing-file error
- **AND** 403 and 500 retain HTTP status, while redirects, CORS and network errors fail without fallback

### Requirement: R54 Keep caller-supplied files and handles read-only

When the app supplies relative paths paired with browser files or a directory handle, the adapter SHALL infer or enumerate exact children, traverse one segment at a time and read only requested files. It SHALL never open a picker, request permission, create entries, upload contents or modify these sources.

#### Scenario: @j1.mount @R54 Equivalent selected and live files

- **WHEN** the same project arrives via HTML file input and a real directory handle
- **THEN** nested discovery yields equal typed values and virtual origins, and differently cased names do not match
- **AND** selected files work without a directory picker

#### Scenario: @j1.recover @R54 Access is revoked

- **WHEN** a required handle operation loses permission
- **THEN** the load fails with permission denied and no other backend is tried
- **AND** missing or wrong-kind entries alone count as absent

### Requirement: R55 Scope persistent changes to an explicit store

Before OPFS access the adapter SHALL validate the namespace segment and virtual root. Only explicit writes and removals may mutate that namespace. Loads stay read-only. No fallback is allowed. Within a JS realm it SHALL serialize mutations by origin and namespace across handles through cleanup, confirm saves only after close, preserve prior data and original errors, and remove failed creations only with proof of ownership.

#### Scenario: @j1.save @R55 Remount and isolate

- **WHEN** the app saves a file under `/state`, reloads the same origin and reopens that namespace at `/restored`
- **THEN** the saved value is available with its new virtual origin
- **AND** removing it leaves the corresponding file in another namespace unchanged

#### Scenario: @j1.save @R55 Exact name and successful close required

- **WHEN** a file or ancestor differs only in case on case-insensitive storage
- **THEN** writing that path fails without changing the existing entry or creating an alias
- **AND** unsupported storage, denial, quota failure and failed close are errors, never successful writes

#### Scenario: @j1.save @R55 Reopened handles share a namespace

- **WHEN** a first save under `/state` pauses after creating a file and another handle queues a save to the same relative path under `/restored` in that namespace
- **THEN** the second save waits for the first writer's failure and cleanup to settle
- **AND** after the second save succeeds its contents survive reopening

#### Scenario: @j1.recover @R55 Cleanup failure

- **WHEN** a quota failure interrupts a first save and removing the new file also fails
- **THEN** the caller receives the quota failure and a safe indication that the file may remain

#### Scenario: @j1.recover @R55 Uncertain ownership

- **WHEN** a failed save cannot establish that it still owns the new file
- **THEN** cleanup leaves the file untouched and reports the original failure

#### Scenario: @j1.mount @R55 No hidden persistence

- **WHEN** the caller loads read-only sources or requests a store with an invalid namespace or root
- **THEN** no persistent entry is created and invalid store inputs cause no storage access

### Requirement: R56 Enforce limits and cancel live work

When loading, the adapter SHALL enforce positive budgets defaulting to 4096 observed entries, 8 MiB of cumulative UTF-8 file bytes and 8192 distinct requests. A limit violation, abort or stream failure SHALL stop further requests and prevent a partial result. The adapter SHALL cancel or abort potentially live work before releasing acquired reader locks and preserve the initial error even if cleanup fails.

#### Scenario: @j1.recover @R56 Finite inputs and live streams

- **WHEN** a mount exceeds its entry budget or a request would exceed its distinct request budget
- **THEN** its content read does not start
- **AND** crossing the byte budget while streaming without a length header stops the upstream transfer, releases the lock and starts no next request

#### Scenario: @j1.recover @R56 Preserve the primary failure

- **WHEN** decoding fails on a live response or a stream read rejects
- **THEN** live transport is stopped, lock release is attempted even after cleanup failure and the original failure is returned

#### Scenario: @j1.recover @R56 Parent cancellation

- **WHEN** the caller supplies an already aborted signal or cancels a pending fetch or file read
- **THEN** the load reports abort, late answers cannot publish a result and no next request starts

### Requirement: R57 Keep errors typed and value-free

When discovery, parsing or binding fails, the adapter SHALL preserve the core error and available virtual source location. For backend failures it SHALL identify the kind, operation and relevant virtual path without exposing secrets, file bodies, credentials or backend URLs in errors or reports.

#### Scenario: @j1.recover @R57 Safe diagnostics

- **WHEN** malformed TOML, a type mismatch and a denied profile are loaded separately
- **THEN** the first two retain their distinct core errors, virtual paths and available positions, and the third identifies the denied read
- **AND** neither reports nor rendered diagnostics contain sentinel contents or the private base URL

### Requirement: R58 Require real browser evidence

When qualifying browser support, the project SHALL first demonstrate asynchronous interop in all required engines, then test each backend and the browser console on real pages. A failed feasibility check SHALL halt dependent work pending owner resolution. Missing engines, stale generated adapters if used, skipped required cases and zero tests SHALL fail qualification.

#### Scenario: @j1.page @R58 Required checks

- **WHEN** Chromium or Firefox fails on a browser-selected pull request
- **THEN** the aggregate check fails
- **AND** a manual full browser run and release qualification also require WebKit

#### Scenario: @j1.page @R58 Cross-target evidence

- **WHEN** JVM, Scala.js and Native replay the same TOML cases and the page loads the corresponding files
- **THEN** a mismatch in case IDs, fixture digest, typed values, origins, ordered reports, typed failures or expected positions fails the comparison
