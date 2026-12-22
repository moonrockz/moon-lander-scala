package moonrockz.lander.openrpc

import kyo.Result

/** OpenRPC `Method.paramStructure` enumeration. */
enum ParamStructure(val wire: String) derives CanEqual:
  case ByName extends ParamStructure("by-name")
  case ByPosition extends ParamStructure("by-position")
  case Either extends ParamStructure("either")

object ParamStructure:
  def parse(text: String): Result[JsonDiagnostic, ParamStructure] =
    text match
      case "by-name" => Result.succeed(ByName)
      case "by-position" => Result.succeed(ByPosition)
      case "either" => Result.succeed(Either)
      case other =>
        Result.fail(
          JsonDiagnostic(
            DiagnosticCode.InvalidValue,
            s"Invalid paramStructure '$other' (expected 'by-name', 'by-position', or 'either')"
          )
        )

/** Example payload choice enforcing mutual exclusion between inline `value` and `externalValue`. */
enum ExamplePayload derives CanEqual:
  case Absent
  case InlineValue(value: JsonValue)
  case ExternalValue(uri: UriReference)

final case class Contact(
    name: Option[String] = None,
    url: Option[UriReference] = None,
    email: Option[String] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object Contact:
  def create(
      name: Option[String] = None,
      url: Option[UriReference] = None,
      email: Option[String] = None,
      extensions: Extensions = Extensions.empty
  ): Contact =
    val b = Vector.newBuilder[(String, JsonValue)]
    name.foreach(v => b += ("name" -> JsonValue.Str(v)))
    url.foreach(v => b += ("url" -> JsonValue.Str(v.raw)))
    email.foreach(v => b += ("email" -> JsonValue.Str(v)))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    Contact(name, url, email, extensions, JsonValue.objUnsafe(b.result()))

final case class License(
    name: Option[String] = None,
    url: Option[UriReference] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object License:
  def create(
      name: Option[String] = None,
      url: Option[UriReference] = None,
      extensions: Extensions = Extensions.empty
  ): License =
    val b = Vector.newBuilder[(String, JsonValue)]
    name.foreach(v => b += ("name" -> JsonValue.Str(v)))
    url.foreach(v => b += ("url" -> JsonValue.Str(v.raw)))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    License(name, url, extensions, JsonValue.objUnsafe(b.result()))

final case class ExternalDocumentation(
    url: UriReference,
    description: Option[String] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object ExternalDocumentation:
  def create(
      url: UriReference,
      description: Option[String] = None,
      extensions: Extensions = Extensions.empty
  ): ExternalDocumentation =
    val b = Vector.newBuilder[(String, JsonValue)]
    b += ("url" -> JsonValue.Str(url.raw))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    ExternalDocumentation(url, description, extensions, JsonValue.objUnsafe(b.result()))

final case class Info(
    title: String,
    version: String,
    description: Option[String] = None,
    termsOfService: Option[UriReference] = None,
    contact: Option[Contact] = None,
    license: Option[License] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object Info:
  def create(
      title: String,
      version: String,
      description: Option[String] = None,
      termsOfService: Option[UriReference] = None,
      contact: Option[Contact] = None,
      license: Option[License] = None,
      extensions: Extensions = Extensions.empty
  ): Info =
    val b = Vector.newBuilder[(String, JsonValue)]
    b += ("title" -> JsonValue.Str(title))
    b += ("version" -> JsonValue.Str(version))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    termsOfService.foreach(v => b += ("termsOfService" -> JsonValue.Str(v.raw)))
    contact.foreach(v => b += ("contact" -> v.raw))
    license.foreach(v => b += ("license" -> v.raw))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    Info(
      title,
      version,
      description,
      termsOfService,
      contact,
      license,
      extensions,
      JsonValue.objUnsafe(b.result())
    )
  end create
end Info

final case class ServerVariable(
    defaultValue: String,
    enumValues: Option[Vector[String]] = None,
    description: Option[String] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object ServerVariable:
  def create(
      defaultValue: String,
      enumValues: Option[Vector[String]] = None,
      description: Option[String] = None,
      extensions: Extensions = Extensions.empty
  ): ServerVariable =
    val b = Vector.newBuilder[(String, JsonValue)]
    b += ("default" -> JsonValue.Str(defaultValue))
    enumValues.foreach(vs => b += ("enum" -> JsonValue.Arr(vs.map(JsonValue.Str(_)))))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    ServerVariable(
      defaultValue,
      enumValues,
      description,
      extensions,
      JsonValue.objUnsafe(b.result())
    )
  end create
end ServerVariable

final case class Server(
    url: String,
    name: Option[String] = None,
    summary: Option[String] = None,
    description: Option[String] = None,
    variables: Option[Vector[(String, ServerVariable)]] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object Server:
  def create(
      url: String,
      name: Option[String] = None,
      summary: Option[String] = None,
      description: Option[String] = None,
      variables: Option[Vector[(String, ServerVariable)]] = None,
      extensions: Extensions = Extensions.empty
  ): Server =
    val b = Vector.newBuilder[(String, JsonValue)]
    b += ("url" -> JsonValue.Str(url))
    name.foreach(v => b += ("name" -> JsonValue.Str(v)))
    summary.foreach(v => b += ("summary" -> JsonValue.Str(v)))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    val dedupVars = variables.map(OpenRpc.dedupPairs)
    dedupVars.foreach(vs =>
      b += ("variables" -> OpenRpc.dedupObj(vs.map { case (k, v) => k -> v.raw }))
    )
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    Server(url, name, summary, description, dedupVars, extensions, OpenRpc.dedupObj(b.result()))
  end create
end Server

final case class Tag(
    name: String,
    summary: Option[String] = None,
    description: Option[String] = None,
    externalDocs: Option[ExternalDocumentation] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object Tag:
  def create(
      name: String,
      summary: Option[String] = None,
      description: Option[String] = None,
      externalDocs: Option[ExternalDocumentation] = None,
      extensions: Extensions = Extensions.empty
  ): Tag =
    val b = Vector.newBuilder[(String, JsonValue)]
    b += ("name" -> JsonValue.Str(name))
    summary.foreach(v => b += ("summary" -> JsonValue.Str(v)))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    externalDocs.foreach(v => b += ("externalDocs" -> v.raw))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    Tag(name, summary, description, externalDocs, extensions, JsonValue.objUnsafe(b.result()))
end Tag

final case class ErrorObject(
    code: ErrorCode,
    message: String,
    data: Option[JsonValue] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object ErrorObject:
  def create(
      code: ErrorCode,
      message: String,
      data: Option[JsonValue] = None,
      extensions: Extensions = Extensions.empty
  ): ErrorObject =
    val b = Vector.newBuilder[(String, JsonValue)]
    b += ("code" -> JsonValue.Num(code.number))
    b += ("message" -> JsonValue.Str(message))
    data.foreach(v => b += ("data" -> v))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    ErrorObject(code, message, data, extensions, JsonValue.objUnsafe(b.result()))

final case class ContentDescriptor(
    name: String,
    schema: SchemaDoc,
    summary: Option[String] = None,
    description: Option[String] = None,
    required: Option[Boolean] = None,
    deprecated: Option[Boolean] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object ContentDescriptor:
  def create(
      name: String,
      schema: SchemaDoc,
      summary: Option[String] = None,
      description: Option[String] = None,
      required: Option[Boolean] = None,
      deprecated: Option[Boolean] = None,
      extensions: Extensions = Extensions.empty
  ): ContentDescriptor =
    val b = Vector.newBuilder[(String, JsonValue)]
    b += ("name" -> JsonValue.Str(name))
    b += ("schema" -> schema.toJson)
    summary.foreach(v => b += ("summary" -> JsonValue.Str(v)))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    required.foreach(v => b += ("required" -> JsonValue.Bool(v)))
    deprecated.foreach(v => b += ("deprecated" -> JsonValue.Bool(v)))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    ContentDescriptor(
      name,
      schema,
      summary,
      description,
      required,
      deprecated,
      extensions,
      JsonValue.objUnsafe(b.result())
    )
  end create
end ContentDescriptor

final case class Example(
    name: Option[String] = None,
    summary: Option[String] = None,
    description: Option[String] = None,
    payload: ExamplePayload = ExamplePayload.Absent,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object Example:
  def create(
      name: Option[String] = None,
      summary: Option[String] = None,
      description: Option[String] = None,
      payload: ExamplePayload = ExamplePayload.Absent,
      extensions: Extensions = Extensions.empty
  ): Example =
    val b = Vector.newBuilder[(String, JsonValue)]
    name.foreach(v => b += ("name" -> JsonValue.Str(v)))
    summary.foreach(v => b += ("summary" -> JsonValue.Str(v)))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    payload match
      case ExamplePayload.Absent => ()
      case ExamplePayload.InlineValue(v) => b += ("value" -> v)
      case ExamplePayload.ExternalValue(u) => b += ("externalValue" -> JsonValue.Str(u.raw))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    Example(name, summary, description, payload, extensions, JsonValue.objUnsafe(b.result()))
  end create
end Example

final case class ExamplePairing(
    name: String,
    params: Vector[InlineOrRef[Example]],
    result: Option[InlineOrRef[Example]] = None,
    summary: Option[String] = None,
    description: Option[String] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object ExamplePairing:
  def create(
      name: String,
      params: Vector[InlineOrRef[Example]],
      result: Option[InlineOrRef[Example]] = None,
      summary: Option[String] = None,
      description: Option[String] = None,
      extensions: Extensions = Extensions.empty
  ): ExamplePairing =
    val b = Vector.newBuilder[(String, JsonValue)]
    b += ("name" -> JsonValue.Str(name))
    b += ("params" -> JsonValue.Arr(params.map(OpenRpc.encodeInlineOrRef(_)(_.raw))))
    result.foreach(r => b += ("result" -> OpenRpc.encodeInlineOrRef(r)(_.raw)))
    summary.foreach(v => b += ("summary" -> JsonValue.Str(v)))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    ExamplePairing(
      name,
      params,
      result,
      summary,
      description,
      extensions,
      JsonValue.objUnsafe(b.result())
    )
  end create
end ExamplePairing

final case class Link(
    name: Option[String] = None,
    summary: Option[String] = None,
    description: Option[String] = None,
    method: Option[MethodName] = None,
    params: Option[JsonValue.Obj] = None,
    server: Option[Server] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object Link:
  def create(
      name: Option[String] = None,
      summary: Option[String] = None,
      description: Option[String] = None,
      method: Option[MethodName] = None,
      params: Option[JsonValue.Obj] = None,
      server: Option[Server] = None,
      extensions: Extensions = Extensions.empty
  ): Link =
    val b = Vector.newBuilder[(String, JsonValue)]
    name.foreach(v => b += ("name" -> JsonValue.Str(v)))
    summary.foreach(v => b += ("summary" -> JsonValue.Str(v)))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    method.foreach(v => b += ("method" -> JsonValue.Str(v.value)))
    params.foreach(v => b += ("params" -> v))
    server.foreach(v => b += ("server" -> v.raw))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    Link(
      name,
      summary,
      description,
      method,
      params,
      server,
      extensions,
      JsonValue.objUnsafe(b.result())
    )
  end create
end Link

final case class Method(
    name: MethodName,
    params: Vector[InlineOrRef[ContentDescriptor]],
    result: Option[InlineOrRef[ContentDescriptor]] = None,
    summary: Option[String] = None,
    description: Option[String] = None,
    tags: Option[Vector[InlineOrRef[Tag]]] = None,
    servers: Option[Vector[Server]] = None,
    deprecated: Option[Boolean] = None,
    paramStructure: Option[ParamStructure] = None,
    errors: Option[Vector[InlineOrRef[ErrorObject]]] = None,
    links: Option[Vector[InlineOrRef[Link]]] = None,
    examples: Option[Vector[InlineOrRef[ExamplePairing]]] = None,
    externalDocs: Option[ExternalDocumentation] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object Method:
  def create(
      name: MethodName,
      params: Vector[InlineOrRef[ContentDescriptor]],
      result: Option[InlineOrRef[ContentDescriptor]] = None,
      summary: Option[String] = None,
      description: Option[String] = None,
      tags: Option[Vector[InlineOrRef[Tag]]] = None,
      servers: Option[Vector[Server]] = None,
      deprecated: Option[Boolean] = None,
      paramStructure: Option[ParamStructure] = None,
      errors: Option[Vector[InlineOrRef[ErrorObject]]] = None,
      links: Option[Vector[InlineOrRef[Link]]] = None,
      examples: Option[Vector[InlineOrRef[ExamplePairing]]] = None,
      externalDocs: Option[ExternalDocumentation] = None,
      extensions: Extensions = Extensions.empty
  ): Method =
    val b = Vector.newBuilder[(String, JsonValue)]
    b += ("name" -> JsonValue.Str(name.value))
    b += ("params" -> JsonValue.Arr(params.map(OpenRpc.encodeInlineOrRef(_)(_.raw))))
    result.foreach(r => b += ("result" -> OpenRpc.encodeInlineOrRef(r)(_.raw)))
    summary.foreach(v => b += ("summary" -> JsonValue.Str(v)))
    description.foreach(v => b += ("description" -> JsonValue.Str(v)))
    tags.foreach(ts => b += ("tags" -> JsonValue.Arr(ts.map(OpenRpc.encodeInlineOrRef(_)(_.raw)))))
    servers.foreach(ss => b += ("servers" -> JsonValue.Arr(ss.map(_.raw))))
    deprecated.foreach(v => b += ("deprecated" -> JsonValue.Bool(v)))
    paramStructure.foreach(v => b += ("paramStructure" -> JsonValue.Str(v.wire)))
    errors.foreach(es =>
      b += ("errors" -> JsonValue.Arr(es.map(OpenRpc.encodeInlineOrRef(_)(_.raw))))
    )
    links.foreach(ls =>
      b += ("links" -> JsonValue.Arr(ls.map(OpenRpc.encodeInlineOrRef(_)(_.raw))))
    )
    examples.foreach(ex =>
      b += ("examples" -> JsonValue.Arr(ex.map(OpenRpc.encodeInlineOrRef(_)(_.raw))))
    )
    externalDocs.foreach(v => b += ("externalDocs" -> v.raw))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    Method(
      name,
      params,
      result,
      summary,
      description,
      tags,
      servers,
      deprecated,
      paramStructure,
      errors,
      links,
      examples,
      externalDocs,
      extensions,
      JsonValue.objUnsafe(b.result())
    )
  end create
end Method

final case class Components(
    contentDescriptors: Option[Vector[(ComponentKey, ContentDescriptor)]] = None,
    schemas: Option[Vector[(ComponentKey, SchemaDoc)]] = None,
    examples: Option[Vector[(ComponentKey, Example)]] = None,
    links: Option[Vector[(ComponentKey, Link)]] = None,
    errors: Option[Vector[(ComponentKey, ErrorObject)]] = None,
    examplePairings: Option[Vector[(ComponentKey, ExamplePairing)]] = None,
    examplePairingObjects: Option[Vector[(ComponentKey, ExamplePairing)]] = None,
    tags: Option[Vector[(ComponentKey, Tag)]] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual

object Components:
  def create(
      contentDescriptors: Option[Vector[(ComponentKey, ContentDescriptor)]] = None,
      schemas: Option[Vector[(ComponentKey, SchemaDoc)]] = None,
      examples: Option[Vector[(ComponentKey, Example)]] = None,
      links: Option[Vector[(ComponentKey, Link)]] = None,
      errors: Option[Vector[(ComponentKey, ErrorObject)]] = None,
      examplePairings: Option[Vector[(ComponentKey, ExamplePairing)]] = None,
      examplePairingObjects: Option[Vector[(ComponentKey, ExamplePairing)]] = None,
      tags: Option[Vector[(ComponentKey, Tag)]] = None,
      extensions: Extensions = Extensions.empty
  ): Components =
    val dCd = contentDescriptors.map(OpenRpc.dedupComponentPairs)
    val dSc = schemas.map(OpenRpc.dedupComponentPairs)
    val dEx = examples.map(OpenRpc.dedupComponentPairs)
    val dLk = links.map(OpenRpc.dedupComponentPairs)
    val dEr = errors.map(OpenRpc.dedupComponentPairs)
    val dEp = examplePairings.map(OpenRpc.dedupComponentPairs)
    val dEpo = examplePairingObjects.map(OpenRpc.dedupComponentPairs)
    val dTg = tags.map(OpenRpc.dedupComponentPairs)
    val b = Vector.newBuilder[(String, JsonValue)]
    dCd.foreach(xs =>
      b += ("contentDescriptors" -> OpenRpc.dedupObj(xs.map { case (k, v) => k.value -> v.raw }))
    )
    dSc.foreach(xs =>
      b += ("schemas" -> OpenRpc.dedupObj(xs.map { case (k, v) => k.value -> v.toJson }))
    )
    dEx.foreach(xs =>
      b += ("examples" -> OpenRpc.dedupObj(xs.map { case (k, v) => k.value -> v.raw }))
    )
    dLk.foreach(xs =>
      b += ("links" -> OpenRpc.dedupObj(xs.map { case (k, v) => k.value -> v.raw }))
    )
    dEr.foreach(xs =>
      b += ("errors" -> OpenRpc.dedupObj(xs.map { case (k, v) => k.value -> v.raw }))
    )
    dEp.foreach(xs =>
      b += ("examplePairings" -> OpenRpc.dedupObj(xs.map { case (k, v) => k.value -> v.raw }))
    )
    dEpo.foreach(xs =>
      b += ("examplePairingObjects" -> OpenRpc.dedupObj(xs.map { case (k, v) => k.value -> v.raw }))
    )
    dTg.foreach(xs => b += ("tags" -> OpenRpc.dedupObj(xs.map { case (k, v) => k.value -> v.raw })))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    Components(
      dCd,
      dSc,
      dEx,
      dLk,
      dEr,
      dEp,
      dEpo,
      dTg,
      extensions,
      OpenRpc.dedupObj(b.result())
    )
  end create
end Components

/** Root OpenRPC `1.3.2` or `1.4.x` document preserving all fields, extensions, and exact JSON. */
final case class Document(
    openrpc: DocumentVersion,
    info: Info,
    methods: Vector[InlineOrRef[Method]],
    servers: Option[Vector[Server]] = None,
    components: Option[Components] = None,
    externalDocs: Option[ExternalDocumentation] = None,
    schemaUri: Option[String] = None,
    extensions: Extensions = Extensions.empty,
    raw: JsonValue.Obj
) derives CanEqual:
  def toJson: JsonValue.Obj = raw

  /** All draft-07 schema root pointers known to the typed OpenRPC document model. */
  def schemaRoots: Vector[JsonPointer] =
    val roots = Vector.newBuilder[JsonPointer]
    var i = 0
    while i < methods.length do
      methods(i) match
        case InlineOrRef.Inline(m) =>
          val mPath = Vector("methods", i.toString)
          var j = 0
          while j < m.params.length do
            m.params(j) match
              case InlineOrRef.Inline(_) =>
                roots += new JsonPointer(mPath ++ Vector("params", j.toString, "schema"))
              case InlineOrRef.Ref(_) => ()
            j += 1
          m.result match
            case Some(InlineOrRef.Inline(_)) =>
              roots += new JsonPointer(mPath ++ Vector("result", "schema"))
            case _ => ()
        case InlineOrRef.Ref(_) => ()
      end match
      i += 1
    end while
    components.foreach { comps =>
      comps.schemas.foreach { schemas =>
        schemas.foreach { case (k, _) =>
          roots += new JsonPointer(Vector("components", "schemas", k.value))
        }
      }
      comps.contentDescriptors.foreach { descs =>
        descs.foreach { case (k, _) =>
          roots += new JsonPointer(Vector("components", "contentDescriptors", k.value, "schema"))
        }
      }
    }
    roots.result()
  end schemaRoots

  /** Export this document as an explicit immutable `Resource` whose `schemaRoots` cover every
    * schema position in its typed model while leaving error `data`, `examples`, and `x-*`
    * extensions opaque.
    */
  def asResource(
      uri: UriReference,
      aliases: Vector[UriReference] = Vector.empty,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, Resource] =
    val checkedRoots = Vector.newBuilder[JsonPointer]
    val roots = schemaRoots
    var i = 0
    while i < roots.length do
      JsonPointer.fromTokens(roots(i).tokens, limits) match
        case Result.Success(ptr) => checkedRoots += ptr
        case Result.Failure(d) => return Result.fail(d)
        case Result.Panic(ex) =>
          return Result.fail(JsonDiagnostic(DiagnosticCode.InvalidPointer, ex.getMessage))
      i += 1
    Resource.create(uri, raw, aliases, checkedRoots.result(), limits)
  end asResource
end Document

object Document:
  def create(
      openrpc: DocumentVersion,
      info: Info,
      methods: Vector[InlineOrRef[Method]],
      servers: Option[Vector[Server]] = None,
      components: Option[Components] = None,
      externalDocs: Option[ExternalDocumentation] = None,
      schemaUri: Option[String] = None,
      extensions: Extensions = Extensions.empty
  ): Document =
    val b = Vector.newBuilder[(String, JsonValue)]
    schemaUri.foreach(s => b += ("$schema" -> JsonValue.Str(s)))
    b += ("openrpc" -> JsonValue.Str(openrpc.value))
    b += ("info" -> info.raw)
    servers.foreach(ss => b += ("servers" -> JsonValue.Arr(ss.map(_.raw))))
    b += ("methods" -> JsonValue.Arr(methods.map(OpenRpc.encodeInlineOrRef(_)(_.raw))))
    components.foreach(c => b += ("components" -> c.raw))
    externalDocs.foreach(d => b += ("externalDocs" -> d.raw))
    extensions.entries.foreach { case (k, v) => b += (k.value -> v) }
    Document(
      openrpc,
      info,
      methods,
      servers,
      components,
      externalDocs,
      schemaUri,
      extensions,
      JsonValue.objUnsafe(b.result())
    )
  end create
end Document

/** Result of reading a JSON string as an OpenRPC document.
  *
  * Even when typed AST lowering fails (e.g., `UnsupportedVersion`, `DuplicateKey`, or `WrongType`),
  * `cst` preserves the exact parsed JSON source when JSON syntax itself was valid.
  */
final case class ReadResult(
    cst: CstDocument,
    document: Option[Document],
    diagnostics: Vector[JsonDiagnostic]
) derives CanEqual:
  def isSuccess: Boolean = document.isDefined && diagnostics.isEmpty

/** Internal decoders shared by `OpenRpc.read` and `Validator` (for resolving referenced objects).
  */
private[openrpc] object OpenRpcDecoders:
  final private class DecodeFail(val diagnostic: JsonDiagnostic)
      extends Exception(diagnostic.message)

  private def fail(code: DiagnosticCode, msg: String, path: Vector[String]): Nothing =
    throw new DecodeFail(JsonDiagnostic(code, msg, path))

  private def expectObj(v: JsonValue, path: Vector[String]): JsonValue.Obj =
    v match
      case o: JsonValue.Obj => o
      case _ => fail(DiagnosticCode.WrongType, "Expected a JSON object", path)

  private def expectArr(v: JsonValue, path: Vector[String]): Vector[JsonValue] =
    v match
      case JsonValue.Arr(items) => items
      case _ => fail(DiagnosticCode.WrongType, "Expected a JSON array", path)

  private def expectStr(v: JsonValue, path: Vector[String], nonEmpty: Boolean = false): String =
    v match
      case JsonValue.Str(s) =>
        if nonEmpty && s.isEmpty then
          fail(DiagnosticCode.InvalidValue, "Expected a non-empty string", path)
        else s
      case _ => fail(DiagnosticCode.WrongType, "Expected a JSON string", path)

  private def expectBool(v: JsonValue, path: Vector[String]): Boolean =
    v match
      case JsonValue.Bool(b) => b
      case _ => fail(DiagnosticCode.WrongType, "Expected a JSON boolean", path)

  private def expectField(o: JsonValue.Obj, name: String, path: Vector[String]): JsonValue =
    o.get(name) match
      case Some(v) => v
      case None => fail(DiagnosticCode.MissingField, s"Missing required field '$name'", path)

  private def optStr(
      o: JsonValue.Obj,
      name: String,
      path: Vector[String],
      nonEmpty: Boolean = false
  ): Option[String] =
    o.get(name).map(v => expectStr(v, path :+ name, nonEmpty))

  private def optBool(o: JsonValue.Obj, name: String, path: Vector[String]): Option[Boolean] =
    o.get(name).map(v => expectBool(v, path :+ name))

  private def expectUri(v: JsonValue, path: Vector[String], limits: JsonLimits): UriReference =
    val s = expectStr(v, path)
    UriReference.parse(s, limits) match
      case Result.Success(u) => u
      case Result.Failure(d) => fail(d.code, d.message, path)
      case Result.Panic(ex) => fail(DiagnosticCode.InvalidReference, ex.getMessage, path)

  private def optUri(
      o: JsonValue.Obj,
      name: String,
      path: Vector[String],
      limits: JsonLimits
  ): Option[UriReference] =
    o.get(name).map(v => expectUri(v, path :+ name, limits))

  private def tryRef(
      v: JsonValue,
      path: Vector[String],
      limits: JsonLimits
  ): Option[ReferenceObject] =
    v match
      case o: JsonValue.Obj =>
        o.get("$ref").map { rv =>
          val u = expectUri(rv, path :+ "$ref", limits)
          ReferenceObject(u, o)
        }
      case _ => None

  private def inlineOrRef[A](v: JsonValue, path: Vector[String], limits: JsonLimits)(
      decodeInline: (JsonValue, Vector[String]) => A
  ): InlineOrRef[A] =
    tryRef(v, path, limits) match
      case Some(r) => InlineOrRef.Ref(r)
      case None => InlineOrRef.Inline(decodeInline(v, path))

  private def decodeContact(v: JsonValue, path: Vector[String], limits: JsonLimits): Contact =
    val o = expectObj(v, path)
    Contact(
      name = optStr(o, "name", path),
      url = optUri(o, "url", path, limits),
      email = optStr(o, "email", path),
      extensions = Extensions.fromObject(o),
      raw = o
    )

  private def decodeLicense(v: JsonValue, path: Vector[String], limits: JsonLimits): License =
    val o = expectObj(v, path)
    License(
      name = optStr(o, "name", path),
      url = optUri(o, "url", path, limits),
      extensions = Extensions.fromObject(o),
      raw = o
    )

  private def decodeExternalDocs(
      v: JsonValue,
      path: Vector[String],
      limits: JsonLimits
  ): ExternalDocumentation =
    val o = expectObj(v, path)
    val url = expectUri(expectField(o, "url", path), path :+ "url", limits)
    val desc = optStr(o, "description", path)
    ExternalDocumentation(url, desc, Extensions.fromObject(o), o)

  private def decodeInfo(v: JsonValue, path: Vector[String], limits: JsonLimits): Info =
    val o = expectObj(v, path)
    val title = expectStr(expectField(o, "title", path), path :+ "title")
    val version = expectStr(expectField(o, "version", path), path :+ "version")
    Info(
      title = title,
      version = version,
      description = optStr(o, "description", path),
      termsOfService = optUri(o, "termsOfService", path, limits),
      contact = o.get("contact").map(c => decodeContact(c, path :+ "contact", limits)),
      license = o.get("license").map(l => decodeLicense(l, path :+ "license", limits)),
      extensions = Extensions.fromObject(o),
      raw = o
    )

  private def decodeServerVar(v: JsonValue, path: Vector[String]): ServerVariable =
    val o = expectObj(v, path)
    val defVal = expectStr(expectField(o, "default", path), path :+ "default")
    val enums = o.get("enum").map { ev =>
      expectArr(ev, path :+ "enum").zipWithIndex.map { case (item, i) =>
        expectStr(item, path :+ "enum" :+ i.toString)
      }
    }
    ServerVariable(defVal, enums, optStr(o, "description", path), Extensions.fromObject(o), o)

  private def decodeServer(v: JsonValue, path: Vector[String]): Server =
    val o = expectObj(v, path)
    val url = expectStr(expectField(o, "url", path), path :+ "url")
    val vars = o.get("variables").map { vv =>
      expectObj(vv, path :+ "variables").fields.map { case (k, fv) =>
        k -> decodeServerVar(fv, path :+ "variables" :+ k)
      }
    }
    Server(
      url = url,
      name = optStr(o, "name", path),
      summary = optStr(o, "summary", path),
      description = optStr(o, "description", path),
      variables = vars,
      extensions = Extensions.fromObject(o),
      raw = o
    )
  end decodeServer

  private def decodeTagInline(v: JsonValue, path: Vector[String], limits: JsonLimits): Tag =
    val o = expectObj(v, path)
    if o.contains("$ref") then
      fail(DiagnosticCode.WrongType, "Expected an inline Tag object, not a $ref", path)
    val name = expectStr(expectField(o, "name", path), path :+ "name", nonEmpty = true)
    Tag(
      name = name,
      summary = optStr(o, "summary", path),
      description = optStr(o, "description", path),
      externalDocs =
        o.get("externalDocs").map(d => decodeExternalDocs(d, path :+ "externalDocs", limits)),
      extensions = Extensions.fromObject(o),
      raw = o
    )

  private def decodeErrorInline(v: JsonValue, path: Vector[String]): ErrorObject =
    val o = expectObj(v, path)
    if o.contains("$ref") then
      fail(DiagnosticCode.WrongType, "Expected an inline Error object, not a $ref", path)
    val codeVal = expectField(o, "code", path)
    val code = codeVal match
      case JsonValue.Num(n) =>
        ErrorCode.fromNumber(n) match
          case Result.Success(ec) => ec
          case Result.Failure(d) => fail(d.code, d.message, path :+ "code")
          case Result.Panic(ex) => fail(DiagnosticCode.InvalidValue, ex.getMessage, path :+ "code")
      case _ =>
        fail(DiagnosticCode.WrongType, "Expected an integer error code", path :+ "code")
    val msg = expectStr(expectField(o, "message", path), path :+ "message")
    ErrorObject(code, msg, o.get("data"), Extensions.fromObject(o), o)
  end decodeErrorInline

  private def decodeDescriptorInline(
      v: JsonValue,
      path: Vector[String],
      limits: JsonLimits
  ): ContentDescriptor =
    val o = expectObj(v, path)
    if o.contains("$ref") then
      fail(
        DiagnosticCode.WrongType,
        "Expected an inline ContentDescriptor object, not a $ref",
        path
      )
    val name = expectStr(expectField(o, "name", path), path :+ "name", nonEmpty = true)
    val schemaVal = expectField(o, "schema", path)
    val schema = SchemaDoc.fromJson(schemaVal, limits) match
      case Result.Success(s) => s
      case Result.Failure(d) => fail(d.code, d.message, path :+ "schema")
      case Result.Panic(ex) => fail(DiagnosticCode.WrongType, ex.getMessage, path :+ "schema")
    ContentDescriptor(
      name = name,
      schema = schema,
      summary = optStr(o, "summary", path),
      description = optStr(o, "description", path),
      required = optBool(o, "required", path),
      deprecated = optBool(o, "deprecated", path),
      extensions = Extensions.fromObject(o),
      raw = o
    )
  end decodeDescriptorInline

  private def decodeExampleInline(v: JsonValue, path: Vector[String], limits: JsonLimits): Example =
    val o = expectObj(v, path)
    if o.contains("$ref") then
      fail(DiagnosticCode.WrongType, "Expected an inline Example object, not a $ref", path)
    val name = optStr(o, "name", path)
    val summary = optStr(o, "summary", path)
    val description = optStr(o, "description", path)
    val hasVal = o.contains("value")
    val hasExt = o.contains("externalValue")
    if hasVal && hasExt then
      fail(
        DiagnosticCode.WrongType,
        "value and externalValue are mutually exclusive",
        path :+ "externalValue"
      )
    val payload =
      if hasVal then ExamplePayload.InlineValue(o.get("value").get)
      else if hasExt then
        ExamplePayload.ExternalValue(
          expectUri(o.get("externalValue").get, path :+ "externalValue", limits)
        )
      else ExamplePayload.Absent
    Example(name, summary, description, payload, Extensions.fromObject(o), o)
  end decodeExampleInline

  private def decodePairingInline(
      v: JsonValue,
      path: Vector[String],
      limits: JsonLimits
  ): ExamplePairing =
    val o = expectObj(v, path)
    if o.contains("$ref") then
      fail(DiagnosticCode.WrongType, "Expected an inline ExamplePairing object, not a $ref", path)
    val name = expectStr(expectField(o, "name", path), path :+ "name", nonEmpty = true)
    val params = expectArr(expectField(o, "params", path), path :+ "params").zipWithIndex.map {
      case (item, i) =>
        inlineOrRef(item, path :+ "params" :+ i.toString, limits)(decodeExampleInline(_, _, limits))
    }
    val result = o
      .get("result")
      .map(r => inlineOrRef(r, path :+ "result", limits)(decodeExampleInline(_, _, limits)))
    ExamplePairing(
      name = name,
      params = params,
      result = result,
      summary = optStr(o, "summary", path),
      description = optStr(o, "description", path),
      extensions = Extensions.fromObject(o),
      raw = o
    )
  end decodePairingInline

  private def decodeLinkInline(v: JsonValue, path: Vector[String]): Link =
    val o = expectObj(v, path)
    if o.contains("$ref") then
      fail(DiagnosticCode.WrongType, "Expected an inline Link object, not a $ref", path)
    val name = optStr(o, "name", path, nonEmpty = true)
    val method = o.get("method").map { mv =>
      val s = expectStr(mv, path :+ "method")
      MethodName.parse(s) match
        case Result.Success(mn) => mn
        case Result.Failure(d) => fail(d.code, d.message, path :+ "method")
        case Result.Panic(ex) => fail(DiagnosticCode.InvalidValue, ex.getMessage, path :+ "method")
    }
    val params = o.get("params").map(pv => expectObj(pv, path :+ "params"))
    val server = o.get("server").map(sv => decodeServer(sv, path :+ "server"))
    Link(
      name = name,
      summary = optStr(o, "summary", path),
      description = optStr(o, "description", path),
      method = method,
      params = params,
      server = server,
      extensions = Extensions.fromObject(o),
      raw = o
    )
  end decodeLinkInline

  private def decodeMethodInline(v: JsonValue, path: Vector[String], limits: JsonLimits): Method =
    val o = expectObj(v, path)
    if o.contains("$ref") then
      fail(DiagnosticCode.WrongType, "Expected an inline Method object, not a $ref", path)
    val rawName = expectStr(expectField(o, "name", path), path :+ "name")
    val name = MethodName.parse(rawName) match
      case Result.Success(mn) => mn
      case Result.Failure(d) => fail(d.code, d.message, path :+ "name")
      case Result.Panic(ex) => fail(DiagnosticCode.InvalidValue, ex.getMessage, path :+ "name")
    val params = expectArr(expectField(o, "params", path), path :+ "params").zipWithIndex.map {
      case (item, i) =>
        inlineOrRef(item, path :+ "params" :+ i.toString, limits)(
          decodeDescriptorInline(_, _, limits)
        )
    }
    val result = o
      .get("result")
      .map(r => inlineOrRef(r, path :+ "result", limits)(decodeDescriptorInline(_, _, limits)))
    val tags = o.get("tags").map { tv =>
      expectArr(tv, path :+ "tags").zipWithIndex.map { case (item, i) =>
        inlineOrRef(item, path :+ "tags" :+ i.toString, limits)(decodeTagInline(_, _, limits))
      }
    }
    val servers = o.get("servers").map { sv =>
      expectArr(sv, path :+ "servers").zipWithIndex.map { case (item, i) =>
        decodeServer(item, path :+ "servers" :+ i.toString)
      }
    }
    val paramStruct = o.get("paramStructure").map { pv =>
      val s = expectStr(pv, path :+ "paramStructure")
      ParamStructure.parse(s) match
        case Result.Success(ps) => ps
        case Result.Failure(d) => fail(d.code, d.message, path :+ "paramStructure")
        case Result.Panic(ex) =>
          fail(DiagnosticCode.InvalidValue, ex.getMessage, path :+ "paramStructure")
    }
    val errors = o.get("errors").map { ev =>
      expectArr(ev, path :+ "errors").zipWithIndex.map { case (item, i) =>
        inlineOrRef(item, path :+ "errors" :+ i.toString, limits)((iv, ip) =>
          decodeErrorInline(iv, ip)
        )
      }
    }
    val links = o.get("links").map { lv =>
      expectArr(lv, path :+ "links").zipWithIndex.map { case (item, i) =>
        inlineOrRef(item, path :+ "links" :+ i.toString, limits)((iv, ip) =>
          decodeLinkInline(iv, ip)
        )
      }
    }
    val examples = o.get("examples").map { ev =>
      expectArr(ev, path :+ "examples").zipWithIndex.map { case (item, i) =>
        inlineOrRef(item, path :+ "examples" :+ i.toString, limits)(
          decodePairingInline(_, _, limits)
        )
      }
    }
    Method(
      name = name,
      params = params,
      result = result,
      summary = optStr(o, "summary", path),
      description = optStr(o, "description", path),
      tags = tags,
      servers = servers,
      deprecated = optBool(o, "deprecated", path),
      paramStructure = paramStruct,
      errors = errors,
      links = links,
      examples = examples,
      externalDocs =
        o.get("externalDocs").map(d => decodeExternalDocs(d, path :+ "externalDocs", limits)),
      extensions = Extensions.fromObject(o),
      raw = o
    )
  end decodeMethodInline

  private def decodeComponents(v: JsonValue, path: Vector[String], limits: JsonLimits): Components =
    val o = expectObj(v, path)

    def decodeTable[A](
        tableName: String
    )(decodeEntry: (JsonValue, Vector[String]) => A): Option[Vector[(ComponentKey, A)]] =
      o.get(tableName).map { tv =>
        val tObj = expectObj(tv, path :+ tableName)
        tObj.fields.map { case (k, fv) =>
          ComponentKey.fromWire(k) -> decodeEntry(fv, path :+ tableName :+ k)
        }
      }

    Components(
      contentDescriptors = decodeTable("contentDescriptors")(decodeDescriptorInline(_, _, limits)),
      schemas = decodeTable("schemas") { (sv, sp) =>
        SchemaDoc.fromJson(sv, limits) match
          case Result.Success(s) => s
          case Result.Failure(d) => fail(d.code, d.message, sp)
          case Result.Panic(ex) => fail(DiagnosticCode.WrongType, ex.getMessage, sp)
      },
      examples = decodeTable("examples")(decodeExampleInline(_, _, limits)),
      links = decodeTable("links")((lv, lp) => decodeLinkInline(lv, lp)),
      errors = decodeTable("errors")((ev, ep) => decodeErrorInline(ev, ep)),
      examplePairings = decodeTable("examplePairings")(decodePairingInline(_, _, limits)),
      examplePairingObjects =
        decodeTable("examplePairingObjects")(decodePairingInline(_, _, limits)),
      tags = decodeTable("tags")(decodeTagInline(_, _, limits)),
      extensions = Extensions.fromObject(o),
      raw = o
    )
  end decodeComponents

  def decodeDocument(value: JsonValue, limits: JsonLimits): Result[JsonDiagnostic, Document] =
    try
      val o = expectObj(value, Vector.empty)
      val verStr = expectStr(expectField(o, "openrpc", Vector.empty), Vector("openrpc"))
      val version = DocumentVersion.parse(verStr) match
        case Result.Success(v) => v
        case Result.Failure(d) => fail(d.code, d.message, Vector("openrpc"))
        case Result.Panic(ex) =>
          fail(DiagnosticCode.UnsupportedVersion, ex.getMessage, Vector("openrpc"))
      val info = decodeInfo(expectField(o, "info", Vector.empty), Vector("info"), limits)
      val methods = expectArr(
        expectField(o, "methods", Vector.empty),
        Vector("methods")
      ).zipWithIndex.map { case (item, i) =>
        inlineOrRef(item, Vector("methods", i.toString), limits)(decodeMethodInline(_, _, limits))
      }
      val servers = o.get("servers").map { sv =>
        expectArr(sv, Vector("servers")).zipWithIndex.map { case (item, i) =>
          decodeServer(item, Vector("servers", i.toString))
        }
      }
      val components =
        o.get("components").map(cv => decodeComponents(cv, Vector("components"), limits))
      val externalDocs =
        o.get("externalDocs").map(dv => decodeExternalDocs(dv, Vector("externalDocs"), limits))
      val schemaUri = o.get("$schema").collect { case JsonValue.Str(s) => s }
      Result.succeed(
        Document(
          openrpc = version,
          info = info,
          methods = methods,
          servers = servers,
          components = components,
          externalDocs = externalDocs,
          schemaUri = schemaUri,
          extensions = Extensions.fromObject(o),
          raw = o
        )
      )
    catch case e: DecodeFail => Result.fail(e.diagnostic)

  def decodeMethod(
      v: JsonValue,
      path: Vector[String],
      limits: JsonLimits
  ): Result[JsonDiagnostic, Method] =
    try Result.succeed(decodeMethodInline(v, path, limits))
    catch case e: DecodeFail => Result.fail(e.diagnostic)

  def decodeDescriptor(
      v: JsonValue,
      path: Vector[String],
      limits: JsonLimits
  ): Result[JsonDiagnostic, ContentDescriptor] =
    try Result.succeed(decodeDescriptorInline(v, path, limits))
    catch case e: DecodeFail => Result.fail(e.diagnostic)

  def decodeExample(
      v: JsonValue,
      path: Vector[String],
      limits: JsonLimits
  ): Result[JsonDiagnostic, Example] =
    try Result.succeed(decodeExampleInline(v, path, limits))
    catch case e: DecodeFail => Result.fail(e.diagnostic)

  def decodePairing(
      v: JsonValue,
      path: Vector[String],
      limits: JsonLimits
  ): Result[JsonDiagnostic, ExamplePairing] =
    try Result.succeed(decodePairingInline(v, path, limits))
    catch case e: DecodeFail => Result.fail(e.diagnostic)

  def decodeLink(v: JsonValue, path: Vector[String]): Result[JsonDiagnostic, Link] =
    try Result.succeed(decodeLinkInline(v, path))
    catch case e: DecodeFail => Result.fail(e.diagnostic)

  def decodeError(v: JsonValue, path: Vector[String]): Result[JsonDiagnostic, ErrorObject] =
    try Result.succeed(decodeErrorInline(v, path))
    catch case e: DecodeFail => Result.fail(e.diagnostic)

  def decodeTag(
      v: JsonValue,
      path: Vector[String],
      limits: JsonLimits
  ): Result[JsonDiagnostic, Tag] =
    try Result.succeed(decodeTagInline(v, path, limits))
    catch case e: DecodeFail => Result.fail(e.diagnostic)
end OpenRpcDecoders

/** Public entry points for reading, lowering, editing, validating, and writing OpenRPC documents.
  */
object OpenRpc:
  private[openrpc] def dedupObj(fields: Vector[(String, JsonValue)]): JsonValue.Obj =
    var obj = JsonValue.emptyObj
    var i = 0
    while i < fields.length do
      val (k, v) = fields(i)
      obj = obj.updated(k, v)
      i += 1
    obj

  private[openrpc] def dedupPairs[A](pairs: Vector[(String, A)]): Vector[(String, A)] =
    val order = scala.collection.mutable.ArrayBuffer.empty[String]
    val map = scala.collection.mutable.HashMap.empty[String, A]
    pairs.foreach { case (k, v) =>
      if !map.contains(k) then order += k
      val _ = map.put(k, v)
    }
    order.iterator.map(k => k -> map(k)).toVector

  private[openrpc] def dedupComponentPairs[A](
      pairs: Vector[(ComponentKey, A)]
  ): Vector[(ComponentKey, A)] =
    val order = scala.collection.mutable.ArrayBuffer.empty[String]
    val map = scala.collection.mutable.HashMap.empty[String, (ComponentKey, A)]
    pairs.foreach { case (k, v) =>
      if !map.contains(k.value) then order += k.value
      val _ = map.put(k.value, (k, v))
    }
    order.iterator.map(k => map(k)).toVector

  private[openrpc] def encodeInlineOrRef[A](item: InlineOrRef[A])(
      f: A => JsonValue.Obj
  ): JsonValue.Obj =
    item match
      case InlineOrRef.Inline(v) => f(v)
      case InlineOrRef.Ref(r) => r.raw

  /** Parse strict JSON into a `CstDocument` and attempt typed OpenRPC AST lowering.
    *
    * Returns `Result.Failure` only when JSON syntax or limits prevent CST construction. When JSON
    * syntax is valid but lowering fails (`DuplicateKey`, `UnsupportedVersion`, `WrongType`, etc.),
    * returns `Result.Success(ReadResult(cst, None, diagnostics))` with the exact CST preserved.
    */
  def read(
      source: String,
      sourceId: Option[String] = None,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, ReadResult] =
    ExactJson.parse(source, sourceId, limits).map { cst =>
      lower(cst, limits) match
        case Result.Success(doc) => ReadResult(cst, Some(doc), Vector.empty)
        case Result.Failure(d) =>
          val located =
            if d.span.isDefined then d
            else
              cst.sourceMap
                .first(d.path)
                .map(loc => d.copy(span = Some(loc.valueSpan)))
                .getOrElse(d)
          ReadResult(cst, None, Vector(located))
        case Result.Panic(ex) =>
          ReadResult(cst, None, Vector(JsonDiagnostic(DiagnosticCode.InvalidValue, ex.getMessage)))
    }

  /** Lower an existing `CstDocument` to a typed `Document`. */
  def lower(
      cst: CstDocument,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, Document] =
    cst.lower(limits).flatMap { json =>
      OpenRpcDecoders.decodeDocument(json, limits).mapFailure { d =>
        if d.span.isDefined then d
        else cst.sourceMap.first(d.path).map(loc => d.copy(span = Some(loc.valueSpan))).getOrElse(d)
      }
    }

  /** Apply an ownership-checked value edit to `cst` and re-lower to `ReadResult`. */
  def replaceValue(
      cst: CstDocument,
      node: NodeId,
      replacement: JsonValue,
      format: WriteFormat = WriteFormat.Canonical,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, ReadResult] =
    cst.replaceValue(node, replacement, format, limits).map { updated =>
      lower(updated, limits) match
        case Result.Success(doc) => ReadResult(updated, Some(doc), Vector.empty)
        case Result.Failure(d) =>
          val located =
            if d.span.isDefined then d
            else
              updated.sourceMap
                .first(d.path)
                .map(loc => d.copy(span = Some(loc.valueSpan)))
                .getOrElse(d)
          ReadResult(updated, None, Vector(located))
        case Result.Panic(ex) =>
          ReadResult(
            updated,
            None,
            Vector(JsonDiagnostic(DiagnosticCode.InvalidValue, ex.getMessage))
          )
    }

  /** Write a `Document` as deterministic canonical or pretty JSON with UTF-16 sorted keys. */
  def write(
      document: Document,
      format: WriteFormat = WriteFormat.Canonical,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, String] =
    ExactJson.write(document.raw, format, limits)

  /** Validate an OpenRPC document across all five facets without performing any I/O. */
  def validate(
      document: Document,
      profile: ValidationProfile = ValidationProfile.Specification,
      resources: ResourceSet = ResourceSet.empty,
      base: Option[UriReference] = None,
      sourceMap: Option[SourceMap] = None,
      limits: JsonLimits = JsonLimits.Default
  ): ValidationReport =
    OpenRpcValidator.validate(document, profile, resources, base, sourceMap, limits)

  /** Validate an OpenRPC document and gate `ValidatedDocument` construction on closed completeness
    * and the selected profile's required facets. The returned `report` is identical to `validate`.
    */
  def validateClosed(
      document: Document,
      profile: ValidationProfile = ValidationProfile.Specification,
      resources: ResourceSet = ResourceSet.empty,
      base: Option[UriReference] = None,
      sourceMap: Option[SourceMap] = None,
      limits: JsonLimits = JsonLimits.Default
  ): ClosedValidation =
    OpenRpcValidator.validateClosed(document, profile, resources, base, sourceMap, limits)

  /** Explicitly validate a standalone or extension-held `SchemaDoc` at a caller-chosen path. */
  def validateSchema(
      schema: SchemaDoc,
      path: Vector[String] = Vector.empty,
      resources: ResourceSet = ResourceSet.empty,
      base: Option[UriReference] = None,
      limits: JsonLimits = JsonLimits.Default
  ): SchemaValidationReport =
    OpenRpcValidator.validateSchema(schema, path, resources, base, limits)
end OpenRpc
