# Explore the component gallery

Try seventeen interactive examples in a single terminal. Each preview uses the
same controls you can compose in your own application. The station readings,
transfer, forms, commit draft, 100,000-row stream, debugger targets and edits are all simulated.

Run these commands from the repository root. Start Java separately so the
gallery can read your keyboard directly.

```sh
mise exec -- sbt "tuiDemo/prepareTui"
mise exec -- java @target/tui.args --gallery
```

[![The component list has focus. The Orbit theme highlights Table, and Kit.table shows six ground stations with signal strengths and link states.](./img/tui-gallery.png)](./img/tui-gallery.png "Open full-size screenshot")

## Try a control

Press **Enter** to focus the table, **Down** to select Canberra, then **t**
to see the same row in the Midnight theme. Press **Enter** again to inspect
the station. **Esc** closes the dialog. A second **Esc** returns to the list.

Use **Up** and **Down** in the list to change examples. **Tab** moves between
panes. A narrow window shows only the focused pane. Press a hotkey (`1`–`9`,
`0`, `f`, `p`, `e`, `z`, `v`, `h`, `d`) to jump straight to a preview, or press **/**, type part of
its name and press **Enter**.

| Key | Example | Try this in the preview |
| --- | --- | --- |
| **1** | [Table](terminal-themes.md) | Compare row styling with **t**. Inspect a station with **Enter**. |
| **2** | [Grid](terminal-grids.md) | Mark a row with **Space**, sort with **s** and resize a column with **+** or **-**. Press **e** in Name to edit. |
| **3** | [Tree](terminal-trees.md) | Select Power. Collapse it with **Left** and expand it with **Right**. |
| **4** | [Progress and log](terminal-progress.md) | Press **Enter** repeatedly to lose the signal, retry, verify the map and replay. |
| **5** | [Tabs and input](terminal-workspaces.md) | Switch between Pilot and Craft with **[** and **]**. Press **Enter** to edit, then **Enter** to save or **Esc** to cancel. |
| **6** | [Diff viewer](terminal-workspaces.md) | Jump between changes with **[** and **]**. Use the arrows to scroll or pan. |
| **7** | [Menu](terminal-menus.md) | Press **Enter**, move **Right** to Jump, then choose a preview. |
| **8** | [Layout](terminal-layout.md) | Cycle justification with **a** and Unicode wrapping with **w**. Resize to see cards reflow. |
| **9** | [Scroll](terminal-layout.md) | Scroll with arrows or **PgUp**/**PgDn**, switch axes with **a**, and cycle scrollbars with **b**. |
| **0** | [Interact](terminal-interaction.md) | Tab across scrolled controls for auto-scroll, click buttons or drag the scrollbar, try **F5** / **Alt+R**, and edit the note with paste or emoji. |
| **f** | [Forms](terminal-component-kit.md) | Edit inline text and masked password fields, open an anchored select dropdown, toggle switches and inspect live validation. |
| **p** | [Feedback](terminal-component-kit.md) | Inspect severity badges, step the spinner, push clickable toasts, dismiss the alert banner and open an anchored popover. |
| **e** | [Editor](terminal-editing.md) | Edit multiline Unicode text with line numbers, word motion (**Ctrl+Left**/**Right**, **Ctrl+W**), undo/redo (**Ctrl+Z**/**Ctrl+Y**) and clipboard copy (**Alt+C**). |
| **z** | [Fuzzy](terminal-editing.md) | Press **Enter** to open the ranked Unicode `Kit.fuzzyPalette`, try queries like `csc`, `fms`, `café` or `東京` and inspect highlighted matches. |
| **v** | [Virtual](terminal-scale-highlighting.md) | Browse 100,000 uniform or 2,000 variable-height rows in `O(visible)` with **Up**/**Down**/**PgDn**, toggle `FollowTail` with **f** and heights with **h**. |
| **h** | [Syntax](terminal-scale-highlighting.md) | Edit live syntax-highlighted code inside `Kit.textArea`, **Tab** to switch between Tree-sitter AST, Lexical, Grammar, Semantic Overlay and Plain engines. |
| **d** | [Debugger](terminal-developer-tooling.md) | Toggle `LayoutDebugger` wireframes with **o**, inject intentional layout defects with **b**, capture a golden baseline with **g** and switch golden mode with **m**. |

Changing examples resets the previous fixture. Switching focus or themes
keeps its state. Press **q** to quit. While a dialog, menu, search or editor
is open, use **Esc** to dismiss it first. In an editor, **q** inserts a letter.

## Compare themes

Press **t** to cycle through Orbit, Midnight and Dark. Start with a
[custom skin](terminal-skins.md) to include it in the rotation.

```sh
mise exec -- java @target/tui.args --gallery --theme midnight
mise exec -- java @target/tui.args --gallery --theme-file modules/tui-demo/harbor.toml
```

Use `--no-color` or `NO_COLOR=1` to disable colors. In CI or with redirected
streams, the JVM launcher prints the catalogue and key hints once on stderr.
Use `--plain` to request that output explicitly or `--machine` to keep both
streams silent.

## Build your own preview

The panel title names the control to look for in
[Gallery.scala](https://github.com/moonrockz/moon-lander-scala/blob/main/modules/tui-demo/src/main/scala/moonrockz/lander/tui/demo/Gallery.scala).
Start with `control` to see how a widget emits messages. Follow one message
through `update`, then see how `body` places the preview beside a `Kit.list`.
The [terminal application guide](terminal-apps.md) walks through a smaller
example you can adapt. The live launcher runs on the JVM. The pure controls
also work in memory on Scala.js and Scala Native.
