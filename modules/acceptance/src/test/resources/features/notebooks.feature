Feature: J4.3 Author, project, and convert notebooks across DIB and Jupyter nbformat

  @J4.3.dib @J4.3.codec @R170 @R171 @R172 @R173 @R174 @R175
  Scenario: A developer round-trips DIB notebooks with custom kernels, lossless boundaries, and metadata protection
    When a developer configures an immutable lossless DIB codec with custom kernel descriptors and parses a BOM-prefixed notebook with nested metadata
    Then canonical aliases, empty cells, and leading or trailing blank lines survive lossless write and re-parse unchanged
    And cells containing column-zero metadata headers emit a protective header while embedded registered selectors fail with UnrepresentableSource
    And unsupported non-JSON metadata headers return UnsupportedMetadataFormat without mutating the base codec

  @J4.3.trees @R176 @R177 @R178 @R179
  Scenario: A developer projects and converts virtual file trees between DIB and Jupyter VFS v1
    When a developer builds a validated FileTree with spaced paths, plain text files, and explicit empty directories
    Then TreePath enforces all six portability rules and FileTree infers parent directories while rejecting duplicates and collisions
    And DIB tree projection writes quoted manifests and files while refusing reserved tree or non-canonical alias kernels
    And FileTrees.convertTree converts DIB to Jupyter VFS v1 and back to DIB with an identical FileTree

  @J4.3.convert @J4.3.navigate @R180 @R181 @R182 @R183
  Scenario: A developer converts notebooks between DIB and Jupyter nbformat with explicit loss policies and shared navigation
    When a developer converts a DIB notebook to Jupyter v4.5 and converts a Jupyter notebook with outputs, IDs, and attachments back to DIB
    Then strict LossPolicy.Reject fails with a non-empty loss report while LossPolicy.SourceOnly succeeds with exact loss accounting
    And unknown cells fail with UnsupportedCell and embedded selector conflicts fail with UnrepresentableSource before loss rejection
    And shared Cursor traversal, NodePath lookup, CellView, and case-sensitive MIME queries work consistently across DIB and nbformat
