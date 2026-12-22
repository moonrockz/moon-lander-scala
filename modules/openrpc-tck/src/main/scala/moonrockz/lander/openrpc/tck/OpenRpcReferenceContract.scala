package moonrockz.lander.openrpc.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.openrpc.*

/** Black-box zero-I/O RFC 3986, RFC 6901, plain-name `$id`, recursive schema, and literal-data
  * isolation conformance contract (`R164`–`R166`).
  */
abstract class OpenRpcReferenceContract extends Test[Any]:
  def driver: OpenRpcDriver = OpenRpcDriver.Default

  protected def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  "R166 escaped RFC 6901 pointers, nested $id scopes with internal definitions, plain-name anchors, and recursive schemas resolve cleanly" in {
    val raw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Graph", "version": "1"},
        |  "methods": [
        |    {
        |      "name": "walk",
        |      "params": [
        |        {"$ref": "#/components/contentDescriptors/a~1b~0c"}
        |      ],
        |      "result": {
        |        "name": "node",
        |        "schema": {
        |          "allOf": [
        |            {"$ref": "https://example.test/schemas/outer.json#outerAnchor"},
        |            {"$ref": "https://example.test/schemas/outer.json#/definitions/Inner"},
        |            {"$ref": "#localAnchor"}
        |          ]
        |        }
        |      }
        |    }
        |  ],
        |  "components": {
        |    "contentDescriptors": {
        |      "a/b~c": {"name": "start", "schema": {"$ref": "#/components/schemas/Node"}}
        |    },
        |    "schemas": {
        |      "LocalAnchor": {
        |        "$id": "#localAnchor",
        |        "type": "object"
        |      },
        |      "Outer": {
        |        "$id": "https://example.test/schemas/outer.json#outerAnchor",
        |        "type": "object",
        |        "definitions": {
        |          "Inner": {"type": "string"}
        |        },
        |        "properties": {
        |          "self": {"$ref": "#"},
        |          "inner": {"$ref": "#/definitions/Inner"}
        |        }
        |      },
        |      "Node": {
        |        "type": "object",
        |        "properties": {
        |          "value": {"type": "string"},
        |          "next": {"$ref": "#/components/schemas/Node"}
        |        }
        |      }
        |    }
        |  }
        |}""".stripMargin
    val read = ok(driver.read(raw, Some("graph.json")))
    val base = ok(UriReference.parse("https://example.test/api/graph.json"))
    val closed = driver.validateClosed(
      read.document.get,
      base = Some(base),
      sourceMap = Some(read.cst.sourceMap)
    )
    assert(closed.report.references == Coverage.Passed, s"Findings: ${closed.report.findings}")
    assert(closed.report.schemas == Coverage.Passed)
    assert(closed.document.isDefined)

    // Relative external ref without base URI reports MissingBaseUri + Incomplete
    val relRaw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Rel", "version": "1"},
        |  "methods": [{"name": "m", "params": [{"name": "p", "schema": {"$ref": "shared.json#/Item"}}]}]
        |}""".stripMargin
    val relRep = driver.validate(ok(driver.read(relRaw)).document.get)
    assert(relRep.references == Coverage.Incomplete)
    assert(relRep.findings.exists(_.diagnostic.code == DiagnosticCode.MissingBaseUri))

    // Malformed RFC 6901 escape fails with InvalidPointer
    assert(JsonPointer.parse("/bad~2escape").isFailure)
  }

  "R166 missing external resource yields identical Incomplete report in validate and validateClosed, then resolves when supplied" in {
    val raw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Ext", "version": "1"},
        |  "methods": [
        |    {
        |      "name": "fetch",
        |      "params": [{"name": "item", "schema": {"$ref": "https://example.test/common.json#/definitions/Item"}}]
        |    }
        |  ]
        |}""".stripMargin
    val doc = ok(driver.read(raw)).document.get

    val openReport = driver.validate(doc)
    val closedMissing = driver.validateClosed(doc)
    assert(openReport == closedMissing.report)
    assert(openReport.references == Coverage.Incomplete)
    assert(openReport.findings.exists(_.diagnostic.code == DiagnosticCode.UnavailableResource))
    assert(closedMissing.document.isEmpty)

    // Supply explicit resource -> zero I/O resolution succeeds
    val extJson =
      ok(ExactJson.parse("""{"definitions":{"Item":{"type":"string"}}}""").flatMap(_.lower()))
    val extUri = ok(UriReference.parse("https://example.test/common.json"))
    val extRes = ok(Resource.schema(extUri, extJson))
    val resSet = ok(ResourceSet.create(Vector(extRes)))

    val closedFound = driver.validateClosed(doc, resources = resSet)
    assert(closedFound.report.references == Coverage.Passed)
    assert(closedFound.document.isDefined)
    assert(closedFound.document.get.resources == Vector(extUri))
  }

  "R166 OpenRPC reference-only cycles and wrong target kinds fail cleanly" in {
    val cycleRaw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Cycle", "version": "1"},
        |  "methods": [{"$ref": "#/methods/1"}, {"$ref": "#/methods/0"}]
        |}""".stripMargin
    val cycleDoc = ok(driver.read(cycleRaw)).document.get
    val cycleReport = driver.validate(cycleDoc)
    assert(cycleReport.references == Coverage.Failed)
    assert(cycleReport.findings.exists(_.diagnostic.code == DiagnosticCode.ReferenceCycle))

    val wrongKindRaw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "WrongKind", "version": "1"},
        |  "methods": [
        |    {"name": "m", "params": [{"$ref": "#/components/tags/NotADescriptor"}]}
        |  ],
        |  "components": {"tags": {"NotADescriptor": {"name": "t"}}}
        |}""".stripMargin
    val wrongDoc = ok(driver.read(wrongKindRaw)).document.get
    val wrongReport = driver.validate(wrongDoc)
    assert(wrongReport.references == Coverage.Failed)
    assert(wrongReport.findings.exists(_.diagnostic.code == DiagnosticCode.WrongType))
  }

  "R164 R165 literal $ref in error data, schema default/examples, and x-* extensions is never resolved; extension schema validates explicitly" in {
    val raw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Iso", "version": "1"},
        |  "methods": [
        |    {
        |      "name": "op",
        |      "params": [
        |        {
        |          "name": "p",
        |          "schema": {
        |            "type": "object",
        |            "default": {"$ref": "https://example.invalid/never-fetched"},
        |            "examples": [{"$ref": "https://example.invalid/also-literal"}],
        |            "properties": {
        |              "default": {"type": "string"},
        |              "examples": {"type": "integer"}
        |            }
        |          }
        |        }
        |      ],
        |      "errors": [
        |        {"code": 100, "message": "err", "data": {"$ref": "https://example.invalid/instance"}}
        |      ],
        |      "x-smithy-error-data": {"type": "object", "properties": {"reason": {"type": "string"}}}
        |    }
        |  ],
        |  "x-vendor": {"$ref": "https://example.invalid/ext"}
        |}""".stripMargin
    val doc = ok(driver.read(raw)).document.get
    val closed = driver.validateClosed(doc)
    assert(closed.report.references == Coverage.Passed, s"Findings: ${closed.report.findings}")
    assert(closed.report.schemas == Coverage.Passed)
    assert(closed.document.isDefined)

    // Explicit validation of extension-held schema
    val m0 = doc.methods.head match
      case InlineOrRef.Inline(m) => m
      case _ => sys.error("Expected inline method")
    val extSchema = ok(SchemaDoc.fromJson(m0.extensions.get("x-smithy-error-data").get))
    val extRep =
      driver.validateSchema(extSchema, path = Vector("methods", "0", "x-smithy-error-data"))
    assert(extRep.schemas == Coverage.Passed && extRep.references == Coverage.Passed)

    // Document.asResource keeps literal data opaque (does not index `$id` inside `x-*` or `error.data`)
    val docUri = ok(UriReference.parse("https://example.test/iso.json"))
    val res = ok(doc.asResource(docUri))
    assert(res.schemaRoots.contains(ok(JsonPointer.parse("/methods/0/params/0/schema"))))
  }
end OpenRpcReferenceContract
