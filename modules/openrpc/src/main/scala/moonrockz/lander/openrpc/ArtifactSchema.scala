package moonrockz.lander.openrpc

import kyo.Result
import scala.collection.mutable

/** Pruned pinned OpenRPC metaschemas (Apache-2.0, OpenRPC 1.3.2 release 1.14.9 and OpenRPC 1.4
  * commit 876aa30e341f7669f5ba261e89520a5fc3057038) and iterative `Artifact` facet evaluator.
  */
private[openrpc] object ArtifactSchema:

  final case class Violation(
      code: DiagnosticCode,
      message: String,
      path: Vector[String],
      expectedField: Option[String]
  )

  // OpenRPC 1.3.2 meta-schema release 1.14.9 (annotations pruned, Apache-2.0).
  private val artifact132Json: String =
    """{"$schema":"https://meta.json-schema.tools/","$id":"https://meta.open-rpc.org/","type":"object","required":["info","methods","openrpc"],"additionalProperties":false,"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}},"properties":{"openrpc":{"type":"string","enum":["1.3.2","1.3.1","1.3.0","1.2.6","1.2.5","1.2.4","1.2.3","1.2.2","1.2.1","1.2.0","1.1.12","1.1.11","1.1.10","1.1.9","1.1.8","1.1.7","1.1.6","1.1.5","1.1.4","1.1.3","1.1.2","1.1.1","1.1.0","1.0.0","1.0.0-rc1","1.0.0-rc0"]},"info":{"$ref":"#/definitions/infoObject"},"externalDocs":{"$ref":"#/definitions/externalDocumentationObject"},"servers":{"type":"array","additionalItems":false,"items":{"$ref":"#/definitions/serverObject"}},"methods":{"type":"array","additionalItems":false,"items":{"oneOf":[{"$ref":"#/definitions/methodObject"},{"$ref":"#/definitions/referenceObject"}]}},"components":{"type":"object","properties":{"schemas":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/JSONSchema"}}},"links":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/linkObject"}}},"errors":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/errorObject"}}},"examples":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/exampleObject"}}},"examplePairings":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/examplePairingObject"}}},"contentDescriptors":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/contentDescriptorObject"}}},"tags":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/tagObject"}}}}},"$schema":{"type":"string"}},"definitions":{"specificationExtension":{},"JSONSchema":{"$ref":"https://meta.json-schema.tools"},"referenceObject":{"type":"object","additionalProperties":false,"required":["$ref"],"properties":{"$ref":{"$ref":"https://meta.json-schema.tools/#/definitions/JSONSchemaObject/properties/$ref"}}},"errorObject":{"type":"object","additionalProperties":false,"required":["code","message"],"properties":{"code":{"type":"integer"},"message":{"type":"string"},"data":{}}},"licenseObject":{"type":"object","additionalProperties":false,"properties":{"name":{"type":"string"},"url":{"type":"string"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"contactObject":{"type":"object","additionalProperties":false,"properties":{"name":{"type":"string"},"email":{"type":"string"},"url":{"type":"string"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"infoObject":{"type":"object","additionalProperties":false,"required":["title","version"],"properties":{"title":{"type":"string"},"description":{"type":"string"},"termsOfService":{"type":"string","format":"uri"},"version":{"type":"string"},"contact":{"$ref":"#/definitions/contactObject"},"license":{"$ref":"#/definitions/licenseObject"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"serverObject":{"type":"object","required":["url"],"additionalProperties":false,"properties":{"url":{"type":"string","format":"uri"},"name":{"type":"string"},"description":{"type":"string"},"summary":{"type":"string"},"variables":{"type":"object","patternProperties":{"[0-z]+":{"type":"object","required":["default"],"properties":{"default":{"type":"string"},"description":{"type":"string"},"enum":{"type":"array","items":{"type":"string"}}}}}}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"linkObject":{"type":"object","additionalProperties":false,"properties":{"name":{"type":"string","minLength":1},"summary":{"type":"string"},"method":{"type":"string"},"description":{"type":"string"},"params":{},"server":{"$ref":"#/definitions/serverObject"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"externalDocumentationObject":{"type":"object","additionalProperties":false,"required":["url"],"properties":{"description":{"type":"string"},"url":{"type":"string","format":"uri"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"methodObject":{"type":"object","required":["name","params"],"additionalProperties":false,"properties":{"name":{"type":"string","minLength":1},"description":{"type":"string"},"summary":{"type":"string"},"servers":{"type":"array","additionalItems":false,"items":{"$ref":"#/definitions/serverObject"}},"tags":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/tagObject"},{"$ref":"#/definitions/referenceObject"}]}},"paramStructure":{"type":"string","enum":["by-position","by-name","either"]},"params":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/contentDescriptorObject"},{"$ref":"#/definitions/referenceObject"}]}},"result":{"oneOf":[{"$ref":"#/definitions/contentDescriptorObject"},{"$ref":"#/definitions/referenceObject"}]},"errors":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/errorObject"},{"$ref":"#/definitions/referenceObject"}]}},"links":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/linkObject"},{"$ref":"#/definitions/referenceObject"}]}},"examples":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/examplePairingObject"},{"$ref":"#/definitions/referenceObject"}]}},"deprecated":{"type":"boolean"},"externalDocs":{"$ref":"#/definitions/externalDocumentationObject"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"tagObject":{"type":"object","additionalProperties":false,"required":["name"],"properties":{"name":{"type":"string","minLength":1},"description":{"type":"string"},"externalDocs":{"$ref":"#/definitions/externalDocumentationObject"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"exampleObject":{"type":"object","required":["name","value"],"properties":{"summary":{"type":"string"},"value":{},"description":{"type":"string"},"name":{"type":"string","minLength":1}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"examplePairingObject":{"type":"object","required":["name","params"],"properties":{"name":{"type":"string","minLength":1},"description":{"type":"string"},"params":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/exampleObject"},{"$ref":"#/definitions/referenceObject"}]}},"result":{"oneOf":[{"$ref":"#/definitions/exampleObject"},{"$ref":"#/definitions/referenceObject"}]}}},"contentDescriptorObject":{"type":"object","additionalProperties":false,"required":["name","schema"],"properties":{"name":{"type":"string","minLength":1},"description":{"type":"string"},"summary":{"type":"string"},"schema":{"$ref":"#/definitions/JSONSchema"},"required":{"type":"boolean"},"deprecated":{"type":"boolean"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}}}}"""

  // OpenRPC 1.4 schema at spec commit 876aa30e341f7669f5ba261e89520a5fc3057038 (Apache-2.0).
  private val artifact14Json: String =
    """{"$schema":"https://meta.json-schema.tools/","$id":"https://meta.open-rpc.org/","type":"object","required":["info","methods","openrpc"],"additionalProperties":false,"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}},"properties":{"openrpc":{"type":"string","pattern":"^1\\.4\\.\\d+$"},"info":{"$ref":"#/definitions/infoObject"},"externalDocs":{"$ref":"#/definitions/externalDocumentationObject"},"servers":{"type":"array","additionalItems":false,"items":{"$ref":"#/definitions/serverObject"}},"methods":{"type":"array","additionalItems":false,"items":{"oneOf":[{"$ref":"#/definitions/methodObject"},{"$ref":"#/definitions/referenceObject"}]}},"components":{"type":"object","properties":{"schemas":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/JSONSchema"}}},"links":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/linkObject"}}},"errors":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/errorObject"}}},"examples":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/exampleObject"}}},"examplePairings":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/examplePairingObject"}}},"contentDescriptors":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/contentDescriptorObject"}}},"tags":{"type":"object","patternProperties":{"[0-z]+":{"$ref":"#/definitions/tagObject"}}}}},"$schema":{"type":"string"}},"definitions":{"specificationExtension":{},"JSONSchema":{"$ref":"https://meta.json-schema.tools"},"referenceObject":{"type":"object","additionalProperties":false,"required":["$ref"],"properties":{"$ref":{"$ref":"https://meta.json-schema.tools/#/definitions/JSONSchemaObject/properties/$ref"}}},"errorObject":{"type":"object","additionalProperties":false,"required":["code","message"],"properties":{"code":{"type":"integer"},"message":{"type":"string"},"data":{}}},"licenseObject":{"type":"object","additionalProperties":false,"properties":{"name":{"type":"string"},"url":{"type":"string"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"contactObject":{"type":"object","additionalProperties":false,"properties":{"name":{"type":"string"},"email":{"type":"string"},"url":{"type":"string"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"infoObject":{"additionalProperties":false,"required":["title","version"],"properties":{"title":{"type":"string"},"description":{"type":"string"},"termsOfService":{"type":"string","format":"uri"},"version":{"type":"string"},"contact":{"$ref":"#/definitions/contactObject"},"license":{"$ref":"#/definitions/licenseObject"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"serverObject":{"type":"object","required":["url"],"additionalProperties":false,"properties":{"url":{"type":"string","format":"uri"},"name":{"type":"string"},"description":{"type":"string"},"summary":{"type":"string"},"variables":{"type":"object","patternProperties":{"[0-z]+":{"type":"object","required":["default"],"properties":{"default":{"type":"string"},"description":{"type":"string"},"enum":{"type":"array","items":{"type":"string"}}}}}}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"linkObject":{"additionalProperties":false,"properties":{"name":{"minLength":1},"summary":{"type":"string"},"method":{"type":"string"},"description":{"type":"string"},"params":{},"server":{"$ref":"#/definitions/serverObject"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"externalDocumentationObject":{"type":"object","additionalProperties":false,"required":["url"],"properties":{"description":{"type":"string"},"url":{"type":"string","format":"uri"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"methodObject":{"type":"object","required":["name","params"],"additionalProperties":false,"properties":{"name":{"type":"string","minLength":1},"description":{"type":"string"},"summary":{"type":"string"},"servers":{"type":"array","additionalItems":false,"items":{"$ref":"#/definitions/serverObject"}},"tags":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/tagObject"},{"$ref":"#/definitions/referenceObject"}]}},"paramStructure":{"type":"string","enum":["by-position","by-name","either"]},"params":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/contentDescriptorObject"},{"$ref":"#/definitions/referenceObject"}]}},"result":{"oneOf":[{"$ref":"#/definitions/contentDescriptorObject"},{"$ref":"#/definitions/referenceObject"}]},"errors":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/errorObject"},{"$ref":"#/definitions/referenceObject"}]}},"links":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/linkObject"},{"$ref":"#/definitions/referenceObject"}]}},"examples":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/examplePairingObject"},{"$ref":"#/definitions/referenceObject"}]}},"deprecated":{"type":"boolean"},"externalDocs":{"$ref":"#/definitions/externalDocumentationObject"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"tagObject":{"type":"object","additionalProperties":false,"required":["name"],"properties":{"name":{"type":"string","minLength":1},"description":{"type":"string"},"externalDocs":{"$ref":"#/definitions/externalDocumentationObject"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"exampleObject":{"type":"object","required":["name","value"],"properties":{"summary":{"type":"string"},"value":{},"description":{"type":"string"},"name":{"type":"string","minLength":1}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}},"examplePairingObject":{"type":"object","required":["name","params"],"properties":{"name":{"type":"string","minLength":1},"description":{"type":"string"},"params":{"type":"array","items":{"oneOf":[{"$ref":"#/definitions/exampleObject"},{"$ref":"#/definitions/referenceObject"}]}},"result":{"oneOf":[{"$ref":"#/definitions/exampleObject"},{"$ref":"#/definitions/referenceObject"}]}}},"contentDescriptorObject":{"type":"object","additionalProperties":false,"required":["name","schema"],"properties":{"name":{"type":"string","minLength":1},"description":{"type":"string"},"summary":{"type":"string"},"schema":{"$ref":"#/definitions/JSONSchema"},"required":{"type":"boolean"},"deprecated":{"type":"boolean"}},"patternProperties":{"^x-":{"$ref":"#/definitions/specificationExtension"}}}}}"""

  private lazy val parsed132: JsonValue = parseEmbedded(artifact132Json)
  private lazy val parsed14: JsonValue = parseEmbedded(artifact14Json)

  private def parseEmbedded(raw: String): JsonValue =
    ExactJson.parse(raw, None, JsonLimits.Unlimited).flatMap(_.lower(JsonLimits.Unlimited)) match
      case Result.Success(v) => v
      case other => sys.error(s"Embedded OpenRPC artifact schema invariant failed: $other")

  private def patternMatches(pattern: String, text: String): Boolean =
    pattern match
      case "^x-" => text.startsWith("x-")
      case "[0-z]+" => text.exists(c => c >= 48 && c <= 122)
      case "^1\\.4\\.\\d+$" =>
        text.startsWith("1.4.") && text.length > 4 && text
          .substring(4)
          .forall(c => c >= '0' && c <= '9')
      case other => sys.error(s"Unexpected embedded artifact pattern: $other")

  private def typeMatches(name: String, value: JsonValue): Boolean =
    (name, value) match
      case ("object", _: JsonValue.Obj) => true
      case ("array", _: JsonValue.Arr) => true
      case ("string", _: JsonValue.Str) => true
      case ("boolean", _: JsonValue.Bool) => true
      case ("null", JsonValue.Null) => true
      case ("number", _: JsonValue.Num) => true
      case ("integer", JsonValue.Num(n)) => n.isInteger
      case _ => false

  def evaluateDocument(document: Document): Vector[Violation] =
    val root = if document.openrpc.isLegacy132 then parsed132 else parsed14
    evaluate(root, root, document.raw, Vector.empty)

  private def evaluate(
      root: JsonValue,
      initialSchema: JsonValue,
      initialValue: JsonValue,
      initialPath: Vector[String]
  ): Vector[Violation] =
    val out = mutable.ArrayBuffer.empty[Violation]
    val stack = mutable.Stack[(JsonValue, JsonValue, Vector[String])]()
    stack.push((initialSchema, initialValue, initialPath))

    while stack.nonEmpty do
      val (schema, value, path) = stack.pop()
      def fail(code: DiagnosticCode, msg: String, expected: Option[String] = None): Unit =
        out += Violation(code, msg, path, expected)

      schema match
        case JsonValue.Bool(true) => ()
        case JsonValue.Bool(false) =>
          fail(DiagnosticCode.InvalidValue, "No value is allowed here")
        case sObj: JsonValue.Obj =>
          sObj.get("$ref").flatMap(_.asString) match
            case Some(target) =>
              if target.startsWith("#/definitions/") then
                val defName = target.substring(14)
                root.get("definitions").flatMap(_.get(defName)) match
                  case Some(definition) => stack.push((definition, value, path))
                  case None => sys.error(s"Missing embedded artifact definition: $defName")
              else if target == "https://meta.json-schema.tools" then
                value match
                  case _: JsonValue.Bool | _: JsonValue.Obj => ()
                  case _ => fail(DiagnosticCode.WrongType, "Expected a boolean or object schema")
              else if value.asString.isEmpty then
                fail(DiagnosticCode.WrongType, "Expected a reference string")
            case None =>
              var typeOk = true
              sObj.get("type").foreach { expected =>
                val names = expected match
                  case JsonValue.Str(n) => Vector(n)
                  case JsonValue.Arr(xs) => xs.flatMap(_.asString)
                  case _ => Vector.empty
                if !names.exists(typeMatches(_, value)) then
                  fail(DiagnosticCode.WrongType, s"Expected ${names.mkString(" or ")}")
                  typeOk = false
              }
              if typeOk then
                sObj.get("enum").flatMap(_.asArray).foreach { allowed =>
                  val matched = allowed.exists { item =>
                    item.deepEquals(value, numeric = true, limits = JsonLimits.Unlimited) match
                      case Result.Success(true) => true
                      case _ => false
                  }
                  if !matched then
                    fail(DiagnosticCode.InvalidValue, "Value is not one of the allowed values")
                }

                value.asString.foreach { text =>
                  sObj.get("pattern").flatMap(_.asString).foreach { pat =>
                    if !patternMatches(pat, text) then
                      fail(DiagnosticCode.InvalidValue, s"Value does not match $pat")
                  }
                  sObj.get("minLength").flatMap(_.asNumber).foreach { minLen =>
                    val cpCount = text.codePointCount(0, text.length)
                    if minLen.numericCompare(JsonNumber.fromLong(cpCount.toLong)) > 0 then
                      fail(DiagnosticCode.InvalidValue, "Value is shorter than the minimum length")
                  }
                }

                sObj.get("oneOf").flatMap(_.asArray).foreach { branches =>
                  val results = branches.map(branch => evaluate(root, branch, value, path))
                  val passed = results.count(_.isEmpty)
                  if passed > 1 then
                    fail(DiagnosticCode.InvalidValue, "Value matches more than one alternative")
                  else if passed == 0 then
                    val isRef = value.get("$ref").isDefined
                    val chosenIdx = branches.indexWhere { branch =>
                      val toRef = branch
                        .get("$ref")
                        .flatMap(_.asString)
                        .contains("#/definitions/referenceObject")
                      toRef == isRef
                    }
                    val idx = if chosenIdx >= 0 then chosenIdx else 0
                    out ++= results(idx)
                }

                value match
                  case vObj: JsonValue.Obj =>
                    sObj.get("required").flatMap(_.asArray).foreach { reqs =>
                      reqs.flatMap(_.asString).foreach { reqName =>
                        if !vObj.contains(reqName) then
                          fail(
                            DiagnosticCode.MissingField,
                            s"Missing required field $reqName",
                            Some(reqName)
                          )
                      }
                    }
                    val props = sObj.get("properties").flatMap(_.asObj)
                    val pats = sObj
                      .get("patternProperties")
                      .flatMap(_.asObj)
                      .map(_.fields)
                      .getOrElse(Vector.empty)
                    val additional = sObj.get("additionalProperties")
                    var i = vObj.fields.length - 1
                    while i >= 0 do
                      val (k, fv) = vObj.fields(i)
                      val at = path :+ k
                      var matched = false
                      props.flatMap(_.get(k)).foreach { propSchema =>
                        matched = true
                        stack.push((propSchema, fv, at))
                      }
                      var pIdx = 0
                      while pIdx < pats.length do
                        val (pat, patSchema) = pats(pIdx)
                        if patternMatches(pat, k) then
                          matched = true
                          stack.push((patSchema, fv, at))
                        pIdx += 1
                      if !matched then
                        additional.foreach {
                          case JsonValue.Bool(false) =>
                            out += Violation(
                              DiagnosticCode.UnknownField,
                              "Field is not allowed by the pinned metaschema",
                              at,
                              None
                            )
                          case addSchema =>
                            stack.push((addSchema, fv, at))
                        }
                      i -= 1
                    end while
                  case JsonValue.Arr(items) =>
                    sObj.get("items").foreach { itemSchema =>
                      var i = items.length - 1
                      while i >= 0 do
                        stack.push((itemSchema, items(i), path :+ i.toString))
                        i -= 1
                    }
                  case _ => ()
                end match
              end if
        case _ => ()
      end match
    end while
    out.toVector
  end evaluate
end ArtifactSchema
