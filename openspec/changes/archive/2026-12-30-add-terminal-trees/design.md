# Tree reports and controls

## Decisions

- **Call**. A covariant immutable Tree[A] contains a value and ordered child vector. Keep Kit.Node source-compatible. Provide leaf and nonempty branch builders. Project caller values into Tree.Label(text: String, details: Option[Line]). A caller can explicitly project a reference leaf with a visible ASCII arrow. The renderer traverses only the provided forest. Equal values still appear in full. Interactive selection and expansion retain their existing equality rules.
- **Call**. Use an iterative preorder walk with a stack of pending siblings and shared ancestor continuation information. Stop report traversal at viewport height. Keep only the nearest complete four-column connector groups that fit while reserving label space. Clip details before the label. Theme.tree supplies checked BorderGlyph values and a connector style, with Unicode and ASCII presets. No unsanitized strings enter spans.
- **Call**. Reuse the same traversal and drawing in Kit.tree and a styled variant, materializing visible nodes for existing key navigation and scrolling. Keep selection and expansion with the caller. No new resource lifecycle or adapter. Tui.printReport returns Unit < Sync and owns output policy. The demo --tree prints the fixture once, --ascii selects ASCII, and --machine suppresses all output.

## Adversarial review

The independent tree_design review identified the distinction between traversal and visibility. Reports stop at the height limit and controls omit collapsed descendants. At one column, even the reference arrow and cursor yield to the first label cell. In a control, callers must provide distinct values for distinct selectable occurrences, even if labels are identical. Cover all three cases with headless tests.
