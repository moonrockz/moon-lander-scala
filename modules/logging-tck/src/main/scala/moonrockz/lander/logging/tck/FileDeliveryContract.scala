package moonrockz.lander.logging.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.logging.*
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.config.{MixedConfig, RawLayer}

/** The rolling file scenarios that a real file system can show, through a session and the file
  * writer on a file system adapter.
  *
  * The group R336 has the leaves of the pinned acceptance program `object_properties` of
  * `moonrockz/moon-lander` and the pinned file rows of `object-json-properties`. The group R353 has
  * leaves for the pinned written-file scenarios listed in PORTING.md, and one for the Scala rule
  * about a JSON Lines file with a broken last line.
  *
  * Supply the adapter, its ownership rule and a second way to the same directories (`RealFiles`).
  * Each leaf sets the clock to 2026-10-27T14:23:07.024Z with `Clock.withTimeControl`, writes only
  * through `Session` and `FileOutput.destination`, and reads the directory only through the second
  * way. Each JSON record is decoded with `ujson`, which shares no code with the formatter. The two
  * ownership rules have the same number of leaves. One leaf has a name and a body for each rule.
  */
abstract class FileDeliveryContract[P] extends Test[Async] with RealFiles[P]:
  import FileDeliveryContract.*

  private def set(
      directory: P,
      stem: String,
      format: FileFormat,
      policy: RollingPolicy,
      retention: Retention = Retention.KeepAll,
      properties: JsonProperties = JsonProperties.OrderedArray
  ): FileSettings[P] =
    FileSettings(
      SinkName.file(sinkName(stem)),
      directory,
      FileSet(stemOf(stem), format, policy),
      retention,
      properties,
      false
    )

  /** A new session on a new writer for each file set. */
  private def open(
      files: Vector[FileSettings[P]],
      rules: FilterRules = FilterRules()
  ): Session < (Scope & Sync) =
    Session.open(files.map(file => FileOutput.destination(file, fileIo)), rules)

  /** Open a session on the file sets, write, and close. */
  private def session(files: Vector[FileSettings[P]], rules: FilterRules = FilterRules())(
      write: Session => Any < Async
  ): LogClose < (Async & Scope) =
    for
      opened <- open(files, rules)
      _ <- write(opened).unit
      closed <- opened.closeSnapshot
    yield closed

  /** The close of a session that took two events and whose only file set could not open.
    *
    * The first event is always accepted. The writer runs at the same time as the second event, so
    * the file set can fail before that event or after it. An event that comes after the failure has
    * no destination and is not accepted. Each accepted event is lost.
    */
  private def assertRefused(closed: LogClose, stem: String)(using AssertScope): Unit =
    closed match
      case LogClose.Acknowledged(delivery, counts) =>
        val target = fileSink(stem)
        assert(delivery.accepted == 1L || delivery.accepted == 2L, delivery.toString)
        assert(delivery.failures == Vector(SinkFailure(target, Operation.Write)))
        assert(delivery.undelivered == Map(target -> delivery.accepted), delivery.toString)
        assert(counts == Map(target -> SinkCounts(0, delivery.accepted, 0)), counts.toString)
      case other => fail(s"expected an acknowledged close, got $other")

  /** The entries of `directory` whose name starts with `prefix` and ends with `suffix`, in the
    * order of their names, with the text of each one.
    */
  private def files(directory: P, prefix: String, suffix: String): Vector[(String, String)] <
    Async =
    names(directory).map { found =>
      Kyo
        .foreach(
          found.getOrElse(Vector.empty).filter(n => n.startsWith(prefix) && n.endsWith(suffix))
        )(name => read(directory, name).map(text => name -> text.getOrElse("")))
        .map(_.toVector)
    }

  /** Each line of the JSON Lines files of one set, decoded, in the order of the file names: the
    * order of the writes.
    */
  private def records(directory: P, prefix: String): Vector[ujson.Value] < Async =
    files(directory, prefix, ".jsonl").map(_.flatMap((_, text) => decoded(text)))

  /** The entries of `directory` with the text of each regular file, without the marker `lock`. */
  private def texts(directory: P, lock: String): Map[String, Option[String]] < Async =
    names(directory).map { found =>
      Kyo
        .foreach(found.getOrElse(Vector.empty).filter(_ != lock))(name =>
          read(directory, name).map(name -> _)
        )
        .map(_.toMap)
    }

  /** The entries of a directory in which no writer is active: the files, and the marker `lock` when
    * the marker stays after a release.
    */
  private def atRest(lock: String, entries: String*): Option[Vector[String]] =
    val kept = if ownership == OwnershipRule.Lock then entries :+ lock else entries
    Some(kept.toVector.sorted)

  /** The two file sets of the pinned program: size rolling at 1 byte, and all files kept. */
  private def pinnedSets(directory: P): Vector[FileSettings[P]] =
    Vector(
      set(directory, "array", FileFormat.JsonLines, RollingPolicy.Size(limit(1L))),
      set(
        directory,
        "named",
        FileFormat.JsonLines,
        RollingPolicy.Size(limit(1L)),
        properties = JsonProperties.NamedObject
      )
    )

  /** The pinned program `object_properties`: four events with a drain after the second. */
  private def pinnedProgram(directory: P): LogClose < (Async & Scope) =
    session(pinnedSets(directory)) { opened =>
      val logger = opened.logger
      for
        _ <- logger.info(
          "{path} {array} {object} {nothing} {flag} {number}",
          Arg("/repo/morphir.toml"),
          json(Vector[Option[Int | FlagValue]](Some(1), None, Some(FlagValue(true)))),
          json(ItemsValue(Vector(false, 2))),
          nothing,
          Arg(true),
          Arg(2.5)
        )
        _ <- logger.info(
          "{path} {level} {path} {command} {path} {level} {duplicateProperties} {properties}",
          nothing,
          Arg("event"),
          oneAndNull,
          Arg("project.list"),
          json(NestedValue(Vector(true, 2))),
          Arg(false),
          Arg("inside"),
          Arg("safe")
        )
        _ <- opened.drain
        _ <- logger.info("{value} {value} {text}", Arg(1), nothing, Arg(awkward))
        _ <- logger.info("empty")
      yield ()
      end for
    }

  "R336 Public rolling sink selection" - {
    "Object records across file rolls" in timed { _ =>
      for
        root <- emptyDirectory
        closed <- pinnedProgram(root)
        named <- files(root, "named", ".jsonl")
        legacy <- files(root, "array", ".jsonl")
      yield
        closed match
          case LogClose.Acknowledged(delivery, counts) =>
            assert(delivery.accepted == 4L && delivery.successful, delivery.toString)
            assert(delivery.totalDropped == 0L)
            assert(
              counts.map((name, count) => name.value -> count) == Map(
                "file.array" -> SinkCounts(4, 0, 0),
                "file.named" -> SinkCounts(4, 0, 0)
              )
            )
          case other => fail(s"expected an acknowledged close, got $other")
        // Each record rolls the file, and each file holds one whole record with its line feed.
        Vector(named, legacy).foreach { written =>
          assert(written.size == 4, written.map(_._1).mkString(","))
          written.foreach((name, text) =>
            assert(text.count(_ == '\n') == 1 && text.endsWith("\n"), name)
          )
        }
        assert(
          named.map(_._1) ==
            Vector("named.jsonl", "named_001.jsonl", "named_002.jsonl", "named_003.jsonl")
        )
        val namedRecords = named.flatMap((_, text) => decoded(text))
        val legacyRecords = legacy.flatMap((_, text) => decoded(text))
        assert(namedRecords.size == 4 && legacyRecords.size == 4)
        namedRecords.zipWithIndex.foreach { (record, index) =>
          assert(record("schemaVersion") == ujson.Num(2), s"record $index")
          assert(record("level") == ujson.Str("Information"), s"record $index")
          assert(record("properties") == ujson.read(pinnedProperties(index)), s"record $index")
          assert(
            record.obj.get("duplicateProperties") == pinnedHistory(index).map(ujson.read(_)),
            s"record $index"
          )
        }
        legacyRecords.zipWithIndex.foreach { (record, index) =>
          assert(record("schemaVersion") == ujson.Num(1), s"record $index")
          assert(!record.obj.contains("duplicateProperties"), s"record $index")
          assert(record("properties").arr.size == Vector(6, 8, 3, 0)(index), s"record $index")
        }
    }

    "Named record of the second pinned event (pinned test)" in timed { _ =>
      for
        root <- emptyDirectory
        _ <- pinnedProgram(root)
        named <- records(root, "named")
      yield
        assert(named.size == 4)
        val second = named(1)
        assert(
          second("properties") == ujson.read(
            """{"path":{"nested":[true,2]},"level":false,"command":"project.list",""" +
              """"duplicateProperties":"inside","properties":"safe"}"""
          )
        )
        assert(
          second("duplicateProperties") == ujson.read(
            """{"path":[null,[1,null],{"nested":[true,2]}],"level":["event",false]}"""
          )
        )
        assert(
          second("properties").obj.keys.toVector ==
            Vector("path", "level", "command", "duplicateProperties", "properties")
        )
    }

    "A restart keeps the policy (pinned test)" in timed { _ =>
      for
        root <- emptyDirectory
        first <- pinnedProgram(root)
        second <- pinnedProgram(root)
        named <- records(root, "named")
        legacy <- records(root, "array")
      yield
        assert(first.successful && second.successful)
        assert(named.size == 8 && legacy.size == 8)
        named.zipWithIndex.foreach { (record, index) =>
          assert(record("schemaVersion") == ujson.Num(2), s"record $index")
          assert(record("properties") == ujson.read(pinnedProperties(index % 4)), s"record $index")
          assert(
            record.obj.get("duplicateProperties") == pinnedHistory(index % 4).map(ujson.read(_)),
            s"record $index"
          )
        }
        assert(legacy.forall(_("schemaVersion") == ujson.Num(1)))
    }

    "Ordered array of the second pinned event (pinned test)" in timed { _ =>
      for
        root <- emptyDirectory
        _ <- pinnedProgram(root)
        legacy <- records(root, "array")
      yield
        assert(legacy.size == 4)
        assert(
          legacy(1)("properties") == ujson.read(
            """[{"name":"path","value":null},{"name":"level","value":"event"},""" +
              """{"name":"path","value":[1,null]},{"name":"command","value":"project.list"},""" +
              """{"name":"path","value":{"nested":[true,2]}},{"name":"level","value":false},""" +
              """{"name":"duplicateProperties","value":"inside"},{"name":"properties","value":"safe"}]"""
          )
        )
    }

    "File sinks include context in both schemas (pinned test)" in timed { _ =>
      for
        root <- emptyDirectory
        closed <- session(
          Vector(
            set(root, "jsonone", FileFormat.JsonLines, RollingPolicy.Daily),
            set(
              root,
              "jsontwo",
              FileFormat.JsonLines,
              RollingPolicy.Daily,
              properties = JsonProperties.NamedObject
            )
          )
        ) { opened =>
          opened.logger
            .withProperty("Target", "native")
            .withProperty("RequestId", "req-7")
            .info("Built {Target}", Arg("wasm"))
        }
        v1 <- read(root, "jsonone-20261027.jsonl")
        v2 <- read(root, "jsontwo-20261027.jsonl")
      yield
        assert(accepted(closed) == 1L && closed.successful)
        val one = v1.getOrElse(fail("no jsonone file"))
        val two = v2.getOrElse(fail("no jsontwo file"))
        val oneRecord = decoded(one)
        val twoRecord = decoded(two)
        assert(oneRecord.size == 1 && twoRecord.size == 1)
        assert(oneRecord.head("schemaVersion") == ujson.Num(1))
        assert(twoRecord.head("schemaVersion") == ujson.Num(2))
        assert(
          one.contains(
            """"properties":[{"name":"Target","value":"native"},""" +
              """{"name":"RequestId","value":"req-7"},{"name":"Target","value":"wasm"}]"""
          ),
          one
        )
        assert(two.contains(""""Target":"wasm""""), two)
        assert(two.contains(""""RequestId":"req-7""""), two)
        assert(two.contains(""""duplicateProperties":{"Target":["native","wasm"]}"""), two)
    }

    "Context enrichment reaches a JSONL v2 file (pinned test)" in timed { _ =>
      for
        root <- emptyDirectory
        closed <- session(
          Vector(
            set(
              root,
              "jsonctx",
              FileFormat.JsonLines,
              RollingPolicy.Daily,
              properties = JsonProperties.NamedObject
            )
          )
        ) { opened =>
          opened.logger
            .withProperty("Target", "native")
            .withProperty("RequestId", "req-99")
            .info("Built {Target}", Arg("wasm"))
        }
        written <- records(root, "jsonctx-")
      yield
        assert(closed.successful && written.size == 1)
        val record = written.head
        assert(record("schemaVersion") == ujson.Num(2))
        assert(record("message") == ujson.Str("Built wasm"))
        assert(record("properties") == ujson.read("""{"Target":"wasm","RequestId":"req-99"}"""))
        assert(record("duplicateProperties") == ujson.read("""{"Target":["native","wasm"]}"""))
    }

    "A configured file drains JSONL v2 records (pinned test)" in timed { _ =>
      // The file of the pinned host program, in the directory `logs`. Upstream sets the level
      // with `--log-level`, which belongs to `host-lifecycle`. Here a later environment layer sets it.
      val toml = """[logging]
                   |level = "Warning"
                   |include_context = true
                   |
                   |[logging.console]
                   |color = "never"
                   |
                   |[logging.files.main]
                   |directory = "logs"
                   |format = "jsonl"
                   |json_properties = "named_object"
                   |rolling = "daily"
                   |""".stripMargin
      def configured(root: P, env: Map[String, String]): LoggingSettings[P] =
        val config = MixedConfig
          .load(Vector(RawLayer("acme.toml", toml)), envPrefix = Some("ACME"), env = env)
          .getOrElse(fail("TOML did not load"))
        val base = AbsolutePath.parse(fileIo.path(root)).getOrElse(fail("no absolute fixture path"))
        LoggingSettings
          .bind(config.root.section(LoggingSettings.defaultPath), base) { directory =>
            Option.when(directory.value == s"${base.value}/logs")(child(root, "logs"))
          }
          .getOrElse(fail("TOML did not bind"))
      def configuredSession(root: P, env: Map[String, String]): LogClose < (Async & Scope) =
        val bound = configured(root, env)
        for
          opened <- Session.open(
            bound.files.map(file => FileOutput.destination(file, fileIo)),
            bound.rules,
            bound.limits
          )
          _ <- write(opened)
          closed <- opened.closeSnapshot
        yield closed
      def write(opened: Session) = opened.logger
        .category("morphir.build")
        .withProperty("RunId", "cfg-1")
        .debug("CLI override enabled debug")
      for
        quiet <- emptyDirectory
        root <- emptyDirectory
        unchanged <- configuredSession(quiet, Map.empty)
        closed <- configuredSession(root, Map("ACME_LOGGING__LEVEL" -> "Debug"))
        skipped <- names(child(quiet, "logs"))
        written <- records(child(root, "logs"), "main-")
      yield
        // At the level `Warning` the debug event reaches no destination, and no directory is made.
        assert(accepted(unchanged) == 0L && skipped.isEmpty)
        assert(accepted(closed) == 1L && closed.successful && written.size == 1)
        val record = written.head
        assert(record("schemaVersion") == ujson.Num(2))
        assert(record("level") == ujson.Str("Debug"))
        assert(record("category") == ujson.Str("morphir.build"))
        assert(record("message") == ujson.Str("CLI override enabled debug"))
        assert(record("properties") == ujson.read("""{"RunId":"cfg-1"}"""))
        assert(!record.obj.contains("duplicateProperties"))
      end for
    }

    "The policy does not change file names, ownership or retention (Scala only)" in timed { _ =>
      def two(root: P, stem: String, properties: JsonProperties) =
        set(
          root,
          stem,
          FileFormat.JsonLines,
          RollingPolicy.Size(limit(1L)),
          Retention.KeepNewest(fileCount(2)),
          properties
        )
      for
        root <- emptyDirectory
        closed <- session(
          Vector(
            two(root, "array", JsonProperties.OrderedArray),
            two(root, "named", JsonProperties.NamedObject)
          )
        ) { opened =>
          for
            _ <- opened.logger.info("one")
            _ <- opened.logger.info("two")
            _ <- opened.logger.info("three")
            _ <- opened.logger.info("four")
          yield ()
        }
        all <- names(root)
        named <- records(root, "named")
        legacy <- records(root, "array")
      yield
        assert(closed.successful)
        // The same names after the stem: the two newest record files, and the marker where the
        // marker stays after the release.
        assert(
          all == Some(
            (atRest("array.jsonl.lock", "array_002.jsonl", "array_003.jsonl").toVector.flatten ++
              atRest(
                "named.jsonl.lock",
                "named_002.jsonl",
                "named_003.jsonl"
              ).toVector.flatten).sorted
          ),
          all.toString
        )
        assert(named.size == 2 && legacy.size == 2)
        assert(named.map(_("message").str) == Vector("three", "four"))
        assert(legacy.map(_("message").str) == Vector("three", "four"))
        assert(named.forall(_("schemaVersion") == ujson.Num(2)))
        assert(legacy.forall(_("schemaVersion") == ujson.Num(1)))
      end for
    }
  }

  "R353 Rolling file scenarios on a real directory" - {
    "One day has several size rolls, and the first event of the next day opens the file of that day" in timed {
      time =>
        // A record of this leaf has about 220 bytes, so a file holds three of them.
        val bytes = 700L
        def acme(root: P) =
          set(
            root,
            "acme",
            FileFormat.JsonLines,
            RollingPolicy.DailyAndSize(limit(bytes)),
            properties = JsonProperties.NamedObject
          )
        for
          root <- emptyDirectory
          opened <- open(Vector(acme(root)))
          _ <- Kyo.foreachDiscard(0 until 7)(index =>
            opened.logger.withProperty("Index", index).info("record {Number}", Arg(index))
          )
          // The file of a record comes from the writer clock, so the records of the first day are
          // written before the clock moves.
          _ <- opened.drain
          _ <- time.set(nextDay)
          _ <- opened.logger.withProperty("Index", 7).info("record {Number}", Arg(7))
          _ <- opened.logger.withProperty("Index", 8).info("record {Number}", Arg(8))
          closed <- opened.closeSnapshot
          first <- files(root, "acme-20261027", ".jsonl")
          second <- files(root, "acme-20261028", ".jsonl")
          all <- names(root)
        yield
          assert(closed.successful && accepted(closed) == 9L)
          // The files of the first day have the sequence numbers in order, with no gap.
          assert(first.size >= 2, first.map(_._1).mkString(","))
          assert(
            first.map(_._1) == first.indices.toVector.map(index =>
              if index == 0 then "acme-20261027.jsonl" else f"acme-20261027_$index%03d.jsonl"
            )
          )
          assert(second.map(_._1) == Vector("acme-20261028.jsonl"))
          assert(
            all == atRest("acme.jsonl.lock", (first ++ second).map(_._1)*),
            all.toString
          )
          // Each file holds whole records, and no file with two records is over the limit.
          val sizes = first.map((_, text) => text.split("\n", -1).toVector.init.map(size))
          (first ++ second).foreach((name, text) => assert(text.endsWith("\n"), name))
          sizes.foreach(lines => assert(lines.size == 1 || lines.sum <= bytes, lines.toString))
          assert(sizes.exists(_.size >= 2), sizes.toString)
          // A file rolls only when the next record does not fit.
          sizes.zip(sizes.drop(1)).foreach((held, next) => assert(held.sum + next.head > bytes))
          // The records are in the order of the writes, in the named form.
          val read = (first ++ second).flatMap((_, text) => decoded(text))
          assert(read.size == 9)
          assert(read.map(_("properties")("Number").num.toInt) == (0 until 9).toVector)
          assert(read.map(_("properties")("Index").num.toInt) == (0 until 9).toVector)
          assert(read.forall(_("schemaVersion") == ujson.Num(2)))
          val nextRecords = decoded(second.head._2)
          assert(nextRecords.size == 2)
          assert(nextRecords.map(_("message").str) == Vector("record 7", "record 8"))
        end for
    }

    "A backward clock does not reopen an older period" in timed { time =>
      for
        root <- emptyDirectory
        opened <- open(Vector(set(root, "acme", FileFormat.Text, RollingPolicy.Daily)))
        _ <- time.set(nextDay)
        _ <- opened.logger.info("day 28")
        _ <- opened.drain
        _ <- time.set(fixture)
        _ <- opened.logger.info("back on day 27")
        closed <- opened.closeSnapshot
        all <- names(root)
        text <- read(root, "acme-20261028.log")
      yield
        assert(closed.successful)
        assert(all == atRest("acme.log.lock", "acme-20261028.log"), all.toString)
        // The record keeps the time that the session captured, and goes to the file of day 28.
        assert(
          text == Some(
            "2026-10-28T00:00:00.000Z [INF] day 28\n" +
              "2026-10-27T14:23:07.024Z [INF] back on day 27\n"
          ),
          text.toString
        )
    }

    "Record larger than the file limit" in timed { _ =>
      for
        root <- emptyDirectory
        closed <- session(
          Vector(set(root, "acme", FileFormat.Text, RollingPolicy.Size(limit(16L))))
        ) { opened =>
          opened.logger.info("larger than the limit").andThen(opened.logger.info("next"))
        }
        end <- texts(root, "acme.log.lock")
      yield
        assert(closed.successful)
        // The empty file takes the whole record, and the next record rolls away from it.
        assert(
          end == Map(
            "acme.log" -> Some(line("larger than the limit")),
            "acme_001.log" -> Some(line("next"))
          ),
          end.toString
        )
    }

    "No event means no file output" in timed { _ =>
      for
        root <- emptyDirectory
        logs = child(child(root, "var"), "logs")
        closed <- session(Vector(set(logs, "acme", FileFormat.Text, RollingPolicy.Daily)))(_ => ())
        made <- names(logs)
        top <- names(root)
      yield
        assert(closed.successful && accepted(closed) == 0L)
        assert(made.isEmpty && top == Some(Vector.empty), s"$made $top")
    }

    "Concurrent owner: a second session fails, removes no marker and changes no file" in timed {
      _ =>
        def acme(root: P) = Vector(set(root, "acme", FileFormat.Text, RollingPolicy.Daily))
        for
          root <- emptyDirectory
          first <- open(acme(root))
          _ <- first.logger.info("first")
          _ <- first.drain
          second <- session(acme(root)) { opened =>
            opened.logger.info("second").andThen(opened.logger.info("again"))
          }
          held <- names(root)
          during <- read(root, "acme-20261027.log")
          _ <- first.logger.info("more")
          closed <- first.closeSnapshot
          released <- names(root)
          third <- session(acme(root))(_.logger.info("third"))
          last <- names(root)
          end <- read(root, "acme-20261027.log")
        yield
          assertRefused(second, "acme")
          // The refused session left the marker and the file of the first one.
          assert(held == Some(Vector("acme-20261027.log", "acme.log.lock")), held.toString)
          assert(during == Some(line("first")))
          assert(closed.successful && third.successful)
          assert(released == atRest("acme.log.lock", "acme-20261027.log") && last == released)
          assert(end == Some(line("first") + line("more") + line("third")))
        end for
    }

    ownership match
      case OwnershipRule.Lock =>
        "A file without a lock: a marker with no owner does not stop the session" in timed { _ =>
          for
            root <- emptyDirectory
            _ <- putFile(root, "acme.log.lock", "left by a crash")
            _ <- putFile(root, "acme-20261027.log", "old\n")
            closed <- session(Vector(set(root, "acme", FileFormat.Text, RollingPolicy.Daily)))(
              _.logger.info("after the crash")
            )
            all <- names(root)
            text <- read(root, "acme-20261027.log")
          yield
            assert(closed.successful && accepted(closed) == 1L)
            assert(all == Some(Vector("acme-20261027.log", "acme.log.lock")))
            assert(text == Some("old\n" + line("after the crash")))
        }
      case OwnershipRule.Marker =>
        "A stale ownership marker stops the session, and the marker and the files stay" in timed {
          _ =>
            for
              root <- emptyDirectory
              _ <- putFile(root, "acme.log.lock", "left by a crash")
              _ <- putFile(root, "acme-20261027.log", "old\n")
              closed <- session(Vector(set(root, "acme", FileFormat.Text, RollingPolicy.Daily))) {
                opened =>
                  opened.logger.info("after the crash").andThen(opened.logger.info("again"))
              }
              all <- names(root)
              text <- read(root, "acme-20261027.log")
              left <- read(root, "acme.log.lock")
            yield
              assertRefused(closed, "acme")
              assert(all == Some(Vector("acme-20261027.log", "acme.log.lock")))
              assert(text == Some("old\n") && left == Some("left by a crash"))
        }
    end match

    "Restart after a clean close continues the newest file and truncates nothing" in timed { _ =>
      // A line with a word of three letters has 35 bytes, so the limit holds two lines.
      def acme(root: P) = Vector(set(root, "acme", FileFormat.Text, RollingPolicy.Size(limit(80L))))
      for
        root <- emptyDirectory
        first <- session(acme(root)) { opened =>
          for
            _ <- opened.logger.info("one")
            _ <- opened.logger.info("two")
            _ <- opened.logger.info("three")
          yield ()
        }
        between <- texts(root, "acme.log.lock")
        second <- session(acme(root)) { opened =>
          opened.logger.info("four").andThen(opened.logger.info("five"))
        }
        end <- texts(root, "acme.log.lock")
      yield
        assert(first.successful && second.successful)
        assert(
          between == Map(
            "acme.log" -> Some(line("one") + line("two")),
            "acme_001.log" -> Some(line("three"))
          ),
          between.toString
        )
        // The new writer continues the newest file while the record fits, and then it rolls.
        assert(
          end == Map(
            "acme.log" -> Some(line("one") + line("two")),
            "acme_001.log" -> Some(line("three") + line("four")),
            "acme_002.log" -> Some(line("five"))
          ),
          end.toString
        )
      end for
    }

    "Another file resembles a log: retention deletes only old regular files of the set" in timed {
      _ =>
        for
          root <- emptyDirectory
          _ <- putFile(root, "acme.log", "old0\n")
          _ <- putDirectory(root, "acme_001.log")
          _ <- putFile(root, "acme_002.log", "old2\n")
          _ <- putFile(root, "acme_003.log", "old3\n")
          _ <- putFile(root, "acme-old.log", "keep\n")
          _ <- putFile(root, "acme.log.bak", "keep\n")
          _ <- putFile(root, "acme_04.log", "keep\n")
          _ <- putFile(root, "other.log", "keep\n")
          _ <- putDirectory(root, "notes")
          closed <- session(
            Vector(
              set(
                root,
                "acme",
                FileFormat.Text,
                RollingPolicy.Size(limit(4L)),
                Retention.KeepNewest(fileCount(2))
              )
            )
          )(_.logger.info("new"))
          end <- texts(root, "acme.log.lock")
        yield
          assert(closed.successful)
          // The open file and the newest other file stay. The directory with an owned name stays.
          assert(
            end == Map(
              "acme_001.log" -> None,
              "acme_003.log" -> Some("old3\n"),
              "acme_004.log" -> Some(line("new")),
              "acme-old.log" -> Some("keep\n"),
              "acme.log.bak" -> Some("keep\n"),
              "acme_04.log" -> Some("keep\n"),
              "other.log" -> Some("keep\n"),
              "notes" -> None
            ),
            end.toString
          )
    }

    "A new roll cannot open: the write fails, and retention deletes nothing" in timed { _ =>
      for
        root <- emptyDirectory
        opened <- open(
          Vector(
            set(
              root,
              "acme",
              FileFormat.Text,
              RollingPolicy.Size(limit(4L)),
              Retention.KeepNewest(fileCount(1))
            )
          )
        )
        _ <- opened.logger.info("kept")
        _ <- opened.drain
        // A directory takes the next name after the first open, so no listing shows it.
        _ <- putDirectory(root, "acme_001.log")
        _ <- opened.logger.info("lost")
        closed <- opened.closeSnapshot
        end <- texts(root, "acme.log.lock")
      yield
        closed match
          case LogClose.Acknowledged(delivery, counts) =>
            assert(delivery.failures == Vector(SinkFailure(fileSink("acme"), Operation.Write)))
            assert(
              counts.map((name, count) => name.value -> count) ==
                Map("file.acme" -> SinkCounts(1, 1, 0))
            )
          case other => fail(s"expected an acknowledged close, got $other")
        assert(
          end == Map("acme.log" -> Some(line("kept")), "acme_001.log" -> None),
          end.toString
        )
    }

    "A truncated JSON Lines tail is not continued (Scala only)" in timed { _ =>
      for
        root <- emptyDirectory
        _ <- putFile(root, "audit.jsonl", "{\"schema")
        closed <- session(
          Vector(set(root, "audit", FileFormat.JsonLines, RollingPolicy.Size(limit(4096L))))
        )(_.logger.info("resumed"))
        broken <- read(root, "audit.jsonl")
        next <- read(root, "audit_001.jsonl")
        all <- names(root)
      yield
        assert(closed.successful)
        assert(broken == Some("{\"schema"))
        val written = next.getOrElse(fail("no next file"))
        val recovered = decoded(written)
        assert(recovered.size == 1)
        assert(written.endsWith("\n") && recovered.map(_("message").str) == Vector("resumed"))
        assert(all == atRest("audit.jsonl.lock", "audit.jsonl", "audit_001.jsonl"), all.toString)
    }
  }
end FileDeliveryContract

// The fixture classes are at the top level, so that the schema of a class does not wait for the
// contract object.
/** `{ "nested": [true, 2] }` of the pinned program. */
final private case class NestedValue(nested: Vector[Boolean | Int]) derives Schema

/** `{ "nested": true }` of the pinned program. */
final private case class FlagValue(nested: Boolean) derives Schema

/** `{ "items": [false, 2] }` of the pinned program. */
final private case class ItemsValue(items: Vector[Boolean | Int]) derives Schema

object FileDeliveryContract:
  /** The time of the pinned tests: 2026-10-27T14:23:07.024Z. */
  private val fixture: Instant =
    Instant.parse("2026-10-27T14:23:07.024Z").getOrElse(sys.error("the fixture time"))

  /** The start of the next UTC day. */
  private val nextDay: Instant =
    Instant.parse("2026-10-28T00:00:00Z").getOrElse(sys.error("the next day"))

  /** Run a leaf with the clock at the fixture time, and end its scope. */
  private def timed[A](body: Clock.TimeControl => A < (Async & Scope)): A < Async =
    Clock.withTimeControl(time => Scope.run(time.set(fixture).andThen(body(time))))

  /** The text line of an information event at the fixture time. */
  private def line(text: String): String = s"2026-10-27T14:23:07.024Z [INF] $text\n"

  private def sinkName(text: String): SinkName =
    SinkName.parse(text).getOrElse(sys.error(s"not a sink name: $text"))

  private def fileSink(stem: String): SinkName = SinkName.file(sinkName(stem))

  private def stemOf(text: String): Stem =
    Stem.parse(text).getOrElse(sys.error(s"not a stem: $text"))

  private def limit(bytes: Long): FileByteLimit =
    FileByteLimit.bytes(bytes).getOrElse(sys.error(s"not a file byte limit: $bytes"))

  private def fileCount(files: Int): RetainedFileCount =
    RetainedFileCount.count(files).getOrElse(sys.error(s"not a file count: $files"))

  private def accepted(closed: LogClose): Long = closed match
    case LogClose.Acknowledged(delivery, _) => delivery.accepted
    case other => sys.error(s"expected an acknowledged close, got $other")

  /** Each line of a JSON Lines text, decoded. */
  private def decoded(text: String): Vector[ujson.Value] =
    text.split("\n", -1).toVector.filter(_.nonEmpty).map(ujson.read(_))

  /** The count of UTF-8 bytes of a line with its line feed. */
  private def size(line: String): Long = ByteCount.ofText(line + "\n").value

  private def json[A: Schema](value: A): Arg = Arg(LogValue.encode(value))

  /** `Json::null()`. */
  private val nothing: Arg = Arg(LogValue.empty)

  /** `[1, Json::null()]`. */
  private val oneAndNull: Arg = json(Vector[Option[Int]](Some(1), None))

  /** The text of the pinned program: two letters outside ASCII, LF, CR, U+001B, `"` and `\`. */
  private val awkward: String = "\u00e9 \ud83d\ude00\n\r\u001b\"\\"

  /** The `properties` of each record of the `named` set, as in the pinned acceptance test. */
  private val pinnedProperties: Vector[String] = Vector(
    """{"path":"/repo/morphir.toml","array":[1,null,{"nested":true}],""" +
      """"object":{"items":[false,2]},"nothing":null,"flag":true,"number":2.5}""",
    """{"path":{"nested":[true,2]},"level":false,"command":"project.list",""" +
      """"duplicateProperties":"inside","properties":"safe"}""",
    ujson.Obj("value" -> ujson.Null, "text" -> ujson.Str(awkward)).render(),
    "{}"
  )

  /** The `duplicateProperties` of each record of the `named` set, or none. */
  private val pinnedHistory: Vector[Option[String]] = Vector(
    None,
    Some("""{"path":[null,[1,null],{"nested":[true,2]}],"level":["event",false]}"""),
    Some("""{"value":[1,null]}"""),
    None
  )
end FileDeliveryContract
