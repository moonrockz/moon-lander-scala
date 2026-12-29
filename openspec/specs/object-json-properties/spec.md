# object-json-properties Specification

## Purpose

Give each log property at its name, with the complete history of each repeated name, through an
opt-in JSON Lines format of schema version 2 and a typed policy on a rolling file destination,
while the ordered array of schema version 1 stays the default. The pinned source is the
`object-json-properties` specification of `moonrockz/moon-lander`.

## Requirements

### Requirement: R33 Keep duplicate history

When formatting JSON Lines the formatter SHALL default to schemaVersion 1 ordered pairs and optionally produce schemaVersion 2 with last-wins properties and duplicateProperties containing complete histories only for repeated names. Each record SHALL end in LF.

#### Scenario: @j1.drain @R33 Keep duplicate history

- **WHEN** an event repeats a field from its context
- **THEN** v2 contains both values in history and the event value wins

### Requirement: R333 Opt-in object format

The formatter SHALL write a JSON Lines record of schema version 2 WHEN the caller selects `JsonProperties.NamedObject`. The record SHALL hold a `properties` object. A property name SHALL stay inside that object and SHALL NOT replace record metadata. WHEN the caller selects no policy, the formatter and a JSON Lines file destination SHALL write schema version 1 with `properties` as an ordered array.

#### Scenario: @j1.named-read @R333 Direct lookup without metadata collision

- **WHEN** an event at `Warning` has the properties `path` = `/repo/morphir.toml` and `level` = `event value` and the object format is selected
- **THEN** `properties.path` is `/repo/morphir.toml`, `properties.level` is `event value`, the record `level` is `Warning` and `schemaVersion` is 2

#### Scenario: @j1.named-read @R333 Existing default

- **WHEN** a caller formats the same event with no policy, and a JSON Lines file is bound with no `json_properties` key
- **THEN** `properties` is an ordered array of name and value pairs, `schemaVersion` is 1, and the file has the policy `OrderedArray`

#### Scenario: @j1.named-history @R333 Named JSON with complete duplicate history (pinned test)

- **WHEN** the template `{path} {path} {level}` has the values `/repo/morphir.toml`, `/repo/app/morphir.toml` and `event value` and the object format is selected
- **THEN** `properties.path` is `/repo/app/morphir.toml`, `properties.level` is `event value`, `duplicateProperties.path` holds both paths in order and the record `level` is `Information`

#### Scenario: @j1.named-history @R333 Registry consumer reads the last path (pinned test)

- **WHEN** the template `{path} {path} {array}` has the values `first`, `last` and `[1,null]`
- **THEN** the object format has schema version 2, `properties.path` is `last`, `properties.array` is `[1,null]` and `duplicateProperties.path` is `["first","last"]`, and the same event with no policy has schema version 1 and an array

#### Scenario: @j1.named-read @R333 Properties with metadata names stay inside properties (Scala only)

- **WHEN** an event has one property for each of the names `schemaVersion`, `timestamp`, `level`, `category`, `messageTemplate`, `message`, `properties`, `duplicateProperties` and `error`
- **THEN** each value is at its name inside `properties`, each record key keeps its metadata value, and the record has no `duplicateProperties` key

#### Scenario: @j1.named-read @R333 Record keys keep the pinned order (pinned source)

- **WHEN** one record has a repeated name and one record has none
- **THEN** the keys of the first are `schemaVersion`, `timestamp`, `level`, `category`, `messageTemplate`, `message`, `properties`, `duplicateProperties`, `error` in this order, and the second has the same keys without `duplicateProperties`

#### Scenario: @j1.named-read @R333 Event lookup keeps the first occurrence (pinned source)

- **WHEN** the template `{path} {path}` has the values `first` and `second`
- **THEN** `LogEvent.property("path")` is `first` and `properties.path` of the object format is `second`

#### Scenario: @j1.named-parity @R333 Named properties run on all targets

- **WHEN** the named properties suite runs on JVM, Scala.js and Scala Native
- **THEN** each target passes the same formatter tests with the same leaf count

### Requirement: R334 Last value and complete duplicate history

WHEN the object format is selected, `properties[name]` SHALL hold the value of the last occurrence of the name in the ordered property list of the event. For each name that occurs more than one time, `duplicateProperties[name]` SHALL hold every occurrence in its original order, with the winner. A name that occurs one time SHALL be absent from `duplicateProperties`. WHEN no name repeats, the record SHALL omit `duplicateProperties`.

#### Scenario: @j1.named-history @R334 Interleaved repeated names

- **WHEN** the template `{path} {user} {command} {path} {count} {command} {path}` has the values `/a`, `ada`, `build`, `/b`, 2, `test` and `/c`
- **THEN** `properties` is `{"path":"/c","user":"ada","command":"test","count":2}` and `duplicateProperties` is `{"path":["/a","/b","/c"],"command":["build","test"]}`

#### Scenario: @j1.named-history @R334 Object properties retain last values and complete interleaved histories (pinned test)

- **WHEN** the template `{path} {level} {path} {onlyArray} {path} {level} {duplicateProperties}` has the values `first`, `event`, null, `[1,null]`, `{"nested":[true,2]}`, false and `inside`
- **THEN** `properties` is `{"path":{"nested":[true,2]},"level":false,"onlyArray":[1,null],"duplicateProperties":"inside"}`, `duplicateProperties` is `{"path":["first",null,{"nested":[true,2]}],"level":["event",false]}`, and the ordered array of the same event has 7 entries

