Feature: J4.2 Read, edit, validate, and write OpenRPC documents

  @J4.2.read @J4.2.edit @J4.2.write @R160 @R161 @R162 @R163 @R164
  Scenario: A developer reads an OpenRPC document with exact numbers, applies a checked CST edit, and writes canonical JSON
    When a developer reads an OpenRPC 1.4.0 document containing exact numeric tokens, CRLF formatting, and x-vendor metadata
    Then the CST reproduces the exact source text and retains distinct document and service versions
    And replacing one extension value updates only that span and rejects reusing the stale node handle
    And canonical writing preserves exact numbers, presence distinctions, and UTF-16 key ordering while Kyo Structure.Value interop stays bounded

  @J4.2.schema @R164 @R165 @R166
  Scenario: A developer validates draft-07 schemas, literal data isolation, and explicit zero-I/O references
    When a developer validates an OpenRPC document with recursive schemas, escaped pointers, literal $ref payloads, and an external reference
    Then without the external resource validation reports Incomplete with UnavailableResource and blocks closed validation
    And supplying the explicit immutable ResourceSet resolves all references without network or file access while keeping literal error data untouched
    And a foreign draft 2020-12 schema marks schema coverage Incomplete with UnsupportedDialect

  @J4.2.validate @R160 @R167 @R168
  Scenario: An operator evaluates five-facet profiles and gates closed validation
    When an operator validates OpenRPC 1.3.2 documents under Specification and MetaschemaCompatibility profiles
    Then only the frozen three discrepancies downgrade to Warning under MetaschemaCompatibility while Link.name and duplicate errors stay Error
    And an artifact-only disagreement yields a ValidatedDocument under Specification but none under MetaschemaCompatibility
    And semantic errors with non-BMP UTF-16 prefixes report exact spans and block ValidatedDocument under both profiles
