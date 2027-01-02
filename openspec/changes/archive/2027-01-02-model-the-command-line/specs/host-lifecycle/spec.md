# Spec Delta

## ADDED Requirements

### Requirement: R655 Subcommands and the options of the host

A program SHALL describe its options and subcommands before a run. The factory of a run SHALL get the selected command and each typed value. An option SHALL be known only to its command, and a shared option also below it. The host options `--config`, `--environment`, `--profiles` and `--no-profiles` SHALL be shared and SHALL NOT enter the configuration. A program SHALL be able to take each of them out and use its name. `--version` SHALL end a run as help does.

#### Scenario: @j1.command-line @R655 Command reads its subcommand

- **WHEN** a program has the subcommand `build`, and the arguments are `build`
- **THEN** the parse result of the run has `build` as its selected command

#### Scenario: @j1.command-line @R655 Version in an embedded run

- **WHEN** a program has a version, and the arguments start with `--version` or `-V`
- **THEN** standard output has only the version, the code is 0, and no load, factory or hook runs

#### Scenario: @j1.command-line @R655 Environment flag after a subcommand

- **WHEN** the arguments are `build --environment Staging`
- **THEN** the environment is `Staging`, and the configuration has no key `environment`

#### Scenario: @j1.command-line @R655 Custom command composes active standard flags

- **WHEN** a program takes `--environment` out of the standard flags and has its own option with that name
- **THEN** the program gets the value of its option, the host selects no environment, and an empty set of standard flags has no options

#### Scenario: @j1.command-line @R655 deeper explicit values win while subcommand defaults keep the explicit ancestor (pinned test)

- **WHEN** the root and `build` each have an option for `log.format`, and the one of `build` has a default
- **THEN** the explicit value of `build` wins, and its default does not hide the explicit value of the root

#### Scenario: @j1.command-line @R655 an option of one command is unknown in another one

- **WHEN** an option of `build` comes after `clean`, or an option of the root that is not shared comes after `build`
- **THEN** the run ends with 2 and names the option

#### Scenario: @j1.command-line @R655 all standard flags are global through nested subcommands (pinned test)

- **WHEN** the standard flags are between and after the words `build release`
- **THEN** each of them has its effect, and lists of profiles keep their order

#### Scenario: @j1.command-line @R655 each standard flag fills only its discovery field (pinned test)

- **WHEN** the arguments have none or one of the standard flags
- **THEN** the other fields of the discovery options stay as they were

#### Scenario: @j1.command-line @R655 each empty or missing standard value is a usage error (pinned test)

- **WHEN** a standard option has no value or an empty one
- **THEN** the run ends with 2 and names the option

#### Scenario: @j1.command-line @R655 StandardFlags is immutable and omits only the requested flag (pinned test)

- **WHEN** a program takes one flag out of the full set
- **THEN** the new set has the others, and the full set still has all

### Requirement: R656 Only explicit values of the command line enter the configuration

A value from an argument, or from the variable that its option names, SHALL go into the configuration at the key of that option, above the files and the variables of the configuration. An argument SHALL win over the variable. A default SHALL go only to the program. An option without a key SHALL NOT change the configuration.

#### Scenario: @j1.command-line @R656 Argparse default does not hide a file value

- **WHEN** `--log-format` has the default `text`, the file sets `log.format = "json"`, and the option is not in the arguments
- **THEN** the configuration has `json` from the file, and the program reads the default `text` of its option

#### Scenario: @j1.command-line @R656 Unmapped option

- **WHEN** the arguments contain `--dry-run`, which has no key
- **THEN** the program gets true, and the configuration has no key from it

### Requirement: R657 Types of the values of the command line

A flag SHALL give a boolean, a count a whole number, and a list option a list, also with one item. An option with one value SHALL give what its reader makes, and a text stays a text. A count of zero from a variable SHALL stay a number. Each value SHALL be read one time. A reader or a key SHALL be able to refuse a value with a rule. Then the run SHALL end with 2 before any load, factory, hook or command.

