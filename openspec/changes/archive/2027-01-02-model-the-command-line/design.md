# Design

## CLM-1. An option is a case, and the case says how it is written

`CliOption` is `Flag`, `Count`, `Single` or `Repeated`. Each case fixes the type of the value, so a list option gives
a `Vector` and a count gives `Occurrences`, which is never below zero. The source has an argument and a separate mapping with an action, and a mapping whose
action does not match the argument fails in the run. Here the key is part of the option, so the two cannot differ.

**Rejected:** a builder with a method for each property. It can make an option that is a flag and has a default text.

## CLM-2. Who reads an option is part of its target

`Target.Program(name)` and `Target.Key(option, key, write)` are the two cases. A key needs an `OverrideOption`, and no
such name is an option of the host. So `--environment` can be an option of a program, but it can never set a key.

## CLM-3. The value is found with the option

`parsed.value(port)` has the type of `port`. No name is written two times, and no value is cast by a caller. `Found`
says whether the value came from an argument, a variable or a default. Only the first two are explicit.

**Rejected:** a map from names to texts, as in the source. A wrong name or type then shows in the run.

## CLM-4. The description is checked before a run

`CommandLine.of` fails when two options that one command can read have one name. The parser takes only a checked
description, so it has no case for a name with two meanings. An option has one place on each path, because its value is
found with it.

## CLM-5. A message has names and places, and no values

`UsageProblem` has a `Spelling`, a place or a rule. An unknown option is shown only when it has the shape of an option
name. Every other argument is shown by its place. The source repeats the argument, which can be a secret.

**Rejected:** the text of the argument parser of the source. It has the value of the user in four messages.

## CLM-6. The reader of a value and the writer of a key are two functions

A `Reader` makes the value of the program from a text. A `Setting` gives the value that a configuration has for such a
type. A key of a count or flag can have its own function, which gets the number or the boolean and can refuse it. The
source gives such a function the text `0`.

## CLM-7. Help ends the reading at once

An argument before `--help` that is wrong is still an error, and nothing after it is read. This is the rule of the
source. Before, the host read all arguments first, and `-h --help` was wrong usage.
