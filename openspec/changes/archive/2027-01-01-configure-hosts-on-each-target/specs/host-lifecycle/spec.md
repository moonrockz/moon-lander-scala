# Spec Delta

## ADDED Requirements

### Requirement: R626 An option of the application sets a configuration value

An application SHALL be able to declare command line options that each set one configuration key. The value SHALL have the rules for the text of an environment variable, and SHALL win over the files and the variables with the option as its source. An option without a value, a second value for it or an option that is not declared SHALL be wrong usage. An option that the host reads itself SHALL NOT be declared.

#### Scenario: @j1.select @R626 An option wins over the file and the environment

- **WHEN** the file, the variable and `--server-port 3` each set `server.port`
- **THEN** the key has the whole number 3 and the source `option --server-port`, and the other keys of the table stay

#### Scenario: @j1.retry @R626 Wrong use of an option

- **WHEN** a host gets `--log-level` with no value, two times or without a declaration
- **THEN** the run ends with usage status 2 and reads no file

#### Scenario: @j1.select @R626 A value that starts with a hyphen

- **WHEN** a host gets `--port=-1` or `--port -1`
- **THEN** the first one sets -1 and the second one is wrong usage

#### Scenario: @j1.enable @R626 Names that are not for the application

- **WHEN** an application declares `config`, `help`, `profiles`, another name of a host option, or a name that is not lowercase words with single hyphens
- **THEN** the declaration fails with the name and the broken rule

#### Scenario: @j1.select @R626 An option cannot select a profile

- **WHEN** profiles are on and an option sets a key below `profiles`
- **THEN** the load fails and names the option
