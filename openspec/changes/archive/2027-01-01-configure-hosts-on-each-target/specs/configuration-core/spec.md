# Spec Delta

## ADDED Requirements

### Requirement: R627 Configuration files on each target

On the JVM, on Node.js and on Scala Native a program SHALL be able to load the TOML file of an application and the files of its environment and profiles from a given directory. The default file MAY be absent. A file that is missing, unreadable, malformed or of another format SHALL fail with its path and that problem. A file next to the primary one SHALL count only with its exact spelling.

#### Scenario: @j1.configure @R627 The default file and the variables

- **WHEN** `acme.toml` sets a text with characters outside ASCII, and a variable sets it too or not
- **THEN** the value of the variable wins, and without it the text of the file is complete

#### Scenario: @j1.configure @R627 An explicit path

- **WHEN** the path is relative with the separator of the platform, or absolute
- **THEN** the relative one starts at the given directory, and the two load the same file

#### Scenario: @j1.recover @R627 A file that cannot be used

- **WHEN** an explicit file is missing, or the file is malformed, has bytes that are not UTF-8, is a directory or has the name `acme.yaml`
- **THEN** the load fails with the path and `Missing`, `InvalidToml`, `Unreadable` or `UnsupportedFormat`

#### Scenario: @j1.configure @R627 The files of an environment and of profiles

- **WHEN** the run selects an environment and two profiles, and one profile has no file
- **THEN** the files merge in that order after the primary one, and the absent file is recorded as not found

#### Scenario: @j1.configure @R627 The spelling of a name

- **WHEN** the run selects the environment `prod` and the directory has `acme.Prod.toml`
- **THEN** the file is not read, also on a file system that ignores the case
