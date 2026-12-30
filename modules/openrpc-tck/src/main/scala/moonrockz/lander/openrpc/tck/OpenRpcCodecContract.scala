package moonrockz.lander.openrpc.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.openrpc.*
import moonrockz.lander.testkit.must

/** Black-box codec, exact-number, CST editing, presence preservation, and canonical writer
  * conformance contract (`R160`–`R164`).
  */
abstract class OpenRpcCodecContract extends Test[Any]:
  def driver: OpenRpcDriver = OpenRpcDriver.Default

  protected def err[E, A](r: Result[E, A]): E =
    r match
      case Result.Failure(e) => e
      case other => sys.error(s"Expected failure, got: $other")

  "R160 R161 supported versions preserve info.version and exact numbers survive round-trip" in {
    Vector("1.3.2", "1.4.0", "1.4.12").foreach { specVer =>
      val raw =
        s"""{
           |  "openrpc": "$specVer",
           |  "info": {"title": "Calc", "version": "2026-10-21"},
           |  "methods": [
           |    {
           |      "name": "ping",
           |      "params": [],
           |      "errors": [
           |        {"code": 9007199254740993, "message": "big", "data": {"f": 0.10000000000000000001, "z": -0.00, "e": 1e400}}
           |      ],
           |      "x-meta": {"hugeZero": 0e99999999999999999999}
           |    }
           |  ]
           |}""".stripMargin
      val res = must(driver.read(raw, Some(s"v-$specVer.json")))
      assert(res.isSuccess)
      val doc = res.document.get
      assert(doc.openrpc.value == specVer)
      assert(doc.info.version == "2026-10-21")
      val emitted = must(driver.write(doc, WriteFormat.Canonical))
      assert(emitted.contains("9007199254740993"))
      assert(emitted.contains("0.10000000000000000001"))
      assert(emitted.contains("-0.00"))
      assert(emitted.contains("1e400"))
      assert(emitted.contains("0e99999999999999999999"))
      val reread = must(driver.read(emitted))
      assert(reread.isSuccess)
      assert(must(reread.document.get.toJson.deepEquals(doc.toJson, numeric = false)))
      assert(must(driver.write(reread.document.get, WriteFormat.Canonical)) == emitted)
    }

    Vector("2.0.0", "1.2.6", "1.4.01").foreach { badVer =>
      val raw = s"""{"openrpc":"$badVer","info":{"title":"T","version":"1"},"methods":[]}"""
      val res = must(driver.read(raw))
      assert(res.cst.reproduce == raw)
      assert(res.document.isEmpty)
      assert(res.diagnostics.exists(_.code == DiagnosticCode.UnsupportedVersion))
    }
  }

  "R162 CST reproduces exact text, reports duplicate decoded keys with both spans, and guards replaceValue" in {
    val dupRaw =
      "{\r\n  \"openrpc\": \"1.4.0\",\r\n  \"\\u0069nfo\": {\"title\": \"A\", \"version\": \"1\"},\r\n  \"info\": {\"title\": \"B\", \"version\": \"1\"},\r\n  \"methods\": []\r\n}"
    val dupRead = must(driver.read(dupRaw, Some("dup.json")))
    assert(dupRead.cst.reproduce == dupRaw)
    assert(dupRead.document.isEmpty)
    val dupDiag = dupRead.diagnostics.head
    assert(dupDiag.code == DiagnosticCode.DuplicateKey && dupDiag.relatedSpans.length == 2)

    val src =
      "{\r\n  \"openrpc\": \"1.4.0\",\r\n  \"info\": {\"title\": \"T\", \"version\": \"1\"},\r\n  \"methods\": [],\r\n  \"x-rev\": 1.00\r\n}"
    val r1 = must(driver.read(src, Some("src.json")))
    assert(r1.isSuccess)
    val revNode = r1.cst.sourceMap.first(Vector("x-rev")).get.nodeId
    val r2 =
      must(driver.replaceValue(r1.cst, revNode, JsonValue.Num(must(JsonNumber.parse("2.00")))))
    assert(r2.isSuccess)
    assert(r2.cst.reproduce == src.replace("1.00", "2.00"))
    assert(
      err(driver.replaceValue(r2.cst, revNode, JsonValue.Null)).code == DiagnosticCode.StaleNode
    )
  }

  "R163 complete AST presence preservation, mutual exclusion, components $ref rejection, and UTF-16 sorting" in {
    val raw =
      """{
        |  "openrpc": "1.3.2",
        |  "info": {
        |    "title": "Full",
        |    "version": "1.0",
        |    "contact": {"name": "Team", "email": "t@example.test", "url": "https://example.test"},
        |    "license": {"name": "Apache-2.0", "url": "https://apache.org/licenses/LICENSE-2.0"}
        |  },
        |  "externalDocs": {"url": "https://docs.example.test", "description": "Docs"},
        |  "servers": [{
        |    "name": "main",
        |    "url": "https://{env}.example.test",
        |    "variables": {"env": {"default": "prod", "enum": ["prod", "stage"]}}
        |  }],
        |  "methods": [
        |    {
        |      "name": "notify",
        |      "deprecated": false,
        |      "params": [],
        |      "tags": []
        |    },
        |    {
        |      "name": "nullResult",
        |      "params": [{"name": "a", "required": false, "schema": {"type": "string"}}],
        |      "result": {"name": "nothing", "schema": {"type": "null"}},
        |      "examples": [{"name": "ex1", "params": [{"name": "p1", "value": "x"}], "result": {"name": "r1", "value": null}}],
        |      "links": [{"name": "next", "method": "notify", "params": {"k": 1}}]
        |    }
        |  ],
        |  "components": {
        |    "contentDescriptors": {"CD": {"name": "cd", "schema": true}},
        |    "schemas": {"S": {"type": "integer"}},
        |    "examples": {"E": {"name": "e", "value": 1}},
        |    "links": {"L": {"name": "l", "method": "notify"}},
        |    "errors": {"Err": {"code": -32000, "message": "oops"}},
        |    "examplePairingObjects": {"P": {"name": "p", "params": []}},
        |    "tags": {"T": {"name": "tag"}}
        |  }
        |}""".stripMargin
    val doc = must(driver.read(raw)).document.get
    val m0 = doc.methods(0) match
      case InlineOrRef.Inline(m) => m
      case _ => sys.error("Expected inline method")
    val m1 = doc.methods(1) match
      case InlineOrRef.Inline(m) => m
      case _ => sys.error("Expected inline method")
    assert(m0.deprecated.contains(false))
    assert(m0.tags.contains(Vector.empty))
    assert(m0.result.isEmpty)
    assert(m1.result.isDefined)
    assert(m1.deprecated.isEmpty)

    val canonical = must(driver.write(doc, WriteFormat.Canonical))
    val pretty = must(driver.write(doc, WriteFormat.Pretty(2)))
    assert(canonical.indexOf("\"components\"") < canonical.indexOf("\"externalDocs\""))
    assert(canonical.indexOf("\"externalDocs\"") < canonical.indexOf("\"info\""))
    assert(pretty.contains("\n  \"info\": {"))

    // Mutually exclusive Example value + externalValue rejected
    val badEx =
      """{"openrpc":"1.3.2","info":{"title":"T","version":"1"},"methods":[],"components":{"examples":{"E":{"name":"e","value":1,"externalValue":"https://e.test"}}}}"""
    assert(must(driver.read(badEx)).diagnostics.exists(_.code == DiagnosticCode.WrongType))

    // `$ref` inside components table rejected
    val badCompRef =
      """{"openrpc":"1.4.0","info":{"title":"T","version":"1"},"methods":[],"components":{"errors":{"E":{"$ref":"#/components/errors/Other"}}}}"""
    assert(must(driver.read(badCompRef)).diagnostics.exists(_.code == DiagnosticCode.WrongType))

    // Unpaired UTF-16 surrogate rejected on write
    val badDoc = Document.create(
      openrpc = DocumentVersion.V1_4_0,
      info = Info.create("bad-\uD800-title", "1.0"),
      methods = Vector.empty
    )
    assert(err(driver.write(badDoc)).code == DiagnosticCode.InvalidValue)
  }

  "R163 ReferenceObject siblings survive read -> write and remain visible to Artifact validation" in {
    val raw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "RefSib", "version": "1"},
        |  "methods": [{"name": "m", "params": [{"$ref": "#/components/contentDescriptors/A", "x-keep": 1}]}],
        |  "components": {"contentDescriptors": {"A": {"name": "a", "schema": {"type": "string"}}}}
        |}""".stripMargin
    val doc = must(driver.read(raw)).document.get
    val written = must(driver.write(doc))
    assert(written.contains("\"x-keep\":1"))
    val report = driver.validate(doc)
    assert(report.references == Coverage.Passed)
    assert(report.artifact == Coverage.Failed)
  }

  "R164 bounded fallible Kyo Structure.Value interop round-trips JSON and rejects non-JSON inputs" in {
    val exactObj = must(
      JsonValue.obj(
        "n" -> JsonValue.Num(must(JsonNumber.parse("0.10000000000000000000000000000000000001"))),
        "k" -> JsonValue.Str("v")
      )
    )
    val sv = must(exactObj.toStructureValue())
    val back = must(JsonValue.fromStructureValue(sv))
    assert(must(exactObj.deepEquals(back, numeric = true)))
    assert(
      err(
        JsonValue.fromStructureValue(kyo.Structure.Value.Decimal(Double.NaN))
      ).code == DiagnosticCode.InvalidNumber
    )
    assert(
      err(
        JsonValue.Num(must(JsonNumber.parse("1e99999999999999999999"))).toStructureValue()
      ).code ==
        DiagnosticCode.LimitExceeded
    )
  }
end OpenRpcCodecContract
