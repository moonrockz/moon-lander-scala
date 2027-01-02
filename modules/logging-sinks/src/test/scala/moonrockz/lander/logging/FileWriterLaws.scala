package moonrockz.lander.logging

import kyo.{Async, Clock, Kyo, <}
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.logging.MemoryKind.{Folder, Link, Regular}

/** Laws of the file writer on the in-memory file system. The expected files come from a model
  * written apart from the writer: a list of files with their texts, where a record goes to the file
  * that a search of the list finds. The model knows no plan, no listing and no step of the port.
  */
class FileWriterLaws extends PropertyTest[Async]:
  import FileWriterLaws.*
  import FileWriterParityTest.{clean, sink}
  import RollingParityTest.{at, keep}

  "R346 R347 a run with rolls, restarts and a clock that moves back writes the files of a model directory" -
    forAll(policyGen, keepGen, Gen.list(stepGen)) { (policy, kept, generated) =>
      holds(policy, kept, generated.take(24))
    }

  private def holds(policy: RollingPolicy, kept: Option[Int], steps: Seq[Step])(using
      AssertScope
  ): Unit < Async =
    val retention = kept.fold(Retention.KeepAll)(keep)
    val settings = sink(policy = policy, retention = retention)
    val model = Model(dated = dated(policy), limit = byteLimit(policy), keep = kept)
    locally {
      for
        fs <- MemoryFiles.init
        _ <- fs.add("/logs", Folder)
        _ <- Kyo.foreachDiscard(seeds)((entry, kind, text) => fs.add("/logs/" + entry, kind, text))
        start = Run(model, FileOutput(settings, fs.io), RollingLaws.firstDay, Vector.empty)
        end <- Kyo.foldLeft(steps.zipWithIndex)(start) { case (run, (step, index)) =>
          val today = run.day + step.days
          val text = record(index, step.size)
          // A restart closes the writer and makes a new one on the same directory.
          val writer: FileOutput[String] < Async =
            if step.restart then
              run.output.close.map { faults =>
                assert(faults.isEmpty, faults.toString)
                FileOutput(settings, fs.io)
              }
            else run.output
          for
            output <- writer
            before <- fs.state
            real <- Clock.now
            // The writer clock is at noon of the day `today`. An offset moves the clock with no
            // wait, where the time control of Kyo waits at each move.
            noon = at(today * 86400000L + 43200000L)
            written <- Clock.withTimeOffset(Clock.TimeOffset.between(real, noon))(
              output.write(text)
            )
            after <- fs.state
          yield
            assert(written == clean, s"$written at $step in $steps")
            val expected = (if step.restart then run.model.closed else run.model).write(today, text)
            val records = run.records :+ text
            val context = s"step $index of $steps with $policy and $kept"
            val owned = ownedFiles(settings.files, after)
            // The directory holds the files of the model, each with its whole text.
            assert(owned == expected.texts, s"$owned is not ${expected.texts} at $context")
            // An entry that the file set does not own keeps its kind and its text.
            seeds.foreach { (entry, kind, text) =>
              assert(after.entries.get("/logs/" + entry) == Some(MemoryEntry(kind, text)), context)
            }
            // No file is truncated: a file that stays keeps the text that it had.
            before.entries.foreach { (path, entry) =>
              after.entries.get(path).foreach { later =>
                assert(later.content.startsWith(entry.content), s"$path at $context")
              }
            }
            // Each record is whole in one file, or in no file after retention deleted its file.
            records.foreach { each =>
              val found = owned.values.map(occurrences(_, each)).sum
              assert(
                if kept.isEmpty then found == 1 else found <= 1,
                s"$found of $each at $context"
              )
            }
            // The records of a file are in the order of the writes, and each line is one record.
            owned.foreach { (file, content) =>
              val lines = content.split("\n", -1).toVector.dropRight(1).map(_ + "\n")
              assert(content.isEmpty || content.endsWith("\n"), s"$file at $context")
              assert(lines.forall(records.contains), s"$file holds a part of a record at $context")
              val order = lines.map(records.indexOf)
              assert(order == order.sorted, s"$file at $context")
              // A file holds a second record only while it stays within the limit.
              byteLimit(policy).foreach { max =>
                assert(lines.sizeIs <= 1 || content.length.toLong <= max, s"$file at $context")
              }
            }
            // The record of this step is in the directory, and the retention kept its count.
            assert(owned.values.exists(_.endsWith(text)), context)
            kept.foreach(count => assert(owned.sizeIs <= count, s"${owned.keys} at $context"))
            assert(legal(settings.files, after.calls.drop(before.calls.size)), context)
            Run(expected, output, today, records)
          end for
        }
        faults <- end.output.close
        names <- fs.names("/logs")
      yield
        assert(faults.isEmpty)
        // The close released the marker, and no other name appeared.
        assert(names.toSet == end.model.texts.keySet ++ seeds.map(_._1))
    }
  end holds
end FileWriterLaws

