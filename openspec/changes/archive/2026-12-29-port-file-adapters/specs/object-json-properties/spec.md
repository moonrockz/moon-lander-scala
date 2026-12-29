# Spec Delta

## MODIFIED Requirements

### Requirement: R336 Public rolling sink selection

A file destination SHALL have a typed JSON property policy with the default `OrderedArray`. WHEN the format is JSON Lines and the policy is `NamedObject`, each record of the file SHALL use the object format across a roll, a drain and a restart. The policy SHALL NOT change text rendering, file names, ownership or retention. Tests SHALL decode the files of a rolling file destination with an independent JSON parser on the JVM, on Node.js and on Scala Native.

#### Scenario: @j1.named-roll @R336 Object records across file rolls

- **WHEN** a session has the JSON Lines files `array` and `named`, both with size rolling at 1 byte and all files kept, `named` has the policy `NamedObject`, and the session writes the four pinned events with a drain after the second and then closes
- **THEN** the session accepts 4 events and each file confirms 4, each set has 4 files of one line, each `named` record has schema version 2, the level `Information` and the pinned `properties` and `duplicateProperties`, and the `array` records have schema version 1 with 6, 8, 3 and 0 entries and no `duplicateProperties`

#### Scenario: @j1.named-roll @R336 Named record of the second pinned event (pinned test)

- **WHEN** the second record of the `named` set is decoded
- **THEN** `properties` is `{"path":{"nested":[true,2]},"level":false,"command":"project.list","duplicateProperties":"inside","properties":"safe"}` and `duplicateProperties` is `{"path":[null,[1,null],{"nested":[true,2]}],"level":["event",false]}`

#### Scenario: @j1.named-roll @R336 A restart keeps the policy (pinned test)

- **WHEN** a second session with the same settings writes the same four events
- **THEN** the `named` set has 8 records, and record `n` has the `properties` and `duplicateProperties` of pinned event `n mod 4`

#### Scenario: @j1.named-roll @R336 Ordered array of the second pinned event (pinned test)

- **WHEN** the second record of the `array` set is decoded
- **THEN** `properties` is the eight pairs `path` null, `level` `event`, `path` `[1,null]`, `command` `project.list`, `path` `{"nested":[true,2]}`, `level` false, `duplicateProperties` `inside` and `properties` `safe`, in this order

#### Scenario: @j1.named-roll @R336 File sinks include context in both schemas (pinned test)

- **WHEN** a logger with the context `Target` = `native` and `RequestId` = `req-7` writes `Built {Target}` with `wasm` to one file of each policy
- **THEN** the ordered array file holds the three pairs `Target` `native`, `RequestId` `req-7`, `Target` `wasm`, and the object file holds `"Target":"wasm"`, `"RequestId":"req-7"` and `"duplicateProperties":{"Target":["native","wasm"]}`

#### Scenario: @j1.named-roll @R336 Context enrichment reaches a JSONL v2 file (pinned test)

- **WHEN** a logger with the context `Target` = `native` and `RequestId` = `req-99` writes `Built {Target}` with `wasm` to the JSON Lines file `jsonctx` with the policy `NamedObject`
- **THEN** the one record has schema version 2, the message `Built wasm`, `properties.Target` = `wasm`, `properties.RequestId` = `req-99` and `duplicateProperties.Target` = `["native","wasm"]`

#### Scenario: @j1.named-roll @R336 A configured file drains JSONL v2 records (pinned test)

- **WHEN** a TOML file sets `level = "Warning"`, `include_context = true` and the file `main` with `directory = "logs"`, `format = "jsonl"`, `json_properties = "named_object"` and `rolling = "daily"`, a later layer sets the level `Debug`, and a logger with the category `morphir.build` and the context `RunId` = `cfg-1` writes `CLI override enabled debug` at `Debug`
- **THEN** the one record of the `main` set below `logs` has schema version 2, the level `Debug`, the category `morphir.build`, the message `CLI override enabled debug` and `properties.RunId` = `cfg-1`

#### Scenario: @j1.named-roll @R336 Select named properties for a rolling JSON file (pinned test)

- **WHEN** a file has the directory `/var/log/acme`, the stem `diagnostics`, the format JSON Lines and `json_properties = "named_object"`
- **THEN** the bound file has the policy `NamedObject` and the format `JsonLines`

#### Scenario: @j1.named-roll @R336 The policy does not change file names, ownership or retention (Scala only)

- **WHEN** two JSON Lines files with size rolling at 1 byte and 2 files kept differ only in stem and policy, and a session writes 4 events and closes
- **THEN** the file names of the two sets are equal after the stem is replaced, each set has 2 record files, and one ownership marker where the marker stays after a close, and the kept records are the last two events

#### Scenario: @j1.named-roll @R336 JSON policies share file ownership and default to the ordered array (pinned test)

- **WHEN** two files have the directory `/logs`, the stem `diagnostics` and the format JSON Lines, and only the second has `json_properties = "named_object"`
- **THEN** binding fails with a duplicate file set, and each file bound alone has its own policy: `OrderedArray` for the first and `NamedObject` for the second

#### Scenario: @j1.named-roll @R336 The policy does not change text rendering (Scala only)

- **WHEN** a text file has the policy `NamedObject`
- **THEN** `FileSettings.render` gives the text line that the same file gives with the policy `OrderedArray`, and a JSON Lines file gives the record of its own policy

#### Scenario: @j1.files-deliver @R336 Rolling files are decoded on each target

- **WHEN** `FileDeliveryContract` runs the eight file scenarios of this requirement on the JVM adapter, on the Node.js adapter and on the Scala Native adapter, each in a temporary directory, with the configured-file leaf loading the pinned TOML through `MixedConfig.load` and `LoggingSettings.bind`
- **THEN** each target passes the eight leaves with the expected values of `ObjectJsonFilesTest`, and each record is decoded with `ujson`
