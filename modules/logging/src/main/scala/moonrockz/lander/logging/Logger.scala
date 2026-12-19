package moonrockz.lander.logging

import kyo.{AtomicRef, Env, Sync, Kyo, <}
import moonrockz.lander.diagnostics.{Diagnostic, Severity}

/** Any receiver can implement just receive. Keep the category-aware check cheap. */
trait Logger:
  self =>
  def receive(event: LogEvent): Unit < Sync

  // A category set by a downstream receiver takes precedence when it receives the event.
  private[logging] def assignedCategory: Option[String] = None
  private[logging] def isCurrentlyReentrant: Boolean < Sync = false
  private[logging] def isReentrant: Boolean < Sync = false
  private[logging] def withSyncBindGuard[A](body: => A): A = body
  private[logging] def bindGuarded[A](body: => A): Option[A] < Sync = Sync.defer(Some(body))
  def enabled(@scala.annotation.unused level: Level): Boolean < Sync = true
  def enabledFor(@scala.annotation.unused category: Option[String], level: Level): Boolean < Sync =
    enabled(level)

  final def write(
      level: Level,
      template: => String,
      args: Seq[Arg] = Seq.empty,
      error: Option[Throwable] = None
  ): Unit < Sync =
    isReentrant.map { reentrant =>
      if reentrant then ()
      else
        enabledFor(None, level).map { allowed =>
          if allowed then
            bindGuarded(LogEvent.bind(level, None, template, args, error.map(_.toString))).map {
              case Some(event) => receive(event)
              case None => ()
            }
          else ()
        }
    }
  final def trace(template: => String, args: Arg*): Unit < Sync = write(Level.Trace, template, args)
  final def debug(template: => String, args: Arg*): Unit < Sync = write(Level.Debug, template, args)
  final def info(template: => String, args: Arg*): Unit < Sync =
    write(Level.Information, template, args)
  final def warn(template: => String, args: Arg*): Unit < Sync =
    write(Level.Warning, template, args)
  final def error(template: => String, args: Arg*): Unit < Sync = write(Level.Error, template, args)
  final def critical(template: => String, args: Arg*): Unit < Sync =
    write(Level.Critical, template, args)

  final def diagnostic(d: Diagnostic): Unit < Sync =
    val level = d.severity match
      case Severity.Hint => Level.Debug
      case Severity.Info => Level.Information
      case Severity.Warning => Level.Warning
      case Severity.Danger | Severity.Error => Level.Error
    write(level, "{Code} {Message}", Seq(Arg(d.code.value), Arg(d.message)))

  final def category(name: String): Logger = new Logger:
    override private[logging] val assignedCategory = self.assignedCategory.orElse(Some(name))
    override private[logging] def isCurrentlyReentrant = self.isCurrentlyReentrant
    override private[logging] def isReentrant = self.isReentrant
    override private[logging] def withSyncBindGuard[A](body: => A) = self.withSyncBindGuard(body)
    override private[logging] def bindGuarded[A](body: => A) = self.bindGuarded(body)
    override def enabled(level: Level) = self.enabledFor(assignedCategory, level)
    def receive(event: LogEvent) = self.receive(event.named(name))

  final def withProperty[A: LogEncoder](name: String, value: A): Logger =
    withProperties(Vector(Property(name, LogEncoder[A].encode(value))))
  final def withProperties(values: Vector[Property]): Logger = new Logger:
    override private[logging] val assignedCategory = self.assignedCategory
    override private[logging] def isCurrentlyReentrant = self.isCurrentlyReentrant
    override private[logging] def isReentrant = self.isReentrant
    override private[logging] def withSyncBindGuard[A](body: => A) = self.withSyncBindGuard(body)
    override private[logging] def bindGuarded[A](body: => A) = self.bindGuarded(body)
    override def enabled(level: Level) = self.enabled(level)
    override def enabledFor(category: Option[String], level: Level) =
      self.enabledFor(category, level)
    def receive(event: LogEvent) = self.receive(event.enrich(values))

  final def filtered(rules: FilterRules): Logger = filterBy(() => rules)
  final def filtered(switch: FilterSwitch): Logger = filterBy(() => switch.get)
  private def filterBy(current: () => FilterRules < Sync): Logger = new Logger:
    override private[logging] val assignedCategory = self.assignedCategory
    override private[logging] def isCurrentlyReentrant = self.isCurrentlyReentrant
    override private[logging] def isReentrant = self.isReentrant
    override private[logging] def withSyncBindGuard[A](body: => A) = self.withSyncBindGuard(body)
    override private[logging] def bindGuarded[A](body: => A) = self.bindGuarded(body)
    override def enabled(level: Level) = enabledFor(None, level)
    override def enabledFor(category: Option[String], level: Level) =
      current().map(rules =>
        val effective = assignedCategory.orElse(category)
        if rules.allows(effective, level) then self.enabledFor(effective, level) else false
      )
    def receive(event: LogEvent) =
      enabledFor(event.category, event.level).map(ok => if ok then self.receive(event) else ())
