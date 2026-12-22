package moonrockz.lander.openrpc.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.openrpc.*

/** Black-box five-facet validation, profile divergence (`Specification` vs
  * `MetaschemaCompatibility`), exact 1.3.2 vs 1.4.x parity, UTF-16 span accuracy, and closed
  * validation gating conformance contract (`R167`–`R168`).
  */
abstract class OpenRpcValidationContract extends Test[Any]:
  def driver: OpenRpcDriver = OpenRpcDriver.Default

  protected def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  "R167 1.3.2 profile divergence downgrades only the frozen 3 discrepancies and never downgrades Link.name" in {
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
    val doc = ok(driver.read(discrepantRaw)).document.get

    val specClosed = driver.validateClosed(doc, profile = ValidationProfile.Specification)
    assert(specClosed.report.normative == Coverage.Failed)
    assert(specClosed.document.isEmpty)
    val specDiscs = specClosed.report.findings.flatMap(_.discrepancy).toSet
    assert(specDiscs == Discrepancy.CompatibilityDiscrepancies.toSet)
    assert(
      specClosed.report.findings
        .filter(_.discrepancy.isDefined)
        .forall(_.severity == Severity.Error)
    )

    val compatClosed =
      driver.validateClosed(doc, profile = ValidationProfile.MetaschemaCompatibility)
    assert(
      compatClosed.report.normative == Coverage.Passed,
      s"Findings: ${compatClosed.report.findings}"
    )
    assert(compatClosed.report.artifact == Coverage.Passed)
    assert(compatClosed.document.isDefined)
    assert(
      compatClosed.report.findings
        .filter(_.discrepancy.isDefined)
        .forall(_.severity == Severity.Warning)
    )

    // Link.name in 1.3.2 is NOT in Discrepancy -> stays Error in BOTH profiles
    val missingLinkName =
      """{
        |  "openrpc": "1.3.2",
        |  "info": {"title": "LinkName", "version": "1"},
        |  "methods": [{"name": "a", "params": [], "links": [{"method": "a"}]}]
        |}""".stripMargin
    val linkDoc = ok(driver.read(missingLinkName)).document.get
    val linkSpec = driver.validateClosed(linkDoc, profile = ValidationProfile.Specification)
    val linkCompat =
      driver.validateClosed(linkDoc, profile = ValidationProfile.MetaschemaCompatibility)
    assert(linkSpec.report.normative == Coverage.Failed && linkSpec.document.isEmpty)
    assert(linkCompat.report.normative == Coverage.Failed && linkCompat.document.isEmpty)
  }

  "R167 1.4.x Example.name/value required in Normative and 1.3.2-only ComponentKey normative grammar" in {
    val v14MissingExampleVal =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Ex14", "version": "1"},
        |  "methods": [],
        |  "components": {"examples": {"e1": {"summary": "no name or value"}}}
        |}""".stripMargin
    val rep14 = driver.validate(ok(driver.read(v14MissingExampleVal)).document.get)
    assert(rep14.normative == Coverage.Failed)
    assert(
      rep14.findings.count(f =>
        f.phase == Phase.Normative && f.diagnostic.code == DiagnosticCode.MissingField
      ) == 2
    )

    // Space in component key: Normative Error in 1.3.2, allowed in 1.4 Normative
    val badKey132 =
      """{"openrpc":"1.3.2","info":{"title":"K","version":"1"},"methods":[],"components":{"schemas":{"bad key":{"type":"string"}}}}"""
    val badKey14 =
      """{"openrpc":"1.4.0","info":{"title":"K","version":"1"},"methods":[],"components":{"schemas":{"bad key":{"type":"string"}}}}"""
    assert(driver.validate(ok(driver.read(badKey132)).document.get).normative == Coverage.Failed)
    assert(driver.validate(ok(driver.read(badKey14)).document.get).normative == Coverage.Passed)
  }

  "R167 R168 semantic errors block ValidatedDocument under both profiles with UTF-16 spans after non-BMP text" in {
    // Non-BMP rocket emoji (2 UTF-16 code units) precedes the invalid link target
    val raw =
      "{\"openrpc\":\"1.4.0\",\"info\":{\"title\":\"\uD83D\uDE80\",\"version\":\"1\"},\"methods\":[" +
        "{\"name\":\"dup\",\"params\":[],\"errors\":[{\"code\":1000,\"message\":\"a\"},{\"code\":1e3,\"message\":\"b\"}]}," +
        "{\"name\":\"dup\",\"params\":[],\"links\":[{\"name\":\"broken\",\"method\":\"missing\"}]}" +
        "]}"
    val read = ok(driver.read(raw, Some("sem.json")))
    val doc = read.document.get

    val spec = driver.validateClosed(
      doc,
      profile = ValidationProfile.Specification,
      sourceMap = Some(read.cst.sourceMap)
    )
    val compat = driver.validateClosed(
      doc,
      profile = ValidationProfile.MetaschemaCompatibility,
      sourceMap = Some(read.cst.sourceMap)
    )
    assert(spec.document.isEmpty && compat.document.isEmpty)
    assert(spec.report.normative == Coverage.Failed && compat.report.normative == Coverage.Failed)

    val codes = spec.report.findings.map(_.diagnostic.code).toSet
    assert(codes.contains(DiagnosticCode.DuplicateName))
    assert(codes.contains(DiagnosticCode.DuplicateErrorCode))
    assert(codes.contains(DiagnosticCode.UnknownMethod))

    val linkFinding =
      spec.report.findings.find(_.diagnostic.code == DiagnosticCode.UnknownMethod).get
    val span = linkFinding.location.span.get
    assert(raw.substring(span.start, span.end) == "\"missing\"")
    val pos = read.cst.sourceMap.positionOf(span.start)
    assert(pos.line == 1 && pos.column == span.start + 1)

    // Unresolved method $ref downgrades missing link target to Information(UnsupportedCheck)
    val incompleteMethodRaw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Inc", "version": "1"},
        |  "methods": [
        |    {"$ref": "https://example.test/ext-method.json#/m"},
        |    {"name": "local", "params": [], "links": [{"name": "go", "method": "remoteMethod"}]}
        |  ]
        |}""".stripMargin
    val incRep = driver.validate(ok(driver.read(incompleteMethodRaw)).document.get)
    assert(incRep.references == Coverage.Incomplete)
    assert(incRep.normative == Coverage.Incomplete)
    assert(
      incRep.findings.exists(f =>
        f.phase == Phase.Normative && f.diagnostic.code == DiagnosticCode.UnsupportedCheck
      )
    )
    assert(!incRep.findings.exists(_.diagnostic.code == DiagnosticCode.UnknownMethod))
  }

  "R168 artifact disagreement distinguishes Specification from MetaschemaCompatibility closed validation" in {
    // Prose-valid OpenRPC 1.3.2 example using externalValue fails the pinned 1.3.2 metaschema (which requires inline `value`)
    val raw =
      """{
        |  "openrpc": "1.3.2",
        |  "info": {"title": "Art", "version": "1"},
        |  "methods": [],
        |  "components": {
        |    "examples": {
        |      "ExtOnly": {"name": "ext", "externalValue": "https://example.test/sample.json"}
        |    }
        |  }
        |}""".stripMargin
    val doc = ok(driver.read(raw)).document.get

    val specClosed = driver.validateClosed(doc, profile = ValidationProfile.Specification)
    assert(
      specClosed.report.normative == Coverage.Passed,
      s"Findings: ${specClosed.report.findings}"
    )
    assert(specClosed.report.artifact == Coverage.Failed)
    assert(specClosed.document.isDefined)

    val compatClosed =
      driver.validateClosed(doc, profile = ValidationProfile.MetaschemaCompatibility)
    assert(compatClosed.report.normative == Coverage.Passed)
    assert(compatClosed.report.artifact == Coverage.Failed)
    assert(compatClosed.document.isEmpty)
  }

  "R165 R167 draft-07 dialect gating, $ref sibling short-circuiting, duplicate params, and finding truncation" in {
    val raw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Schemas", "version": "1", "x-ok": 1},
        |  "methods": [
        |    {
        |      "name": "m",
        |      "params": [
        |        {"name": "p", "schema": {"$schema": "https://json-schema.org/draft/2020-12/schema"}},
        |        {"name": "p", "schema": {"$ref": "#/components/schemas/Ok", "multipleOf": 0}}
        |      ]
        |    }
        |  ],
        |  "components": {
        |    "schemas": {
        |      "Ok": {"$schema": "https://json-schema.org/draft-07/schema#", "type": "string"}
        |    }
        |  }
        |}""".stripMargin
    val doc = ok(driver.read(raw)).document.get
    val rep = driver.validate(doc)
    assert(rep.schemas == Coverage.Incomplete)
    assert(rep.findings.exists(_.diagnostic.code == DiagnosticCode.UnsupportedDialect))
    assert(rep.normative == Coverage.Failed)
    assert(
      rep.findings.exists(f =>
        f.diagnostic.code == DiagnosticCode.DuplicateName && f.location.path == Vector(
          "methods",
          "0",
          "params",
          "1",
          "name"
        )
      )
    )

    // Non-failed facet truncated by maxFindings becomes Incomplete with LimitExceeded
    val warnOnlyRaw =
      """{
        |  "openrpc": "1.4.0",
        |  "info": {"title": "Warn", "version": "1", "extraA": 1, "extraB": 2},
        |  "methods": []
        |}""".stripMargin
    val warnDoc = ok(driver.read(warnOnlyRaw)).document.get
    val truncRep = driver.validate(warnDoc, limits = JsonLimits(maxFindings = 1))
    assert(truncRep.normative == Coverage.Incomplete)
    assert(
      truncRep.findings.exists(f =>
        f.phase == Phase.Normative && f.diagnostic.code == DiagnosticCode.LimitExceeded
      )
    )
  }
end OpenRpcValidationContract
