# Design

## LST-1. A rule error has its value

`LimitError` had four cases with no value, and one of them stood for two rules. Each case now has the value
that broke it, and a record limit above the queue limit has both. `SinkNameError` is a pair of the input and
a rule, because each rule has the same input.

**Rejected:** one error with a text. A program could not tell the rules apart.

## LST-2. One place for two destinations of one file set

`withFiles` compares the directory and the name of the ownership marker, which the stem and the format give.
That is the file that two writers would fight for. The reader of a configuration keeps its own check, because
its failure names two keys.

## LST-3. Destinations of a test

`Recorder` makes a destination that is healthy, stalls until the test frees it, or fails at a given write. The
tests say with it what happens, and no test sleeps. The clock of a session is the one of Kyo, so the time
limit of a close passes when the test moves that clock.

## LST-4. The compiler answers questions about modules

`typeChecks` shows that a name does not compile in the module. It sees the class path of the tests, which
is larger than the one of a program. So it can prove that the host is absent, and it says nothing about the
modules that the log brings. `PORTING.md` lists those.

## LST-5. Two scenarios that Scala does not meet in full

"A library imports only logging" asks for a log API with no configuration and no asynchronous dependency. The
module of Scala brings both. The local scenario states what is true, and the capability stays `partial` until
the owner decides.
