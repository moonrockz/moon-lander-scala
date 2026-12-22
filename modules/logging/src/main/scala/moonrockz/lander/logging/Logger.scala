package moonrockz.lander.logging

import kyo.{AtomicRef, Env, Sync, Kyo, <}
import moonrockz.lander.diagnostics.{Diagnostic, Severity}

/** Any receiver can implement just receive. Keep the category-aware check cheap. */
trait Logger:
  self =>
  def receive(event: LogEvent): Unit < Sync

  // The category that this logger gives to an event with no category.
  private[logging] def assignedCategory: Option[String] = None
  private[logging] def isCurrentlyReentrant: Boolean < Sync = false
  private[logging] def isReentrant: Boolean < Sync = false
  private[logging] def withSyncBindGuard[A](body: => A): A = body
  private[logging] def bindGuarded[A](body: => A): Option[A] < Sync = Sync.defer(Some(body))

  /** True when this logger wants an event of `level`. A write asks this before it reads the
    * template or a value. The default accepts each level.
    */
  def enabled(@scala.annotation.unused level: Level): Boolean < Sync = true

  /** True when this logger wants an event of `level` with `category`. A category wrapper and a
    * filter ask this. The default asks `enabled`. A logger that overrides this member overrides
    * `enabled` too, because a write with no category wrapper asks only `enabled`.
    */
  def enabledFor(@scala.annotation.unused category: Option[String], level: Level): Boolean < Sync =
    enabled(level)

  /** Write one event when `enabled(level)` is true. The template and each `Arg` are read only then.
    * `error` is a plain argument, so the caller makes it for a disabled level too.
    */
  final def write(
      level: Level,
      template: => String,
      args: Seq[Arg] = Seq.empty,
      error: Option[Throwable] = None
  ): Unit < Sync =
    isReentrant.map { reentrant =>
      if reentrant then ()
      else
        enabled(level).map { allowed =>
          if allowed then
            bindGuarded(LogEvent.bind(level, None, template, args, error)).map {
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

  /** Write one `Trace` event that holds `cause`. */
  final def trace(cause: Throwable, template: => String, args: Arg*): Unit < Sync =
    write(Level.Trace, template, args, Option(cause))

  /** Write one `Debug` event that holds `cause`. */
  final def debug(cause: Throwable, template: => String, args: Arg*): Unit < Sync =
    write(Level.Debug, template, args, Option(cause))

  /** Write one `Information` event that holds `cause`. */
  final def info(cause: Throwable, template: => String, args: Arg*): Unit < Sync =
    write(Level.Information, template, args, Option(cause))

  /** Write one `Warning` event that holds `cause`. */
  final def warn(cause: Throwable, template: => String, args: Arg*): Unit < Sync =
    write(Level.Warning, template, args, Option(cause))

  /** Write one `Error` event that holds `cause`. */
  final def error(cause: Throwable, template: => String, args: Arg*): Unit < Sync =
    write(Level.Error, template, args, Option(cause))

  /** Write one `Critical` event that holds `cause`. */
  final def critical(cause: Throwable, template: => String, args: Arg*): Unit < Sync =
    write(Level.Critical, template, args, Option(cause))

  final def diagnostic(d: Diagnostic): Unit < Sync =
    val level = d.severity match
      case Severity.Hint => Level.Debug
      case Severity.Info => Level.Information
      case Severity.Warning => Level.Warning
      case Severity.Danger | Severity.Error => Level.Error
    write(level, "{Code} {Message}", Seq(Arg(d.code.value), Arg(d.message)))

  /** A logger that gives the category `name` to each event with no category.
    *
    * In nested wrappers the wrapper at the call site decides: it names the event first, and a
    * wrapper nearer the receiver keeps that name. The level check uses the same category.
    */
  final def category(name: String): Logger = new Logger:
    override private[logging] val assignedCategory = Some(name)
    override private[logging] def isCurrentlyReentrant = self.isCurrentlyReentrant
    override private[logging] def isReentrant = self.isReentrant
    override private[logging] def withSyncBindGuard[A](body: => A) = self.withSyncBindGuard(body)
    override private[logging] def bindGuarded[A](body: => A) = self.bindGuarded(body)
    override def enabled(level: Level) = self.enabledFor(assignedCategory, level)
    override def enabledFor(category: Option[String], level: Level) =
      self.enabledFor(category.orElse(assignedCategory), level)
    def receive(event: LogEvent) =
      val named = event.named(name)
      self.enabledFor(named.category, named.level).map(ok => if ok then self.receive(named) else ())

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

  /** A logger that passes an event only when its level is `minimum` or higher and this logger
    * enables it.
    */
  final def minLevel(minimum: Level): Logger = filtered(FilterRules.fromLevel(minimum))

  /** A logger that reads `switch` on each level check and each event. */
  final def minLevel(switch: LevelSwitch): Logger = filterBy(() => switch.get.map(FilterRules(_)))

  /** A logger that passes an event only when `rules` and this logger enable it.
    *
    * An event with no category uses the category that this logger gives it, so the result is the
    * same when the filter is outside a category wrapper and when it is inside.
    */
  final def filtered(rules: FilterRules): Logger = filterBy(() => rules)

  /** A logger that reads `switch` on each level check and each event. */
  final def filtered(switch: FilterSwitch): Logger = filterBy(() => switch.get)
  private def filterBy(current: () => FilterRules < Sync): Logger = new Logger:
    override private[logging] val assignedCategory = self.assignedCategory
    override private[logging] def isCurrentlyReentrant = self.isCurrentlyReentrant
    override private[logging] def isReentrant = self.isReentrant
    override private[logging] def withSyncBindGuard[A](body: => A) = self.withSyncBindGuard(body)
    override private[logging] def bindGuarded[A](body: => A) = self.bindGuarded(body)
    override def enabled(level: Level) =
      current().map(rules =>
        if rules.allows(assignedCategory, level) then self.enabled(level) else false
      )
    override def enabledFor(category: Option[String], level: Level) =
      current().map(rules =>
        if rules.allows(category.orElse(assignedCategory), level) then
          self.enabledFor(category, level)
        else false
      )
    def receive(event: LogEvent) =
      enabledFor(event.category, event.level).map(ok => if ok then self.receive(event) else ())
end Logger

/** A level filter that can change. A logger from `minLevel(switch)` reads it on each check. */
final class LevelSwitch private (ref: AtomicRef[LevelFilter]):
  /** Replace the filter. Each logger made from this switch uses it from its next check. */
  def set(filter: LevelFilter): Unit < Sync = ref.set(filter)

  /** The current filter. */
  def get: LevelFilter < Sync = ref.get

  /** True when the current filter accepts `level`. */
  def allows(level: Level): Boolean < Sync = ref.get.map(_.allows(level))
object LevelSwitch:
  /** A new switch that holds `initial`. */
  def init(initial: LevelFilter = LevelFilter.default): LevelSwitch < Sync =
    AtomicRef.init(initial).map(new LevelSwitch(_))

/** Filter rules that can change. A logger from `filtered(switch)` reads them on each check. */
final class FilterSwitch private (ref: AtomicRef[FilterRules]):
  def set(rules: FilterRules): Unit < Sync = ref.set(rules)
  def get: FilterRules < Sync = ref.get

  /** True when the current rules accept an event with `category` and `level`. */
  def allows(category: Option[String], level: Level): Boolean < Sync =
    ref.get.map(_.allows(category, level))
object FilterSwitch:
  def init(initial: FilterRules = FilterRules()): FilterSwitch < Sync =
    AtomicRef.init(initial).map(new FilterSwitch(_))

final class MemoryLogger private[logging] (ref: AtomicRef[Vector[LogEvent]]) extends Logger:
  def receive(event: LogEvent): Unit < Sync = ref.updateAndGet(_ :+ event).unit
  def events: Vector[LogEvent] < Sync = ref.get

object Logger:
  def memory: MemoryLogger < Sync = AtomicRef.init(Vector.empty[LogEvent]).map(new MemoryLogger(_))
  val silent: Logger = new Logger:
    override def enabled(level: Level) = false
    def receive(event: LogEvent) = ()

  /** A logger that gives each event to each of `targets` in order. It enables a level when one of
    * them does, and gives an event only to those that enable its level and category. A later change
    * to the given sequence does not change the logger.
    */
  def fanOut(targets: Logger*): Logger = new Logger:
    // `toVector` on a wrapped array of at most 32 references may keep the caller's array on a
    // target whose arrays do not record their element class (Scala Native), so copy the elements.
    private val loggers = Vector.from(targets.iterator)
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
    override def enabled(level: Level) =
      Kyo.foreach(loggers)(_.enabled(level)).map(_.contains(true))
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

  /** Write one event that holds `cause` to the logger of the environment. */
  def write(
      level: Level,
      cause: Throwable,
      template: => String,
      args: Arg*
  ): Unit < (Env[Logger] & Sync) =
    Env.use[Logger](_.write(level, template, args, Option(cause)))
  def trace(template: => String, args: Arg*) = write(Level.Trace, template, args*)
  def debug(template: => String, args: Arg*) = write(Level.Debug, template, args*)
  def info(template: => String, args: Arg*) = write(Level.Information, template, args*)
  def warn(template: => String, args: Arg*) = write(Level.Warning, template, args*)
  def error(template: => String, args: Arg*) = write(Level.Error, template, args*)
  def critical(template: => String, args: Arg*) = write(Level.Critical, template, args*)

  /** Write one `Trace` event that holds `cause`. */
  def trace(cause: Throwable, template: => String, args: Arg*) =
    write(Level.Trace, cause, template, args*)

  /** Write one `Debug` event that holds `cause`. */
  def debug(cause: Throwable, template: => String, args: Arg*) =
    write(Level.Debug, cause, template, args*)

  /** Write one `Information` event that holds `cause`. */
  def info(cause: Throwable, template: => String, args: Arg*) =
    write(Level.Information, cause, template, args*)

  /** Write one `Warning` event that holds `cause`. */
  def warn(cause: Throwable, template: => String, args: Arg*) =
    write(Level.Warning, cause, template, args*)

  /** Write one `Error` event that holds `cause`. */
  def error(cause: Throwable, template: => String, args: Arg*) =
    write(Level.Error, cause, template, args*)

  /** Write one `Critical` event that holds `cause`. */
  def critical(cause: Throwable, template: => String, args: Arg*) =
    write(Level.Critical, cause, template, args*)
end Log
