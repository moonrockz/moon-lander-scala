package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit
import Receive.*

/** A reusable protocol. Only an interpreter owns the input, clock and continuations. */
final class Receive[M, A] private (
    private val build: [R] => (Context[M, R], A => Step[R]) => Step[R]
):
  def map[B](f: A => B): Receive[M, B] = flatMap(a => done(f(a)))

  // Bounce both descent into the left operand and return into the right one.
  def flatMap[B](f: A => Receive[M, B]): Receive[M, B] =
    new Receive([R] =>
      (c: Context[M, R], k: B => Step[R]) => c.defer(build[R](c, a => c.defer(f(a).build[R](c, k))))
    )

  def zip[B](other: Receive[M, B]): Receive[M, (A, B)] = zipWith(other)((_, _))
  def zipWith[B, C](other: Receive[M, B])(f: (A, B) => C): Receive[M, C] =
    flatMap(a => other.map(b => f(a, b)))
  def andThen[B](other: => Receive[M, B]): Receive[M, B] = flatMap(_ => other)

  def recover(handler: Throwable => Receive[M, A]): Receive[M, A] =
    new Receive([R] =>
      (c: Context[M, R], k: A => Step[R]) =>
        val inner = c.copy(recovery = Some(e => c.defer(handler(e).build[R](c, k))))
        inner.defer(build[R](inner, k))
    )

  def onClosed(handler: => Receive[M, A]): Receive[M, A] =
    new Receive([R] =>
      (c: Context[M, R], k: A => Step[R]) =>
        val inner = c.copy(closed = () => c.defer(handler.build[R](c, k)))
        inner.defer(build[R](inner, k))
    )

  /** Only parked time is charged. The outermost limit wins a tie. */
  def within(limit: TimeLimit)(fallback: => Receive[M, A]): Receive[M, A] =
    new Receive([R] =>
      (c: Context[M, R], k: A => Step[R]) =>
        val due = WaitBudget.after(c.input.spent, limit)
        val inner = c.deadline match
          case Some(outer) if outer.at.noLaterThan(due) => c
          case _ => c.copy(deadline = Some(Limit(due, () => c.defer(fallback.build[R](c, k)))))
        inner.defer(build[R](inner, k))
    )
end Receive

object Receive:
  type Effects = Async & Abort[Throwable]
  private enum Step[R]:
    case More(run: () => Step[R] < Effects, recovery: Option[Throwable => Step[R]])
    case End(outcome: TestOutcome[R])

  final private case class Limit[R](at: WaitBudget, expire: () => Step[R])
  final private case class Context[M, R](
      input: ReceiveInput[M],
      closed: () => Step[R],
      recovery: Option[Throwable => Step[R]],
      deadline: Option[Limit[R]]
  ):
    def defer(run: => Step[R] < Effects): Step[R] = Step.More(() => run, recovery)

    def work[A](body: => A < Effects)(k: A => Step[R]): Step[R] = defer {
      input.work(body).map {
        case Present(a) => k(a)
        case Absent => Step.End(TestOutcome.Waiting)
      }
    }

    def read[A](request: Read[M, A], k: A => Step[R]): Step[R] = defer {
      input.read(request, deadline.map(_.at)).map {
        case Reading.Value(a) => k(a)
        case Reading.Closed => closed()
        case Reading.Cancelled => Abort.fail(Interrupted(summon[Frame]))
        case Reading.Waiting => Step.End(TestOutcome.Waiting)
        case Reading.Expired => deadline.get.expire()
      }
    }
  end Context

  def done[M, A](value: A): Receive[M, A] =
    new Receive([R] => (_: Context[M, R], k: A => Step[R]) => k(value))

  def eval[M, A](work: => A < Effects): Receive[M, A] =
    new Receive([R] => (c: Context[M, R], k: A => Step[R]) => c.work(work)(k))

  def next[M]: Receive[M, M] =
    new Receive([R] => (c: Context[M, R], k: M => Step[R]) => c.read(Read.First(), k))

  def select[M, A](choose: M => Maybe[A] < (Sync & Abort[Throwable])): Receive[M, A] =
    new Receive([R] => (c: Context[M, R], k: A => Step[R]) => c.read(Read.Select(choose), k))

  def poll[M](onEmpty: => Receive[M, M]): Receive[M, M] =
    new Receive([R] =>
      (c: Context[M, R], k: M => Step[R]) =>
        c.read[Maybe[M]](
          Read.Poll(),
          {
            case Present(m) => k(m)
            case Absent => c.defer(onEmpty.build[R](c, k))
          }
        )
    )

  def loop[M, S](initial: S)(step: (S, M) => Next[S] < Effects): Receive[M, S] =
    new Receive([R] =>
      (c: Context[M, R], k: S => Step[R]) =>
        def repeat(state: S): Step[R] =
          c.copy(closed = () => k(state))
            .read[M](
              Read.First(),
              m =>
                c.work(step(state, m)) {
                  case Next.Continue(s) => repeat(s)
                  case Next.Stop => k(state)
                }
            )
        repeat(initial)
    )

  def receiveAll[M](handle: M => Unit < Effects): Receive[M, Unit] =
    loop[M, Unit](())((_, m) => handle(m).andThen(Next.Continue(())))

  def receiveN[M](count: MessageCount)(handle: M => Unit < Effects): Receive[M, Unit] =
    loop[M, MessageCount](count) { (left, m) =>
      handle(m).map { _ =>
        MessageCount.of(left.value - 1).foldError(Next.Continue(_), _ => Next.Stop)
      }
    }.map(_ => ())

  private[actors] def run[M, A](program: Receive[M, A], input: ReceiveInput[M]): TestOutcome[A] <
    Effects =
    val context = Context[M, A](input, () => Step.End(TestOutcome.MailboxClosed), None, None)
    def drive(step: Step[A]): TestOutcome[A] < Effects = step match
      case Step.End(outcome) => outcome
      case Step.More(run, recovery) =>
        Abort.run[Throwable](Sync.defer(run())).map { result =>
          result.foldError(
            drive,
            error =>
              val cause = error.failureOrPanic
              recovery match
                case Some(resume)
                    if !cause.isInstanceOf[Interrupted] && scala.util.control.NonFatal(cause) =>
                  drive(resume(cause))
                case _ => Abort.fail(cause)
          )
        }
    Sync.defer(drive(program.build[A](context, a => Step.End(TestOutcome.Finished(a)))))
  end run

  private[actors] def live[M, A](program: Receive[M, A], inbox: Mailbox[M, A]): ReceiveEnd[A] <
    Effects =
    run(program, inbox.input).map {
      case TestOutcome.Finished(a) => ReceiveEnd.Finished(a)
      case TestOutcome.MailboxClosed => ReceiveEnd.MailboxClosed
      case TestOutcome.Waiting => throw new IllegalStateException("live input cannot be exhausted")
    }
end Receive
