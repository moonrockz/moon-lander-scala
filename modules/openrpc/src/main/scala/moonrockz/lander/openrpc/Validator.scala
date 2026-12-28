package moonrockz.lander.openrpc

import kyo.Result
import scala.collection.mutable

/** Per-facet validation outcome. */
enum Coverage derives CanEqual:
  case Passed, Failed, Incomplete

/** Validation profile governing the three recorded prose/metaschema discrepancies and closed gate.
  */
enum ValidationProfile derives CanEqual:
  case Specification, MetaschemaCompatibility

/** Severity of one validation finding. */
enum Severity derives CanEqual:
  case Error, Warning, Information

/** Validation facet to which a finding belongs. */
enum Phase derives CanEqual:
  case Model, SchemaDocument, References, Normative, Artifact

/** Frozen list of recorded prose-vs-metaschema discrepancies that downgrade from `Error` to
  * `Warning` under `ValidationProfile.MetaschemaCompatibility`.
  */
enum Discrepancy derives CanEqual:
  case OptionalParameterBeforeRequired, ServerNameOmitted, LicenseNameOmitted

object Discrepancy:
  val CompatibilityDiscrepancies: Vector[Discrepancy] = Vector(
    OptionalParameterBeforeRequired,
    ServerNameOmitted,
    LicenseNameOmitted
  )

/** Location of a finding, carrying source span and sourceId only for the input document when a
  * `SourceMap` was supplied.
  */
final case class FindingLocation(
    resource: Option[UriReference],
    path: Vector[String],
    span: Option[Span] = None,
    sourceId: Option[String] = None
) derives CanEqual

/** One structured validation finding. */
final case class Finding(
    diagnostic: JsonDiagnostic,
    severity: Severity,
    phase: Phase,
    location: FindingLocation,
    related: Vector[FindingLocation] = Vector.empty,
    chain: Vector[FindingLocation] = Vector.empty,
    expectedField: Option[String] = None,
    discrepancy: Option[Discrepancy] = None,
    version: DocumentVersion,
    profile: ValidationProfile
) derives CanEqual

/** Five-facet validation report returned by `OpenRpc.validate` and `OpenRpc.validateClosed`. */
final case class ValidationReport(
    profile: ValidationProfile,
    version: DocumentVersion,
    model: Coverage,
    schemas: Coverage,
    references: Coverage,
    normative: Coverage,
    artifact: Coverage,
    findings: Vector[Finding]
) derives CanEqual:
  def hasErrors: Boolean = findings.exists(_.severity == Severity.Error)

/** Proof token constructible ONLY via `OpenRpc.validateClosed` when all required facets pass. */
final class ValidatedDocument private[openrpc] (
    val document: Document,
    val report: ValidationReport,
    val resources: Vector[UriReference]
):
  def profile: ValidationProfile = report.profile
  def version: DocumentVersion = document.openrpc

  override def equals(that: Any): Boolean =
    that match
      case other: ValidatedDocument =>
        this.document == other.document && this.report == other.report && this.resources == other.resources
      case _ => false

  override def hashCode: Int =
    (document, report, resources).hashCode
end ValidatedDocument

object ValidatedDocument:
  given CanEqual[ValidatedDocument, ValidatedDocument] = CanEqual.derived

/** Outcome of `OpenRpc.validateClosed`: identical `report` plus optional `ValidatedDocument`. */
final case class ClosedValidation(
    report: ValidationReport,
    document: Option[ValidatedDocument]
) derives CanEqual

/** Result of explicitly validating a standalone or extension-held `SchemaDoc`. */
final case class SchemaValidationReport(
    schemas: Coverage,
    references: Coverage,
    diagnostics: Vector[JsonDiagnostic],
    diagnosticResources: Vector[Option[UriReference]]
) derives CanEqual:
  def isComplete: Boolean = schemas != Coverage.Incomplete && references != Coverage.Incomplete

/** Pluggable black-box driver interface enabling reusable TCK contracts against alternate OpenRPC
  * implementations.
  */
trait OpenRpcDriver:
  def read(
      source: String,
      sourceId: Option[String] = None,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, ReadResult]

  def lower(
      cst: CstDocument,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, Document]

  def replaceValue(
      cst: CstDocument,
      node: NodeId,
      replacement: JsonValue,
      format: WriteFormat = WriteFormat.Canonical,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, ReadResult]

  def write(
      document: Document,
      format: WriteFormat = WriteFormat.Canonical,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, String]

  def validate(
      document: Document,
      profile: ValidationProfile = ValidationProfile.Specification,
      resources: ResourceSet = ResourceSet.empty,
      base: Option[UriReference] = None,
      sourceMap: Option[SourceMap] = None,
      limits: JsonLimits = JsonLimits.Default
  ): ValidationReport

  def validateClosed(
      document: Document,
      profile: ValidationProfile = ValidationProfile.Specification,
      resources: ResourceSet = ResourceSet.empty,
      base: Option[UriReference] = None,
      sourceMap: Option[SourceMap] = None,
      limits: JsonLimits = JsonLimits.Default
  ): ClosedValidation

  def validateSchema(
      schema: SchemaDoc,
      path: Vector[String] = Vector.empty,
      resources: ResourceSet = ResourceSet.empty,
      base: Option[UriReference] = None,
      limits: JsonLimits = JsonLimits.Default
  ): SchemaValidationReport
end OpenRpcDriver

object OpenRpcDriver:
  object Default extends OpenRpcDriver:
    def read(
        source: String,
        sourceId: Option[String],
        limits: JsonLimits
    ): Result[JsonDiagnostic, ReadResult] =
      OpenRpc.read(source, sourceId, limits)
    def lower(cst: CstDocument, limits: JsonLimits): Result[JsonDiagnostic, Document] =
      OpenRpc.lower(cst, limits)
    def replaceValue(
        cst: CstDocument,
        node: NodeId,
        replacement: JsonValue,
        format: WriteFormat,
        limits: JsonLimits
    ): Result[JsonDiagnostic, ReadResult] =
      OpenRpc.replaceValue(cst, node, replacement, format, limits)
    def write(
        document: Document,
        format: WriteFormat,
        limits: JsonLimits
    ): Result[JsonDiagnostic, String] =
      OpenRpc.write(document, format, limits)
    def validate(
        document: Document,
        profile: ValidationProfile,
        resources: ResourceSet,
        base: Option[UriReference],
        sourceMap: Option[SourceMap],
        limits: JsonLimits
    ): ValidationReport =
      OpenRpc.validate(document, profile, resources, base, sourceMap, limits)
    def validateClosed(
        document: Document,
        profile: ValidationProfile,
        resources: ResourceSet,
        base: Option[UriReference],
        sourceMap: Option[SourceMap],
        limits: JsonLimits
    ): ClosedValidation =
      OpenRpc.validateClosed(document, profile, resources, base, sourceMap, limits)
    def validateSchema(
        schema: SchemaDoc,
        path: Vector[String],
        resources: ResourceSet,
        base: Option[UriReference],
        limits: JsonLimits
    ): SchemaValidationReport =
      OpenRpc.validateSchema(schema, path, resources, base, limits)
  end Default
end OpenRpcDriver

