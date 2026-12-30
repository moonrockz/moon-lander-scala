package moonrockz.lander.notebooks

import kyo.{Abort, Chunk, Result, Structure}
import kyo.test.*
import moonrockz.lander.notebooks.conversion.*
import moonrockz.lander.notebooks.dib as sourceDib
import moonrockz.lander.notebooks.files.*
import moonrockz.lander.notebooks.files.dib as dibTree
import moonrockz.lander.notebooks.files.ipynb as ipynbTree
import moonrockz.lander.notebooks.nbformat as nb
import moonrockz.lander.testkit.must

class NotebooksUnitTest extends Test[Any]:

  private def err[E, A](r: Result[E, A]): E =
    r match
      case Result.Failure(e) => e
      case other => sys.error(s"Expected failure, got: $other")

  "JsonCodec enforces RFC 8259 strictness, duplicate decoded keys, surrogates, extreme numbers, and Structure.Value" in {
    // Duplicate escaped keys rejected
    val dup = err(JsonValue.parse("""{"\u0069d": 1, "id": 2}"""))
    assert(dup.isInstanceOf[JsonError.DuplicateKey])

    // Unpaired surrogates rejected (escaped and literal)
    assert(err(JsonValue.parse("\"\\uD800\"")).isInstanceOf[JsonError.InvalidUnicode])
    assert(err(JsonValue.parse("\"\\uDC00\"")).isInstanceOf[JsonError.InvalidUnicode])
    assert(err(JsonValue.parse("\"\uD800\"")).isInstanceOf[JsonError.InvalidUnicode])
    // Valid surrogate pair accepted
    assert(must(JsonValue.parse("\"\\uD83D\\uDE80\"")) == must(JsonValue.str("\uD83D\uDE80")))

    // Unpaired surrogates cannot be constructed via JsonValue.str/obj or fromStructureValue
    assert(err(JsonValue.str("\uD800")).isInstanceOf[JsonError.InvalidUnicode])
    assert(err(JsonValue.obj("k\uD800" -> JsonValue.Null)).isInstanceOf[JsonError.InvalidUnicode])
    assert(
      err(JsonValue.fromStructureValue(Structure.Value.Str("\uD800")))
        .isInstanceOf[JsonError.InvalidUnicode]
    )
    assert(
      err(
        JsonValue.fromStructureValue(
          Structure.Value.Record(Chunk("k\uD800" -> Structure.Value.Null))
        )
      ).isInstanceOf[JsonError.InvalidUnicode]
    )

    // Extreme exponents checked algebraically without OOM or signed Long overflow (P0-1)
    val huge = must(JsonNumber.parse("1e9999999999"))
    assert(huge.isNonNegativeInteger)
    assert(huge.toExactInt.isEmpty)
    assert(huge.toExactLong.isEmpty)
    assert(huge.toFiniteDouble.isEmpty)

    val overflowMinLong = must(JsonNumber.parse("4e99999999999999999999"))
    assert(overflowMinLong.isNonNegativeInteger)
    assert(overflowMinLong.toExactInt.isEmpty)
    assert(overflowMinLong.toExactLong.isEmpty)
    assert(
      err(JsonValue.Num(overflowMinLong).toStructureValue())
        .isInstanceOf[JsonError.UnsupportedStructure]
    )

    val nearMinLong = must(JsonNumber.parse("123456789e9223372036854775800"))
    assert(nearMinLong.toExactInt.isEmpty)
    assert(nearMinLong.toExactLong.isEmpty)

    // Huge exponent in nbformat version fields rejected (never wraps to 4/5)
    val hugeNbVer =
      """{"nbformat":4e99999999999999999999,"nbformat_minor":5e99999999999999999999,"metadata":{},"cells":[]}"""
    assert(err(nb.NbFormat.parse(hugeNbVer)).isInstanceOf[nb.FormatError.InvalidJson])
    val hugeNbJson = must(
      JsonValue.obj(
        "nbformat" -> JsonValue.Num(overflowMinLong),
        "nbformat_minor" -> JsonValue.fromInt(5),
        "metadata" -> JsonValue.emptyObject,
        "cells" -> JsonValue.emptyArray
      )
    )
    assert(err(nb.NbFormat.fromJson(hugeNbJson)).isInstanceOf[nb.FormatError.InvalidField])

    val hugeZero = must(JsonNumber.parse("0e99999999999999999999"))
    assert(hugeZero.isZero && hugeZero.isNonNegativeInteger && hugeZero.toExactInt.contains(0))

    val negZero = must(JsonNumber.parse("-0"))
    assert(negZero.isZero && !negZero.isNegative && negZero.isNonNegativeInteger)

    // Structure.Value round-trip preserves exact 64-bit Long integers (P1-2) and rejects non-finite values
    val bigLong = 9007199254740993L
    val sample = must(
      JsonValue.obj(
        "n" -> JsonValue.fromInt(42),
        "big" -> JsonValue.fromLong(bigLong),
        "b" -> JsonValue.Bool(true),
        "s" -> must(JsonValue.str("ok"))
      )
    )
    val sv = must(sample.toStructureValue())
    sv match
      case Structure.Value.Record(fields) =>
        assert(fields.toVector.contains("big" -> Structure.Value.Integer(bigLong)))
      case other => fail(s"Expected Record, got $other")
    assert(must(JsonValue.fromStructureValue(sv)) == sample)
    assert(
      err(JsonValue.fromStructureValue(Structure.Value.Decimal(Double.NaN)))
        .isInstanceOf[JsonError.InvalidNumber]
    )
    assert(err(JsonValue.Num(huge).toStructureValue()).isInstanceOf[JsonError.UnsupportedStructure])
    assert(
      err(
        JsonValue.fromStructureValue(
          Structure.Value.Record(Chunk("a" -> Structure.Value.Null, "a" -> Structure.Value.Null))
        )
      ).isInstanceOf[JsonError.DuplicateKey]
    )

    // Depth limit enforced identically across parse, toStructureValue, and fromStructureValue (P1-1)
    val depth1 = JsonLimits(maxDepth = must(MaxJsonDepth.parse(1)))
    assert(err(JsonValue.parse("[[]]", depth1)).isInstanceOf[JsonError.LimitExceeded])
    assert(
      err(JsonValue.arr(JsonValue.emptyArray).toStructureValue(depth1))
        .isInstanceOf[JsonError.LimitExceeded]
    )
    val depth5 = JsonLimits(maxDepth = must(MaxJsonDepth.parse(5)))
    val deep = "[" * 20 + "]" * 20
    assert(err(JsonValue.parse(deep, depth5)).isInstanceOf[JsonError.LimitExceeded])

    // Deep nesting (2000 levels) succeeds iteratively without StackOverflowError (P1-1)
    val deepLimits = JsonLimits(
      maxDepth = must(MaxJsonDepth.parse(2500)),
      maxNodes = must(MaxJsonNodes.parse(10000))
    )
    var nested: JsonValue = JsonValue.fromInt(1)
    var d = 0
    while d < 2000 do
      nested = JsonValue.arr(nested)
      d += 1
    val deepSv = must(nested.toStructureValue(deepLimits))
    val roundTrippedDeep = must(JsonValue.fromStructureValue(deepSv, deepLimits))
    var cur = roundTrippedDeep
    var unwrapped = 0
    while cur match
        case JsonValue.Arr(items) if items.size == 1 =>
          cur = items.head
          unwrapped += 1
          true
        case _ => false
    do ()
    assert(unwrapped == 2000 && cur == JsonValue.fromInt(1))

    // Unpaired UTF-16 surrogates and all ASCII control chars rejected across TreePath, Metadata, KernelName, and nbformat
    Vector("a\uD800b", "a\tb", "a\bb", "a\u001Fb", "a\u007Fb").foreach { badPath =>
      assert(
        err(TreePath.parse(badPath)) == TreeError.InvalidPath(
          badPath,
          PathRule.ControlCharacter
        )
      )
    }
    assert(
      err(Metadata.of("k\uD800" -> JsonValue.Null)).isInstanceOf[MetadataError.InvalidKey]
    )
    assert(
      err(nb.Cell.create(nb.CellContent.Markdown("\uD800"), Some(must(nb.CellId.parse("c0")))))
        .isInstanceOf[nb.FormatError.InvalidField]
    )
    assert(
      err(nb.Output.create(nb.OutputContent.Stream(StreamName.Stdout, "\uD800")))
        .isInstanceOf[nb.FormatError.InvalidField]
    )
    assert(
      err(sourceDib.KernelName.parse("a\uD800")) == sourceDib.FormatError.InvalidKernelName(
        "a\uD800"
      )
    )

    // Unicode White_Space rejected in KernelName (P2-1)
    assert(
      err(sourceDib.KernelName.parse("\u00A0")) == sourceDib.FormatError.InvalidKernelName("\u00A0")
    )
  }

  "R170 R171 DIB issue #109 boundary lines, empty cells, BOM, and Normalized vs Lossless modes" in {
    val lossless = sourceDib.Codec.lossless
    val norm = sourceDib.Codec.standard(sourceDib.SourceMode.Normalized)

    // Empty / BOM / single newline framing
    assert(must(lossless.parse("")).cells.isEmpty)
    assert(must(lossless.parse("\uFEFF")).cells.isEmpty)
    assert(
      must(lossless.parse("\n")).cells == Vector(
        sourceDib.Cell("", sourceDib.KernelName.CSharp, sourceDib.SourceMode.Lossless)
      )
    )
    assert(
      must(lossless.parse("#!md\n")).cells == Vector(
        sourceDib.Cell("", sourceDib.KernelName.Markdown, sourceDib.SourceMode.Lossless)
      )
    )
    assert(
      must(lossless.parse("#!md\n\n")).cells == Vector(
        sourceDib.Cell("", sourceDib.KernelName.Markdown, sourceDib.SourceMode.Lossless)
      )
    )
    assert(
      must(lossless.parse("#!md\n\n\n")).cells == Vector(
        sourceDib.Cell("\n", sourceDib.KernelName.Markdown, sourceDib.SourceMode.Lossless)
      )
    )

    // Consecutive empty cells & leading/trailing blank lines survive lossless write->parse
    val cells = Vector(
      must(lossless.cell("\nline1\n", Some(sourceDib.KernelName.CSharp))),
      must(lossless.cell("", Some(sourceDib.KernelName.Markdown))),
      must(lossless.cell("\n\n", Some(sourceDib.KernelName.FSharp))),
      must(lossless.cell("", Some(sourceDib.KernelName.CSharp)))
    )
    val nb = must(lossless.notebook(cells))
    val text = must(lossless.write(nb))
    assert(must(lossless.parse(text)) == nb)

    // Normalized mode drops empty cells on write and trims empty boundary lines
    val normNb = must(norm.parse("#!csharp\n\n\n#!md\n\n  \nhello\n\n"))
    assert(normNb.cells.size == 1)
    assert(normNb.cells.head.kernel == sourceDib.KernelName.Markdown)
    assert(normNb.cells.head.source == "  \nhello")
  }

  "R172 R173 DIB metadata namespaces, late metadata default preservation, invalid JSON line numbers, and KernelName validation" in {
    // KernelName rejects blank, #, newlines, and all 5 #!meta* headers
    Vector(
      "",
      "   ",
      "#foo",
      "a\nb",
      "a\rb",
      "meta",
      "meta json",
      "meta yaml",
      "meta toml",
      "meta ion"
    ).foreach { bad =>
      assert(err(sourceDib.KernelName.parse(bad)) == sourceDib.FormatError.InvalidKernelName(bad))
    }

    // dotnet_interactive fallback when kernelInfo and polyglot_notebook are absent
    val doc =
      """#!meta json
        |
        |{"dotnet_interactive":{"kernelInfo":{"defaultKernelName":"fsharp","items":[{"name":"fsharp","aliases":["fs"]}]}}}
        |
        |#!import helper.fsx
        |let x = 1
        |""".stripMargin
    val nb = must(sourceDib.Dib.parse(doc))
    assert(nb.registry.defaultKernel == sourceDib.KernelName.FSharp)
    assert(nb.cells.head.kernel == sourceDib.KernelName.FSharp)
    assert(nb.cells.head.source == "#!import helper.fsx\nlet x = 1")
    // Environment-only kernel (e.g. sql) is retained alongside declared items
    assert(nb.registry.resolve("sql").contains(sourceDib.KernelName.Sql))

    // Late metadata after non-empty cell does NOT change already-started cell's kernel
    val late =
      """val first = 1
        |#!meta
        |{"kernelInfo":{"defaultKernelName":"fsharp"}}
        |#!import more.cs
        |val stillFirst = 2
        |""".stripMargin
    val lateNb = must(sourceDib.Dib.parse(late))
    assert(lateNb.cells.size == 1)
    assert(lateNb.cells.head.kernel == sourceDib.KernelName.CSharp)
    assert(lateNb.registry.defaultKernel == sourceDib.KernelName.FSharp)

    // Invalid JSON metadata reports 1-based start line
    val badMeta = "#!meta\n{not json\n#!csharp\n1\n"
    err(sourceDib.Dib.parse(badMeta)) match
      case sourceDib.FormatError.InvalidMetadata(line, _) => assert(line == LineNumber.unsafe(2))
      case other => fail(s"Expected InvalidMetadata, got $other")

    // Second #!meta is kept as cell source (only first metadata header is consumed)
    val secondMeta = "#!meta\n{}\n#!md\n#!meta\nnot parsed\n"
    val secondNb = must(sourceDib.Codec.lossless.parse(secondMeta))
    assert(secondNb.cells.head.source == "#!meta\nnot parsed")
    assert(secondNb.cells.head.directives.head.name == must(DirectiveName.parse("meta")))
  }

  "nbformat v4 validates versions, cell IDs, metadata schemas, exact ExecutionCount, unknown cells/outputs, and MIME bundles" in {
    // v4.4 allows omitted cell IDs; v4.5 requires them
    val v44 =
      """{"nbformat":4,"nbformat_minor":4,"metadata":{},"cells":[{"cell_type":"markdown","metadata":{},"source":["hi\r\n","there"]}]}"""
    val nb44 = must(nb.NbFormat.parse(v44))
    assert(nb44.nbformatMinor == NbMinorVersion.V4)
    assert(nb44.cells.head.id.isEmpty)
    // Multiline source preserves \r\n verbatim without rewriting
    assert(nb44.cells.head.source.contains("hi\r\nthere"))

    // v4.4 still validates ID format and uniqueness when present
    val v44Dup =
      """{"nbformat":4,"nbformat_minor":4,"metadata":{},"cells":[
        |{"cell_type":"markdown","id":"dup","metadata":{},"source":"a"},
        |{"cell_type":"markdown","id":"dup","metadata":{},"source":"b"}
        |]}""".stripMargin
    assert(
      err(nb.NbFormat.parse(v44Dup)) == nb.FormatError.DuplicateCellId(must(nb.CellId.parse("dup")))
    )

    // v4.5 requires cell ID
    val v45MissingId =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{},"cells":[{"cell_type":"markdown","metadata":{},"source":"a"}]}"""
    assert(
      err(nb.NbFormat.parse(v45MissingId)) ==
        nb.FormatError.InvalidField(
          must(JsonPath.parse("$.cells[0].id")),
          "required cell ID in nbformat 4.5 and later"
        )
    )

    // Unsupported major version
    val v3 = """{"nbformat":3,"nbformat_minor":0,"metadata":{},"cells":[]}"""
    assert(
      err(nb.NbFormat.parse(v3)) == nb.FormatError
        .UnsupportedVersion(NbMajorVersion.of(3), RawMinorVersion.of(0))
    )

    // Duplicate cell metadata.name rejected
    val dupName =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{},"cells":[
        |{"cell_type":"markdown","id":"a","metadata":{"name":"intro"},"source":"1"},
        |{"cell_type":"markdown","id":"b","metadata":{"name":"intro"},"source":"2"}
        |]}""".stripMargin
    assert(
      err(nb.NbFormat.parse(dupName)) == nb.FormatError.DuplicateCellName(
        must(CellName.parse("intro"))
      )
    )

    // Root and cell metadata validation checks
    val badTag =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{},"cells":[{"cell_type":"markdown","id":"a","metadata":{"tags":["a,b"]},"source":"x"}]}"""
    assert(err(nb.NbFormat.parse(badTag)).isInstanceOf[nb.FormatError.InvalidField])

    val badScrolled =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{},"cells":[{"cell_type":"code","id":"a","metadata":{"scrolled":"maybe"},"source":"x","execution_count":null,"outputs":[]}]}"""
    assert(
      err(nb.NbFormat.parse(badScrolled)) == nb.FormatError
        .InvalidField(must(JsonPath.parse("$.cells[0].metadata.scrolled")), "boolean or 'auto'")
    )

    val badOrig =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{"orig_nbformat":0},"cells":[]}"""
    assert(
      err(nb.NbFormat.parse(badOrig)) == nb.FormatError
        .InvalidField(must(JsonPath.parse("$.metadata.orig_nbformat")), "positive integer")
    )

    val badOutputIso =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{},"cells":[{"cell_type":"code","id":"a","metadata":{},"source":"x","execution_count":null,"outputs":[{"output_type":"display_data","data":{},"metadata":{"isolated":"yes"}}]}]}"""
    assert(
      err(nb.NbFormat.parse(badOutputIso)) == nb.FormatError
        .InvalidField(must(JsonPath.parse("$.cells[0].outputs[0].metadata.isolated")), "boolean")
    )

    // Large exact ExecutionCount preserved verbatim
    val bigEcJson =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{},"cells":[{"cell_type":"code","id":"a","metadata":{},"source":"1","execution_count":9007199254740993,"outputs":[{"output_type":"execute_result","data":{"application/vnd.custom+json":{"a":1},"text/plain":["ok"]},"metadata":{"isolated":true},"execution_count":9007199254740993}]}]}"""
    val bigEcNb = must(nb.NbFormat.parse(bigEcJson))
    val rendered = bigEcNb.render
    assert(rendered.contains("9007199254740993"))
    assert(must(nb.NbFormat.parse(rendered)) == bigEcNb)

    // Unknown cell/output reject reserved keys in fields and have empty extensions
    val badUnknownCell = nb.Cell.create(
      nb.CellContent.Unknown(
        must(UnknownCellType.parse("custom")),
        must(nb.JsonObject.of("cell_type" -> must(JsonValue.str("custom"))))
      )
    )
    assert(err(badUnknownCell).isInstanceOf[nb.FormatError.InvalidField])
    val badUnknownOut = nb.Output.create(
      nb.OutputContent.Unknown(
        must(UnknownOutputType.parse("custom_out")),
        must(nb.JsonObject.of("output_type" -> must(JsonValue.str("custom_out"))))
      )
    )
    assert(err(badUnknownOut).isInstanceOf[nb.FormatError.InvalidField])
  }

  "R177 R178 files.dib and files.ipynb edge cases: custom text default, whitespace manifest lines, bare #!file, VFS errors" in {
    // Custom default kernel named `text` with alias `plain` succeeds
    val textDefault = sourceDib.KernelInfo(
      sourceDib.KernelName.Text,
      Vector(must(sourceDib.KernelName.parse("plain")))
    )
    val customDibFmt = must(dibTree.Format.withDefault(textDefault))
    assert(customDibFmt.registry.resolve("plain").contains(sourceDib.KernelName.Text))

    // Another kernel aliasing `text` fails DuplicateKernelName(KernelName.Text)
    val badAliasDefault = sourceDib.KernelInfo(
      must(sourceDib.KernelName.parse("notes")),
      Vector(sourceDib.KernelName.Text)
    )
    assert(
      err(dibTree.Format.withDefault(badAliasDefault)) ==
        sourceDib.FormatError.DuplicateKernelName(sourceDib.KernelName.Text)
    )

    // Whitespace-only line in #!tree fails InvalidDeclaration; bare #!file fails InvalidDeclaration; "#!file   " fails TreeError Empty
    val wsTree = "#!tree\n#!directory docs\n   \n"
    assert(
      err(dibTree.Format.standard.read(wsTree)) ==
        dibTree.DibTreeError.Declaration(
          dibTree.DeclarationError.InvalidDeclaration(CellIndex.Zero, LineNumber.unsafe(2), "   ")
        )
    )
    assert(
      err(dibTree.Format.standard.read("#!csharp\n#!file\nbody\n")) ==
        dibTree.DibTreeError.Declaration(
          dibTree.DeclarationError.InvalidDeclaration(CellIndex.Zero, LineNumber.First, "#!file")
        )
    )
    assert(
      err(dibTree.Format.standard.read("#!csharp\n#!file   \nbody\n")) ==
        dibTree.DibTreeError.Tree(TreeError.InvalidPath("", PathRule.Empty))
    )

    // Jupyter VFS errors: wrong version, near-1 fractional version (exact check, no Double rounding), marked unknown cell
    val badVfsVer =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{"vfs":{"version":2}},"cells":[]}"""
    assert(
      err(ipynbTree.Format.default.read(badVfsVer)) ==
        ipynbTree.IpynbTreeError.Mapping(
          ipynbTree.MappingError
            .InvalidMetadata(must(JsonPath.parse("$.metadata.vfs.version")), "VFS version 1")
        )
    )
    val fractionalVfsVer =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{"vfs":{"version":1.00000000000000000001}},"cells":[]}"""
    assert(
      err(ipynbTree.Format.default.read(fractionalVfsVer)) ==
        ipynbTree.IpynbTreeError.Mapping(
          ipynbTree.MappingError
            .InvalidMetadata(must(JsonPath.parse("$.metadata.vfs.version")), "VFS version 1")
        )
    )
    val exactFloatVfsVer =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{"vfs":{"version":1.0}},"cells":[]}"""
    assert(must(ipynbTree.Format.default.read(exactFloatVfsVer)).files.isEmpty)
    val markedUnknown =
      """{"nbformat":4,"nbformat_minor":5,"metadata":{},"cells":[{"cell_type":"mystery","id":"m0","metadata":{"vfs":{"path":"a.txt","kernel":"text"}}}]}"""
    assert(
      err(ipynbTree.Format.default.read(markedUnknown)) ==
        ipynbTree.IpynbTreeError.Mapping(
          ipynbTree.MappingError
            .UnsupportedCell(CellIndex.Zero, must(UnknownCellType.parse("mystery")))
        )
    )

    // FileTrees.convertTree distinguishes ReadFailed vs WriteFailed
    assert(
      err(FileTrees.convertTree("{not json", ipynbTree.Format.default, dibTree.Format.standard))
        .isInstanceOf[TreeConversionError.ReadFailed[?, ?]]
    )
  }

  "R180 R181 R182 R183 Converter unused-default rule, kernelspec->language_info fallback, hasExtraCellMetadata, and Kyo Abort" in {
    // Unused unknown kernelspec does NOT fail when every code cell carries polyglot_notebook.kernelName
    val explicitCodeJson =
      """{
        |  "nbformat": 4,
        |  "nbformat_minor": 4,
        |  "metadata": {"kernelspec": {"name": "nonexistent", "display_name": "Nope"}},
        |  "cells": [
        |    {"cell_type": "code", "metadata": {"polyglot_notebook": {"kernelName": "fsharp"}}, "source": "1", "execution_count": null, "outputs": []},
        |    {"cell_type": "markdown", "metadata": {"polyglot_notebook": {"kernelName": "markdown"}}, "source": "# Hi"},
        |    {"cell_type": "raw", "metadata": {"polyglot_notebook": {"kernelName": "text"}}, "source": "raw"}
        |  ]
        |}""".stripMargin
    val explicitNb = must(nb.NbFormat.parse(explicitCodeJson))
    val convStrict = Converter.standard(LossPolicy.Reject)
    val dibRes = must(convStrict.toDib(explicitNb))
    assert(dibRes.losses.isEmpty)
    assert(
      dibRes.notebook.cells.map(_.kernel) == Vector(
        sourceDib.KernelName.FSharp,
        sourceDib.KernelName.Markdown,
        sourceDib.KernelName.Text
      )
    )

    // Fallback: unknown kernelspec.name falls back to language_info.name
    val fallbackJson =
      """{
        |  "nbformat": 4,
        |  "nbformat_minor": 4,
        |  "metadata": {
        |    "kernelspec": {"name": "custom_fs_kernel", "display_name": "F#"},
        |    "language_info": {"name": "fsharp"}
        |  },
        |  "cells": [
        |    {"cell_type": "code", "metadata": {}, "source": "let x = 1", "execution_count": null, "outputs": []}
        |  ]
        |}""".stripMargin
    val fallbackRes = must(convStrict.toDib(must(nb.NbFormat.parse(fallbackJson))))
    assert(fallbackRes.notebook.cells.head.kernel == sourceDib.KernelName.FSharp)

    // Both kernelspec.name and language_info.name unknown -> fails with UnknownKernel(kernelspecName)
    val unknownFallbackJson =
      """{
        |  "nbformat": 4,
        |  "nbformat_minor": 4,
        |  "metadata": {
        |    "kernelspec": {"name": "missing_ks", "display_name": "Missing"},
        |    "language_info": {"name": "missing_lang"}
        |  },
        |  "cells": [
        |    {"cell_type": "code", "metadata": {}, "source": "1", "execution_count": null, "outputs": []}
        |  ]
        |}""".stripMargin
    assert(
      err(convStrict.toDib(must(nb.NbFormat.parse(unknownFallbackJson)))) ==
        ConversionError.Dib(sourceDib.FormatError.UnknownKernel("missing_ks"))
    )

    // toJupyter reports NotebookKernelMetadata ONLY when overwriting a different kernelInfo
    val metaWithOldInfo = must(
      Metadata.parse(
        """{"polyglot_notebook":{"kernelInfo":{"defaultKernelName":"csharp","items":[]}}}"""
      )
    )
    val dibWithOldInfo = must(sourceDib.Codec.lossless.notebook(Vector.empty, metaWithOldInfo))
    assert(
      err(convStrict.toJupyter(dibWithOldInfo)) ==
        ConversionError.Lossy(NonEmptyChunk.one(Loss.NotebookKernelMetadata))
    )

    // toJupyter updates authoritative top-level kernelInfo when present so round-trip resolves custom kernels
    val scalaKernel = sourceDib.KernelInfo(
      must(sourceDib.KernelName.parse("scala")),
      Vector(must(sourceDib.KernelName.parse("sc"))),
      Some(sourceDib.LanguageName.of("Scala"))
    )
    val scalaCodec = must(sourceDib.Codec.lossless.withKernel(scalaKernel))
    val dibWithTopLevel = must(
      scalaCodec.parse(
        """#!meta
          |{"kernelInfo":{"defaultKernelName":"csharp"}}
          |
          |#!scala
          |val answer = 42
          |""".stripMargin
      )
    )
    val scalaConv = must(Converter.standard(LossPolicy.SourceOnly).withKernel(scalaKernel))
    val jupyterExport = must(scalaConv.toJupyter(dibWithTopLevel))
    assert(jupyterExport.losses == Vector(Loss.NotebookKernelMetadata))
    assert(
      jupyterExport.notebook.metadata.get("kernelInfo") ==
        jupyterExport.notebook.metadata
          .get("polyglot_notebook")
          .collect { case obj: JsonValue.Obj => obj.get("kernelInfo") }
          .flatten
    )
    val roundTripped = must(Converter.standard(LossPolicy.SourceOnly).toDib(jupyterExport.notebook))
    assert(roundTripped.notebook.cells.map(_.kernel) == Vector(scalaKernel.name))
    assert(roundTripped.notebook.cells.map(_.source) == Vector("val answer = 42"))

    // Custom text default kernel works on Converter.withDefault
    val textConv = must(
      Converter.withDefault(
        sourceDib.KernelInfo(
          sourceDib.KernelName.Text,
          Vector(must(sourceDib.KernelName.parse("plain")))
        )
      )
    )
    assert(textConv.registry.resolve("plain").contains(sourceDib.KernelName.Text))

    // Kyo Abort convenience entrypoints compose cleanly
    val kyoResult = Abort
      .run[ConversionError] {
        textConv
          .toJupyterKyo(must(sourceDib.Codec.lossless.parse("#!md\nhi\n")))
          .map(_.notebook.cells.size)
      }
      .eval
    assert(kyoResult == Result.succeed(1))
  }
end NotebooksUnitTest