private object FileWriterLaws:
  /** One record of a run: its size, the days that the clock moves before it, and a restart of the
    * writer before it.
    */
  final case class Step(size: Int, days: Long, restart: Boolean)

  val stepGen: Gen[Step] =
    for
      size <- Gen.oneOf(6, 10, 20, 21, 40, 41, 60)
      days <- Gen.oneOf(0L, 0L, 0L, 0L, 1L, 1L, 2L, -1L, -3L)
      restart <- Gen.frequency(5 -> Gen.const(false), 1 -> Gen.const(true))
    yield Step(size, days, restart)

  val policyGen: Gen[RollingPolicy] = Gen.oneOf(
    RollingPolicy.Daily,
    RollingPolicy.Size(RollingParityTest.limit(20L)),
    RollingPolicy.Size(RollingParityTest.limit(41L)),
    RollingPolicy.DailyAndSize(RollingParityTest.limit(20L)),
    RollingPolicy.DailyAndSize(RollingParityTest.limit(60L))
  )

  /** No count for `KeepAll`, or the count of `KeepNewest`. */
  val keepGen: Gen[Option[Int]] = Gen.oneOf(None, Some(1), Some(2), Some(3))

  def dated(policy: RollingPolicy): Boolean = policy match
    case RollingPolicy.Size(_) => false
    case _ => true

  def byteLimit(policy: RollingPolicy): Option[Long] = policy match
    case RollingPolicy.Daily => None
    case RollingPolicy.Size(limit) => Some(limit.value)
    case RollingPolicy.DailyAndSize(limit) => Some(limit.value)

  /** Entries that the text file set `acme` does not own under any policy. */
  val seeds: Vector[(String, MemoryKind, String)] = Vector(
    ("acme-old.log", Regular, "keep\n"),
    ("acme.log.bak", Regular, "keep\n"),
    ("acmex-20261027.log", Regular, "another stem\n"),
    ("acme-20261027.jsonl", Regular, "{}\n"),
    ("acme_01.log", Regular, "two digits\n"),
    ("notes", Folder, ""),
    ("acme-20261027.log.link", Link, "")
  )

  /** The record with the number `index`: `size` ASCII characters with the line feed. */
  def record(index: Int, size: Int): String =
    val head = "r" + ("000" + index).takeRight(3)
    head + "." * (size - head.length - 1) + "\n"

  def occurrences(text: String, part: String): Int =
    Iterator.iterate(text.indexOf(part))(at => text.indexOf(part, at + 1)).takeWhile(_ >= 0).size

  /** The regular entries of `/logs` that `set` owns, with their texts. */
  def ownedFiles(set: FileSet, state: MemoryState): Map[String, String] =
    MemoryFiles
      .names(state, "/logs")
      .flatMap { entry =>
        val found = state.entries("/logs/" + entry)
        Option.when(found.kind == Regular && set.parseName(entry).isDefined)(entry -> found.content)
      }
      .toMap

  /** True when the steps of one write are in a legal order: the writer writes only to the file that
    * it opened last, deletes only owned files and never the file that takes the record, and deletes
    * only between an open and the write.
    */
  def legal(set: FileSet, calls: Vector[String]): Boolean =
    val written = calls.collect { case s"write $file" => file }
    val opened = calls.collect { case s"open $file" => file }
    val removed = calls.collect { case s"remove $file" => file }
    val lastOpen = calls.lastIndexWhere(_.startsWith("open "))
    written.sizeIs == 1 && calls.last == s"write ${written.head}" &&
    opened.lastOption.forall(_ == written.head) &&
    removed.forall(file => set.parseName(file).isDefined && file != written.head) &&
    calls.indices.forall(at => !calls(at).startsWith("remove ") || at > lastOpen) &&
    (removed.isEmpty || lastOpen >= 0)

  /** One file of the model: its day, its sequence number and its text. */
  final case class Kept(day: Option[Long], sequence: Int, content: String):
    def key: (Option[Long], Int) = (day, sequence)
    def name: String = RollingLaws.Stored(day, sequence, 0L).text

  /** The files of a directory and the file that the writer has open. A record goes to the file that
    * a search of the list finds, and an open keeps the newest files.
    */
  final case class Model(
      dated: Boolean,
      limit: Option[Long],
      keep: Option[Int],
      files: Vector[Kept] = Vector.empty,
      open: Option[(Option[Long], Int)] = None
  ):
    def closed: Model = copy(open = None)

    def texts: Map[String, String] = files.map(file => file.name -> file.content).toMap

    private def fits(file: Kept, record: String): Boolean =
      file.content.isEmpty || limit.forall(max => file.content.length + record.length <= max)

    /** Write `record` at the day `today`. */
    def write(today: Long, record: String): Model =
      val active = open.flatMap(key => files.find(_.key == key))
      // The writer stays in the day of its open file until a later day comes.
      val stays = active.exists(file => file.day.forall(_ >= today))
      val period = if !dated then None else if stays then active.flatMap(_.day) else Some(today)
      val newest =
        if stays then active else files.filter(_.day == period).sortBy(_.sequence).lastOption
      val target = newest match
        case None => Kept(period, 0, "")
        case Some(file) if fits(file, record) => file
        case Some(file) => Kept(period, file.sequence + 1, "")
      val others = files.filterNot(_.key == target.key)
      // An open keeps the file that it opened and the newest other files.
      val survivors =
        if open.contains(target.key) then others
        else keep.fold(others)(count => others.sortBy(_.key).takeRight(count - 1))
      copy(
        files = survivors :+ target.copy(content = target.content + record),
        open = Some(target.key)
      )
    end write
  end Model

  /** The state of a generated run: the model, the writer, the day of the clock and the records. */
  final case class Run(
      model: Model,
      output: FileOutput[String],
      day: Long,
      records: Vector[String]
  )
end FileWriterLaws