private[openrpc] object OpenRpcValidator:

  final private case class Site(resource: Option[UriReference], path: Vector[String])

  final private case class Draft(
      diagnostic: JsonDiagnostic,
      severity: Severity,
      phase: Phase,
      site: Site,
      related: Vector[Site],
      chain: Vector[Site],
      expectedField: Option[String],
      discrepancy: Option[Discrepancy]
  )

  final private case class Resolved[A](
      value: A,
      owner: Option[UriReference],
      path: Vector[String],
      chain: Vector[Site]
  )

  private enum ObjectKind:
    case DocumentObject, InfoObject, ContactObject, LicenseObject, ServerObject,
      ServerVariableObject,
      MethodObject, ContentDescriptorObject, ExampleObject, ExamplePairingObject, LinkObject,
      ErrorObjectKind, TagObject, ExternalDocumentationObject, ComponentsObject

  private def allKnownFields(kind: ObjectKind): Vector[String] =
    kind match
      case ObjectKind.DocumentObject =>
        Vector("openrpc", "info", "servers", "methods", "components", "externalDocs", "$schema")
      case ObjectKind.InfoObject =>
        Vector("title", "description", "termsOfService", "contact", "license", "version")
      case ObjectKind.ContactObject => Vector("name", "url", "email")
      case ObjectKind.LicenseObject => Vector("name", "url")
      case ObjectKind.ServerObject => Vector("name", "url", "summary", "description", "variables")
      case ObjectKind.ServerVariableObject => Vector("enum", "default", "description")
      case ObjectKind.MethodObject =>
        Vector(
          "name",
          "tags",
          "summary",
          "description",
          "externalDocs",
          "params",
          "result",
          "deprecated",
          "servers",
          "errors",
          "links",
          "paramStructure",
          "examples"
        )
      case ObjectKind.ContentDescriptorObject =>
        Vector("name", "summary", "description", "required", "schema", "deprecated")
      case ObjectKind.ExampleObject =>
        Vector("name", "summary", "description", "value", "externalValue")
      case ObjectKind.ExamplePairingObject =>
        Vector("name", "summary", "description", "params", "result")
      case ObjectKind.LinkObject =>
        Vector("name", "description", "summary", "method", "params", "server")
      case ObjectKind.ErrorObjectKind => Vector("code", "message", "data")
      case ObjectKind.TagObject => Vector("name", "summary", "description", "externalDocs")
      case ObjectKind.ExternalDocumentationObject => Vector("description", "url")
      case ObjectKind.ComponentsObject =>
        Vector(
          "contentDescriptors",
          "schemas",
          "examples",
          "links",
          "errors",
          "examplePairings",
          "examplePairingObjects",
          "tags"
        )

  private def versionFields(version: DocumentVersion, kind: ObjectKind): Set[String] =
    val excluded: Set[String] =
      if version.isLegacy132 then
        kind match
          case ObjectKind.DocumentObject => Set("$schema")
          case ObjectKind.ComponentsObject => Set("examplePairings")
          case _ => Set.empty
      else
        kind match
          case ObjectKind.TagObject => Set("summary")
          case ObjectKind.ExamplePairingObject => Set("summary")
          case ObjectKind.ExampleObject => Set("externalValue")
          case ObjectKind.ComponentsObject => Set("examplePairingObjects")
          case _ => Set.empty
    allKnownFields(kind).filterNot(excluded.contains).toSet
  end versionFields

  private def isUnavailable(code: DiagnosticCode): Boolean =
    code == DiagnosticCode.MissingBaseUri || code == DiagnosticCode.UnavailableResource

  private def refSeverity(code: DiagnosticCode): Severity =
    if isUnavailable(code) || code == DiagnosticCode.UnsupportedCheck then Severity.Information
    else Severity.Error

  private def resourceKey(resource: Option[UriReference]): String =
    resource.map(_.identity).getOrElse("")

  private def isArrayIndexToken(token: String): Boolean =
    token.nonEmpty && (token == "0" || !token.startsWith("0")) && token.forall(c =>
      c >= '0' && c <= '9'
    )

  private def comparePaths(a: Vector[String], b: Vector[String]): Int =
    val n = math.min(a.length, b.length)
    var i = 0
    while i < n do
      val x = a(i)
      val y = b(i)
      val cmp =
        if isArrayIndexToken(x) && isArrayIndexToken(y) && x.length != y.length then
          Integer.compare(x.length, y.length)
        else ExactJson.compareUtf16(x, y)
      if cmp != 0 then return cmp
      i += 1
    Integer.compare(a.length, b.length)

  private def compareFindings(a: Finding, b: Finding): Int =
    val rCmp =
      ExactJson.compareUtf16(resourceKey(a.location.resource), resourceKey(b.location.resource))
    if rCmp != 0 then return rCmp
    val pCmp = comparePaths(a.location.path, b.location.path)
    if pCmp != 0 then return pCmp
    val cCmp = ExactJson.compareUtf16(a.diagnostic.code.toString, b.diagnostic.code.toString)
    if cCmp != 0 then return cCmp
    val sCmp = (a.location.span, b.location.span) match
      case (Some(x), Some(y)) => Integer.compare(x.start, y.start)
      case (Some(_), None) => -1
      case (None, Some(_)) => 1
      case (None, None) => 0
    if sCmp != 0 then return sCmp
    ExactJson.compareUtf16(a.diagnostic.message, b.diagnostic.message)
  end compareFindings

  private def computeCoverage(findings: Vector[Finding], phase: Phase): Coverage =
    if findings.exists(f =>
        f.phase == phase && f.severity == Severity.Error && f.diagnostic.code != DiagnosticCode.LimitExceeded
      )
    then Coverage.Failed
    else if findings.exists(f =>
        f.phase == phase && (
          f.diagnostic.code == DiagnosticCode.UnsupportedCheck ||
            f.diagnostic.code == DiagnosticCode.UnsupportedDialect ||
            f.diagnostic.code == DiagnosticCode.LimitExceeded ||
            isUnavailable(f.diagnostic.code)
        )
      )
    then Coverage.Incomplete
    else Coverage.Passed

  // ---------------- Draft-07 iterative schema-document validator ----------------

  final private case class SchemaCheckWork(
      value: JsonValue,
      owner: Option[UriReference],
      path: Vector[String],
      depth: Int
  )

  final private case class SchemaWalkOutcome(
      diagnostics: Vector[(JsonDiagnostic, Option[UriReference])],
      schemaComplete: Boolean,
      schemaFailed: Boolean,
      schemaIncomplete: Boolean,
      refFailed: Boolean,
      refIncomplete: Boolean,
      schemaTruncated: Boolean,
      refTruncated: Boolean
  )

  private val SchemaRefCodes: Set[DiagnosticCode] = Set(
    DiagnosticCode.UnresolvedReference,
    DiagnosticCode.InvalidReference,
    DiagnosticCode.ConflictingIdentifier,
    DiagnosticCode.UnavailableResource,
    DiagnosticCode.MissingBaseUri
  )

  private def isSchemaRefDiagnostic(d: JsonDiagnostic): Boolean =
    SchemaRefCodes.contains(d.code) ||
      (d.code == DiagnosticCode.UnsupportedCheck && d.path.lastOption.contains("$ref"))

  private def validateSchemaIn(
      schema: SchemaDoc,
      index: SchemaIndex,
      owner: Option[UriReference],
      rootPath: Vector[String],
      limits: JsonLimits,
      visitedSchemas: mutable.HashMap[String, Int],
      findingCap: Option[Int] = None
  ): SchemaWalkOutcome =
    val out = mutable.ArrayBuffer.empty[(JsonDiagnostic, Option[UriReference])]
    var schemaComplete = true
    var schemaFailed = false
    var schemaIncomplete = false
    var refFailed = false
    var refIncomplete = false
    var schemaTruncated = false
    var refTruncated = false
    val cap = findingCap.map(math.max(0, _))

    def emit(d: JsonDiagnostic, res: Option[UriReference]): Unit =
      val isRef = isSchemaRefDiagnostic(d)
      if isRef then
        if isUnavailable(d.code) || d.code == DiagnosticCode.UnsupportedCheck ||
          d.code == DiagnosticCode.LimitExceeded
        then refIncomplete = true
        else refFailed = true
      else if d.code == DiagnosticCode.UnsupportedDialect || d.code == DiagnosticCode.UnsupportedCheck ||
        d.code == DiagnosticCode.LimitExceeded
      then
        schemaComplete = false
        schemaIncomplete = true
      else schemaFailed = true

      cap match
        case Some(max) if out.length >= max =>
          if isRef then refTruncated = true else schemaTruncated = true
        case _ =>
          out += (d -> res)
    end emit

    val stack = mutable.Stack[SchemaCheckWork]()
    stack.push(SchemaCheckWork(schema.toJson, owner, rootPath, 0))
    var steps = 0

    def pushSub(v: JsonValue, res: Option[UriReference], p: Vector[String], d: Int): Unit =
      stack.push(SchemaCheckWork(v, res, p, d))

    while stack.nonEmpty do
      val item = stack.pop()
      steps += 1
      if steps > limits.maxNodes then
        emit(
          JsonDiagnostic(
            DiagnosticCode.LimitExceeded,
            s"Schema validation exceeded maxNodes (${limits.maxNodes})",
            item.path
          ),
          item.owner
        )
        stack.clear()
      else if item.depth > limits.maxDepth then
        emit(
          JsonDiagnostic(
            DiagnosticCode.LimitExceeded,
            s"Schema validation exceeded maxDepth (${limits.maxDepth})",
            item.path
          ),
          item.owner
        )
      else
        val siteId = SchemaIndex.siteKey(item.owner, item.path)
        val alreadyVisitedAtShallowOrEqual = visitedSchemas.get(siteId).exists(_ <= item.depth)
        if !alreadyVisitedAtShallowOrEqual then
          val _ = visitedSchemas.put(siteId, item.depth)
          item.value match
            case _: JsonValue.Bool => ()
            case obj: JsonValue.Obj =>
              // 1. Check `$schema` dialect FIRST (all 4 http/https draft-07 URIs accepted)
              var skipKeywords = false
              obj.get("$schema").foreach {
                case JsonValue.Str(s) =>
                  if !SchemaDoc.isDraft07Dialect(s) then
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.UnsupportedDialect,
                        s"Unsupported JSON Schema dialect '$s' (only draft-07 is validated)",
                        item.path :+ "$schema"
                      ),
                      item.owner
                    )
                    skipKeywords = true
                case _ =>
                  emit(
                    JsonDiagnostic(
                      DiagnosticCode.WrongType,
                      "$schema must be a string",
                      item.path :+ "$schema"
                    ),
                    item.owner
                  )
                  skipKeywords = true
              }

              // 2. Draft-07 `$ref` short-circuit: ignore all sibling keywords when `$ref` is present
              if !skipKeywords && obj.contains("$ref") then
                obj.get("$ref").foreach {
                  case JsonValue.Str(rawRef) =>
                    UriReference.parse(rawRef, limits) match
                      case Result.Failure(d) =>
                        emit(d.copy(path = item.path :+ "$ref"), item.owner)
                      case Result.Panic(ex) =>
                        emit(
                          JsonDiagnostic(
                            DiagnosticCode.InvalidReference,
                            ex.getMessage,
                            item.path :+ "$ref"
                          ),
                          item.owner
                        )
                      case Result.Success(uriRef) =>
                        val scopeBase = index.scopeAt(item.owner, item.path)
                        index.resolve(uriRef, scopeBase, limits) match
                          case Left(errs) =>
                            errs.foreach(d => emit(d.copy(path = item.path :+ "$ref"), item.owner))
                          case Right(loc) =>
                            loc.target match
                              case _: JsonValue.Bool | _: JsonValue.Obj =>
                                // Follow target schema once (visitedSchemas breaks recursive schema cycles cleanly)
                                pushSub(
                                  loc.target,
                                  loc.resource,
                                  loc.pointer.tokens,
                                  item.depth + 1
                                )
                              case _ =>
                                emit(
                                  JsonDiagnostic(
                                    DiagnosticCode.InvalidSchema,
                                    s"Schema $$ref '$rawRef' resolves to a non-schema JSON value",
                                    item.path :+ "$ref"
                                  ),
                                  item.owner
                                )
                        end match
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.InvalidReference,
                        "$ref must be a string",
                        item.path :+ "$ref"
                      ),
                      item.owner
                    )
                }
              else if !skipKeywords then
                // 3. Draft-07 keywords
                obj.get("$id").foreach {
                  case JsonValue.Str(s) =>
                    UriReference.parse(s, limits) match
                      case Result.Success(_) => ()
                      case Result.Failure(d) => emit(d.copy(path = item.path :+ "$id"), item.owner)
                      case Result.Panic(ex) =>
                        emit(
                          JsonDiagnostic(
                            DiagnosticCode.InvalidReference,
                            ex.getMessage,
                            item.path :+ "$id"
                          ),
                          item.owner
                        )
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "$id must be a string",
                        item.path :+ "$id"
                      ),
                      item.owner
                    )
                }

                obj.get("multipleOf").foreach {
                  case JsonValue.Num(n) if n.isPositive => ()
                  case JsonValue.Num(_) =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.InvalidSchema,
                        "multipleOf must be strictly greater than 0",
                        item.path :+ "multipleOf"
                      ),
                      item.owner
                    )
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "multipleOf must be a number",
                        item.path :+ "multipleOf"
                      ),
                      item.owner
                    )
                }

                Vector("maximum", "exclusiveMaximum", "minimum", "exclusiveMinimum").foreach { kw =>
                  obj.get(kw).foreach {
                    case _: JsonValue.Num => ()
                    case _ =>
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.WrongType,
                          s"$kw must be a number",
                          item.path :+ kw
                        ),
                        item.owner
                      )
                  }
                }

                Vector(
                  "maxLength",
                  "minLength",
                  "maxItems",
                  "minItems",
                  "maxProperties",
                  "minProperties"
                ).foreach { kw =>
                  obj.get(kw).foreach {
                    case JsonValue.Num(n) if n.isInteger && !n.isNegative => ()
                    case JsonValue.Num(_) =>
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.InvalidSchema,
                          s"$kw must be a non-negative integer",
                          item.path :+ kw
                        ),
                        item.owner
                      )
                    case _ =>
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.WrongType,
                          s"$kw must be a non-negative integer",
                          item.path :+ kw
                        ),
                        item.owner
                      )
                  }
                }

                Vector("uniqueItems", "readOnly", "writeOnly").foreach { kw =>
                  obj.get(kw).foreach {
                    case _: JsonValue.Bool => ()
                    case _ =>
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.WrongType,
                          s"$kw must be a boolean",
                          item.path :+ kw
                        ),
                        item.owner
                      )
                  }
                }

                Vector(
                  "title",
                  "description",
                  "format",
                  "contentMediaType",
                  "contentEncoding",
                  "$comment"
                ).foreach { kw =>
                  obj.get(kw).foreach {
                    case _: JsonValue.Str => ()
                    case _ =>
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.WrongType,
                          s"$kw must be a string",
                          item.path :+ kw
                        ),
                        item.owner
                      )
                  }
                }

                obj.get("pattern").foreach {
                  case JsonValue.Str(pat) =>
                    SchemaDoc.validateEcma262Pattern(pat) match
                      case Result.Success(_) => ()
                      case Result.Failure(err) =>
                        emit(
                          JsonDiagnostic(
                            DiagnosticCode.InvalidSchema,
                            s"Invalid ECMA-262 pattern: $err",
                            item.path :+ "pattern"
                          ),
                          item.owner
                        )
                      case Result.Panic(ex) =>
                        emit(
                          JsonDiagnostic(
                            DiagnosticCode.InvalidSchema,
                            ex.getMessage,
                            item.path :+ "pattern"
                          ),
                          item.owner
                        )
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "pattern must be a string",
                        item.path :+ "pattern"
                      ),
                      item.owner
                    )
                }

                obj.get("type").foreach {
                  case JsonValue.Str(t) =>
                    if !SchemaDoc.SimpleTypes.contains(t) then
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.InvalidSchema,
                          s"Unknown draft-07 type '$t'",
                          item.path :+ "type"
                        ),
                        item.owner
                      )
                  case JsonValue.Arr(items) =>
                    if items.isEmpty then
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.InvalidSchema,
                          "type array must be non-empty",
                          item.path :+ "type"
                        ),
                        item.owner
                      )
                    else
                      val seenTypes = mutable.HashSet.empty[String]
                      var i = 0
                      while i < items.length do
                        items(i) match
                          case JsonValue.Str(t) =>
                            if !SchemaDoc.SimpleTypes.contains(t) then
                              emit(
                                JsonDiagnostic(
                                  DiagnosticCode.InvalidSchema,
                                  s"Unknown draft-07 type '$t'",
                                  item.path :+ "type" :+ i.toString
                                ),
                                item.owner
                              )
                            else if !seenTypes.add(t) then
                              emit(
                                JsonDiagnostic(
                                  DiagnosticCode.InvalidSchema,
                                  s"Duplicate type '$t' in type array",
                                  item.path :+ "type" :+ i.toString
                                ),
                                item.owner
                              )
                          case _ =>
                            emit(
                              JsonDiagnostic(
                                DiagnosticCode.WrongType,
                                "type array items must be strings",
                                item.path :+ "type" :+ i.toString
                              ),
                              item.owner
                            )
                        end match
                        i += 1
                      end while
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "type must be a string or array of strings",
                        item.path :+ "type"
                      ),
                      item.owner
                    )
                }

                obj.get("required").foreach {
                  case JsonValue.Arr(items) =>
                    val seenReq = mutable.HashSet.empty[String]
                    var i = 0
                    while i < items.length do
                      items(i) match
                        case JsonValue.Str(s) =>
                          if !seenReq.add(s) then
                            emit(
                              JsonDiagnostic(
                                DiagnosticCode.InvalidSchema,
                                s"Duplicate property '$s' in required",
                                item.path :+ "required" :+ i.toString
                              ),
                              item.owner
                            )
                        case _ =>
                          emit(
                            JsonDiagnostic(
                              DiagnosticCode.WrongType,
                              "required elements must be strings",
                              item.path :+ "required" :+ i.toString
                            ),
                            item.owner
                          )
                      end match
                      i += 1
                    end while
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "required must be an array of strings",
                        item.path :+ "required"
                      ),
                      item.owner
                    )
                }

                obj.get("enum").foreach {
                  case JsonValue.Arr(items) =>
                    if items.isEmpty then
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.InvalidSchema,
                          "enum must be a non-empty array",
                          item.path :+ "enum"
                        ),
                        item.owner
                      )
                    else
                      var budget = limits.maxNodes
                      var dupReported = false
                      var limitReported = false
                      var i = 0
                      while i < items.length && !dupReported && !limitReported do
                        var j = 0
                        while j < i && !dupReported && !limitReported do
                          JsonValue.deepEqualsBudget(
                            items(i),
                            items(j),
                            numeric = true,
                            limits.maxDepth,
                            budget
                          ) match
                            case Result.Success((true, rem)) =>
                              budget = rem
                              emit(
                                JsonDiagnostic(
                                  DiagnosticCode.InvalidSchema,
                                  "enum elements must be mathematically unique",
                                  item.path :+ "enum" :+ i.toString
                                ),
                                item.owner
                              )
                              dupReported = true
                            case Result.Success((false, rem)) =>
                              budget = rem
                            case Result.Failure(d) =>
                              emit(d.copy(path = item.path :+ "enum"), item.owner)
                              limitReported = true
                            case Result.Panic(ex) =>
                              emit(
                                JsonDiagnostic(
                                  DiagnosticCode.InvalidSchema,
                                  ex.getMessage,
                                  item.path :+ "enum"
                                ),
                                item.owner
                              )
                              limitReported = true
                          end match
                          j += 1
                        end while
                        i += 1
                      end while
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "enum must be a non-empty array",
                        item.path :+ "enum"
                      ),
                      item.owner
                    )
                }

                // `examples` must be an array (contents are literal instance data, NEVER walked as schemas)
                obj.get("examples").foreach {
                  case _: JsonValue.Arr => ()
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "examples must be an array",
                        item.path :+ "examples"
                      ),
                      item.owner
                    )
                }

                // Single subschema positions
                Vector(
                  "additionalItems",
                  "additionalProperties",
                  "contains",
                  "propertyNames",
                  "not",
                  "if",
                  "then",
                  "else"
                ).foreach { kw =>
                  obj.get(kw).foreach {
                    case sub @ (_: JsonValue.Bool | _: JsonValue.Obj) =>
                      pushSub(sub, item.owner, item.path :+ kw, item.depth + 1)
                    case _ =>
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.WrongType,
                          s"$kw must be a boolean or object schema",
                          item.path :+ kw
                        ),
                        item.owner
                      )
                  }
                }

                // `items`: subschema OR non-empty array of subschemas
                obj.get("items").foreach {
                  case sub @ (_: JsonValue.Bool | _: JsonValue.Obj) =>
                    pushSub(sub, item.owner, item.path :+ "items", item.depth + 1)
                  case JsonValue.Arr(elems) =>
                    if elems.isEmpty then
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.InvalidSchema,
                          "items array must be non-empty",
                          item.path :+ "items"
                        ),
                        item.owner
                      )
                    else
                      var i = elems.length - 1
                      while i >= 0 do
                        elems(i) match
                          case sub @ (_: JsonValue.Bool | _: JsonValue.Obj) =>
                            pushSub(
                              sub,
                              item.owner,
                              item.path :+ "items" :+ i.toString,
                              item.depth + 1
                            )
                          case _ =>
                            emit(
                              JsonDiagnostic(
                                DiagnosticCode.WrongType,
                                "items array elements must be boolean or object schemas",
                                item.path :+ "items" :+ i.toString
                              ),
                              item.owner
                            )
                        end match
                        i -= 1
                      end while
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "items must be a schema or non-empty schema array",
                        item.path :+ "items"
                      ),
                      item.owner
                    )
                }

                // `allOf`, `anyOf`, `oneOf`: non-empty arrays of subschemas
                Vector("allOf", "anyOf", "oneOf").foreach { kw =>
                  obj.get(kw).foreach {
                    case JsonValue.Arr(elems) =>
                      if elems.isEmpty then
                        emit(
                          JsonDiagnostic(
                            DiagnosticCode.InvalidSchema,
                            s"$kw must be a non-empty array",
                            item.path :+ kw
                          ),
                          item.owner
                        )
                      else
                        var i = elems.length - 1
                        while i >= 0 do
                          elems(i) match
                            case sub @ (_: JsonValue.Bool | _: JsonValue.Obj) =>
                              pushSub(
                                sub,
                                item.owner,
                                item.path :+ kw :+ i.toString,
                                item.depth + 1
                              )
                            case _ =>
                              emit(
                                JsonDiagnostic(
                                  DiagnosticCode.WrongType,
                                  s"$kw elements must be boolean or object schemas",
                                  item.path :+ kw :+ i.toString
                                ),
                                item.owner
                              )
                          end match
                          i -= 1
                        end while
                    case _ =>
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.WrongType,
                          s"$kw must be a non-empty array",
                          item.path :+ kw
                        ),
                        item.owner
                      )
                  }
                }

                // `properties`, `definitions`: map of key -> subschema
                Vector("properties", "definitions").foreach { kw =>
                  obj.get(kw).foreach {
                    case mapObj: JsonValue.Obj =>
                      var i = mapObj.fields.length - 1
                      while i >= 0 do
                        val (k, v) = mapObj.fields(i)
                        v match
                          case sub @ (_: JsonValue.Bool | _: JsonValue.Obj) =>
                            pushSub(sub, item.owner, item.path :+ kw :+ k, item.depth + 1)
                          case _ =>
                            emit(
                              JsonDiagnostic(
                                DiagnosticCode.WrongType,
                                s"$kw entries must be boolean or object schemas",
                                item.path :+ kw :+ k
                              ),
                              item.owner
                            )
                        i -= 1
                      end while
                    case _ =>
                      emit(
                        JsonDiagnostic(
                          DiagnosticCode.WrongType,
                          s"$kw must be an object",
                          item.path :+ kw
                        ),
                        item.owner
                      )
                  }
                }

                // `patternProperties`: keys are ECMA-262 regexes, values are subschemas
                obj.get("patternProperties").foreach {
                  case mapObj: JsonValue.Obj =>
                    var i = mapObj.fields.length - 1
                    while i >= 0 do
                      val (pat, v) = mapObj.fields(i)
                      SchemaDoc.validateEcma262Pattern(pat) match
                        case Result.Success(_) => ()
                        case Result.Failure(err) =>
                          emit(
                            JsonDiagnostic(
                              DiagnosticCode.InvalidSchema,
                              s"Invalid ECMA-262 pattern '$pat' in patternProperties: $err",
                              item.path :+ "patternProperties" :+ pat
                            ),
                            item.owner
                          )
                        case Result.Panic(ex) =>
                          emit(
                            JsonDiagnostic(
                              DiagnosticCode.InvalidSchema,
                              ex.getMessage,
                              item.path :+ "patternProperties" :+ pat
                            ),
                            item.owner
                          )
                      end match
                      v match
                        case sub @ (_: JsonValue.Bool | _: JsonValue.Obj) =>
                          pushSub(
                            sub,
                            item.owner,
                            item.path :+ "patternProperties" :+ pat,
                            item.depth + 1
                          )
                        case _ =>
                          emit(
                            JsonDiagnostic(
                              DiagnosticCode.WrongType,
                              "patternProperties entries must be boolean or object schemas",
                              item.path :+ "patternProperties" :+ pat
                            ),
                            item.owner
                          )
                      end match
                      i -= 1
                    end while
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "patternProperties must be an object",
                        item.path :+ "patternProperties"
                      ),
                      item.owner
                    )
                }

                // `dependencies`: values are either subschema or array of unique strings
                obj.get("dependencies").foreach {
                  case depObj: JsonValue.Obj =>
                    var i = depObj.fields.length - 1
                    while i >= 0 do
                      val (k, v) = depObj.fields(i)
                      v match
                        case sub @ (_: JsonValue.Bool | _: JsonValue.Obj) =>
                          pushSub(sub, item.owner, item.path :+ "dependencies" :+ k, item.depth + 1)
                        case JsonValue.Arr(reqItems) =>
                          val seen = mutable.HashSet.empty[String]
                          var j = 0
                          while j < reqItems.length do
                            reqItems(j) match
                              case JsonValue.Str(s) =>
                                if !seen.add(s) then
                                  emit(
                                    JsonDiagnostic(
                                      DiagnosticCode.InvalidSchema,
                                      s"Duplicate property '$s' in dependencies",
                                      item.path :+ "dependencies" :+ k :+ j.toString
                                    ),
                                    item.owner
                                  )
                              case _ =>
                                emit(
                                  JsonDiagnostic(
                                    DiagnosticCode.WrongType,
                                    "Dependency array entries must be strings",
                                    item.path :+ "dependencies" :+ k :+ j.toString
                                  ),
                                  item.owner
                                )
                            end match
                            j += 1
                          end while
                        case _ =>
                          emit(
                            JsonDiagnostic(
                              DiagnosticCode.WrongType,
                              "dependencies values must be a schema or array of strings",
                              item.path :+ "dependencies" :+ k
                            ),
                            item.owner
                          )
                      end match
                      i -= 1
                    end while
                  case _ =>
                    emit(
                      JsonDiagnostic(
                        DiagnosticCode.WrongType,
                        "dependencies must be an object",
                        item.path :+ "dependencies"
                      ),
                      item.owner
                    )
                }
              end if
            case _ =>
              emit(
                JsonDiagnostic(
                  DiagnosticCode.WrongType,
                  "Schema must be a JSON boolean or object",
                  item.path
                ),
                item.owner
              )
          end match
        end if
      end if
    end while
    SchemaWalkOutcome(
      diagnostics = out.toVector,
      schemaComplete = schemaComplete,
      schemaFailed = schemaFailed,
      schemaIncomplete = schemaIncomplete,
      refFailed = refFailed,
      refIncomplete = refIncomplete,
      schemaTruncated = schemaTruncated,
      refTruncated = refTruncated
    )
  end validateSchemaIn

  def validateSchema(
      schema: SchemaDoc,
      path: Vector[String],
      resources: ResourceSet,
      base: Option[UriReference],
      limits: JsonLimits
  ): SchemaValidationReport =
    val max = math.max(0, limits.maxFindings)
    val baseErrs = mutable.ArrayBuffer.empty[(JsonDiagnostic, Option[UriReference])]
    val validBase: Option[UriReference] = base match
      case Some(u) if !u.isAbsolute || u.fragment.isDefined =>
        baseErrs += (JsonDiagnostic(
          DiagnosticCode.InvalidReference,
          "Schema base URI must be absolute and fragment-free",
          path
        ) -> None)
        None
      case other => other

    val index = SchemaIndex.build(
      resources = resources,
      input = Some(schema.toJson),
      inputBase = validBase,
      inputRoots = Vector(JsonPointer.Root),
      limits = limits
    )
    // Walk relative to JsonPointer.Root so index.scopeAt matches `$id` scopes cleanly, then prefix own diagnostics with `path`.
    val walk = validateSchemaIn(
      schema,
      index,
      validBase,
      Vector.empty,
      limits,
      mutable.HashMap.empty[String, Int],
      findingCap = Some(max)
    )
    val ownKey = resourceKey(validBase)
    def prefixOwn(
        pair: (JsonDiagnostic, Option[UriReference])
    ): (JsonDiagnostic, Option[UriReference]) =
      val (d, res) = pair
      if path.nonEmpty && resourceKey(res) == ownKey then (d.copy(path = path ++ d.path), res)
      else pair

    val combined =
      baseErrs.toVector ++ index.diagnostics.map(prefixOwn) ++ walk.diagnostics.map(prefixOwn)

    var schemaFailed = walk.schemaFailed
    var schemaIncomplete = walk.schemaIncomplete || walk.schemaTruncated
    var refFailed = walk.refFailed
    var refIncomplete = !index.isComplete || walk.refIncomplete || walk.refTruncated

    // Account for baseErrs and index.diagnostics before applying the finding cap.
    (baseErrs.toVector ++ index.diagnostics).foreach { case (d, _) =>
      val isRef = isSchemaRefDiagnostic(d)
      if isRef then
        if isUnavailable(d.code) || d.code == DiagnosticCode.UnsupportedCheck ||
          d.code == DiagnosticCode.LimitExceeded
        then refIncomplete = true
        else refFailed = true
      else if d.code == DiagnosticCode.UnsupportedDialect || d.code == DiagnosticCode.UnsupportedCheck ||
        d.code == DiagnosticCode.LimitExceeded
      then schemaIncomplete = true
      else schemaFailed = true
    }

    val (kept, dropped) =
      if combined.length > max then combined.splitAt(max) else (combined, Vector.empty)
    val droppedSchema = walk.schemaTruncated || dropped.exists(p => !isSchemaRefDiagnostic(p._1))
    val droppedRef = walk.refTruncated || dropped.exists(p => isSchemaRefDiagnostic(p._1))
    if droppedSchema then schemaIncomplete = true
    if droppedRef then refIncomplete = true

    val finalBuf = mutable.ArrayBuffer.from(kept)
    if droppedSchema || droppedRef then
      finalBuf += (
        JsonDiagnostic(
          DiagnosticCode.LimitExceeded,
          s"Finding limit maxFindings=$max exceeded; later diagnostics were omitted",
          path
        ) -> validBase
      )
    val finalPairs = finalBuf.toVector

    val schemaCov =
      if schemaFailed then Coverage.Failed
      else if schemaIncomplete then Coverage.Incomplete
      else Coverage.Passed
    val refCov =
      if refFailed then Coverage.Failed
      else if refIncomplete then Coverage.Incomplete
      else Coverage.Passed

    SchemaValidationReport(
      schemas = schemaCov,
      references = refCov,
      diagnostics = finalPairs.map(_._1),
      diagnosticResources = finalPairs.map(_._2)
    )
  end validateSchema

  // ---------------- Five-facet document validator ----------------

  def validate(
      document: Document,
      profile: ValidationProfile,
      resources: ResourceSet,
      base: Option[UriReference],
      sourceMap: Option[SourceMap],
      limits: JsonLimits
  ): ValidationReport =
    val drafts = mutable.ArrayBuffer.empty[Draft]
    val checked = mutable.HashSet.empty[String]
    val visitedSchemas = mutable.HashMap.empty[String, Int]
    val links = mutable.ArrayBuffer.empty[(String, Site, Vector[Site])]

    def addDraft(
        code: DiagnosticCode,
        message: String,
        path: Vector[String],
        phase: Phase,
        severity: Severity = Severity.Error,
        resource: Option[UriReference] = None,
        related: Vector[Site] = Vector.empty,
        chain: Vector[Site] = Vector.empty,
        expectedField: Option[String] = None,
        discrepancy: Option[Discrepancy] = None
    ): Unit =
      drafts += Draft(
        diagnostic = JsonDiagnostic(code, message, path),
        severity = severity,
        phase = phase,
        site = Site(resource, path),
        related = related,
        chain = chain,
        expectedField = expectedField,
        discrepancy = discrepancy
      )

    def normative(
        code: DiagnosticCode,
        message: String,
        site: Site,
        chain: Vector[Site] = Vector.empty,
        related: Vector[Site] = Vector.empty,
        expectedField: Option[String] = None,
        discrepancy: Option[Discrepancy] = None
    ): Unit =
      val sev =
        if discrepancy.isDefined && profile == ValidationProfile.MetaschemaCompatibility then
          Severity.Warning
        else Severity.Error
      addDraft(
        code,
        message,
        site.path,
        Phase.Normative,
        sev,
        site.resource,
        related,
        chain,
        expectedField,
        discrepancy
      )
    end normative

    val effectiveBase: Option[UriReference] = base match
      case Some(uri) if !uri.isAbsolute || uri.fragment.isDefined =>
        addDraft(
          DiagnosticCode.InvalidReference,
          "Document base URI must be absolute and fragment-free",
          Vector.empty,
          Phase.References
        )
        None
      case other => other

    // Detect conflicting registered resource at the same base URI (preserving LimitExceeded as Incomplete)
    val registeredAtBase = effectiveBase.flatMap(resources.get)
    var baseMatchesRegistered = false
    registeredAtBase.foreach { reg =>
      reg.document.deepEquals(document.raw, numeric = false, limits = limits) match
        case Result.Success(true) =>
          baseMatchesRegistered = true
        case Result.Success(false) =>
          addDraft(
            DiagnosticCode.ConflictingIdentifier,
            "Base URI names a registered resource with different content; the input document is used",
            Vector.empty,
            Phase.References
          )
        case Result.Failure(d) =>
          addDraft(
            d.code,
            d.message,
            Vector.empty,
            Phase.References,
            severity = if d.code == DiagnosticCode.LimitExceeded then Severity.Information
            else Severity.Error
          )
        case Result.Panic(ex) =>
          addDraft(DiagnosticCode.InvalidValue, ex.getMessage, Vector.empty, Phase.References)
    }

    // Build index (when registered resource matches input document, merge document schemaRoots into it)
    val docRoots = document.schemaRoots
    val (index, owner) =
      if baseMatchesRegistered then
        val reg = registeredAtBase.get
        val knownPtrs = reg.schemaRoots.map(_.render).toSet
        val mergedRoots = reg.schemaRoots ++ docRoots.filterNot(r => knownPtrs.contains(r.render))
        val replaced = new Resource(reg.uri, reg.document, reg.aliases, mergedRoots)
        val mergedSet = ResourceSet
          .create(
            resources.resources
              .map(r => if r.uri.identity == reg.uri.identity then replaced else r),
            JsonLimits.Unlimited
          )
          .getOrElse(resources)
        (SchemaIndex.build(mergedSet, limits = limits), Some(reg.uri))
      else
        val filteredResources = registeredAtBase match
          case Some(reg) =>
            ResourceSet
              .create(
                resources.resources.filterNot(_.uri.identity == reg.uri.identity),
                JsonLimits.Unlimited
              )
              .getOrElse(resources)
          case None => resources
        (
          SchemaIndex.build(
            filteredResources,
            input = Some(document.raw),
            inputBase = effectiveBase,
            inputRoots = docRoots,
            limits = limits
          ),
          effectiveBase
        )

    index.diagnostics.foreach { case (d, diagOwner) =>
      val sev =
        if d.code == DiagnosticCode.LimitExceeded then Severity.Information
        else refSeverity(d.code)
      addDraft(d.code, d.message, d.path, Phase.References, sev, resource = diagOwner)
    }

    def checkFields(
        kind: ObjectKind,
        value: JsonValue.Obj,
        siteOwner: Option[UriReference],
        path: Vector[String],
        chain: Vector[Site] = Vector.empty
    ): Unit =
      val key = "fields " + SchemaIndex.siteKey(siteOwner, path)
      if !checked.add(key) then return
      val known = versionFields(document.openrpc, kind)
      value.fields.foreach { case (fieldName, _) =>
        if !known.contains(fieldName) && !fieldName.startsWith("x-") then
          addDraft(
            DiagnosticCode.UnknownField,
            s"Field is not defined by OpenRPC ${document.openrpc.value}",
            path :+ fieldName,
            Phase.Normative,
            Severity.Warning,
            siteOwner,
            chain = chain
          )
      }
    end checkFields

    def checkLegacyName(
        name: Option[String],
        siteOwner: Option[UriReference],
        path: Vector[String],
        objectName: String,
        chain: Vector[Site] = Vector.empty,
        discrepancy: Option[Discrepancy]
    ): Unit =
      if document.openrpc.isLegacy132 && name.isEmpty then
        normative(
          DiagnosticCode.MissingField,
          s"$objectName name is required by OpenRPC 1.3.2",
          Site(siteOwner, path),
          chain = chain,
          expectedField = Some("name"),
          discrepancy = discrepancy
        )

    def checkExternalDocs(
        docs: Option[ExternalDocumentation],
        siteOwner: Option[UriReference],
        path: Vector[String],
        chain: Vector[Site] = Vector.empty
    ): Unit =
      docs.foreach(d =>
        checkFields(
          ObjectKind.ExternalDocumentationObject,
          d.raw,
          siteOwner,
          path :+ "externalDocs",
          chain
        )
      )

    def checkServer(
        server: Server,
        siteOwner: Option[UriReference],
        path: Vector[String],
        chain: Vector[Site]
    ): Unit =
      checkFields(ObjectKind.ServerObject, server.raw, siteOwner, path, chain)
      checkLegacyName(
        server.name,
        siteOwner,
        path,
        "Server",
        chain,
        Some(Discrepancy.ServerNameOmitted)
      )
      server.variables.foreach { vars =>
        vars.foreach { case (varName, sv) =>
          checkFields(
            ObjectKind.ServerVariableObject,
            sv.raw,
            siteOwner,
            path :+ "variables" :+ varName,
            chain
          )
        }
      }
    end checkServer

    def checkServers(
        servers: Option[Vector[Server]],
        siteOwner: Option[UriReference],
        path: Vector[String],
        chain: Vector[Site] = Vector.empty
    ): Unit =
      servers.foreach { ss =>
        var i = 0
        while i < ss.length do
          checkServer(ss(i), siteOwner, path :+ i.toString, chain)
          i += 1
      }

    def checkLink(
        link: Link,
        siteOwner: Option[UriReference],
        path: Vector[String],
        chain: Vector[Site] = Vector.empty
    ): Unit =
      if checked.contains("fields " + SchemaIndex.siteKey(siteOwner, path)) then return
      checkFields(ObjectKind.LinkObject, link.raw, siteOwner, path, chain)
      // OpenRPC 1.3.2 requires Link.name with NO Discrepancy downgrade!
      checkLegacyName(link.name, siteOwner, path, "Link", chain, discrepancy = None)
      link.server.foreach(s => checkServer(s, siteOwner, path :+ "server", chain))
      link.method.foreach(target =>
        links += ((target.value, Site(siteOwner, path :+ "method"), chain))
      )

    def checkTag(
        tag: Tag,
        siteOwner: Option[UriReference],
        path: Vector[String],
        chain: Vector[Site] = Vector.empty
    ): Unit =
      checkFields(ObjectKind.TagObject, tag.raw, siteOwner, path, chain)
      checkExternalDocs(tag.externalDocs, siteOwner, path, chain)

    def checkExample(
        exRaw: JsonValue.Obj,
        siteOwner: Option[UriReference],
        path: Vector[String],
        chain: Vector[Site] = Vector.empty
    ): Unit =
      if checked.contains("fields " + SchemaIndex.siteKey(siteOwner, path)) then return
      checkFields(ObjectKind.ExampleObject, exRaw, siteOwner, path, chain)
      if document.openrpc.is14x then
        Vector("name", "value").foreach { field =>
          if !exRaw.contains(field) then
            normative(
              DiagnosticCode.MissingField,
              s"Example $field is required by OpenRPC 1.4",
              Site(siteOwner, path),
              chain = chain,
              expectedField = Some(field)
            )
        }
    end checkExample

    def checkSchema(
        schema: SchemaDoc,
        siteOwner: Option[UriReference],
        path: Vector[String]
    ): Unit =
      val key = "schema " + SchemaIndex.siteKey(siteOwner, path)
      if !checked.add(key) then return
      val walk = validateSchemaIn(schema, index, siteOwner, path, limits, visitedSchemas)
      val rawDiags = walk.diagnostics
      val complete = walk.schemaComplete
      val refCodes = Set(
        DiagnosticCode.UnresolvedReference,
        DiagnosticCode.InvalidReference,
        DiagnosticCode.ConflictingIdentifier,
        DiagnosticCode.UnavailableResource,
        DiagnosticCode.MissingBaseUri
      )
      rawDiags.foreach { case (d, diagOwner) =>
        val isRef = refCodes.contains(
          d.code
        ) || (d.code == DiagnosticCode.UnsupportedCheck && d.path.lastOption.contains("$ref"))
        val sev =
          if d.code == DiagnosticCode.UnsupportedCheck || d.code == DiagnosticCode.UnsupportedDialect ||
            d.code == DiagnosticCode.LimitExceeded || isUnavailable(d.code)
          then Severity.Information
          else Severity.Error
        addDraft(
          d.code,
          d.message,
          d.path,
          if isRef then Phase.References else Phase.SchemaDocument,
          sev,
          diagOwner.orElse(siteOwner)
        )
      }
      if !complete && rawDiags.isEmpty then
        addDraft(
          DiagnosticCode.UnsupportedCheck,
          "Schema checks incomplete",
          path,
          Phase.SchemaDocument,
          Severity.Information,
          siteOwner
        )
    end checkSchema

    def followRef(
        value: JsonValue,
        startOwner: Option[UriReference],
        startPath: Vector[String],
        startChain: Vector[Site]
    ): Option[Resolved[JsonValue]] =
      var current = value
      var curOwner = startOwner
      var curPath = startPath
      val chainBuf = mutable.ArrayBuffer.from(startChain)
      val seen = mutable.HashSet.empty[String]
      val _ = seen.add(SchemaIndex.siteKey(startOwner, startPath))
      var steps = 0
      while steps < limits.maxDepth do
        current.get("$ref") match
          case None =>
            return Some(Resolved(current, curOwner, curPath, chainBuf.toVector))
          case Some(rawRef) =>
            val refPath = curPath :+ "$ref"
            rawRef match
              case JsonValue.Str(refText) =>
                UriReference.parse(refText, limits) match
                  case Result.Failure(d) =>
                    addDraft(
                      d.code,
                      d.message,
                      refPath,
                      Phase.References,
                      Severity.Error,
                      curOwner,
                      chain = chainBuf.toVector
                    )
                    return None
                  case Result.Panic(ex) =>
                    addDraft(
                      DiagnosticCode.InvalidReference,
                      ex.getMessage,
                      refPath,
                      Phase.References,
                      Severity.Error,
                      curOwner,
                      chain = chainBuf.toVector
                    )
                    return None
                  case Result.Success(uriRef) =>
                    index.resolve(uriRef, curOwner, limits) match
                      case Left(errs) =>
                        errs.foreach { d =>
                          addDraft(
                            d.code,
                            d.message,
                            refPath,
                            Phase.References,
                            refSeverity(d.code),
                            curOwner,
                            chain = chainBuf.toVector
                          )
                        }
                        return None
                      case Right(target) =>
                        if !seen.add(target.identity) then
                          addDraft(
                            DiagnosticCode.ReferenceCycle,
                            "OpenRPC reference-only cycle has no concrete target",
                            refPath,
                            Phase.References,
                            Severity.Error,
                            curOwner,
                            chain = chainBuf.toVector
                          )
                          return None
                        chainBuf += Site(curOwner, refPath)
                        current = target.target
                        curOwner = target.resource
                        curPath = target.pointer.tokens
              case _ =>
                addDraft(
                  DiagnosticCode.InvalidReference,
                  "Reference must be a string",
                  refPath,
                  Phase.References,
                  Severity.Error,
                  curOwner,
                  chain = chainBuf.toVector
                )
                return None
            end match
        end match
        steps += 1
      end while
      addDraft(
        DiagnosticCode.LimitExceeded,
        "OpenRPC reference chain limit exceeded",
        startPath,
        Phase.References,
        Severity.Information,
        startOwner,
        chain = chainBuf.toVector
      )
      None
    end followRef

    def resolveTyped[A](
        value: JsonValue,
        siteOwner: Option[UriReference],
        path: Vector[String],
        kindLabel: String,
        decode: (JsonValue, Vector[String]) => Result[JsonDiagnostic, A],
        chain: Vector[Site] = Vector.empty
    ): Option[Resolved[A]] =
      val referenced = value.get("$ref").isDefined
      followRef(value, siteOwner, path, chain).flatMap { target =>
        decode(target.value, target.path) match
          case Result.Success(decoded) =>
            Some(Resolved(decoded, target.owner, target.path, target.chain))
          case Result.Failure(d) =>
            if referenced && target.chain.nonEmpty then
              val last = target.chain.last
              addDraft(
                DiagnosticCode.WrongType,
                s"Reference target is not a valid $kindLabel: ${d.message}",
                last.path,
                Phase.References,
                Severity.Error,
                last.resource,
                chain = target.chain.dropRight(1)
              )
            else
              addDraft(
                d.code,
                d.message,
                d.path,
                Phase.Model,
                Severity.Error,
                target.owner,
                chain = target.chain
              )
            end if
            None
          case Result.Panic(ex) =>
            addDraft(
              DiagnosticCode.WrongType,
              ex.getMessage,
              target.path,
              Phase.Model,
              Severity.Error,
              target.owner,
              chain = target.chain
            )
            None
      }
    end resolveTyped

    def checkPairing(
        value: JsonValue,
        siteOwner: Option[UriReference],
        path: Vector[String],
        chain: Vector[Site] = Vector.empty
    ): Unit =
      resolveTyped(
        value,
        siteOwner,
        path,
        "example pairing",
        OpenRpcDecoders.decodePairing(_, _, limits),
        chain
      ).foreach { pairing =>
        if checked.add("pairing " + SchemaIndex.siteKey(pairing.owner, pairing.path)) then
          checkFields(
            ObjectKind.ExamplePairingObject,
            pairing.value.raw,
            pairing.owner,
            pairing.path,
            pairing.chain
          )
          val resolvedExamples = mutable.ArrayBuffer.empty[Resolved[Example]]
          pairing.value.raw.get("params").flatMap(_.asArray).foreach { items =>
            var i = 0
            while i < items.length do
              resolveTyped(
                items(i),
                pairing.owner,
                pairing.path :+ "params" :+ i.toString,
                "example",
                OpenRpcDecoders.decodeExample(_, _, limits),
                pairing.chain
              ).foreach(resolvedExamples += _)
              i += 1
          }
          pairing.value.raw.get("result").foreach { resVal =>
            resolveTyped(
              resVal,
              pairing.owner,
              pairing.path :+ "result",
              "example",
              OpenRpcDecoders.decodeExample(_, _, limits),
              pairing.chain
            ).foreach(resolvedExamples += _)
          }
          resolvedExamples.foreach(ex => checkExample(ex.value.raw, ex.owner, ex.path, ex.chain))
      }

    // Root document checks
    val root = document.raw
    checkFields(ObjectKind.DocumentObject, root, owner, Vector.empty)
    checkFields(ObjectKind.InfoObject, document.info.raw, owner, Vector("info"))
    document.info.contact.foreach(c =>
      checkFields(ObjectKind.ContactObject, c.raw, owner, Vector("info", "contact"))
    )
    document.info.license.foreach { l =>
      checkFields(ObjectKind.LicenseObject, l.raw, owner, Vector("info", "license"))
      checkLegacyName(
        l.name,
        owner,
        Vector("info", "license"),
        "License",
        discrepancy = Some(Discrepancy.LicenseNameOmitted)
      )
    }
    checkExternalDocs(document.externalDocs, owner, Vector.empty)
    checkServers(document.servers, owner, Vector("servers"))
    root.get("$schema").foreach {
      case _: JsonValue.Str => ()
      case _ =>
        addDraft(
          DiagnosticCode.WrongType,
          "Root $schema must be a string",
          Vector("$schema"),
          Phase.Model,
          resource = owner
        )
    }

    // Methods & per-method checks
    val rawMethods = root.get("methods").flatMap(_.asArray).getOrElse(Vector.empty)
    val resolvedMethods = mutable.ArrayBuffer.empty[Resolved[Method]]
    val resolvedMethodErrors = mutable.ArrayBuffer.empty[Vector[Resolved[ErrorObject]]]
    var methodsComplete = true

    var mi = 0
    while mi < rawMethods.length do
      resolveTyped(
        rawMethods(mi),
        owner,
        Vector("methods", mi.toString),
        "method",
        OpenRpcDecoders.decodeMethod(_, _, limits)
      ) match
        case None => methodsComplete = false
        case Some(rm) =>
          resolvedMethods += rm
          val mChain = rm.chain
          checkFields(ObjectKind.MethodObject, rm.value.raw, rm.owner, rm.path, mChain)
          checkExternalDocs(rm.value.externalDocs, rm.owner, rm.path, mChain)
          checkServers(rm.value.servers, rm.owner, rm.path :+ "servers", mChain)

          val paramNames = mutable.HashMap.empty[String, Vector[Site]]
          var optionalSeen = false
          val rawParams = rm.value.raw.get("params").flatMap(_.asArray).getOrElse(Vector.empty)
          var pi = 0
          while pi < rawParams.length do
            val paramPath = rm.path :+ "params" :+ pi.toString
            resolveTyped(
              rawParams(pi),
              rm.owner,
              paramPath,
              "content descriptor",
              OpenRpcDecoders.decodeDescriptor(_, _, limits),
              mChain
            ).foreach { desc =>
              checkFields(
                ObjectKind.ContentDescriptorObject,
                desc.value.raw,
                desc.owner,
                desc.path,
                desc.chain
              )
              val paramSite = Site(desc.owner, desc.path :+ "name")
              paramNames.get(desc.value.name) match
                case Some(first) =>
                  normative(
                    DiagnosticCode.DuplicateName,
                    "Parameter names must be unique",
                    paramSite,
                    chain = desc.chain,
                    related = first
                  )
                case None =>
                  paramNames.put(desc.value.name, paramSite +: desc.chain)
              val isReq = desc.value.required.getOrElse(false)
              if isReq && optionalSeen then
                normative(
                  DiagnosticCode.ParameterOrder,
                  "Optional parameters precede a required parameter",
                  Site(rm.owner, paramPath),
                  chain = mChain,
                  discrepancy = Some(Discrepancy.OptionalParameterBeforeRequired)
                )
              if !isReq then optionalSeen = true
              checkSchema(desc.value.schema, desc.owner, desc.path :+ "schema")
            }
            pi += 1
          end while

          rm.value.raw.get("result").foreach { rawResult =>
            resolveTyped(
              rawResult,
              rm.owner,
              rm.path :+ "result",
              "content descriptor",
              OpenRpcDecoders.decodeDescriptor(_, _, limits),
              mChain
            ).foreach { desc =>
              checkFields(
                ObjectKind.ContentDescriptorObject,
                desc.value.raw,
                desc.owner,
                desc.path,
                desc.chain
              )
              checkSchema(desc.value.schema, desc.owner, desc.path :+ "schema")
            }
          }

          val mErrors = mutable.ArrayBuffer.empty[Resolved[ErrorObject]]
          rm.value.raw.get("errors").flatMap(_.asArray).foreach { rawErrs =>
            var ei = 0
            while ei < rawErrs.length do
              resolveTyped(
                rawErrs(ei),
                rm.owner,
                rm.path :+ "errors" :+ ei.toString,
                "error",
                (v, p) => OpenRpcDecoders.decodeError(v, p),
                mChain
              ).foreach { err =>
                checkFields(
                  ObjectKind.ErrorObjectKind,
                  err.value.raw,
                  err.owner,
                  err.path,
                  err.chain
                )
                mErrors += err
              }
              ei += 1
            end while
          }
          resolvedMethodErrors += mErrors.toVector

          rm.value.raw.get("links").flatMap(_.asArray).foreach { rawLinks =>
            var li = 0
            while li < rawLinks.length do
              resolveTyped(
                rawLinks(li),
                rm.owner,
                rm.path :+ "links" :+ li.toString,
                "link",
                (v, p) => OpenRpcDecoders.decodeLink(v, p),
                mChain
              ).foreach { l =>
                checkLink(l.value, l.owner, l.path, l.chain)
              }
              li += 1
          }

          rm.value.raw.get("tags").flatMap(_.asArray).foreach { rawTags =>
            var ti = 0
            while ti < rawTags.length do
              resolveTyped(
                rawTags(ti),
                rm.owner,
                rm.path :+ "tags" :+ ti.toString,
                "tag",
                OpenRpcDecoders.decodeTag(_, _, limits),
                mChain
              ).foreach { t =>
                checkTag(t.value, t.owner, t.path, t.chain)
              }
              ti += 1
          }

          rm.value.raw.get("examples").flatMap(_.asArray).foreach { rawEx =>
            var ei = 0
            while ei < rawEx.length do
              checkPairing(rawEx(ei), rm.owner, rm.path :+ "examples" :+ ei.toString, mChain)
              ei += 1
          }
      end match
      mi += 1
    end while

    // Components checks
    document.components.foreach { comps =>
      checkFields(ObjectKind.ComponentsObject, comps.raw, owner, Vector("components"))
      // 1.3.2 normative component key grammar (1.4 enforces [0-z]+ in Artifact only)
      if document.openrpc.isLegacy132 then
        val tables: Vector[(String, Vector[ComponentKey])] = Vector(
          "schemas" -> comps.schemas.getOrElse(Vector.empty).map(_._1),
          "contentDescriptors" -> comps.contentDescriptors.getOrElse(Vector.empty).map(_._1),
          "examples" -> comps.examples.getOrElse(Vector.empty).map(_._1),
          "links" -> comps.links.getOrElse(Vector.empty).map(_._1),
          "errors" -> comps.errors.getOrElse(Vector.empty).map(_._1),
          "tags" -> comps.tags.getOrElse(Vector.empty).map(_._1),
          "examplePairings" -> comps.examplePairings.getOrElse(Vector.empty).map(_._1),
          "examplePairingObjects" -> comps.examplePairingObjects.getOrElse(Vector.empty).map(_._1)
        )
        tables.foreach { case (tableName, keys) =>
          keys.foreach { key =>
            if !key.isConforming then
              normative(
                DiagnosticCode.InvalidValue,
                "Component keys must match ^[a-zA-Z0-9.\\-_]+$",
                Site(owner, Vector("components", tableName, key.value))
              )
          }
        }
      end if

      comps.schemas.foreach(_.foreach { case (k, s) =>
        checkSchema(s, owner, Vector("components", "schemas", k.value))
      })
      comps.contentDescriptors.foreach(_.foreach { case (k, d) =>
        val p = Vector("components", "contentDescriptors", k.value)
        checkFields(ObjectKind.ContentDescriptorObject, d.raw, owner, p)
        checkSchema(d.schema, owner, p :+ "schema")
      })
      comps.examples.foreach(_.foreach { case (k, e) =>
        checkExample(e.raw, owner, Vector("components", "examples", k.value))
      })
      comps.links.foreach(_.foreach { case (k, l) =>
        checkLink(l, owner, Vector("components", "links", k.value))
      })
      comps.errors.foreach(_.foreach { case (k, e) =>
        checkFields(
          ObjectKind.ErrorObjectKind,
          e.raw,
          owner,
          Vector("components", "errors", k.value)
        )
      })
      comps.tags.foreach(_.foreach { case (k, t) =>
        checkTag(t, owner, Vector("components", "tags", k.value))
      })
      comps.examplePairings.foreach(_.foreach { case (k, ep) =>
        checkPairing(ep.raw, owner, Vector("components", "examplePairings", k.value))
      })
      comps.examplePairingObjects.foreach(_.foreach { case (k, ep) =>
        checkPairing(ep.raw, owner, Vector("components", "examplePairingObjects", k.value))
      })
    }

    // Method uniqueness, error code uniqueness, link targets
    val methodNames = mutable.HashMap.empty[String, Vector[Site]]
    resolvedMethods.foreach { rm =>
      val site = Site(rm.owner, rm.path :+ "name")
      methodNames.get(rm.value.name.value) match
        case Some(first) =>
          normative(
            DiagnosticCode.DuplicateName,
            "Method names must be unique",
            site,
            chain = rm.chain,
            related = first
          )
        case None =>
          methodNames.put(rm.value.name.value, site +: rm.chain)
    }

    resolvedMethodErrors.foreach { methodErrs =>
      val seenCodes = mutable.HashMap.empty[String, Vector[Site]]
      methodErrs.foreach { err =>
        val site = Site(err.owner, err.path :+ "code")
        val key = err.value.code.numericKey
        seenCodes.get(key) match
          case Some(first) =>
            normative(
              DiagnosticCode.DuplicateErrorCode,
              "Error codes must be unique within a method",
              site,
              chain = err.chain,
              related = first
            )
          case None =>
            seenCodes.put(key, site +: err.chain)
      }
    }

    links.foreach { case (targetMethod, linkSite, linkChain) =>
      if !methodNames.contains(targetMethod) then
        if !methodsComplete then
          addDraft(
            DiagnosticCode.UnsupportedCheck,
            "Link target not checked because a method did not resolve",
            linkSite.path,
            Phase.Normative,
            Severity.Information,
            linkSite.resource,
            chain = linkChain
          )
        else
          normative(
            DiagnosticCode.UnknownMethod,
            "Link method must name an existing method",
            linkSite,
            chain = linkChain
          )
    }

    // Artifact facet: pruned pinned OpenRPC 1.3.2 / 1.4 metaschemas
    ArtifactSchema.evaluateDocument(document).foreach { v =>
      addDraft(
        v.code,
        v.message,
        v.path,
        Phase.Artifact,
        Severity.Error,
        owner,
        expectedField = v.expectedField
      )
    }

    finishReport(drafts.toVector, document, owner, sourceMap, profile, index.isComplete, limits)
  end validate

  private def finishReport(
      drafts: Vector[Draft],
      document: Document,
      owner: Option[UriReference],
      sourceMap: Option[SourceMap],
      profile: ValidationProfile,
      indexComplete: Boolean,
      limits: JsonLimits
  ): ValidationReport =
    val ownKey = resourceKey(owner)

    def locate(site: Site): FindingLocation =
      var span: Option[Span] = None
      var sourceId: Option[String] = None
      if resourceKey(site.resource) == ownKey then
        sourceMap.flatMap(_.first(site.path)).foreach { loc =>
          span = Some(loc.valueSpan)
          sourceId = loc.sourceId
        }
      FindingLocation(site.resource, site.path, span, sourceId)

    val uniqueBuf = mutable.ArrayBuffer.empty[Finding]
    val seenKeys = mutable.HashSet.empty[String]
    drafts.foreach { d =>
      val dedupKey =
        s"${resourceKey(d.site.resource)}|${d.phase}|${d.severity}|${d.diagnostic.code}|${SchemaIndex.siteKey(None, d.site.path)}|${d.diagnostic.message}"
      if seenKeys.add(dedupKey) then
        val loc = locate(d.site)
        uniqueBuf += Finding(
          diagnostic = d.diagnostic.copy(span = loc.span),
          severity = d.severity,
          phase = d.phase,
          location = loc,
          related = d.related.map(locate),
          chain = d.chain.map(locate),
          expectedField = d.expectedField,
          discrepancy = d.discrepancy,
          version = document.openrpc,
          profile = profile
        )
    }

    val sortedAll = uniqueBuf.toVector.sortWith((a, b) => compareFindings(a, b) < 0)

    // Compute Failed facets BEFORE truncation so dropping findings never hides a failure!
    val allPhases =
      Vector(Phase.Model, Phase.SchemaDocument, Phase.References, Phase.Normative, Phase.Artifact)
    val failedPhases = allPhases.filter { phase =>
      sortedAll.exists(f =>
        f.phase == phase && f.severity == Severity.Error && f.diagnostic.code != DiagnosticCode.LimitExceeded
      )
    }.toSet

    val max = math.max(0, limits.maxFindings)
    val (kept, dropped) =
      if sortedAll.length > max then sortedAll.splitAt(max)
      else (sortedAll, Vector.empty)

    val finalBuf = mutable.ArrayBuffer.from(kept)
    def marker(phase: Phase, msg: String): Finding =
      Finding(
        diagnostic = JsonDiagnostic(DiagnosticCode.LimitExceeded, msg),
        severity = Severity.Information,
        phase = phase,
        location = FindingLocation(None, Vector.empty, None, None),
        version = document.openrpc,
        profile = profile
      )

    val truncatedPhases = dropped.map(_.phase).toSet
    allPhases.foreach { phase =>
      if truncatedPhases.contains(phase) then
        finalBuf += marker(
          phase,
          s"Finding limit maxFindings=$max exceeded; later findings were omitted"
        )
    }
    if !indexComplete then finalBuf += marker(Phase.References, "Reference index is incomplete")

    val finalFindings = finalBuf.toVector.sortWith((a, b) => compareFindings(a, b) < 0)

    def facet(phase: Phase): Coverage =
      if failedPhases.contains(phase) then Coverage.Failed
      else computeCoverage(finalFindings, phase)

    ValidationReport(
      profile = profile,
      version = document.openrpc,
      model = facet(Phase.Model),
      schemas = facet(Phase.SchemaDocument),
      references = facet(Phase.References),
      normative = facet(Phase.Normative),
      artifact = facet(Phase.Artifact),
      findings = finalFindings
    )
  end finishReport

  def validateClosed(
      document: Document,
      profile: ValidationProfile,
      resources: ResourceSet,
      base: Option[UriReference],
      sourceMap: Option[SourceMap],
      limits: JsonLimits
  ): ClosedValidation =
    val report = validate(document, profile, resources, base, sourceMap, limits)
    val passed =
      report.model == Coverage.Passed &&
        report.schemas == Coverage.Passed &&
        report.references == Coverage.Passed &&
        report.normative == Coverage.Passed &&
        (profile == ValidationProfile.Specification || report.artifact == Coverage.Passed)
    ClosedValidation(
      report = report,
      document =
        if passed then Some(new ValidatedDocument(document, report, resources.resources.map(_.uri)))
        else None
    )
  end validateClosed
end OpenRpcValidator
