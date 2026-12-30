package moonrockz.lander.openrpc

import kyo.{Chunk, Result, Structure}
import kyo.test.*
import moonrockz.lander.testkit.must

class OpenRpcUnitTest extends Test[Any]:

  private def err[E, A](r: Result[E, A]): E =
    r match
      case Result.Failure(e) => e
      case other => sys.error(s"Expected failure, got: $other")

  "R161 JsonNumber exact precision, zero-mantissa DoS safety, and comparison" in {
    val big1 = must(JsonNumber.parse("9007199254740993"))
    val big2 = must(JsonNumber.parse("9007199254740992"))
    assert(big1.token == "9007199254740993")
    assert(!big1.numericEqual(big2))
    assert(big1.numericCompare(big2) > 0)

    val frac = must(JsonNumber.parse("0.10000000000000000001"))
    val frac2 = must(JsonNumber.parse("0.1"))
    assert(frac.token == "0.10000000000000000001")
    assert(frac.numericCompare(frac2) > 0)

    val huge = must(JsonNumber.parse("1e400"))
    val tiny = must(JsonNumber.parse("1e-400"))
    assert(huge.isPositive && huge.isInteger)
    assert(tiny.isPositive && !tiny.isInteger)
    assert(huge.numericCompare(tiny) > 0)

    // Zero mantissas short-circuit before exponent parsing (DoS safe)
    val negZero = must(JsonNumber.parse("-0.00"))
    val hugeZero = must(JsonNumber.parse("0e99999999999999999999"))
    val plusZero = must(JsonNumber.parse("0.000e+99999999999999999999"))
    assert(negZero.token == "-0.00")
    assert(negZero.isZero && negZero.isInteger && !negZero.isPositive && !negZero.isNegative)
    assert(negZero.numericEqual(hugeZero) && hugeZero.numericEqual(plusZero))
    assert(negZero != hugeZero) // exact token equality

    val oneA = must(JsonNumber.parse("1"))
    val oneB = must(JsonNumber.parse("1.0"))
    val oneC = must(JsonNumber.parse("1e0"))
    val oneD = must(JsonNumber.parse("1.00e+0"))
    assert(oneA.numericEqual(oneB) && oneB.numericEqual(oneC) && oneC.numericEqual(oneD))
    assert(oneA.isInteger && oneB.isInteger && oneC.isInteger)
    assert(oneA != oneB) // token equality

    // Invalid numbers & maxNumberLength
    Vector("", "01", "+1", ".5", "1.", "1e", "1e+", "NaN", "Infinity", null).foreach { bad =>
      assert(err(JsonNumber.parse(bad)).code == DiagnosticCode.InvalidNumber)
    }
    val tooLong = err(JsonNumber.parse("1" + "0" * 20, JsonLimits(maxNumberLength = 10)))
    assert(tooLong.code == DiagnosticCode.LimitExceeded)
  }

  "R161 checked domain identifiers and duplicate-free JsonValue.Obj" in {
    assert(must(DocumentVersion.parse("1.3.2")).isLegacy132)
    assert(must(DocumentVersion.parse("1.4.0")).is14x)
    assert(must(DocumentVersion.parse("1.4.12")).is14x)
    Vector("", "1.2.6", "2.0.0", "1.4.01", "1.4.", "1.4.a", null).foreach { bad =>
      assert(err(DocumentVersion.parse(bad)).code == DiagnosticCode.UnsupportedVersion)
    }

    assert(err(MethodName.parse("")).code == DiagnosticCode.InvalidValue)
    assert(err(ExtensionName.parse("vendor-data")).code == DiagnosticCode.InvalidValue)
    assert(must(ExtensionName.parse("x-vendor")).value == "x-vendor")

    assert(must(ComponentKey.parse("User.v1_a-b")).isConforming)
    assert(err(ComponentKey.parse("bad key")).code == DiagnosticCode.InvalidValue)
    val wireBad = ComponentKey.fromWire("bad key")
    assert(!wireBad.isConforming && wireBad.value == "bad key")

    val ec1 = must(ErrorCode.parse("1000"))
    val ec2 = must(ErrorCode.parse("1e3"))
    assert(ec1 == ec2 && ec1.hashCode == ec2.hashCode)
    assert(ec1.number.token == "1000" && ec2.number.token == "1e3")
    assert(err(ErrorCode.parse("1.5")).code == DiagnosticCode.InvalidValue)

    assert(
      err(
        JsonValue.obj("a" -> JsonValue.Null, "a" -> JsonValue.Bool(true))
      ).code == DiagnosticCode.DuplicateKey
    )
    assert(err(JsonValue.obj((null: String) -> JsonValue.Null)).code == DiagnosticCode.InvalidValue)
  }

  "R162 CST exact reproduction, duplicate decoded keys, ownership-checked replaceValue, and limits" in {
    val raw = "{\r\n  \"\\u006eame\" : 1.00,\r\n  \"name\" : 2\r\n}"
    val cst = must(ExactJson.parse(raw, Some("dup.json")))
    assert(cst.reproduce == raw)
    val dupErr = err(cst.lower())
    assert(dupErr.code == DiagnosticCode.DuplicateKey)
    assert(dupErr.relatedSpans.length == 2)
    assert(dupErr.relatedSpans(0) != dupErr.relatedSpans(1))

    val editable =
      "{\r\n  \"openrpc\": \"1.4.0\",\r\n  \"x-note\": 1.00,\r\n  \"info\": {\"title\": \"T\", \"version\": \"1\"},\r\n  \"methods\": []\r\n}"
    val r1 = must(OpenRpc.read(editable, Some("edit.json")))
    assert(r1.isSuccess)
    val noteLoc = r1.cst.sourceMap.first(Vector("x-note")).get
    val r2 = must(OpenRpc.replaceValue(r1.cst, noteLoc.nodeId, JsonValue.Str("updated")))
    assert(r2.isSuccess)
    assert(r2.cst.reproduce.contains("\"x-note\": \"updated\""))
    assert(r2.cst.reproduce.contains("\r\n"))

    // Stale NodeId from r1.cst must be rejected on r2.cst
    assert(
      err(
        OpenRpc.replaceValue(r2.cst, noteLoc.nodeId, JsonValue.Null)
      ).code == DiagnosticCode.StaleNode
    )

    // Overflow-safe maxSource enforcement on replaceValue
    val tinyLimit = JsonLimits(maxSource = editable.length + 2)
    assert(
      err(
        r1.cst.replaceValue(noteLoc.nodeId, JsonValue.Str("a" * 50), limits = tinyLimit)
      ).code == DiagnosticCode.LimitExceeded
    )

    // Deep nesting bounded by maxDepth without stack overflow
    val deep = "[" * 300 + "]" * 300
    assert(
      err(
        ExactJson.parse(deep, limits = JsonLimits(maxDepth = 64))
      ).code == DiagnosticCode.LimitExceeded
    )
    val validDeep = "[" * 200 + "]" * 200
    assert(must(ExactJson.parse(validDeep, limits = JsonLimits(maxDepth = 256))).lower().isSuccess)

    // Non-JSON syntax failures
    assert(err(ExactJson.parse("/* comment */ {}")).code == DiagnosticCode.SyntaxError)
    assert(err(ExactJson.parse("{\"a\":1,}")).code == DiagnosticCode.SyntaxError)
    assert(err(ExactJson.parse("{}{}")).code == DiagnosticCode.SyntaxError)
  }

  "R164 bounded fallible iterative Kyo Structure.Value interop" in {
    val obj = must(
      JsonValue.obj(
        "int" -> JsonValue.Num(must(JsonNumber.parse("42"))),
        "big" -> JsonValue.Num(must(JsonNumber.parse("9007199254740993"))),
        "dec" -> JsonValue.Num(must(JsonNumber.parse("0.10000000000000000001"))),
        "precise38" -> JsonValue.Num(
          must(JsonNumber.parse("0.10000000000000000000000000000000000001"))
        ),
        "arr" -> JsonValue.Arr(Vector(JsonValue.Null, JsonValue.Bool(true), JsonValue.Str("hi")))
      )
    )
    val sv = must(obj.toStructureValue())
    val back = must(JsonValue.fromStructureValue(sv))
    assert(must(obj.deepEquals(back, numeric = true)))
    // >34-digit decimal MUST NOT silently round via DECIMAL128
    val p38 = must(JsonNumber.parse("0.10000000000000000000000000000000000001"))
    assert(must(p38.toBigDecimal()).toString == "0.10000000000000000000000000000000000001")

    // Out-of-range exponent fails cleanly instead of OOM / ArithmeticException
    val huge = JsonValue.Num(must(JsonNumber.parse("1e99999999999999999999")))
    assert(err(huge.toStructureValue()).code == DiagnosticCode.LimitExceeded)

    // Non-finite Double fails cleanly
    assert(
      err(
        JsonValue.fromStructureValue(Structure.Value.Decimal(Double.NaN))
      ).code == DiagnosticCode.InvalidNumber
    )
    assert(
      err(
        JsonValue.fromStructureValue(Structure.Value.Decimal(Double.PositiveInfinity))
      ).code == DiagnosticCode.InvalidNumber
    )

    // Null string, non-string MapEntries key, duplicate MapEntries key, and non-JSON variants fail cleanly
    assert(
      err(
        JsonValue.fromStructureValue(Structure.Value.Str(null))
      ).code == DiagnosticCode.InvalidValue
    )
    val badMapKey =
      Structure.Value.MapEntries(Chunk(Structure.Value.Integer(1L) -> Structure.Value.Null))
    assert(err(JsonValue.fromStructureValue(badMapKey)).code == DiagnosticCode.InvalidValue)
    val dupMapKey = Structure.Value.MapEntries(
      Chunk(
        Structure.Value.Str("k") -> Structure.Value.Null,
        Structure.Value.Str("k") -> Structure.Value.Bool(false)
      )
    )
    assert(err(JsonValue.fromStructureValue(dupMapKey)).code == DiagnosticCode.DuplicateKey)
    assert(
      err(
        JsonValue.fromStructureValue(Structure.Value.Duration(java.time.Duration.ZERO))
      ).code == DiagnosticCode.InvalidValue
    )
  }

  "R165 draft-07 keywords, 4-URI dialect check, $ref sibling short-circuit, and ECMA-262 regexes" in {
    // Valid patterns (including [\b-\t], \cA control escapes, and huge upper bounds without BigInt DoS)
    Vector(
      "^[a-z0-9_]+$",
      "(?:foo|bar)+",
      "(?<id>[A-Z]{1,3})",
      "\\p{Letter}",
      "[a-z\\-0-9]",
      "[\\b-\\t]",
      "[\\cA-\\cZ]",
      "a{1,99999999999999999999}"
    ).foreach { p =>
      assert(SchemaDoc.validateEcma262Pattern(p).isSuccess, s"Expected valid pattern: $p")
    }
    // Invalid patterns (including digit-leading named groups and quantified lookbehind/lookahead assertions)
    Vector(
      "[a-z",
      "(abc",
      "a)",
      "*abc",
      "[z-a]",
      "a{5,2}",
      "\\xZZ",
      "(?P<bad>x)",
      "(?<1bad>x)",
      "(?<=a)+",
      "(?=a)*",
      "\\c1",
      "(?<x>a)(?<x>b)"
    ).foreach { p =>
      assert(SchemaDoc.validateEcma262Pattern(p).isFailure, s"Expected invalid pattern: $p")
    }

    // Duplicate named capture rejected through OpenRpc.validateSchema as well
    val dupCaptureSchema = SchemaDoc.ObjectSchema(
      must(JsonValue.obj("pattern" -> JsonValue.Str("(?<x>a)(?<x>b)")))
    )
    assert(OpenRpc.validateSchema(dupCaptureSchema).schemas == Coverage.Failed)

    // All 4 draft-07 $schema URIs pass
    SchemaDoc.Draft07Uris.foreach { uri =>
      val s = SchemaDoc.ObjectSchema(
        must(JsonValue.obj("$schema" -> JsonValue.Str(uri), "type" -> JsonValue.Str("string")))
      )
      val rep = OpenRpc.validateSchema(s)
      assert(
        rep.schemas == Coverage.Passed && rep.references == Coverage.Passed,
        s"Failed for dialect $uri: $rep"
      )
    }

    // Foreign dialect -> Incomplete + UnsupportedDialect
    val s2020 = SchemaDoc.ObjectSchema(
      must(
        JsonValue.obj(
          "$schema" -> JsonValue.Str("https://json-schema.org/draft/2020-12/schema"),
          "type" -> JsonValue.Str("string")
        )
      )
    )
    val rep2020 = OpenRpc.validateSchema(s2020)
    assert(rep2020.schemas == Coverage.Incomplete)
    assert(rep2020.diagnostics.exists(_.code == DiagnosticCode.UnsupportedDialect))

    // Draft-07 `$ref` short-circuits invalid sibling keywords while preserving raw JSON
    val target = must(JsonValue.obj("type" -> JsonValue.Str("integer")))
    val targetUri = must(UriReference.parse("https://example.test/target.json"))
    val resSet = must(ResourceSet.create(Vector(must(Resource.schema(targetUri, target)))))
    val withSibling = SchemaDoc.ObjectSchema(
      must(
        JsonValue.obj(
          "$ref" -> JsonValue.Str("https://example.test/target.json"),
          "multipleOf" -> JsonValue.Num(must(JsonNumber.parse("0"))), // ignored in draft-07!
          "pattern" -> JsonValue.Str("[unclosed") // ignored in draft-07!
        )
      )
    )
    val repSib = OpenRpc.validateSchema(withSibling, resources = resSet)
    assert(repSib.schemas == Coverage.Passed && repSib.references == Coverage.Passed)
    assert(withSibling.toJson.get("multipleOf").isDefined)

    // Mathematical uniqueness in `enum` (`1` == `1.0`) and exact `multipleOf > 0`
    val badEnum = SchemaDoc.ObjectSchema(
      must(
        JsonValue.obj(
          "enum" -> JsonValue.Arr(
            Vector(
              JsonValue.Num(must(JsonNumber.parse("1"))),
              JsonValue.Num(must(JsonNumber.parse("1.0")))
            )
          )
        )
      )
    )
    assert(OpenRpc.validateSchema(badEnum).schemas == Coverage.Failed)

    val tinyMultipleOf = SchemaDoc.ObjectSchema(
      must(JsonValue.obj("multipleOf" -> JsonValue.Num(must(JsonNumber.parse("1e-400")))))
    )
    assert(OpenRpc.validateSchema(tinyMultipleOf).schemas == Coverage.Passed)

    val negZeroMultipleOf = SchemaDoc.ObjectSchema(
      must(JsonValue.obj("multipleOf" -> JsonValue.Num(must(JsonNumber.parse("-0.0")))))
    )
    assert(OpenRpc.validateSchema(negZeroMultipleOf).schemas == Coverage.Failed)
  }

  "R166 single-pass UTF-8 fragment percent-decoding, plain-name $id, and RFC 3986 resolution" in {
    val u1 = must(UriReference.parse("#/a%2Fb"))
    assert(
      must(u1.decodeFragment()) == ReferenceFragment.PointerFragment(
        must(JsonPointer.fromTokens(Vector("a", "b")))
      )
    )

    val u2 = must(UriReference.parse("#/a%252Fb"))
    assert(
      must(u2.decodeFragment()) == ReferenceFragment.PointerFragment(
        must(JsonPointer.fromTokens(Vector("a%2Fb")))
      )
    )

    val u3 = must(UriReference.parse("#/a~1b"))
    assert(
      must(u3.decodeFragment()) == ReferenceFragment.PointerFragment(
        must(JsonPointer.fromTokens(Vector("a/b")))
      )
    )

    val uAnchor = must(UriReference.parse("#my_Anchor-1"))
    assert(must(uAnchor.decodeFragment()) == ReferenceFragment.IdentifierFragment("my_Anchor-1"))

    // Bad percent encoding or invalid UTF-8 fails
    assert(err(UriReference.parse("#/bad%ZZ")).code == DiagnosticCode.InvalidReference)
    val badUtf8 = must(UriReference.parse("#/%FF"))
    assert(err(badUtf8.decodeFragment()).code == DiagnosticCode.InvalidReference)

    // RFC 3986 §5.2 relative resolution with dot-segment removal
    val base = must(UriReference.parse("https://example.test/a/b/c/spec.json"))
    val rel = must(UriReference.parse("../shared/types.json#/components/schemas/Item"))
    assert(
      base.resolve(rel).raw == "https://example.test/a/b/shared/types.json#/components/schemas/Item"
    )
  }

  "R160 R167 finding limit truncation preserves Failed facets and marks truncated non-failed facets Incomplete" in {
    val raw =
      """{
        |  "openrpc": "1.3.2",
        |  "info": {"title": "T", "version": "1", "extraA": 1, "extraB": 2, "extraC": 3},
        |  "servers": [{"url": "https://s.example"}],
        |  "methods": [
        |    {"name": "dup", "params": []},
        |    {"name": "dup", "params": []}
        |  ]
        |}""".stripMargin
    val read = must(OpenRpc.read(raw))
    val doc = read.document.get
    val report = OpenRpc.validate(doc, limits = JsonLimits(maxFindings = 1))
    // Normative failed before truncation (duplicate method + missing server.name) and MUST stay Failed
    assert(report.normative == Coverage.Failed)
    assert(report.findings.exists(_.diagnostic.code == DiagnosticCode.LimitExceeded))

    // Pretty write with huge indent respects maxSource without OOM
    val smallObj = must(JsonValue.obj("a" -> JsonValue.Arr(Vector(JsonValue.Null))))
    assert(
      err(
        ExactJson.write(smallObj, WriteFormat.Pretty(10_000_000), JsonLimits(maxSource = 100))
      ).code ==
        DiagnosticCode.LimitExceeded
    )

    // 2-hop cycle (0 -> 1 -> 0) at maxDepth = 2 reports ReferenceCycle, not LimitExceeded
    val selfCycleRaw =
      """{"openrpc":"1.4.0","info":{"title":"Self","version":"1"},"methods":[{"$ref":"#/methods/1"},{"$ref":"#/methods/0"}]}"""
    val selfCycleRep = OpenRpc.validate(
      must(OpenRpc.read(selfCycleRaw)).document.get,
      limits = JsonLimits(maxDepth = 2)
    )
    assert(selfCycleRep.references == Coverage.Failed)
    assert(selfCycleRep.findings.exists(_.diagnostic.code == DiagnosticCode.ReferenceCycle))

    // OpenRpc.validateSchema with non-empty path preserves embedded `$id` scopes & separates schema vs ref Incomplete
    val extSchemaJson = must(
      ExactJson
        .parse(
          """{"$id":"https://example.test/s.json","definitions":{"Id":{"type":"string"}},"properties":{"id":{"$ref":"#/definitions/Id"}}}"""
        )
        .flatMap(_.lower())
    )
    val extRep = OpenRpc.validateSchema(
      must(SchemaDoc.fromJson(extSchemaJson)),
      path = Vector("methods", "0", "x-ext")
    )
    assert(extRep.schemas == Coverage.Passed && extRep.references == Coverage.Passed)

    val missingExtSchema = SchemaDoc.ObjectSchema(
      must(JsonValue.obj("$ref" -> JsonValue.Str("https://example.test/missing.json")))
    )
    val missingRep = OpenRpc.validateSchema(missingExtSchema, path = Vector("x-ext"))
    assert(missingRep.schemas == Coverage.Passed && missingRep.references == Coverage.Incomplete)
    assert(missingRep.diagnostics.head.path == Vector("x-ext", "$ref"))

    // Unbound nested relative `$id` without document base reports MissingBaseUri (never silently falls back to root)
    val unboundRelRaw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "RelId", "version": "1"},
        |  "methods": [],
        |  "components": {
        |    "schemas": {
        |      "Outer": {
        |        "$id": "sub/a.json",
        |        "properties": {
        |          "inner": {
        |            "$id": "b.json",
        |            "properties": {"x": {"$ref": "#/components/schemas/Outer"}}
        |          }
        |        }
        |      }
        |    }
        |  }
        |}""".stripMargin
    val unboundRep = OpenRpc.validate(must(OpenRpc.read(unboundRelRaw)).document.get)
    assert(unboundRep.references == Coverage.Incomplete)
    assert(unboundRep.findings.exists(_.diagnostic.code == DiagnosticCode.MissingBaseUri))

    // Standalone OpenRpc.validateSchema enforces maxFindings while preserving Failed coverage
    val manyBadReq = SchemaDoc.ObjectSchema(
      must(
        JsonValue.obj(
          "required" -> JsonValue.Arr(
            Vector(
              JsonValue.Num(JsonNumber.fromLong(1)),
              JsonValue.Num(JsonNumber.fromLong(2)),
              JsonValue.Num(JsonNumber.fromLong(3))
            )
          )
        )
      )
    )
    val cappedSchemaRep = OpenRpc.validateSchema(manyBadReq, limits = JsonLimits(maxFindings = 1))
    assert(cappedSchemaRep.schemas == Coverage.Failed)
    assert(cappedSchemaRep.diagnostics.count(_.code == DiagnosticCode.WrongType) == 1)
    assert(cappedSchemaRep.diagnostics.exists(_.code == DiagnosticCode.LimitExceeded))

    // Immutable AST updates keep typed fields and serialized JSON strictly synchronized
    val origDoc = must(
      OpenRpc.read(
        """{"openrpc":"1.4.0","info":{"title":"Old","version":"1"},"methods":[],"x-keep":true}"""
      )
    ).document.get
    val updatedDoc = origDoc
      .withInfo(origDoc.info.withTitle("New title").withVersion("2"))
      .withMethods(
        Vector(InlineOrRef.Inline(Method.create(must(MethodName.parse("ping")), Vector.empty)))
      )
    val emitted = must(OpenRpc.write(updatedDoc, WriteFormat.Canonical))
    val reparsed = must(OpenRpc.read(emitted)).document.get
    assert(reparsed.info.title == "New title" && reparsed.info.version == "2")
    assert(reparsed.methods.length == 1)
    assert(reparsed.extensions.get("x-keep").contains(JsonValue.Bool(true)))
  }
end OpenRpcUnitTest