#### Scenario: @j1.named-history @R334 No repeated names

- **WHEN** the template `{array} {object} {null}` has the values `[1,2]`, `{}` and null, and a second event has the template `empty` and no value
- **THEN** `properties` is `{"array":[1,2],"object":{},"null":null}` for the first and `{}` for the second, and both records have no `duplicateProperties`

#### Scenario: @j1.named-history @R334 A null last value wins (pinned test)

- **WHEN** the template `{value} {value} {text}` has the values 1, null and a text
- **THEN** `properties.value` is null and `duplicateProperties.value` is `[1,null]`

#### Scenario: @j1.named-history @R334 Names keep the order of their first occurrence (pinned source)

- **WHEN** the template `{b} {a} {b} {c} {a}` has five values
- **THEN** the keys of `properties` are `b`, `a`, `c` and the keys of `duplicateProperties` are `b`, `a`

### Requirement: R335 Preserve JSON values

The object format SHALL keep the JSON type of each value: null, array and nested object. One property with an array value SHALL NOT make a duplicate history. A text and a name SHALL use JSON escapes, and a record SHALL be one physical line that ends with one LF. A number that is not finite SHALL be null.

#### Scenario: @j1.named-history @R335 Mixed duplicate values

- **WHEN** the name `path` occurs with null, then `[1,null]`, then `{"nested":[true,2]}`
- **THEN** `properties.path` is the object, and `duplicateProperties.path` is `[null,[1,null],{"nested":[true,2]}]` with no value flattened or changed to text

#### Scenario: @j1.named-read @R335 One array-valued property

- **WHEN** the name `onlyArray` occurs one time with the value `[1,null]`
- **THEN** `properties.onlyArray` is `[1,null]` and the record has no `duplicateProperties`

#### Scenario: @j1.named-read @R335 Each JSON type keeps its type (pinned test)

- **WHEN** the template `{path} {array} {object} {nothing} {flag} {number}` has the values `/repo/morphir.toml`, `[1,null,{"nested":true}]`, `{"items":[false,2]}`, null, true and 2.5
- **THEN** `properties` is `{"path":"/repo/morphir.toml","array":[1,null,{"nested":true}],"object":{"items":[false,2]},"nothing":null,"flag":true,"number":2.5}`

#### Scenario: @j1.named-read @R335 Strings remain one physical JSON line (pinned test)

- **WHEN** a property has the text `é 😀`, a line feed, a carriage return, U+001B, a quotation mark and a backslash
- **THEN** the record has one LF, which is its last character, holds no carriage return and no U+001B, and the decoded text is equal to the given text

#### Scenario: @j1.named-read @R335 Names use JSON escapes (Scala only)

- **WHEN** a context property has a name with a quotation mark, a line feed, U+001B and `é`, a second has the name `__proto__`, and a third has the first name again
- **THEN** the record is one physical line with no U+001B, and each decoded name of `properties` and of `duplicateProperties` is equal to the given name, in the file record and in the console payload

#### Scenario: @j1.named-history @R335 Numbers that are not finite stay null in both schemas

- **WHEN** the name `n` occurs with NaN and then with positive infinity, and the name `list` has an array with negative infinity
- **THEN** each of these values is null in the ordered array and in the object format, and `duplicateProperties.n` is `[null,null]`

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

### Requirement: R337 Context property precedence in named JSON

WHEN the object format renders a record, context properties SHALL come from the outer scope to the inner scope, before the template properties. A template property SHALL win over an inner context property, and an inner one over an outer one. `duplicateProperties[name]` SHALL hold every occurrence in that order. A context property name SHALL stay inside `properties` and SHALL NOT replace record metadata.

#### Scenario: @j1.named-history @R337 Event property overrides inner context and outer context

- **WHEN** an event has the outer context `Target` = `native`, the inner context `Target` = `js` and the template property `Target` = `wasm`, and the object format is selected
- **THEN** `properties.Target` is `wasm` and `duplicateProperties.Target` is `["native","js","wasm"]`

#### Scenario: @j1.named-read @R337 Unique context properties do not create duplicateProperties

- **WHEN** an event has the context `RequestId` = `req-42` and the template property `Count` = 3, and the object format is selected
- **THEN** `properties` is `{"RequestId":"req-42","Count":3}` and the record has no `duplicateProperties`

#### Scenario: @j1.named-read @R337 Context property named level cannot overwrite record metadata

- **WHEN** an event at `Information` has the context `level` = `custom`, and the object format is selected
- **THEN** the record `level` is `Information` and `properties.level` is `custom`

#### Scenario: @j1.named-history @R337 Precedence and metadata isolation in one record (pinned test)

- **WHEN** a logger gets the context `Target` = `native`, then `level` = `custom`, then `Target` = `js`, and writes `Building {Target}` with `wasm`
- **THEN** the record has schema version 2 and the level `Information`, `properties.Target` is `wasm`, `properties.level` is `custom` and `duplicateProperties` is `{"Target":["native","js","wasm"]}`

#### Scenario: @j1.named-read @R337 Ordered array writes context before event properties (pinned test)

- **WHEN** a logger with the context `RequestId` = `req-42` writes `Loaded {Count}` with 3 and no policy is selected
- **THEN** the record has schema version 1 and `properties` is the pair `RequestId` `req-42` followed by the pair `Count` 3
