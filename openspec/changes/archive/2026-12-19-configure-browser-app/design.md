# Design

## Context

In the [J1.8 journey](proposal.md), Acme serves a page and a directory containing `acme.toml`. The page binds a port, checks the source, then logs “Loaded {Count} settings”. The operator sees a number in DevTools without seeing the settings. The [configuration](specs/browser-configuration/spec.md) and [console](specs/browser-console-logging/spec.md) contracts describe the observable behavior.

The current `Discovery.resolve/resume` asks for one file at a time. The JVM `TomlConfig` uses paths and tomlj. Neither supplies browser directory listings. The JS tests execute under Node. The logger already supports deferred arguments, live filters, frozen properties and bounded destinations. Adapters and signatures below are proposals.

## Goals / Non-Goals

**Goals.** Make the first page small, preserve core behavior across targets, and prove every grant of access with a corresponding refusal test.

**Non-goals.** No process bootstrap, UI, permission broker, ambient configuration or new generic effect system. Keep broader platform qualification and performance audits in J1.9.

## Decisions

### WEB-1. Prove a public browser consumer first

**Owner.** Preserve Scala 3 domain modeling, Kyo effects and tests, sbt 2 and the pinned observable contracts. Use Cucumber-Scala where the runner is JVM-based.

**Call.** Add a Scala.js library `browser` over `config.js` and `logging.js`. A separate non-published `browserExample` links an ES module using the public API. Keep direct Scala.js facades at the boundary. Avoid a second generated TypeScript implementation. Use a locked npm harness for bundling and Playwright, separate from Docusaurus. Check resolved module imports and run with no Node globals or polyfills. A successful Node test alone says nothing about the page.

Start with a real hosted TOML file, a resolved and a rejected Promise, a cancelled read, a synchronous console call and a scoped session in Chromium, Firefox and WebKit. Prove the linked Kyo runtime, clock and JSON codec on the page. Evaluate a browser ESM TOML parser (first candidate `smol-toml`) behind a private facade. Before adoption pin the tested version and verify exact signed 64-bit integers including 9007199254740993, overflow rejection, dotted versus quoted keys, arrays under profiles, and duplicate rejection. Compare typed documents and failure kinds with `TomlConfig.parseDocument`. It discards parse locations. Check positions separately against hand-annotated malformed TOML or direct tomlj diagnostics. Independently inject the pinned parse failure at line 7, column 3 on `/workspace/acme.toml` to check that the adapter preserves the supplied position. Require a lossless integer mode or parser that retains integer tokens. A rounded JS number cannot be repaired downstream. Record dependency, license and consumer bundling instructions. Stop dependent implementation and present the failing fixture if the bridge or a required engine cannot satisfy the contract.

### CFG-1. Mount the sources the page explicitly grants

**Call.** Use opaque checked values for absolute paths, relative paths, namespace, directory URL, operation and positive budgets. Constructors return typed results. Preserve original spelling without normalization. Model read capabilities separately from writes. Here are representative signatures with the browser objects confined to the JS project.

```scala
opaque type VirtualPath = String
opaque type RelativePath = String
opaque type Namespace = String

enum Request:
  case ReadFile(path: VirtualPath)
  case ListDir(path: VirtualPath)

enum LoadFailure:
  case Core(error: ConfigError, position: Option[SourcePosition])
  case Boundary(error: BrowserError)

trait BrowserConfig:
  def load(plan: LoadPlan, signal: Option[AbortSignal]):
    Loaded < (Async & Abort[LoadFailure])
  def openStore(name: Namespace, root: VirtualPath):
    Store < (Async & Abort[BrowserError])

trait Store:
  def mount: Mount
  def writeText(path: RelativePath, text: String): Unit < (Async & Abort[BrowserError])
  def remove(path: RelativePath): Boolean < (Async & Abort[BrowserError])
```

One checked plan holds an immutable ordered vector of sources, mounts, explicit run inputs and limits. Source order controls priority. Mount order only supplies a default working directory. Example use after validating the base, manifest and root:

```scala
for
  loaded <- browser.load(plan, None)
  settings <- Abort.get(serverBinding.bind(loaded.section(serverKey), None))
  _ <- logger.info("Loaded {Count} settings", Arg(settings.origins.size))
yield settings
```

Index each canonical root by path segment. Accept `/` alone. Reject empty components, trailing separators except root, dot segments, drive prefixes, backslashes, NUL, duplicate or overlapping grants and file/directory collisions. Use sorted exact direct-child names. Treat `%2e%2e` as a literal file component and encode its percent signs. Never decode a path before routing. Validate declared paths and working directory before starting reads. Bind workspace walks to the selected root.

