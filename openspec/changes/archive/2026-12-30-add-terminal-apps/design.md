# Terminal applications

## Decisions

- **Call**. Model the application as pure `App[S,M]` functions for view, update, shortcuts, completion and summary. A transition returns `Action.Continue(state)` or `Action.Exit(state)`. One immutable runtime owns either a running state with the current layout and focus or a stopped value. The latter cannot route further events. The headless harness drives this same runtime. Kyo supplies asynchronous messages at the host boundary.
- **Call**. A `View[M]` declares a layout with typed key handlers. Stable control identities preserve focus, Tab cycles visible controls, hidden controls lose focus, and modal screens isolate input. A focused control gets first refusal before application shortcuts. Ctrl-C and EOF always exit. Use whole printable ASCII cells, fixed and shared tracks, bounded borders and scroll windows. Allocate immutable visible lines and compare rows by content and style. A resize invalidates the previous frame.
- **Call**. Keep the synchronous terminal bracket. One JVM reader decodes keys including arrow sequences. The driver interprets incremental updates and handles idle turns and unattended completion. Preserve the progress adapter and its plain and machine policies. No public pluggable device boundary. Test the actual driver with a controlled terminal, property laws and process checks.
- **Call**. The fixture composes a selection, status, inspection, log and command UI. Widgets emit messages. Domain state owns selection, command query, dialog and scroll position. Document trade-offs and compare live and headless results.

## Review

Independent adversarial review by app_review of design 19b8885e identified ambiguous duplicate IDs, modal shortcut leakage and the prior View name. Disable all colliding controls and expose their IDs. A modal replaces the active routing scope even at zero size. Only interrupt and EOF bypass it. Use the `tui.app` namespace for the new generic view and retain the flat `tui.View` API. Cover these cases through interaction tests and compilation of a legacy caller.

`AppTest` exercises colliding IDs before and after clipping, a modal at zero
size, and an explicitly typed progress callback. The palette test types an
application shortcut into the search field and checks the resulting command.
`TuiTest` exercises the progress entry point, raw key sequences and release
on interruption. The acceptance journey checks focus across a resize with a
second application built from task buttons.

## Dashboard and data grids

- **Call**. `View.grid` takes explicit vectors of fixed or flexible tracks typed by axis. Fill row-major, leave missing cells blank, ignore excess cells. Reuse the split combinators, overriding child extents at each track. Preserve existing modal and clipping rules.
- **Call**. `Grid[A,K]` is an immutable model, initialized with a key function, any rows (first occurrence wins), and at least one field. A field has a text projection, width, optional custom order and optional validated writer. The app owns the current model. `Kit.grid` emits replacement models and row activations. Retain marks and focus by key after sort and refresh, drop removed marks, select the first remaining row when the current one disappears. Empty data cannot own a selection or editor.
- **Call**. Use one cursor enum with empty, browsing and editing cases. Editing holds a draft with validation feedback, captures input as a modal, and exits on cancel, successful commit or row removal. Submit to the latest row and reject key changes. Focused cells have horizontal and vertical priority over frozen columns at tiny sizes. Recompute visible slices from the cursor on resize. Sorting costs O(n log n), selection and refresh use linear scans and drawing formats the visible window. Target modest batches.
- **Call**. Add an in-memory task plan to the existing JVM demo, reachable with g. Show the same pure controls in headless tests. No new host, dependencies or effects beyond the existing Kyo driver.

The independent grid review identified zero-sized editors and invisible data
fields. A zero-sized editor keeps its modal scope and draft until visible.
Normalize data field widths to at least four cells including two for delimiters,
saturate increases and clip to actual space, showing the value alone in one
cell. Cover both cases in the clipping tests in task 3.2.
