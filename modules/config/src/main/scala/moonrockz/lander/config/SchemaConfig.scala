package moonrockz.lander.config

import java.nio.charset.StandardCharsets
import java.time.{Duration as JDuration, Instant as JInstant}
import kyo.{Codec, Frame, Result, Schema, SchemaException, Span, Structure}
import kyo.{
  MissingFieldException,
  NoVariantMatchException,
  ParseException,
  RangeException,
  ValidationFailedException
}
import scala.util.control.NonFatal

/** Direct `kyo.Schema[A]` bridge over `ConfigNode` and `ConfigValue` via public `kyo.Codec`.
  *
  * Lets applications bind and encode nested products, sealed `enum` ADTs, collections, maps,
  * `Option`/`Maybe`, renamed fields, and Kyo schema constraints directly over merged `ConfigNode`
  * trees across JVM, Scala.js, and Scala Native while enforcing read-time secret-reference
  * isolation, schema-aware default overlays, visited-leaf-only origins, and value-free diagnostics.
  */
object SchemaConfig:
  private val MaxExactDoubleInt: Long = 1L << 53

  final private class NodeDecodeAbort(val error: DecodeError)
      extends RuntimeException("config decode failed", null, false, false)

  final private class EncodeCodec(writer: ConfigValueWriter) extends Codec:
    def newWriter(): Codec.Writer = writer
    def newReader(input: Span[Byte])(using f: Frame): Codec.Reader =
      new ConfigNodeReader(ConfigNode.empty, f, Vector.empty, scala.collection.mutable.Map.empty)

  final private class DecodeCodec(node: ConfigNode, prefix: Vector[String]) extends Codec:
    private var activeReader: Option[ConfigNodeReader] = None
    val visitedOrigins: scala.collection.mutable.Map[KeyPath, Origin] =
      scala.collection.mutable.Map.empty

    def lastPath: DecodePath = activeReader.map(_.currentPath).getOrElse(DecodePath.root)
    def newWriter(): Codec.Writer = new ConfigValueWriter
    def newReader(input: Span[Byte])(using f: Frame): Codec.Reader =
      val reader = new ConfigNodeReader(node, f, Vector.empty, visitedOrigins, prefix)
      activeReader = Some(reader)
      reader

  /** Derive a `ConfigEncoder[A]` from any `kyo.Schema[A]`. */
  def encoder[A](using schema: Schema[A], frame: Frame): ConfigEncoder[A] = value =>
    val writer = new ConfigValueWriter
    given codec: EncodeCodec = new EncodeCodec(writer)
    val _ = schema.encode[EncodeCodec](value)
    writer.resultValue

  /** Derive a `ConfigDecoder[A]` from any `kyo.Schema[A]`, preserving read-time secret-reference
    * rejection, live `DecodePath` tracking, schema-aware defaults, and value-free diagnostics.
    */
  def decoder[A](using schema: Schema[A], frame: Frame): ConfigDecoder[A] = new ConfigDecoder[A]:
    def decode(node: ConfigNode): Result[DecodeError, A] =
      decodeWithDefault(node, None)

    override private[config] def decodeWithDefault(
        node: ConfigNode,
        default: Option[A]
    ): Result[DecodeError, A] =
      decodeWithOrigins(Vector.empty, node, default).map(_._1)

    override private[config] def collectOrigins(
        prefix: Vector[String],
        node: Option[ConfigNode],
        default: Option[A]
    ): Map[KeyPath, Origin] =
      val target = node.getOrElse(ConfigNode.empty)
      decodeWithOrigins(prefix, target, default) match
        case Result.Success((_, origins)) => origins
        case _ => Map.empty

  /** Derive a bidirectional `ConfigCodec[A]` from any `kyo.Schema[A]`. */
  def codec[A](using schema: Schema[A], frame: Frame): ConfigCodec[A] =
    ConfigCodec.from(decoder[A], encoder[A])

  /** Bind a named section using `kyo.Schema[A]`, preserving nested defaults and visited origins. */
  def bind[A](
      section: Option[ConfigNode],
      path: KeyPath,
      default: Option[A] = None
  )(using schema: Schema[A], frame: Frame): Result[ConfigError, Bound[A]] =
    section match
      case None if default.isEmpty => Result.fail(ConfigError.UnsetSection(path))
      case _ =>
        val node = section.getOrElse(ConfigNode.empty)
        node.value match
          case Value.Secret(_) =>
            Result.fail(ConfigError.Decode(path, DecodeError.SecretReference, node.sources))
          case _ =>
            decodeWithOrigins(path.segments, node, default)
              .mapFailure(Binding.toConfigError(DecodePath.fromKeyPath(path), node, _))
              .map { case (value, origins) => Bound(value, origins) }

  /** Bind the full root configuration tree using `kyo.Schema[A]`. */
  def bindRoot[A](
      root: ConfigNode,
      default: Option[A] = None
  )(using schema: Schema[A], frame: Frame): Result[ConfigError, Bound[A]] =
    root.value match
      case Value.Secret(_) =>
        Result.fail(
          ConfigError.DecodeAt(DecodePath.root, DecodeError.SecretReference, root.sources)
        )
      case _ =>
        decodeWithOrigins(Vector.empty, root, default)
          .mapFailure(Binding.toConfigError(DecodePath.root, root, _))
          .map { case (value, origins) => Bound(value, origins) }

  private def decodeWithOrigins[A](
      prefix: Vector[String],
      node: ConfigNode,
      default: Option[A]
  )(using schema: Schema[A], frame: Frame): Result[DecodeError, (A, Map[KeyPath, Origin])] =
    val effective = default match
      case None => node
      case Some(d) => mergeOverDefault(d, node)
    given codec: DecodeCodec = new DecodeCodec(effective, prefix)
    try
      schema.decode[DecodeCodec](Span.from(Array.emptyByteArray)) match
        case Result.Success(a) => Result.succeed((a, codec.visitedOrigins.toMap))
        case Result.Failure(err) => Result.fail(translateError(err, codec.lastPath))
        case Result.Panic(err) =>
          err match
            case abort: NodeDecodeAbort => Result.fail(abort.error)
            case other => Result.Panic(other)
    catch
      case abort: NodeDecodeAbort => Result.fail(abort.error)
      case err: SchemaException => Result.fail(translateError(err, codec.lastPath))
      case NonFatal(_) =>
        val p = codec.lastPath
        val cause = DecodeError("schema decode failed")
        Result.fail(if p.isEmpty then cause else DecodeError.Nested(p, cause))
    end try
  end decodeWithOrigins

  private def mergeOverDefault[A](default: A, overlay: ConfigNode)(using
      schema: Schema[A],
      frame: Frame
  ): ConfigNode =
    val defaultValue = encoder[A].encode(default)
    val baseNode = ConfigNode.fromValueWithDefaultOrigin(defaultValue)
    overlayTyped(baseNode, overlay, schema.structure)

  /** Schema-aware default overlay: merges only `Structure.Type.Product` records field-by-field;
    * `Sum` enum variants, `Mapping`, `Collection`, and primitives replace cleanly so
    * payload-bearing enum defaults never collide with different overlay variants.
    */
  private def overlayTyped(
      base: ConfigNode,
      overlay: ConfigNode,
      tpe: Structure.Type
  ): ConfigNode =
    val unwrapped = unwrapType(tpe)
    (unwrapped, base.value, overlay.value) match
      case (prod: Structure.Type.Product, Value.Table(_), Value.Table(_)) =>
        if overlay.fields.isEmpty && overlay.rankedOrigins.isEmpty then base
        else
          val fieldTypes = prod.fields.toVector.map(f => f.name -> f.fieldType).toMap
          val merged = overlay.fields.foldLeft(base.fields) { case (acc, (k, child)) =>
            val updated = acc.get(k) match
              case Some(existing) =>
                fieldTypes.get(k).fold(child)(ft => overlayTyped(existing, child, ft))
              case None => child
            acc.updated(k, updated)
          }
          ConfigNode.tableWith(merged, overlay.rankedOrigins)
      case _ => overlay
  end overlayTyped

  private def unwrapType(tpe: Structure.Type): Structure.Type = tpe match
    case opt: Structure.Type.Optional => unwrapType(opt.innerType)
    case other => other

  private def parseSchemaPath(segments: Seq[String]): DecodePath =
    val steps = segments.toVector.map { seg =>
      if seg.startsWith("[") && seg.endsWith("]") then
        seg.substring(1, seg.length - 1).toIntOption match
          case Some(n) => PathStep.Index(n)
          case None => PathStep.Field(seg)
      else PathStep.Field(seg)
    }
    DecodePath(steps)

  private def translateError(err: SchemaException, fallbackPath: DecodePath): DecodeError =
    def attach(path: DecodePath, cause: DecodeError): DecodeError =
      val effective = if path.isEmpty then fallbackPath else path
      if effective.isEmpty then cause else DecodeError.Nested(effective, cause)

    err match
      case e: MissingFieldException =>
        val path = parseSchemaPath(e.path)
        val effective = if path.isEmpty then fallbackPath else path
        if effective.isEmpty then DecodeError.MissingField(e.fieldName)
        else DecodeError.Nested(effective, DecodeError.MissingField(e.fieldName))
      case e: ValidationFailedException =>
        attach(parseSchemaPath(e.path), DecodeError("schema validation failed"))
      case e: ParseException =>
        attach(parseSchemaPath(e.path), DecodeError(s"expected ${e.targetType}"))
      case e: RangeException =>
        attach(DecodePath.root, DecodeError(s"expected ${e.targetType} in range"))
      case _: NoVariantMatchException =>
        attach(DecodePath.root, DecodeError("no matching variant"))
      case _ =>
        attach(DecodePath.root, DecodeError("schema decode failed"))
    end match
  end translateError

  /** Streaming `kyo.Codec.Reader` over an immutable `ConfigNode` tree with live `DecodePath`,
    * read-time `Value.Secret` gating (never triggered by `skip()`), and visited-leaf origin
    * tracking.
    */
  final private class ConfigNodeReader(
      root: ConfigNode,
      val frame: Frame,
      initialPath: Vector[PathStep],
      originsSink: scala.collection.mutable.Map[KeyPath, Origin],
      prefix: Vector[String] = Vector.empty
  ) extends Codec.Reader:
    /** An open object or array, with the index of its next child. The path has a step for the child
      * before that one, so it has none while the index is zero.
      */
    private enum FrameKind:
      case Obj(entries: Vector[(String, ConfigNode)], var idx: Int)
      case Arr(items: Vector[ConfigNode], var idx: Int)

    private var current: ConfigNode = root
    private var lastKey: String = ""
    private var stack: List[FrameKind] = Nil
    private var pathSteps: Vector[PathStep] = initialPath

    def currentPath: DecodePath = DecodePath(pathSteps)
    def requireEndOfInput(): Unit = ()

    private def guardSecret(): Unit = current.value match
      case Value.Secret(_) =>
        val err =
          if pathSteps.isEmpty then DecodeError.SecretReference
          else DecodeError.Nested(DecodePath(pathSteps), DecodeError.SecretReference)
        throw new NodeDecodeAbort(err)
      case _ => ()

    private def recordVisitedOrigin(): Unit =
      val full = DecodePath(prefix.map(PathStep.Field(_)) ++ pathSteps)
      for
        kp <- full.toKeyPath
        orig <- current.origin
      do originsSink.update(kp, orig)

    private def failDecode(rule: String): Nothing =
      val err =
        if pathSteps.isEmpty then DecodeError(rule)
        else DecodeError.Nested(DecodePath(pathSteps), DecodeError(rule))
      throw new NodeDecodeAbort(err)

    private def replaceTopStep(step: PathStep, read: Int): Unit =
      if read > 0 && pathSteps.nonEmpty then pathSteps = pathSteps.init :+ step
      else pathSteps = pathSteps :+ step

    private def popStep(read: Int): Unit =
      if read > 0 && pathSteps.nonEmpty then pathSteps = pathSteps.init

    def objectStart(): Int =
      guardSecret()
      checkDepth()
      current.value match
        case Value.Table(_) =>
          val entries = current.fields.toVector.sortBy(_._1)
          stack = FrameKind.Obj(entries, 0) :: stack
          entries.size
        case _ => failDecode("expected table")

    def objectEnd(): Unit =
      decrementDepth()
      stack match
        case FrameKind.Obj(_, read) :: tail =>
          popStep(read)
          stack = tail
        case _ => failDecode("unbalanced object")

    def hasNextField(): Boolean = stack match
      case FrameKind.Obj(entries, idx) :: _ => idx < entries.size
      case _ => false

    def field(): String =
      fieldParse()
      lastKey

    def fieldParse(): Unit = stack match
      case (f @ FrameKind.Obj(entries, idx)) :: _ if idx < entries.size =>
        val (k, v) = entries(idx)
        f.idx = idx + 1
        replaceTopStep(PathStep.Field(k), idx)
        lastKey = k
        current = v
      case _ => failDecode("no next field")

    def matchField(expected: Array[Byte]): Boolean =
      lastKey == new String(expected, StandardCharsets.UTF_8)

    def lastFieldName(): String = lastKey

    def mapStart(): Int = objectStart()
    def mapEnd(): Unit = objectEnd()
    def hasNextEntry(): Boolean = hasNextField()

    def arrayStart(): Int =
      guardSecret()
      checkDepth()
      current.value match
        case Value.Elements(items) =>
          recordVisitedOrigin()
          val nodes = items.map(ConfigNode.fromRawWithOrigins(_, current.rankedOrigins))
          stack = FrameKind.Arr(nodes, 0) :: stack
          nodes.size
        case _ => failDecode("expected sequence")

    def arrayEnd(): Unit =
      decrementDepth()
      stack match
        case FrameKind.Arr(_, read) :: tail =>
          popStep(read)
          stack = tail
        case _ => failDecode("unbalanced array")

    def hasNextElement(): Boolean = stack match
      case (f @ FrameKind.Arr(items, idx)) :: _ if idx < items.size =>
        val next = items(idx)
        f.idx = idx + 1
        replaceTopStep(PathStep.Index(idx), idx)
        current = next
        true
      case _ => false

    def isNil(): Boolean = current.value match
      case Value.Other => true
      case _ => false

    def skip(): Unit = ()

    def captureValue(): Codec.Reader =
      new ConfigNodeReader(current, frame, pathSteps, originsSink, prefix)

    def string(): String =
      guardSecret()
      current.value match
        case Value.Text(s) =>
          recordVisitedOrigin()
          s
        case _ => failDecode("expected text")

    def boolean(): Boolean =
      guardSecret()
      current.value match
        case Value.Flag(b) =>
          recordVisitedOrigin()
          b
        case _ => failDecode("expected boolean")

    def int(): Int =
      guardSecret()
      current.value match
        case Value.Whole(n) if n.isValidInt =>
          recordVisitedOrigin()
          n.toInt
        case _ => failDecode("expected signed 32-bit integer")

    def long(): Long =
      guardSecret()
      current.value match
        case Value.Whole(n) =>
          recordVisitedOrigin()
          n
        case _ => failDecode("expected signed 64-bit integer")

    def short(): Short =
      guardSecret()
      current.value match
        case Value.Whole(n) if n >= Short.MinValue && n <= Short.MaxValue =>
          recordVisitedOrigin()
          n.toShort
        case _ => failDecode("expected signed 16-bit integer")

    def byte(): Byte =
      guardSecret()
      current.value match
        case Value.Whole(n) if n >= Byte.MinValue && n <= Byte.MaxValue =>
          recordVisitedOrigin()
          n.toByte
        case _ => failDecode("expected signed 8-bit integer")

    def char(): Char =
      guardSecret()
      current.value match
        case Value.Text(s) if s.length == 1 =>
          recordVisitedOrigin()
          s.charAt(0)
        case _ => failDecode("expected single character")

    def double(): Double =
      guardSecret()
      current.value match
        case Value.Decimal(d) if !d.isNaN && !d.isInfinite =>
          recordVisitedOrigin()
          d
        case Value.Whole(n) if n >= -MaxExactDoubleInt && n <= MaxExactDoubleInt =>
          recordVisitedOrigin()
          n.toDouble
        case _ => failDecode("expected finite number")

    def float(): Float = double().toFloat

    def bigInt(): BigInt =
      guardSecret()
      current.value match
        case Value.Whole(n) =>
          recordVisitedOrigin()
          BigInt(n)
        case _ => failDecode("expected integer")

    def bigDecimal(): BigDecimal =
      guardSecret()
      current.value match
        case Value.Decimal(d) if !d.isNaN && !d.isInfinite =>
          recordVisitedOrigin()
          BigDecimal(d)
        case Value.Whole(n) =>
          recordVisitedOrigin()
          BigDecimal(n)
        case _ => failDecode("expected finite number")

    def bytes(): Span[Byte] =
      guardSecret()
      current.value match
        case Value.Text(s) =>
          recordVisitedOrigin()
          Span.from(s.getBytes(StandardCharsets.UTF_8))
        case _ => failDecode("expected text")

    def instant(): JInstant =
      guardSecret()
      current.value match
        case Value.Text(s) =>
          try
            val inst = JInstant.parse(s)
            recordVisitedOrigin()
            inst
          catch case NonFatal(_) => failDecode("expected ISO-8601 instant")
        case _ => failDecode("expected ISO-8601 instant")

    def duration(): JDuration =
      guardSecret()
      current.value match
        case Value.Text(s) =>
          try
            val dur = JDuration.parse(s)
            recordVisitedOrigin()
            dur
          catch case NonFatal(_) => failDecode("expected ISO-8601 duration")
        case _ => failDecode("expected ISO-8601 duration")
  end ConfigNodeReader

  /** Streaming `kyo.Codec.Writer` producing an immutable `ConfigValue` tree with no JSON hop. */
  final private class ConfigValueWriter extends Codec.Writer:
    private enum FrameKind:
      case Obj(
          fields: scala.collection.mutable.LinkedHashMap[String, ConfigValue],
          var key: Option[String],
          omitNil: Boolean
      )
      case Arr(items: scala.collection.mutable.ArrayBuffer[ConfigValue])

    private var stack: List[FrameKind] = Nil
    private var root: Option[ConfigValue] = None

    override def canWriteTopLevelNonObject: Boolean = true
    override def codecName: String = "ConfigValue"

    def resultValue: ConfigValue = root.getOrElse(ConfigValue.Record(Map.empty))
    def result(): Span[Byte] = Span.from(Array.emptyByteArray)

    private def emit(value: Option[ConfigValue]): Unit = stack match
      case Nil => root = Some(value.getOrElse(ConfigValue.Null))
      case (obj @ FrameKind.Obj(fields, keyOpt, omitNil)) :: _ =>
        keyOpt.foreach { k =>
          value match
            case Some(v) => fields.update(k, v)
            case None if !omitNil => fields.update(k, ConfigValue.Null)
            case None => ()
          obj.key = None
        }
      case FrameKind.Arr(items) :: _ =>
        items += value.getOrElse(ConfigValue.Null)

    def objectStart(name: String, fieldCount: Int): Unit =
      val _ = (name, fieldCount)
      stack =
        FrameKind.Obj(scala.collection.mutable.LinkedHashMap.empty, None, omitNil = true) :: stack

    def objectEnd(): Unit = stack match
      case FrameKind.Obj(fields, _, _) :: tail =>
        stack = tail
        emit(Some(ConfigValue.Record(fields.toMap)))
      case _ => ()

    def mapStart(size: Int): Unit =
      val _ = size
      stack =
        FrameKind.Obj(scala.collection.mutable.LinkedHashMap.empty, None, omitNil = false) :: stack

    def mapEnd(): Unit = objectEnd()

    def arrayStart(size: Int): Unit =
      val _ = size
      stack = FrameKind.Arr(scala.collection.mutable.ArrayBuffer.empty) :: stack

    def arrayEnd(): Unit = stack match
      case FrameKind.Arr(items) :: tail =>
        stack = tail
        emit(Some(ConfigValue.Sequence(items.toVector)))
      case _ => ()

    def fieldBytes(nameBytes: Array[Byte], index: Int): Unit =
      val _ = index
      stack match
        case (obj: FrameKind.Obj) :: _ =>
          obj.key = Some(new String(nameBytes, StandardCharsets.UTF_8))
        case _ => ()

    def string(value: String): Unit = emit(Some(ConfigValue.Text(value)))
    def boolean(value: Boolean): Unit = emit(Some(ConfigValue.Flag(value)))
    def int(value: Int): Unit = emit(Some(ConfigValue.Whole(value.toLong)))
    def long(value: Long): Unit = emit(Some(ConfigValue.Whole(value)))
    def short(value: Short): Unit = emit(Some(ConfigValue.Whole(value.toLong)))
    def byte(value: Byte): Unit = emit(Some(ConfigValue.Whole(value.toLong)))
    def char(value: Char): Unit = emit(Some(ConfigValue.Text(value.toString)))
    def float(value: Float): Unit = emit(Some(ConfigValue.Decimal(value.toDouble)))
    def double(value: Double): Unit = emit(Some(ConfigValue.Decimal(value)))
    def nil(): Unit = emit(None)
    def bytes(value: Span[Byte]): Unit =
      emit(Some(ConfigValue.Text(new String(value.toArrayUnsafe, StandardCharsets.UTF_8))))
    def bigInt(value: BigInt): Unit =
      if value.isValidLong then emit(Some(ConfigValue.Whole(value.toLong)))
      else emit(Some(ConfigValue.Decimal(value.toDouble)))
    def bigDecimal(value: BigDecimal): Unit =
      if value.isValidLong then emit(Some(ConfigValue.Whole(value.toLong)))
      else emit(Some(ConfigValue.Decimal(value.toDouble)))
    def instant(value: JInstant): Unit = emit(Some(ConfigValue.Text(value.toString)))
    def duration(value: JDuration): Unit = emit(Some(ConfigValue.Text(value.toString)))
  end ConfigValueWriter
end SchemaConfig