**Call.** For URL mounts validate the parsed HTTP(S) base, version and exact manifest fields. Build each URL by encoding individual segments and verify the final origin and directory boundary. Omit credentials and disallow redirects. Classify only 404 as absent. A rejected fetch is a safe transport error. Selected `File` objects use caller-provided paths and browser text semantics. Directory handles use exact listings and read-only child lookups. Wrong kind or absence is missing. Revocation and unsupported APIs terminate the load. No backend fallback.

### CFG-2. Extend the portable resolver without duplicating the merge

**Call.** Add a pure request planner in `config` with typed file/list requests and immutable answers. Keep existing `LoadStep`, `FileReply` matching and JVM entry points compatible. Factor the ordered layer assembly out of `Discovery` so both paths share profile selection, `Config.merge`, environment rules and binding. A list request carries its own operation identity. Never pass a directory listing to a file continuation. Resolve relative primary paths against the supplied virtual working directory before constructing origins. Carry required versus optional selection separately so qualification cannot turn optional absence into an error.

Acme mounts hosted defaults at `/defaults` and a project at `/work`. A search starting at `/work/src` considers the current location and ancestors up to the boundary, including the root. Competing `acme.toml` and `.acme/acme.toml` at the same location yield ambiguity with both virtual candidates. Respect selected environment and profile order and retain in-mount `acme.local.toml` then `acme.user.toml` overrides. Do not read machine directories. Apply explicitly configured sources in order with defaults below files, ordinary supplied variables above files, and an explicit final value overlay when requested. A malformed lower source still fails. Lock order with the TOML cases in QA-1 before factoring shared code.

The result exposes section lookup, ordered candidate reports and winning metadata. Use `ConfigError.Ambiguous` with both paths and `Origin.Explicit` with source label `none`. Audit all exhaustive matches and document the source migration. Preserve existing core errors verbatim in `LoadFailure.Core` and attach available safe line/column data separately. Use a closed boundary error algebra for invalid mount/path, outside mount, unsupported, denied, HTTP status, I/O, exceeded budget, aborted and protocol failure. Include operation and safe virtual path where available. Never include raw exception strings, response text, credentials or URLs.

#### One load and its evidence