end Logger

final class FilterSwitch private (ref: AtomicRef[FilterRules]):
  def set(rules: FilterRules): Unit < Sync = ref.set(rules)
  def get: FilterRules < Sync = ref.get
object FilterSwitch:
  def init(initial: FilterRules): FilterSwitch < Sync =
    AtomicRef.init(initial).map(new FilterSwitch(_))

final class MemoryLogger private[logging] (ref: AtomicRef[Vector[LogEvent]]) extends Logger:
  def receive(event: LogEvent): Unit < Sync = ref.updateAndGet(_ :+ event).unit
  def events: Vector[LogEvent] < Sync = ref.get

object Logger:
  def memory: MemoryLogger < Sync = AtomicRef.init(Vector.empty[LogEvent]).map(new MemoryLogger(_))
  val silent: Logger = new Logger:
    override def enabled(level: Level) = false
    def receive(event: LogEvent) = ()

  def fanOut(loggers: Logger*): Logger = new Logger:
    override private[logging] def isCurrentlyReentrant: Boolean < Sync =
      if loggers.isEmpty then false
      else Kyo.foreach(loggers)(_.isCurrentlyReentrant).map(_.forall(identity))
    override private[logging] def isReentrant: Boolean < Sync =
      isCurrentlyReentrant.map { allReentrant =>
        if allReentrant then Kyo.foreachDiscard(loggers)(_.isReentrant).map(_ => true)
        else false
      }
    override private[logging] def withSyncBindGuard[A](body: => A): A =
      def loop(idx: Int): A =
        if idx >= loggers.length then body
        else loggers(idx).withSyncBindGuard(loop(idx + 1))
      loop(0)
    override private[logging] def bindGuarded[A](body: => A): Option[A] < Sync =
      Sync.defer(Some(withSyncBindGuard(body)))
    override def enabled(level: Level) = enabledFor(None, level)
    override def enabledFor(category: Option[String], level: Level) =
      Kyo.foreach(loggers)(_.enabledFor(category, level)).map(_.contains(true))
    def receive(event: LogEvent) = Kyo.foreachDiscard(loggers) { logger =>
      logger.isReentrant.map { reentrant =>
        if reentrant then ()
        else
          logger
            .enabledFor(event.category, event.level)
            .map(ok => if ok then logger.receive(event) else ())
      }
    }

  /** Forward to the active Kyo backend with the original severity visible in the rendered line. */
  val kyoBackend: Logger = new Logger:
    override def enabled(level: Level) = kyo.Log.use { backend =>
      val mapped = level match
        case Level.Trace => kyo.Log.Level.trace
        case Level.Debug => kyo.Log.Level.debug
        case Level.Information => kyo.Log.Level.info
        case Level.Warning => kyo.Log.Level.warn
        case Level.Error | Level.Critical => kyo.Log.Level.error
      mapped.enabled(backend.level)
    }
    def receive(event: LogEvent) =
      val line = Format.line(event)
      event.level match
        case Level.Trace => kyo.Log.trace(line)
        case Level.Debug => kyo.Log.debug(line)
        case Level.Information => kyo.Log.info(line)
        case Level.Warning => kyo.Log.warn(line)
        case Level.Error | Level.Critical => kyo.Log.error(line)

  def scoped[A, S](properties: Vector[Property])(body: Logger => A < S): A < (Env[Logger] & S) =
    Env.use[Logger](l => body(l.withProperties(properties)))
end Logger

object Log:
  def withProperty[A: LogEncoder, B, S](name: String, value: A)(
      body: => B < (Env[Logger] & S)
  ): B < (Env[Logger] & S) =
    Env.use[Logger](logger => Env.run(logger.withProperty(name, value))(body))
  def write(level: Level, template: => String, args: Arg*): Unit < (Env[Logger] & Sync) =
    Env.use[Logger](_.write(level, template, args))
  def trace(template: => String, args: Arg*) = write(Level.Trace, template, args*)
  def debug(template: => String, args: Arg*) = write(Level.Debug, template, args*)
  def info(template: => String, args: Arg*) = write(Level.Information, template, args*)
  def warn(template: => String, args: Arg*) = write(Level.Warning, template, args*)
  def error(template: => String, args: Arg*) = write(Level.Error, template, args*)
  def critical(template: => String, args: Arg*) = write(Level.Critical, template, args*)
