# Gallery design

## Decisions

- **Call** Use the existing JVM launcher, theme loader and Kyo terminal loop. **Owner** tuiDemo. The loop owns terminal acquisition, cancellation and cleanup. The gallery has no timers, files to edit or background work.
- **Call** Give the catalogue and preview stable focus IDs in a responsive workspace. **Owner** Gallery. Derive the selection from the active example. Switching examples starts fresh. Keep focus in the app runtime. Use one overlay at a time and let controls own their modal input.
- **Call** Resolve the selected theme around the complete view. **Owner** Gallery. Keep the launch theme available alongside built-ins. A theme change leaves the active example intact. Use the same catalogue metadata for plain output and the guide.

## Verification

Drive the pure app with TestApp, including resize and modal keys. Exercise output modes through the JVM launcher. Use bounded fixtures and the existing viewport rendering. No change to the library or platform matrix.

## Interaction lifecycle

**Call** Gallery owns immutable state. Its pure reducer has signature
`(State, Msg) => Action[State]`. The driver owns focus and interprets Exit.

```scala
enum Screen:
  case Live(example: Example)
  case Search(back: Idle, query: Kit.Search)
  case Inspect(back: Idle, detail: String)
  case Rename(field: Field, draft: Input)
  case Menu(session: MenuBar.Open[Operation])
```

Example is a sum of the selected control models. Idle is a checked example without a grid draft. Only Live can contain an editing grid. Only idle Live can start a search or inspection. A grid edit returns to idle on cancel or valid submit. These transitions exclude stacked modals. Search keeps its origin until cancel or jump. Inspection returns to its origin. Rename submits the draft or discards it. Menu closes on selection or dismissal. Theme is independent of the screen. The progress example steps through ready, transmitting, failure, retry and completion, then restarts. Test these laws before wiring the driver.
