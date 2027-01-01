# Gallery design

## Decisions

- **Call** Use the existing JVM launcher, theme loader and Kyo terminal loop. **Owner** tuiDemo. The loop owns terminal acquisition, cancellation and cleanup. The gallery has no timers, files to edit or background work.
- **Call** Give the catalogue and preview stable focus IDs in a responsive workspace. **Owner** Gallery. Derive the selection from the active example. Switching examples starts fresh. Keep focus in the app runtime. Use one overlay at a time and let controls own their modal input.
- **Call** Resolve the selected theme around the complete view. **Owner** Gallery. Keep the launch theme available alongside built-ins. A theme change leaves the active example intact. Use the same catalogue metadata for plain output and the guide.

## Verification

Drive the pure app with TestApp, including resize and modal keys. Exercise output modes through the JVM launcher. Use bounded fixtures and the existing viewport rendering. No change to the library or platform matrix.
