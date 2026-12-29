package moonrockz.ci

import java.nio.file.{Files, Path, StandardOpenOption}
import java.nio.charset.StandardCharsets.UTF_8
import kyo.{Abort, Json, Result, Sync, <}
import scala.util.Using
import scala.util.control.NonFatal

object Ci:
  private def liveLabels(repo: String, number: Long): Result[CiError, List[String]] =
    val proc = new ProcessBuilder("gh", "api", s"repos/$repo/pulls/$number")
      .redirectError(ProcessBuilder.Redirect.INHERIT)
      .start()
    val body = Using.resource(proc.getInputStream)(_.readAllBytes())
    if proc.waitFor() == 0 then Wire.labels(new String(body, UTF_8))
    else Result.fail(CiError("Cannot read current PR labels"))

  def select(
      event: String,
      payload: String,
      repo: String,
      input: String,
      checkout: Checkout,
      readLabels: (String, Long) => Result[CiError, List[String]]
  ): Result[CiError, Selection] =
    event match
      case "pull_request" =>
        for
          pr <- Wire.pull(payload)
          labels <- readLabels(repo, pr.number.toLong)
          selected <- Policy.select(event, labels, input)
          base <- pr.pull_request.base match
            case Some(revision) => Result.succeed(revision)
            case None => Result.fail(CiError("Missing pull request base"))
        yield checkout.compare(selected, base.sha.getOrElse(""), Some(pr), repo)
      case "push" =>
        for
          push <- Wire.decode[Wire.Push](payload)
          selected <- Policy.select(event, Nil, input)
        yield checkout.compare(selected, push.before.getOrElse(""), None, repo)
      case _ => Wire.decode[Wire.Push](payload).flatMap(_ => Policy.select(event, Nil, input))

  private def run(command: String, env: Map[String, String]): Unit < (Sync & Abort[CiError]) =
    Sync.defer {
      def output(name: String, value: String): Unit =
        val line = s"$name=$value"
        println(line)
        val _ = Files.writeString(
          Path.of(env("GITHUB_OUTPUT")),
          line + "\n",
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND
        )
      val result = command match
        case "select" =>
          val payload = Files.readString(Path.of(env("GITHUB_EVENT_PATH")))
          select(
            env("GITHUB_EVENT_NAME"),
            payload,
            env.getOrElse("GITHUB_REPOSITORY", ""),
            env.getOrElse("CI_SLICES", ""),
            new Checkout(Path.of("."), env),
            liveLabels
          ).map { selection =>
            output("selected", Json.encode(Policy.slices.filter(selection.slices).map(_.name)))
            output("suffix", selection.suffix.getOrElse(""))
          }
        case "plan" => Wire.plan(env("STEPS")).map(output("plan", _))
        case "evaluate" =>
          Wire.evaluate(env("NEEDS")).map { verdict =>
            verdict.failures.foreach(f => System.err.println("::error::" + f))
            // Let Actions save successful siblings before the final step fails the gate.
            output("passed", Json.encode(verdict.passed))
            output("ok", verdict.failures.isEmpty.toString)
          }
        case _ => Result.fail(CiError("Expected select, plan or evaluate"))
      Abort.get(result)
    }

  def main(args: Array[String]): Unit =
    import kyo.AllowUnsafe.embrace.danger
    try
      Sync.Unsafe.evalOrThrow(Abort.run[CiError](run(args.headOption.getOrElse(""), sys.env))) match
        case Result.Success(_) => ()
        case Result.Failure(error) =>
          System.err.println(error.message)
          sys.exit(1)
        case Result.Panic(cause) => throw cause
    catch
      case NonFatal(error) =>
        System.err.println(error.getMessage)
        sys.exit(1)
end Ci
