package moonrockz.lander.notebooks.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.notebooks.*
import moonrockz.lander.notebooks.dib.*
import moonrockz.lander.testkit.must

/** Black-box conformance contract for DIB source round-trip and configured codec (`R170`–`R175`).
  */
abstract class DibCodecContract extends Test[Any]:
  def standardNormalizedCodec: Codec = Codec.standard(SourceMode.Normalized)
  def standardLosslessCodec: Codec = Codec.lossless
  def customCodec(default: KernelDescriptor, mode: SourceMode): Result[FormatError, Codec] =
    Codec.withDefault(default, mode)

  protected def err[E, A](r: Result[E, A]): E =
    r match
      case Result.Failure(e) => e
      case other => sys.error(s"Expected failure, got: $other")

  "R170 Normalized mode strips BOM, trims empty boundary lines, retains whitespace-only lines, and canonicalizes aliases" in {
    val src = "\uFEFF#!c#\r\n\r\n  \r\nlet x = 1\r\n\r\n  \r\n\r\n#!md\r\n\r\n# Title\r\n\r\n"
    val nb = must(standardNormalizedCodec.parse(src))
    assert(nb.cells.size == 2)
    assert(nb.cells(0).kernel == KernelName.CSharp)
    assert(nb.cells(0).source == "  \nlet x = 1\n\n  ")
    assert(nb.cells(1).kernel == KernelName.Markdown)
    assert(nb.cells(1).source == "# Title")

    val emptyNb = must(standardNormalizedCodec.parse(""))
    assert(emptyNb.cells.size == 1)
    assert(emptyNb.cells(0).kernel == KernelName.CSharp)
    assert(emptyNb.cells(0).source == "")
  }

  "R171 Lossless mode preserves empty cells, leading/trailing blank lines, and zero-cell empty document" in {
    val codec = standardLosslessCodec
    assert(must(codec.parse("")).cells.isEmpty)
    assert(must(codec.parse("\uFEFF")).cells.isEmpty)
    val singleNewline = must(codec.parse("\n"))
    assert(singleNewline.cells.size == 1 && singleNewline.cells(0).source == "")

    val emptyMd1 = must(codec.parse("#!md\n"))
    val emptyMd2 = must(codec.parse("#!md\n\n"))
    val oneBlankMd = must(codec.parse("#!md\n\n\n"))
    assert(emptyMd1.cells.size == 1 && emptyMd1.cells(0).source == "")
    assert(emptyMd2.cells.size == 1 && emptyMd2.cells(0).source == "")
    assert(oneBlankMd.cells.size == 1 && oneBlankMd.cells(0).source == "\n")

    val cells = Vector(
      must(codec.cell("\n\nhello\n\n", Some(KernelName.CSharp))),
      must(codec.cell("", Some(KernelName.Markdown))),
      must(codec.cell("", Some(KernelName.CSharp)))
    )
    val nb = must(codec.notebook(cells))
    val rendered = must(codec.write(nb))
    val reread = must(codec.parse(rendered))
    assert(reread == nb)
  }

  "R172 Metadata header precedence, nested kernelInfo, unsupported header rejection, and in-cell header protection" in {
    val doc =
      """#!meta
        |
        |{"polyglot_notebook":{"kernelInfo":{"defaultKernelName":"scala","items":[{"name":"scala","aliases":["sc"],"languageName":"Scala"}]}}}
        |
        |#!sc
        |val a = 42
        |""".stripMargin
    val nb = must(standardNormalizedCodec.parse(doc))
    assert(nb.registry.defaultKernel == must(KernelName.parse("scala")))
    assert(nb.cells.size == 1)
    assert(nb.cells(0).kernel == must(KernelName.parse("scala")))
    assert(nb.cells(0).source == "val a = 42")

    // Unsupported non-JSON metadata headers return structured UnsupportedMetadataFormat
    val yamlErr = err(standardNormalizedCodec.parse("#!meta yaml\nfoo: bar\n#!csharp\n1\n"))
    assert(
      yamlErr == FormatError.UnsupportedMetadataFormat(MetadataFormat.Yaml, LineNumber.unsafe(2))
    )
    val tomlErr = err(standardNormalizedCodec.parse("#!meta toml\na = 1\n"))
    assert(
      tomlErr == FormatError.UnsupportedMetadataFormat(MetadataFormat.Toml, LineNumber.unsafe(2))
    )
    val ionErr = err(standardNormalizedCodec.parse("#!meta ion\n{a: 1}\n"))
    assert(
      ionErr == FormatError.UnsupportedMetadataFormat(MetadataFormat.Ion, LineNumber.unsafe(2))
    )

    // Cell containing column-zero #!meta yaml emits protective #!meta\n\n{}\n header on write
    val codec = standardLosslessCodec
    val protectedCell = must(codec.cell("#!meta yaml\nkey: value", Some(KernelName.Markdown)))
    val nbProtected = must(codec.notebook(Vector(protectedCell)))
    val written = must(codec.write(nbProtected))
    assert(written.startsWith("#!meta\n\n{}\n"))
    assert(must(codec.parse(written)) == nbProtected)
  }

  "R173 Embedded registered selectors fail with UnrepresentableSource while unregistered directives stay source" in {
    val codec = standardLosslessCodec
    val safeCell = must(
      codec.cell("#!import helper.cs\n  #!csharp\nConsole.WriteLine(1);", Some(KernelName.CSharp))
    )
    val safeNb = must(codec.notebook(Vector(safeCell)))
    assert(must(codec.parse(must(codec.write(safeNb)))) == safeNb)
    assert(safeCell.directives.size == 1)
    assert(safeCell.directives.head.name == must(DirectiveName.parse("import")))
    assert(safeCell.directives.head.arguments == "helper.cs")
    assert(safeCell.directives.head.line == LineNumber.First)

    val badCell = must(codec.cell("line1\n#!f#\nline3", Some(KernelName.CSharp)))
    val badNb = must(codec.notebook(Vector(badCell)))
    assert(
      err(codec.write(badNb)) ==
        FormatError.UnrepresentableSource(CellIndex.Zero, LineNumber.unsafe(2))
    )
  }

  "R174 R175 Configured Codec is immutable, supports open KernelDescriptor, and rejects duplicates" in {
    final case class CustomDescriptor(kName: String, alts: Vector[String]) extends KernelDescriptor:
      def kernelInfo: KernelInfo =
        KernelInfo(
          must(KernelName.parse(kName)),
          alts.map(a => must(KernelName.parse(a))),
          Some(LanguageName.of("Custom"))
        )

    val base = must(customCodec(CustomDescriptor("scala", Vector("sc")), SourceMode.Lossless))
    val extended = must(base.withKernel(CustomDescriptor("rego", Vector("opa"))))
    assert(base.registry.resolve("rego").isEmpty)
    assert(extended.registry.resolve("opa").contains(must(KernelName.parse("rego"))))
    assert(extended.registry.resolve("md").contains(KernelName.Markdown))
    assert(
      err(extended.withKernel(CustomDescriptor("other", Vector("sc")))) ==
        FormatError.DuplicateKernelName(must(KernelName.parse("sc")))
    )

    val defaultCell = must(extended.cell("val x = 1"))
    assert(defaultCell.kernel == must(KernelName.parse("scala")))
    val nb = must(
      extended.notebook(
        Vector(
          defaultCell,
          must(extended.cell("allow := true", Some(must(KernelName.parse("opa")))))
        )
      )
    )
    val roundtripped = must(extended.parse(must(extended.write(nb))))
    assert(roundtripped == nb)
  }
end DibCodecContract