#### Scenario: @j1.command-line @R657 Count flag

- **WHEN** the count `-v` has the key `log.verbosity`, and the arguments contain `-vvv`
- **THEN** the configuration has the whole number 3

#### Scenario: @j1.command-line @R657 Append with one value and a custom parser

- **WHEN** a list option reads whole numbers, and the arguments give `42`
- **THEN** the configuration has a list with the whole number 42

#### Scenario: @j1.command-line @R657 Explicit variable value

- **WHEN** the variable of an option has the value `yaml`, and a file has another one
- **THEN** the configuration has `yaml` from the source `overrides`

#### Scenario: @j1.command-line @R657 Zero count from a variable

- **WHEN** the variable of a count is `0`, and the one of a flag is `false`
- **THEN** the configuration has the whole number 0 and the boolean false, and a function for the key gets the number 0

#### Scenario: @j1.command-line @R657 Global and selected subcommand mappings

- **WHEN** a shared option is before or after `build release`, and `release` has an option of its own
- **THEN** the configuration has both values, the shared one is read one time, and a command that is not selected gives nothing

#### Scenario: @j1.command-line @R657 Custom parser failure

- **WHEN** the reader of `--port` refuses the value
- **THEN** the fault and standard error have the option and the rule, the code is 2, and nothing else runs

#### Scenario: @j1.command-line @R657 mapped flags counts set and append preserve their types (pinned test)

- **WHEN** flags, counts, single values and lists are in one command line, also as `--no-cache` and as the group `-cvp80`
- **THEN** each has its type in the configuration

#### Scenario: @j1.command-line @R657 custom parsers convert each append text and scalar text with typed configuration values (pinned test)

- **WHEN** a single value and a list read whole numbers
- **THEN** the configuration has the number and the list of numbers, and a wrong item ends the run with 2

#### Scenario: @j1.command-line @R657 Env values count as explicit with the same flag count set and append types (pinned test)

- **WHEN** the variables of a flag, a count, a single value and a list are set
- **THEN** each has the same type as from an argument, and an argument wins over the variable

#### Scenario: @j1.command-line @R657 a count is never below zero

- **WHEN** a number becomes the count of an option
- **THEN** a number below zero is refused

#### Scenario: @j1.command-line @R657 the count of an option is how often it is written

- **WHEN** a count is written in a group and alone
- **THEN** its value is the sum

#### Scenario: @j1.command-line @R657 a variable with a wrong value is wrong usage that names the variable

- **WHEN** a variable has no word for a flag, a count below zero or a text for a whole number
- **THEN** the run ends with 2 and names the variable and the rule

### Requirement: R658 Help and the messages about wrong usage

Help SHALL show the usage of the selected command, its text, its subcommands and each option that it can read, with the short name, the negation and the variable. `--help` SHALL end the reading of arguments at once. A message about wrong usage SHALL name the option or the place of the argument, and SHALL come before the help of the command. It SHALL NOT have a text that the user gave as a value.

#### Scenario: @j1.command-line @R658 no message has a value that the user wrote

- **WHEN** a secret is the value of an unknown option, of a flag, of a number, or an argument that no option takes
- **THEN** the message names the option or the place of the argument, and has no part of the secret

#### Scenario: @j1.command-line @R658 help comes at once, so it does not matter what follows it

- **WHEN** a wrong argument comes after `--help`, or before it
- **THEN** the first run shows the help, and the second one ends with 2

#### Scenario: @j1.command-line @R658 a wrong standard option shows the help of the selected command

- **WHEN** `build` is selected, and `--environment` has a wrong name or the profile options conflict
- **THEN** the help after the message is the one of `build`

#### Scenario: @j1.command-line @R658 nothing after two hyphens is an option

- **WHEN** `--` is the last argument, or an option comes after it
- **THEN** the first run goes on, and the second one ends with 2 and names the place of the argument