The [load sequence](#one-load-and-its-evidence) keeps the original request identity through each asynchronous answer. Only the final successful snapshot can be bound.

```mermaid
sequenceDiagram
    participant Page
    participant Driver
    participant Planner
    participant Mount
    Page->>Driver: Load acme with explicit inputs
    loop Until done or failed
        Driver->>Planner: Advance with immutable answers
        Planner-->>Driver: Request or outcome
        opt Unknown request within budget
            Driver->>Mount: Read file or list direct children
            Mount-->>Driver: Answer or typed failure
        end
    end
    Driver-->>Page: Complete snapshot or failure
```

### IO-1. End a load deterministically

**Call.** Own a per-load cache keyed by operation and canonical virtual path. Record absence and missing ancestors. Cache raw parsed documents independently of layer role, then reply with the exact requested role. A provider requesting only known answers without progress fails. Reject empty unresolved batches and reserve distinct requests before dispatch. Charge unique observed entries including inferred directories, excluding mount roots, without charging a repeated listing twice. Count implicit handle listings too. Use the R56 defaults and test exact limits and one beyond each. Reads are sequential to avoid speculative work after a failure.

Stream HTTP bodies with strict UTF-8 decoding. Count actual bytes across files before retaining a chunk, including compressed responses after transport decoding. A length header is insufficient. For selected files bound the read using file size and check the UTF-8 size of decoded text, including replacement characters. On cancellation reject late Promise completions, remove listeners and preserve Kyo interruption. An external abort maps to typed Aborted. Propagate cancellation to owned fetches. For a live reader attempt cancellation or fetch abort before lock release even when decoding fails. Always attempt remaining cleanup and keep the original failure. A non-cancellable browser Promise may settle later. It has no authority to resume the load.

### IO-2. Save explicitly and keep grants separate

**Call.** Opening a store validates both inputs before accessing OPFS. Use the pinned `moon-lander/<namespace>` directory, independent of the read mount root. Check each exact name including namespace before using a handle. Recheck creation against the parent's exact listing before descending or opening a writable stream. Reject case aliases. Only explicit writes can create descendants. Remove only exact files, returning false on absence and never deleting a directory.

Share one mutation queue per origin and namespace in the JS realm across store handles, regardless of virtual root. Enter before checking existence and release only after write, close or abort and cleanup settle, including on caller interruption. Await close before reporting success. On failure abort an acquired writer and attempt removal only for a newly created exact file still known to belong to this operation. Leave existing files and files of uncertain ownership untouched. Preserve the original failure if cleanup fails and report a possible leftover file without disclosing its contents. The queue offers no cross-tab transaction guarantee. Isolate tests by origin and namespace.

### LOG-1. Share a payload between direct and queued logging

**Call.** Provide a `Logger` backed by `Sync` and a `Destination` named `browser-console`. Direct emission honors the active filter before evaluating deferred arguments, with injectable UTC time defaulting to the browser clock. Reuse the session's captured `LogRecord` for queued events. Format plain text without context or trailing newline. Follow the pinned `pkgs/logging/formatting/text.mbt` rules for visible lowercase `\xNN` escapes, preserved LF and TAB, and four-space indentation of message continuations and error lines. Leave stdout and JSONL formatting unchanged.

Use frozen `LogValue` JSON via the existing Kyo encoders. Build a compact object from outer-to-inner context when enabled followed by template fields. Preserve duplicate occurrences per R61. Escape keys, including user fields named `__proto__` and `duplicateProperties`, and convert via JSON parsing without assigning through object prototypes. Normalize non-finite numbers to null before serialization. Keep DevTools metadata typed and separate from text. Use one argument for no metadata. Direct calls emit immediately. For sessions use the existing rendered string slot with the pin's NUL separator only when metadata exists. Neither escaped text nor compact JSON contains raw NUL. Charge the complete UTF-8 payload at admission and split once at delivery. No console I/O under the session lock.

### QA-1. Prove behavior from outside the library

**Call.** Supply public operations to reusable `configTck` and `loggingTck` contracts. Keep Scala.js dependencies out of the portable suites. Compare fixed inputs and expected results independently on JVM, JS and Native using Kyo Test. Run generated path, tree, cache, priority, payload and budget laws on all three. Keep the page entry and real host facades in JS-only tests. Use promises and Kyo virtual time for races, deterministic clocks for rendering and bounded external timeouts only to detect hangs.

Cucumber-Scala in `acceptance` covers the common scenario on the JVM using supplied observations and public portable behavior. Playwright drives the linked page on an isolated loopback origin with fixture routes, file input and real storage. Intercept console calls while forwarding them, then verify actual DevTools events. Check observed requests, upstream disconnect, lock release, DOM-visible safe test results and reload behavior independently. No process-wide browser polyfills. Compare the pin's `tests/browser` fixtures for feasibility, mounts, selected files, profiles, directory, store, parity and logging. Record engine versions, mismatches and missing reference evidence. Keep the 33 shared cases separate.

#### TOML comparison cases

The pinned `tests/browser-parity/parity.mbt` uses `tests/config-fixture/fixture.mbt`. Restrict this comparison to TOML, supplied variables and explicit overrides. Exclude YAML, JSON, JSON5, Ion, arbitrary-precision numbers, append and exclusion policies, and skipped-source assertions. Keep the port mapping partial. Use the following local cases from the pin's `tests/browser/` suite.

| Local case | Pinned example | Required observation |
| --- | --- | --- |
| hosted-override | `mounts.spec.ts` | Reports in order are `/defaults/acme.toml`, `/workspace/acme.toml`, `none`. Host is `workspace` from the second file and port is 9000 from `none`. |
| local-user | `selected.spec.ts` | Under `/workspace`, report `acme.toml`, `acme.local.toml`, `acme.user.toml` in order. Name stays `primary`, host becomes `local` and port becomes 3, each from its respective file. |
| ambiguous | `selected.spec.ts` | Report both `/workspace/acme.toml` and `/workspace/.acme/acme.toml` in the ambiguity failure. |
| selected-profile | `profiles.spec.ts` | Select common, production, metrics in order. Host is `profile` from `/workspace/acme.profile.metrics.toml`. Never read the unused overlay. |
| invalid-input | `mounts.spec.ts` | Distinguish malformed `bad.toml` from a decode failure at `server.host` in `wrong-type.toml`. Verify available positions as in WEB-1. |

Freeze one bundle of case IDs, TOML bytes, virtual paths, ordered sources, explicit environment and overrides, expected typed documents and observations. Check its digest and case IDs in every run. Include the R49 environment example. The JVM and page parse the same bytes independently. Replay the expected documents and failures through portable `configTck` on JVM, JS under Node and Native. Check each result against the fixed expectations. Native replay covers resolution only.

### CI-1. Select the browser gate without expanding every PR

**Call.** Extend the existing Scala CLI slice policy with `browser`. Automatically select it for PRs touching browser inputs, transitively used core/config/diagnostics/logging projects and their contracts, build/tool pins, browser harness or CI selection. Include deletions and renames. Select on uncertain diffs. Add `ci:browser`, `ci:full` and manual dispatch coverage. Preserve fast Linux defaults elsewhere, requirements-only skips, live labels and code-hash reuse. Never reuse a two-engine pass for a full run. The required `ci-ok` result must include the new job.

Require Chromium and Firefox in the selected PR job. Run all three engines for manual browser qualification, local Strict checks and release preparation. Include the first three-engine feasibility run before further backend work. Provision the locked engines explicitly. Require expected case IDs and positive counts per engine and fail missing tools, skipped required cases or console errors outside the fixture expectations. Build the linked fixture fresh. If generated adapters become necessary, compare regeneration in scratch space and fail on drift.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Browser parsing silently loses integer precision | Compare exact typed results and error locations with the JVM parser before integrating. |
| A high-priority layer masks an inaccessible file | Check a denied selected profile with an overriding variable and assert no partial result. |
| Handle access or a late callback crosses an ownership boundary | Test revocation, spelling conflicts, cancellation and independent loads with hostile inputs. |
| Large manifests or metadata hide cost | Bound the index and byte budget, use opaque wrappers and immutable snapshots, and avoid eager reads and disabled-event work. |
| JS execution is mistaken for browser coverage | Report actual engine runs separately from Node and portable contracts. |

## Migration Plan

Introduce the optional library and test fixture together, then qualify sources and console behavior in successive task groups. Keep both capabilities partial wherever upstream behavior is unverified, including WasmGC-specific console contracts. Roll back the adapter, example and browser selection together if needed. Preserve the existing portable entry points and never delete user OPFS data as part of rollback.

## Planning review

The independent adversarial review by `browser_plan_challenge` at `3ab8225` found that the plan **holds with conditions**. The initial delivery checkpoint advised continuing. The findings below refer to the upstream pin in the proposal except for the JVM parser. The corrected requirements specify the checks. Each runtime result remains open and blocks completion of the corresponding task.

| Finding | Evidence | Required verification |
| --- | --- | --- |
| P1. A failed save can erase another handle's completed write. | With simulated handles under Node 24.14.1, the reviewer paused A after creation, let B close successfully and failed A with quota. Cleanup in `pkgs/config/adapters/browser/index.ts:194–210` removed B's file. | IO-2 and R55 require shared serialization. Task 5.2 must reproduce the interleaving, retain B's data and test cleanup failures. |
| P2. The JVM wrapper loses parse positions. | `TomlConfig.scala:89–92` returns only InvalidToml on parse failure. | WEB-1 and task 1.3 check independent diagnostics and the supplied position from `tests/browser/mounts.spec.ts:219–229`. |
| P2. Full parity exceeds TOML scope. | `tests/browser-parity/parity.mbt:26–48` uses the mixed inputs in `tests/config-fixture/fixture.mbt:12–53`. | QA-1 lists the local cases and exclusions. Task 4.4 must detect mismatches against the fixed observations. |
| P2. Escaping every control changes multiline output. | `pkgs/logging/formatting/text.mbt:20–22,82–110` preserves LF and TAB. See `tests/browser/logging.spec.ts:75–89`. | R60 specifies the exceptions and indentation. Task 6.3 must verify exact text on both paths. |

## Implementation review

Codex reviewed the implementation from `8c416ee` through `24d4d09` against
the code-review checklist for OpenSpec agreement, typed errors and test
coverage. The review confirmed these P2 findings. Locations refer to
`24d4d09`. Task 7.2 records the verification of the corrections.

| Location and contract | Counterexample | Correction and closure check |
| --- | --- | --- |
| `BrowserConfig.scala:35`, `ProjectPlan.scala:78` (R51) | Discovery could not combine hosted defaults, a nested working directory, an explicit platform and a final override. Replay could restore disabled profile controls from defaults. | Preserve caller inputs and replay only the filtered layers. Check the ordered workspace in Profiles and the disabled defaults in ProjectPlanTest on all targets. |
| `Hosted.scala:11,73` (R54, R57) | A vanished optional file could end a load. A denial did not distinguish listing from reading. A quota error omitted the virtual root. | Return missing to the planner. Assert the surviving local value, exact operations and mounted paths in Workspace, Profiles, Cleanup, Serialization and Ownership. These five tests failed against the prior Chromium bundle. |
| `browser-tests/feasibility.spec.mjs:6` (R58) | An unexpected page exception was printed and console errors could pass unnoticed. | Fail each case on uncaught errors and accept only the expected fixture diagnostics. A temporary Chromium test injecting a console error failed the new guard. All 36 original cases passed with the guard enabled. |
