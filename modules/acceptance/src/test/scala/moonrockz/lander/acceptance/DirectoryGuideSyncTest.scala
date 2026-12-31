package moonrockz.lander.acceptance

import java.nio.file.{Files, Path}
import kyo.test.*

/** Verifies that EVERY fenced Scala code block in `website/docs/journeys/named-actors.md` has a
  * unique `// example:<id>` marker and matches `DirectoryGuideExamples.scala` verbatim (R602 /
  * J213-10 / J213-C11).
  */
class DirectoryGuideSyncTest extends Test[Any]:
  private enum ExtractionError derives CanEqual:
    case UnmarkedScalaBlock(line: Int)
    case DuplicateExampleId(id: String)
    case UnclosedExample(id: String)

  private def normalizeIndent(lines: Vector[String]): String =
    val nonEmpty = lines.filter(_.trim.nonEmpty)
    val minIndent =
      if nonEmpty.isEmpty then 0
      else nonEmpty.map(_.takeWhile(_ == ' ').length).min
    lines.map(l => if l.length >= minIndent then l.drop(minIndent) else l.trim).mkString("\n").trim

  private def extractMarkdownExamples(
      markdown: String
  ): Either[ExtractionError, Map[String, String]] =
    val lines = markdown.linesIterator.toVector
    var result = Map.empty[String, String]
    var i = 0
    while i < lines.length do
      if lines(i).trim.startsWith("```scala") then
        if i + 1 >= lines.length || !lines(i + 1).trim.startsWith("// example:") then
          return Left(ExtractionError.UnmarkedScalaBlock(i + 1))
        val id = lines(i + 1).trim.stripPrefix("// example:").trim
        if id.isEmpty then return Left(ExtractionError.UnmarkedScalaBlock(i + 1))
        if result.contains(id) then return Left(ExtractionError.DuplicateExampleId(id))
        var j = i + 2
        val body = Vector.newBuilder[String]
        while j < lines.length && lines(j).trim != "```" do
          body += lines(j)
          j += 1
        if j >= lines.length then return Left(ExtractionError.UnclosedExample(id))
        result = result.updated(id, normalizeIndent(body.result()))
        i = j + 1
      else i += 1
    end while
    Right(result)
  end extractMarkdownExamples

  private def extractFixtureExamples(
      source: String
  ): Either[ExtractionError, Map[String, String]] =
    val lines = source.linesIterator.toVector
    var result = Map.empty[String, String]
    var i = 0
    while i < lines.length do
      if lines(i).trim.startsWith("// example:") then
        val id = lines(i).trim.stripPrefix("// example:").trim
        if result.contains(id) then return Left(ExtractionError.DuplicateExampleId(id))
        var j = i + 1
        val body = Vector.newBuilder[String]
        while j < lines.length && lines(j).trim != s"// end:$id" do
          body += lines(j)
          j += 1
        if j >= lines.length then return Left(ExtractionError.UnclosedExample(id))
        result = result.updated(id, normalizeIndent(body.result()))
        i = j + 1
      else i += 1
    Right(result)
  end extractFixtureExamples

  private def findRepoRoot(start: Path)(using AssertScope): Path =
    var dir = start.toAbsolutePath.normalize
    while dir != null && !Files.exists(dir.resolve("build.sbt")) do dir = dir.getParent
    assert(dir != null, s"Could not find repository root above $start")
    dir

  "R602 J213-10 J213-C11 published Scala examples in named-actors.md match cross-compiled DirectoryGuideExamples verbatim" in {
    val root = findRepoRoot(Path.of("."))
    val guidePath = root.resolve("website/docs/journeys/named-actors.md")
    val fixturePath = root.resolve(
      "modules/actors-tck/src/main/scala/moonrockz/lander/actors/tck/DirectoryGuideExamples.scala"
    )
    assert(Files.exists(guidePath), s"Missing guide: $guidePath")
    assert(Files.exists(fixturePath), s"Missing fixture: $fixturePath")

    val guideExamples = extractMarkdownExamples(Files.readString(guidePath)) match
      case Right(map) => map
      case Left(err) => fail(s"Invalid guide Scala blocks: $err")
    val fixtureExamples = extractFixtureExamples(Files.readString(fixturePath)) match
      case Right(map) => map
      case Left(err) => fail(s"Invalid fixture blocks: $err")

    assert(guideExamples.nonEmpty, "No Scala examples found in named-actors.md")
    assert(
      guideExamples.keySet == fixtureExamples.keySet,
      s"Example IDs differ: guide=${guideExamples.keySet} fixture=${fixtureExamples.keySet}"
    )
    for (id, guideCode) <- guideExamples do
      val fixtureCode = fixtureExamples(id)
      assert(
        guideCode == fixtureCode,
        s"Example '$id' in named-actors.md drifted from DirectoryGuideExamples.scala:\n--- GUIDE ---\n$guideCode\n--- FIXTURE ---\n$fixtureCode"
      )
  }

  "R603 R606 R607 R608 published Scala examples in actor-services-topics.md match cross-compiled ServiceAndTopicGuideExamples verbatim" in {
    val root = findRepoRoot(Path.of("."))
    val guidePath = root.resolve("website/docs/journeys/actor-services-topics.md")
    val fixturePath = root.resolve(
      "modules/actors-tck/src/main/scala/moonrockz/lander/actors/tck/ServiceAndTopicGuideExamples.scala"
    )
    assert(Files.exists(guidePath), s"Missing guide: $guidePath")
    assert(Files.exists(fixturePath), s"Missing fixture: $fixturePath")

    val guideExamples = extractMarkdownExamples(Files.readString(guidePath)) match
      case Right(map) => map
      case Left(err) => fail(s"Invalid guide Scala blocks: $err")
    val fixtureExamples = extractFixtureExamples(Files.readString(fixturePath)) match
      case Right(map) => map
      case Left(err) => fail(s"Invalid fixture blocks: $err")

    assert(guideExamples.nonEmpty, "No Scala examples found in actor-services-topics.md")
    assert(
      guideExamples.keySet == fixtureExamples.keySet,
      s"Example IDs differ: guide=${guideExamples.keySet} fixture=${fixtureExamples.keySet}"
    )
    for (id, guideCode) <- guideExamples do
      val fixtureCode = fixtureExamples(id)
      assert(
        guideCode == fixtureCode,
        s"Example '$id' in actor-services-topics.md drifted from ServiceAndTopicGuideExamples.scala:\n--- GUIDE ---\n$guideCode\n--- FIXTURE ---\n$fixtureCode"
      )
  }

  "R602 J213-C11 extractor rejects unmarked Scala fences and duplicate example IDs" in {
    val unmarked =
      """# Demo
        |```scala
        |val bad = dir + ref
        |```
        |""".stripMargin
    assert(extractMarkdownExamples(unmarked) == Left(ExtractionError.UnmarkedScalaBlock(2)))

    val duplicateMd =
      """```scala
        |// example:dup
        |val a = 1
        |```
        |```scala
        |// example:dup
        |val b = 2
        |```
        |""".stripMargin
    assert(extractMarkdownExamples(duplicateMd) == Left(ExtractionError.DuplicateExampleId("dup")))

    val duplicateFixture =
      """// example:dup
        |val a = 1
        |// end:dup
        |// example:dup
        |val b = 2
        |// end:dup
        |""".stripMargin
    assert(
      extractFixtureExamples(duplicateFixture) == Left(ExtractionError.DuplicateExampleId("dup"))
    )
  }
end DirectoryGuideSyncTest
