package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Result, Structure}
import moonrockz.lander.openrpc.*
import moonrockz.lander.testkit.must

final class OpenRpcSteps extends ScalaDsl with EN:

  final private case class EditJourneyResult(
      originalSource: String,
      readResult: ReadResult,
      editedResult: ReadResult,
      staleError: DiagnosticCode,
      canonicalOutput: String,
      svRoundTripped: Boolean,
      svRejectedNaN: Boolean
  )

  final private case class SchemaRefJourneyResult(
      openWithoutExt: ValidationReport,
      closedWithoutExt: ClosedValidation,
      closedWithExt: ClosedValidation,
      foreignDialectReport: SchemaValidationReport
  )

  final private case class ProfileJourneyResult(
      discrepantSpec: ClosedValidation,
      discrepantCompat: ClosedValidation,
      linkNameCompat: ClosedValidation,
      artifactSpec: ClosedValidation,
      artifactCompat: ClosedValidation,
      semanticSpec: ClosedValidation,
      semanticCompat: ClosedValidation,
      semanticRaw: String,
      semanticSourceMap: SourceMap
  )

  private var editJourney = Option.empty[EditJourneyResult]
  private var schemaRefJourney = Option.empty[SchemaRefJourneyResult]
  private var profileJourney = Option.empty[ProfileJourneyResult]

  When(
    "a developer reads an OpenRPC 1.4.0 document containing exact numeric tokens, CRLF formatting, and x-vendor metadata"
  ) { () =>
    val src =
      "{\r\n" +
        "  \"openrpc\": \"1.4.0\",\r\n" +
        "  \"info\": {\"title\": \"Ledger\", \"version\": \"2026-10-21\"},\r\n" +
        "  \"methods\": [\r\n" +
        "    {\r\n" +
        "      \"name\": \"record\",\r\n" +
        "      \"deprecated\": false,\r\n" +
        "      \"params\": [],\r\n" +
        "      \"errors\": [{\"code\": 9007199254740993, \"message\": \"overflow\", \"data\": {\"eps\": 0.10000000000000000001, \"z\": -0.00}}]\r\n" +
        "    }\r\n" +
        "  ],\r\n" +
        "  \"x-vendor\": 1.00\r\n" +
        "}"
    val r1 = must(OpenRpc.read(src, Some("ledger.openrpc.json")))
    val vendorNode = r1.cst.sourceMap.first(Vector("x-vendor")).get.nodeId
    val r2 = must(OpenRpc.replaceValue(r1.cst, vendorNode, JsonValue.Str("v2")))
    val staleErr = OpenRpc.replaceValue(r2.cst, vendorNode, JsonValue.Null) match
      case Result.Failure(d) => d.code
      case other => sys.error(s"Expected StaleNode, got $other")
    val canonical = must(OpenRpc.write(r2.document.get, WriteFormat.Canonical))

    val sampleObj = must(
      JsonValue.obj(
        "id" -> JsonValue.Num(must(JsonNumber.parse("42"))),
        "tag" -> JsonValue.Str("ok")
      )
    )
    val sv = must(sampleObj.toStructureValue())
    val back = must(JsonValue.fromStructureValue(sv))
    val svOk = must(sampleObj.deepEquals(back, numeric = true))
    val nanRejected = JsonValue.fromStructureValue(Structure.Value.Decimal(Double.NaN)).isFailure

    editJourney = Some(
      EditJourneyResult(src, r1, r2, staleErr, canonical, svOk, nanRejected)
    )
  }

  Then(
    "the CST reproduces the exact source text and retains distinct document and service versions"
  ) { () =>
    val j = editJourney.get
    assert(j.readResult.isSuccess)
    assert(j.readResult.cst.reproduce == j.originalSource)
    val doc = j.readResult.document.get
    assert(doc.openrpc == DocumentVersion.V1_4_0)
    assert(doc.info.version == "2026-10-21")
  }

  And(
    "replacing one extension value updates only that span and rejects reusing the stale node handle"
  ) { () =>
    val j = editJourney.get
    assert(j.editedResult.isSuccess)
    assert(j.editedResult.cst.reproduce == j.originalSource.replace("1.00", "\"v2\""))
    assert(j.staleError == DiagnosticCode.StaleNode)
  }

  And(
    "canonical writing preserves exact numbers, presence distinctions, and UTF-16 key ordering while Kyo Structure.Value interop stays bounded"
  ) { () =>
    val j = editJourney.get
    assert(j.canonicalOutput.contains("9007199254740993"))
    assert(j.canonicalOutput.contains("0.10000000000000000001"))
    assert(j.canonicalOutput.contains("-0.00"))
    assert(j.canonicalOutput.contains("\"deprecated\":false"))
    assert(j.canonicalOutput.indexOf("\"info\"") < j.canonicalOutput.indexOf("\"methods\""))
    assert(j.canonicalOutput.indexOf("\"methods\"") < j.canonicalOutput.indexOf("\"openrpc\""))
    assert(j.svRoundTripped && j.svRejectedNaN)
  }

  When(
    "a developer validates an OpenRPC document with recursive schemas, escaped pointers, literal $ref payloads, and an external reference"
  ) { () =>
    val raw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Graph", "version": "1.0"},
        |  "methods": [
        |    {
        |      "name": "walk",
        |      "params": [
        |        {"$ref": "#/components/contentDescriptors/a~1b~0c"},
        |        {"name": "ext", "schema": {"$ref": "https://example.test/ext.json#/definitions/ExtId"}}
        |      ],
        |      "errors": [
        |        {"code": -32001, "message": "boom", "data": {"$ref": "https://example.invalid/instance-only"}}
        |      ]
        |    }
        |  ],
        |  "components": {
        |    "contentDescriptors": {
        |      "a/b~c": {"name": "node", "schema": {"$ref": "#/components/schemas/Node"}}
        |    },
        |    "schemas": {
        |      "Node": {
        |        "type": "object",
        |        "properties": {"next": {"$ref": "#/components/schemas/Node"}}
        |      }
        |    }
        |  }
        |}""".stripMargin
    val doc = must(OpenRpc.read(raw)).document.get
    val openMissing = OpenRpc.validate(doc)
    val closedMissing = OpenRpc.validateClosed(doc)

    val extJson =
      must(ExactJson.parse("""{"definitions":{"ExtId":{"type":"string"}}}""").flatMap(_.lower()))
    val extUri = must(UriReference.parse("https://example.test/ext.json"))
    val resSet = must(ResourceSet.create(Vector(must(Resource.schema(extUri, extJson)))))
    val closedPresent = OpenRpc.validateClosed(doc, resources = resSet)

    val s2020 = SchemaDoc.ObjectSchema(
      must(
        JsonValue.obj("$schema" -> JsonValue.Str("https://json-schema.org/draft/2020-12/schema"))
      )
    )
    val foreignRep = OpenRpc.validateSchema(s2020)

    schemaRefJourney =
      Some(SchemaRefJourneyResult(openMissing, closedMissing, closedPresent, foreignRep))
  }

  Then(
    "without the external resource validation reports Incomplete with UnavailableResource and blocks closed validation"
  ) { () =>
    val j = schemaRefJourney.get
    assert(j.openWithoutExt == j.closedWithoutExt.report)
    assert(j.openWithoutExt.references == Coverage.Incomplete)
    assert(
      j.openWithoutExt.findings.exists(_.diagnostic.code == DiagnosticCode.UnavailableResource)
    )
    assert(j.closedWithoutExt.document.isEmpty)
  }

  And(
    "supplying the explicit immutable ResourceSet resolves all references without network or file access while keeping literal error data untouched"
  ) { () =>
    val j = schemaRefJourney.get
    assert(j.closedWithExt.report.references == Coverage.Passed)
    assert(j.closedWithExt.report.schemas == Coverage.Passed)
    assert(j.closedWithExt.document.isDefined)
  }

  And("a foreign draft 2020-12 schema marks schema coverage Incomplete with UnsupportedDialect") {
    () =>
      val rep = schemaRefJourney.get.foreignDialectReport
      assert(rep.schemas == Coverage.Incomplete)
      assert(rep.diagnostics.exists(_.code == DiagnosticCode.UnsupportedDialect))
  }

  When(
    "an operator validates OpenRPC 1.3.2 documents under Specification and MetaschemaCompatibility profiles"
  ) { () =>
    val discrepantRaw =
      """{
          |  "openrpc": "1.3.2",
          |  "info": {"title": "Compat", "version": "1", "license": {"url": "https://apache.org"}},
          |  "servers": [{"url": "https://api.example.test"}],
          |  "methods": [
          |    {
          |      "name": "op",
          |      "params": [
          |        {"name": "opt", "required": false, "schema": {"type": "string"}},
          |        {"name": "req", "required": true, "schema": {"type": "string"}}
          |      ]
          |    }
          |  ]
          |}""".stripMargin
    val discDoc = must(OpenRpc.read(discrepantRaw)).document.get

    val linkRaw =
      """{
          |  "openrpc": "1.3.2",
          |  "info": {"title": "Link", "version": "1"},
          |  "methods": [{"name": "a", "params": [], "links": [{"method": "a"}]}]
          |}""".stripMargin
    val linkDoc = must(OpenRpc.read(linkRaw)).document.get

    val artifactRaw =
      """{
          |  "openrpc": "1.3.2",
          |  "info": {"title": "Art", "version": "1"},
          |  "methods": [],
          |  "components": {"examples": {"Ext": {"name": "e", "externalValue": "https://example.test/ex.json"}}}
          |}""".stripMargin
    val artDoc = must(OpenRpc.read(artifactRaw)).document.get

    val semRaw =
      "{\"openrpc\":\"1.3.2\",\"info\":{\"title\":\"\uD83D\uDE80\",\"version\":\"1\"},\"methods\":[" +
        "{\"name\":\"dup\",\"params\":[],\"errors\":[{\"code\":1000,\"message\":\"a\"},{\"code\":1e3,\"message\":\"b\"}]}," +
        "{\"name\":\"dup\",\"params\":[],\"links\":[{\"name\":\"bad\",\"method\":\"ghost\"}]}" +
        "]}"
    val semRead = must(OpenRpc.read(semRaw, Some("sem.json")))
    val semDoc = semRead.document.get

    profileJourney = Some(
      ProfileJourneyResult(
        discrepantSpec = OpenRpc.validateClosed(discDoc, profile = ValidationProfile.Specification),
        discrepantCompat =
          OpenRpc.validateClosed(discDoc, profile = ValidationProfile.MetaschemaCompatibility),
        linkNameCompat =
          OpenRpc.validateClosed(linkDoc, profile = ValidationProfile.MetaschemaCompatibility),
        artifactSpec = OpenRpc.validateClosed(artDoc, profile = ValidationProfile.Specification),
        artifactCompat =
          OpenRpc.validateClosed(artDoc, profile = ValidationProfile.MetaschemaCompatibility),
        semanticSpec = OpenRpc.validateClosed(
          semDoc,
          profile = ValidationProfile.Specification,
          sourceMap = Some(semRead.cst.sourceMap)
        ),
        semanticCompat = OpenRpc.validateClosed(
          semDoc,
          profile = ValidationProfile.MetaschemaCompatibility,
          sourceMap = Some(semRead.cst.sourceMap)
        ),
        semanticRaw = semRaw,
        semanticSourceMap = semRead.cst.sourceMap
      )
    )
  }

  Then(
    "only the frozen three discrepancies downgrade to Warning under MetaschemaCompatibility while Link.name and duplicate errors stay Error"
  ) { () =>
    val j = profileJourney.get
    assert(
      j.discrepantSpec.report.normative == Coverage.Failed && j.discrepantSpec.document.isEmpty
    )
    assert(
      j.discrepantCompat.report.normative == Coverage.Passed && j.discrepantCompat.document.isDefined
    )
    assert(
      j.discrepantCompat.report.findings
        .filter(_.discrepancy.isDefined)
        .forall(_.severity == Severity.Warning)
    )
    assert(
      j.linkNameCompat.report.normative == Coverage.Failed && j.linkNameCompat.document.isEmpty
    )
  }

  And(
    "an artifact-only disagreement yields a ValidatedDocument under Specification but none under MetaschemaCompatibility"
  ) { () =>
    val j = profileJourney.get
    assert(j.artifactSpec.report.artifact == Coverage.Failed && j.artifactSpec.document.isDefined)
    assert(j.artifactCompat.report.artifact == Coverage.Failed && j.artifactCompat.document.isEmpty)
  }

  And(
    "semantic errors with non-BMP UTF-16 prefixes report exact spans and block ValidatedDocument under both profiles"
  ) { () =>
    val j = profileJourney.get
    assert(j.semanticSpec.document.isEmpty && j.semanticCompat.document.isEmpty)
    val ghost =
      j.semanticSpec.report.findings.find(_.diagnostic.code == DiagnosticCode.UnknownMethod).get
    val span = ghost.location.span.get
    assert(j.semanticRaw.substring(span.start, span.end) == "\"ghost\"")
    val pos = j.semanticSourceMap.positionOf(span.start)
    assert(pos.line == 1 && pos.column == span.start + 1)
  }
end OpenRpcSteps
