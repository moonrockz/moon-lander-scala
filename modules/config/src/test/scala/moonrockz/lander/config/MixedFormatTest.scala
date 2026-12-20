package moonrockz.lander.config

import kyo.Result
import kyo.test.*

class MixedFormatTest extends Test[Any]:
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))

  "R79 Equivalent TOML, YAML, JSON, and JSON5 documents yield identical value trees" in {
    val toml =
      """[ir]
        |layout = "single-file"
        |strict_mode = true
        |[server]
        |port = 8080
        |ratio = 1.5
        |large = 9007199254740993
        |tags = ["a", "b"]
        |""".stripMargin
    val yaml =
      """ir:
        |  layout: single-file
        |  strict_mode: true
        |server:
        |  port: 8080
        |  ratio: 1.5
        |  large: 9007199254740993
        |  tags:
        |    - a
        |    - b
        |""".stripMargin
    val json =
      """{
        |  "ir": { "layout": "single-file", "strict_mode": true },
        |  "server": { "port": 8080, "ratio": 1.5, "large": 9007199254740993, "tags": ["a", "b"] }
        |}""".stripMargin
    val json5 =
      """{
        |  // JSON5 comments and unquoted keys
        |  ir: { layout: 'single-file', strict_mode: true, },
        |  /* block comment */
        |  server: { port: +8080, ratio: 1.5, large: 9007199254740993, tags: ['a', 'b',], },
        |}""".stripMargin

    val parsedToml = Formats.toml.parse(toml, "app.toml").getOrElse(fail("toml"))
    val parsedYaml = Formats.yaml().parse(yaml, "app.yaml").getOrElse(fail("yaml"))
    val parsedJson = Formats.json5.parse(json, "app.json").getOrElse(fail("json"))
    val parsedJson5 = Formats.json5.parse(json5, "app.json5").getOrElse(fail("json5"))

    assert(parsedToml == parsedYaml)
    assert(parsedYaml == parsedJson)
    assert(parsedJson == parsedJson5)
  }

  "R79 JSON5 lexeme number rules, duplicate rejection, InvalidRoot, and CRLF positions" in {
    val nums = Formats.json5
      .parse("""{a: 3, b: 1.0, c: 1e3, d: 0x2A, e: .5}""", "nums.json5")
      .getOrElse(fail("nums"))
    assert(nums("a") == Value.Whole(3))
    assert(nums("b") == Value.Decimal(1.0))
    assert(nums("c") == Value.Decimal(1000.0))
    assert(nums("d") == Value.Whole(42))
    assert(nums("e") == Value.Decimal(0.5))

    // 64-bit integer overflow is rejected rather than silently rounded
    assert(Formats.json5.parse("""{"big": 9223372036854775808}""", "big.json").isFailure)
    // Duplicate key rejected
    assert(Formats.json5.parse("""{"a": 1, "a": 2}""", "dup.json").isFailure)
    // Non-object root fails with InvalidRoot
    assert(
      Formats.json5.parse("[1, 2]", "numbers.json") == Result.fail(
        ConfigError.InvalidRoot("JSON5", "numbers.json", "list")
      )
    )
    // CRLF-normalized 1-based line and column
    Formats.json5.parse("{\r\n    !\r\n}", "app.json") match
      case Result.Failure(ConfigError.Parse("JSON5", "app.json", _, Some(pos))) =>
        assert(pos.line == 2 && pos.column == 5)
      case other => fail(s"unexpected: $other")
  }

  "R79 YAML 1.2 core schema, aliases, strict profile, Billion Laughs, and cyclic alias guards" in {
    val core =
      """a: true
        |b: 42
        |c: 1.5
        |d: yes
        |e: "42"
        |f: 2026-09-28
        |g: 0x2A
        |h: 0o52
        |i: 0xnode
        |j: -0x2A
        |k: +0o52
        |""".stripMargin
    val parsed = Formats.yaml().parse(core, "core.yaml").getOrElse(fail("core"))
    assert(parsed("a") == Value.Flag(true))
    assert(parsed("b") == Value.Whole(42))
    assert(parsed("c") == Value.Decimal(1.5))
    assert(parsed("d") == Value.Text("yes"))
    assert(parsed("e") == Value.Text("42"))
    assert(parsed("f") == Value.Text("2026-09-28"))
    assert(parsed("g") == Value.Whole(42))
    assert(parsed("h") == Value.Whole(42))
    assert(parsed("i") == Value.Text("0xnode"))
    assert(parsed("j") == Value.Text("-0x2A"))
    assert(parsed("k") == Value.Text("+0o52"))

    // Explicit !!int with signed radix forms and empty-string key
    val tagged = Formats
      .yaml()
      .parse("a: !!int 0x2A\nb: !!int -0o52\n\"\": kept\n", "tag.yaml")
      .getOrElse(fail("tag"))
    assert(tagged("a") == Value.Whole(42) && tagged("b") == Value.Whole(-42))
    assert(tagged("") == Value.Text("kept"))
    assert(Formats.yaml().parse("a: !!int 12abc\n", "bad.yaml").isFailure)

    // Default profile expands aliases; empty document -> empty map
    val aliased = Formats.yaml().parse("a: &x 1\nb: *x\n", "alias.yaml").getOrElse(fail("alias"))
    assert(aliased == Map("a" -> Value.Whole(1), "b" -> Value.Whole(1)))
    assert(Formats.yaml().parse("", "empty.yaml") == Result.succeed(Map.empty))
    assert(Formats.yaml().parse("# only comment\n", "comment.yaml") == Result.succeed(Map.empty))

    // Top-level null or sequence is a non-mapping root
    assert(
      Formats.yaml().parse("~\n", "null.yaml") == Result.fail(
        ConfigError.InvalidRoot("YAML", "null.yaml", "null")
      )
    )
    assert(
      Formats.yaml().parse("- 1\n", "list.yaml") == Result.fail(
        ConfigError.InvalidRoot("YAML", "list.yaml", "list")
      )
    )

    // Duplicate key even when first is null; merge key rejected; multi-doc rejected
    assert(Formats.yaml().parse("port: null\nport: 8080\n", "dup.yaml").isFailure)
    Formats.yaml().parse("<<: a\n", "/w/app.yaml") match
      case Result.Failure(ConfigError.UnsupportedYaml("/w/app.yaml", "merge key", Some(pos))) =>
        assert(pos.line == 1)
      case other => fail(s"unexpected: $other")
    Formats.yaml().parse("a: 1\n---\nb: 2\n", "/w/app.yaml") match
      case Result.Failure(ConfigError.Parse("YAML", "/w/app.yaml", _, Some(pos))) =>
        assert(pos.line == 2)
      case other => fail(s"unexpected: $other")

    // Strict profile rejects anchors, aliases, null, custom tags, and non-mapping root
    val strict = Formats.yaml(YamlProfile.Strict)
    assert(strict.parse("a: &x 1\nb: *x\n", "s.yaml") match
      case Result.Failure(ConfigError.UnsupportedYaml("s.yaml", "anchor", Some(_))) => true
      case _ => false)
    assert(strict.parse("a: ~\n", "s.yaml") match
      case Result.Failure(ConfigError.UnsupportedYaml("s.yaml", "a", Some(_))) => true
      case _ => false)
    assert(strict.parse("a: !custom val\n", "s.yaml") match
      case Result.Failure(ConfigError.UnsupportedYaml("s.yaml", _, Some(_))) => true
      case _ => false)
    assert(strict.parse("- 1\n", "s.yaml") match
      case Result.Failure(ConfigError.UnsupportedYaml("s.yaml", "non-mapping root", Some(_))) =>
        true
      case _ => false)

    // Billion Laughs alias bomb stops cleanly with Limit (no OOM)
    val bomb =
      """a: &a [x, x, x, x, x, x, x, x, x, x]
        |b: &b [*a, *a, *a, *a, *a, *a, *a, *a, *a, *a]
        |c: &c [*b, *b, *b, *b, *b, *b, *b, *b, *b, *b]
        |d: &d [*c, *c, *c, *c, *c, *c, *c, *c, *c, *c]
        |e: &e [*d, *d, *d, *d, *d, *d, *d, *d, *d, *d]
        |f: &f [*e, *e, *e, *e, *e, *e, *e, *e, *e, *e]
        |g: [*f, *f, *f, *f, *f, *f, *f, *f, *f, *f]
        |""".stripMargin
    assert(Formats.yaml().parse(bomb, "bomb.yaml") match
      case Result.Failure(ConfigError.Limit("bomb.yaml", _, _, _)) => true
      case _ => false)

    // Cyclic alias fails cleanly
    assert(Formats.yaml().parse("a: &a [*a]\n", "cycle.yaml").isFailure)
  }

  "R79 TOML arrays of tables, dotted/quoted keys, multiline strings, radix ints, and duplicates" in {
    val doc =
      """title = "demo"
        |"a.b" = 1
        |a.b = 2
        |hex = 0x2A
        |oct = 0o52
        |bin = 0b101010
        |multi = '''
        |line1
        |line2'''
        |[[targets]]
        |name = "eu"
        |port = 8080
        |[[targets]]
        |name = "us"
        |port = 9090
        |""".stripMargin
    val parsed = Formats.toml.parse(doc, "app.toml").getOrElse(fail("toml"))
    assert(parsed("a.b") == Value.Whole(1))
    assert(parsed("a") == Value.Table(Map("b" -> Value.Whole(2))))
    assert(parsed("hex") == Value.Whole(42))
    assert(parsed("oct") == Value.Whole(42))
    assert(parsed("bin") == Value.Whole(42))
    assert(parsed("multi") == Value.Text("line1\nline2"))
    assert(
      parsed("targets") == Value.Elements(
        Vector(
          Value.Table(Map("name" -> Value.Text("eu"), "port" -> Value.Whole(8080))),
          Value.Table(Map("name" -> Value.Text("us"), "port" -> Value.Whole(9090)))
        )
      )
    )
    assert(Formats.toml.parse("a = 1\na = 2\n", "dup.toml").isFailure)
    assert(Formats.toml.parse("big = 9223372036854775808\n", "big.toml").isFailure)
  }

  "R80 Conflicting YAML, JSON5, and TOML layers with scalar/object replacement and provenance" in {
    // Scalar replaces object and clears stale descendant origins
    val scalarOverObj = MixedConfig
      .load(
        Vector(
          RawLayer("base.yaml", "server:\n  host: yaml\n  port: 8080\n"),
          RawLayer("override.json5", "{ server: 'disabled' }")
        )
      )
      .getOrElse(fail("scalar over object"))
    val srv = scalarOverObj.section(key("server")).getOrElse(fail("server"))
    assert(srv.value == Value.Text("disabled"))
    assert(srv.sources == Vector(Origin.File("override.json5")))
    assert(scalarOverObj.section(key("server.host")).isEmpty)
    assert(scalarOverObj.section(key("server.port")).isEmpty)

    // Object replaces scalar across formats
    val objOverScalar = MixedConfig
      .load(
        Vector(
          RawLayer("base.json", """{"server": "disabled"}"""),
          RawLayer("override.toml", "[server]\nport = 9090\n")
        )
      )
      .getOrElse(fail("object over scalar"))
    val port = objOverScalar.section(key("server.port")).getOrElse(fail("port"))
    assert(port.value == Value.Whole(9090))
    assert(port.sources == Vector(Origin.File("override.toml")))
    assert(objOverScalar.section(key("server")).get.sources == Vector(Origin.File("override.toml")))

    // Null overlay and null-only nested table preserve base scalar and lower format origins
    val nullPreserved = MixedConfig
      .load(
        Vector(
          RawLayer("base.toml", "mode = \"disabled\"\n[server]\nport = 8080\n"),
          RawLayer("overlay.yaml", "mode:\n  nested:\n    a: null\nserver:\n  port: null\n")
        )
      )
      .getOrElse(fail("null preserved"))
    assert(nullPreserved.section(key("mode")).get.value == Value.Text("disabled"))
    assert(nullPreserved.section(key("mode")).get.sources == Vector(Origin.File("base.toml")))
    assert(nullPreserved.section(key("server.port")).get.value == Value.Whole(8080))
    assert(
      nullPreserved.section(key("server.port")).get.sources == Vector(Origin.File("base.toml"))
    )
  }

  "R80 List Append and MergeByKey preserve exact interleaved merge-order provenance" in {
    val mergeKey = MergeKeyName.parse("name").getOrElse(fail("merge key"))
    val opts = MergeOptions(
      keyPolicies = Map(
        key("plugins") -> MergePolicy.Append,
        key("targets") -> MergePolicy.MergeByKey(mergeKey)
      )
    )
    // Interleaved 4-layer merge: base.json (a), mid.yaml (plugins[0]), mid.toml (b), top.toml (plugins[1])
    val merged = MixedConfig
      .load(
        Vector(
          RawLayer("base.json", """{"a": 1}"""),
          RawLayer(
            "mid.yaml",
            "plugins:\n  - alpha\ntargets:\n  - name: eu\n    port: 1\n"
          ),
          RawLayer("mid.toml", "b = 2\n"),
          RawLayer(
            "top.toml",
            "plugins = [\"beta\"]\n[[targets]]\nname = \"eu\"\nport = 2\n[[targets]]\nname = \"us\"\nport = 3\n"
          )
        ),
        options = opts
      )
      .getOrElse(fail("merged"))

    assert(
      merged.section(key("plugins")).get.value == Value.Elements(
        Vector(Value.Text("alpha"), Value.Text("beta"))
      )
    )
    assert(
      merged.section(key("plugins")).get.sources == Vector(
        Origin.File("mid.yaml"),
        Origin.File("top.toml")
      )
    )
    // Root table sources must preserve exact merge order: base.json, mid.yaml, mid.toml, top.toml
    assert(
      merged.root.sources == Vector(
        Origin.File("base.json"),
        Origin.File("mid.yaml"),
        Origin.File("mid.toml"),
        Origin.File("top.toml")
      )
    )
    assert(
      merged.section(key("targets")).get.value == Value.Elements(
        Vector(
          Value.Table(Map("name" -> Value.Text("eu"), "port" -> Value.Whole(2))),
          Value.Table(Map("name" -> Value.Text("us"), "port" -> Value.Whole(3)))
        )
      )
    )
    assert(
      merged.section(key("targets")).get.sources == Vector(
        Origin.File("mid.yaml"),
        Origin.File("top.toml")
      )
    )

    // Single-layer MergeByKey invalid/duplicate item blames that layer
    val bad = MixedConfig.load(
      Vector(RawLayer("bad.yaml", "targets:\n  - name: eu\n  - name: eu\n")),
      options = opts
    )
    assert(bad == Result.fail(ConfigError.MergeKey(DecodePath.field("targets"), 1, "bad.yaml")))

    // MergeByKey under quoted dotted key preserves exact DecodePath (never fabricates "list")
    val badQuoted = MixedConfig.load(
      Vector(RawLayer("q.toml", "[[\"us.east\"]]\nname = \"a\"\n[[\"us.east\"]]\nname = \"a\"\n")),
      options = MergeOptions(defaultPolicy = MergePolicy.MergeByKey(mergeKey))
    )
    assert(
      badQuoted == Result.fail(ConfigError.MergeKey(DecodePath.field("us.east"), 1, "q.toml"))
    )
  }

  "R79–80 Flow anchors, non-string flow keys, recursive null stripping, multi-doc, float suffixes, and boundaries" in {
    // Flow anchor inside mapping value with nested sequence
    val flowAnchor = Formats
      .yaml()
      .parse("{ a: &x [1, 2], b: *x }\n", "flow.yaml")
      .getOrElse(fail("flow anchor"))
    assert(
      flowAnchor == Map(
        "a" -> Value.Elements(Vector(Value.Whole(1), Value.Whole(2))),
        "b" -> Value.Elements(Vector(Value.Whole(1), Value.Whole(2)))
      )
    )

    // Non-string mapping keys rejected in both flow and block syntax
    for badKey <- List("{ 1: a }\n", "{ true: b }\n", "{ null: c }\n", "True: a\n", "1.5: a\n") do
      assert(Formats.yaml().parse(badKey, "badkey.yaml").isFailure)

    // Recursive null-only tables omitted in direct parse and array elements, while explicit {} stays
    val nullNested = Formats
      .yaml()
      .parse(
        "server:\n  tls:\n    port: null\nempty: {}\ntargets:\n  - name: eu\n    tls:\n      port: null\n",
        "nulls.yaml"
      )
      .getOrElse(fail("nulls"))
    assert(!nullNested.contains("server"))
    assert(nullNested("empty") == Value.Table(Map.empty))
    assert(
      nullNested("targets") == Value.Elements(
        Vector(Value.Table(Map("name" -> Value.Text("eu"))))
      )
    )

    // Multi-document after explicit --- / ... fails; strict float lexemes reject Java suffixes & overflow
    assert(Formats.yaml().parse("---\n...\n---\na: 1\n", "multi.yaml").isFailure)
    assert(Formats.yaml().parse("x: !!float 1e500\n", "ovf.yaml").isFailure)
    assert(Formats.toml.parse("x = 1.0d\n", "bad.toml").isFailure)
    assert(Formats.toml.parse("x = 1.0f\n", "bad.toml").isFailure)

    // Smart constructor and registry boundary checks
    assert(ParsePosition.create(0, 1).isFailure)
    assert(ParsePosition.create(1, 0).isFailure)
    assert(ParsePosition.create(1, 1).isSuccess)
    assert(MergeKeyName.parse("").isFailure)
    assert(MergeKeyName.parse("a\u0000").isFailure)
    assert(Formats.standard.formatFor("app.ini").isFailure)
    assert(Formats.standard.formatFor("C:\\dir\\APP.YAML").map(_.name) == Result.succeed("YAML"))
  }

  "R79 YAML folded block scalars preserve paragraph breaks, more-indented lines, and leading blanks" in {
    val yaml =
      """single_blank: >-
        |  alpha
        |
        |  beta
        |double_blank: >-
        |  alpha
        |
        |
        |  beta
        |folded_pair: >-
        |  alpha
        |  beta
        |more_indented: >-
        |  alpha
        |    indented
        |  beta
        |more_indented_blanks: >-
        |  alpha
        |
        |    indented
        |
        |  beta
        |leading_blank: >-
        |
        |  alpha
        |clipped_paragraph: >
        |  alpha
        |
        |  beta
        |""".stripMargin
    val parsed = Formats.yaml().parse(yaml, "folded.yaml").getOrElse(fail("folded"))
    assert(parsed("single_blank") == Value.Text("alpha\nbeta"))
    assert(parsed("double_blank") == Value.Text("alpha\n\nbeta"))
    assert(parsed("folded_pair") == Value.Text("alpha beta"))
    assert(parsed("more_indented") == Value.Text("alpha\n  indented\nbeta"))
    assert(parsed("more_indented_blanks") == Value.Text("alpha\n\n  indented\n\nbeta"))
    assert(parsed("leading_blank") == Value.Text("\nalpha"))
    assert(parsed("clipped_paragraph") == Value.Text("alpha\nbeta\n"))
  }
end MixedFormatTest