#### Scenario: @j1.command-line @R658 a record of wrong usage has the message

- **WHEN** a program writes JSON records to standard error, and an argument is wrong
- **THEN** standard error has one record, which has the message

#### Scenario: @j1.command-line @R658 an empty command uses the application name and rejects extra arguments (pinned test)

- **WHEN** a program with no options of its own gets the argument `extra`
- **THEN** the run ends with 2, and its help has the name of the program

#### Scenario: @j1.command-line @R658 help shows each name, the variable and the negation of an option

- **WHEN** a program has options with short names, variables and a negation
- **THEN** each line of the help has them

### Requirement: R659 A description that no user can write is refused

A program SHALL get an error before a run when two options that one command can read have the same name, when two subcommands at one place have the same name, or when an option has the name of help or version. The error SHALL have the command and the name. The type of a name SHALL refuse a text that no user can write.

#### Scenario: @j1.command-line @R659 a description with two options or commands of one name is refused

- **WHEN** two options have one long name, one short name or one negated name, also through a shared option
- **THEN** the description fails with the path of the command and the name

#### Scenario: @j1.command-line @R659 a name that no user can write is refused

- **WHEN** a short name is no ASCII letter or digit, a variable name has `=`, or a command name has an uppercase letter
- **THEN** the type refuses the text

## MODIFIED Requirements

### Requirement: R626 An option of the application sets a configuration value

An application SHALL be able to declare command line options that each set one configuration key. The value SHALL have the type that the option declares, and SHALL win over the files and the variables with the option as its source. An option without a value, a second use of an option with one value, or an option that is not declared SHALL be wrong usage. An option that the host reads itself SHALL NOT have a configuration key.

#### Scenario: @j1.select @R626 An option wins over the file and the environment

- **WHEN** the file, the variable and `--server-port 3` each set `server.port`, and the option reads a whole number
- **THEN** the key has the whole number 3 and the source `option --server-port`, and the other keys of the table stay

#### Scenario: @j1.retry @R626 Wrong use of an option

- **WHEN** a host gets `--log-level` with no value, two times or without a declaration
- **THEN** the run ends with usage status 2 and reads no file

#### Scenario: @j1.select @R626 A value that starts with a hyphen

- **WHEN** a host gets `--port=-1` or `--port -1`
- **THEN** the first one sets -1 and the second one is wrong usage

#### Scenario: @j1.enable @R626 Names that are not for the application

- **WHEN** an application declares a key for `config`, `help`, `profiles`, another name of a host option, or a name that is not lowercase words with single hyphens
- **THEN** the declaration fails with the name and the broken rule

#### Scenario: @j1.select @R626 An option cannot select a profile

- **WHEN** profiles are on and an option sets a key below `profiles`
- **THEN** the load fails and names the option

### Requirement: R642 Arguments are parsed before configuration

A configured host SHALL read its arguments before it loads a configuration. A wrong argument SHALL end the run with 2, with a message and the help on standard error. Help SHALL end it with 0 and its text on standard output. Both SHALL read no file, run no factory and run no hook. `--config <path>` SHALL give exactly that path to the discovery.

#### Scenario: @j1.host-inputs @R642 Unknown option

- **WHEN** the arguments contain `--no-such-option`
- **THEN** standard error starts with a message that names the option, and then has the help. The code is 2, and no load, factory or hook runs

#### Scenario: @j1.host-inputs @R642 Help in an embedded run

- **WHEN** the arguments contain `--help`
- **THEN** standard output starts with the usage, the outcome has no fault and the code 0, and no load, factory or hook runs

#### Scenario: @j1.host-inputs @R642 Explicit configuration file

- **WHEN** the arguments contain `--config ../configs/project.yaml`
- **THEN** the discovery gets that path as the explicit file

#### Scenario: @j1.host-inputs @R642 Empty environment value

- **WHEN** the arguments contain `--environment=`
- **THEN** the run ends with a usage error and the code 2, and no load, factory or hook runs
