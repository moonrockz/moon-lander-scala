# Design

## PRG-1. One program and three targets

`LogPrograms` is portable. Each target gives it a `Machine` with its console and its files. The
arguments are an `enum Program`, so the test and the program use one type for them, and a law of
the arguments runs on each target.

## PRG-2. The tests run on the JVM

Kyo 1.0.0-RC7 has no process API that runs on each target. The tests start each program from a JVM.
One project for each linked target depends on its linked program, so a run of the JVM tests links
nothing.

## PRG-3. Two locks on Linux

A `flock` and a record lock do not see each other on Linux. `FileChannel.tryLock` takes a record lock.
The Scala Native adapter now takes the two: `flock`, which also stops a program that uses only that call,
and `F_OFD_SETLK` with a write lock over the whole file. A record lock of an open file belongs
to that file and not to the process, so a second writer in the process is refused too, and the
close of another file with the same inode does not end it.

**Rejected:** the plain `F_SETLK`. A process loses it when it closes any descriptor of the
file, such as the one of a second session that was refused. Then a JVM writer gets the file set. A
process test shows this.

**Rejected:** only the record lock. An older Scala Native program takes only a `flock`.

## PRG-4. The burst waits for no clock

The pinned program depends on the speed of its writer for the count of dropped events. The Scala
program holds the console during the burst, so 64 of 500 events find room in the queue each time.
