package moonrockz.lander.notebooks.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.notebooks.*
import moonrockz.lander.notebooks.dib.*

/** Black-box conformance contract for DIB source round-trip and configured codec (`R170`–`R175`).
  */
abstract class DibCodecContract extends Test[Any]:
  def standardNormalizedCodec: Codec = Codec.standard(SourceMode.Normalized)
  def standardLosslessCodec: Codec = Codec.lossless
  def customCodec(default: KernelDescriptor, mode: SourceMode): Result[FormatError, Codec] =
    Codec.withDefault(default, mode)

  protected def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  protected def err[E, A](r: Result[E, A]): E =
    r match
      case Result.Failure(e) => e
      case other => sys.error(s"Expected failure, got: $other")

  "R170 Normalized mode strips BOM, trims empty boundary lines, retains whitespace-only lines, and canonicalizes aliases" in {
    val src = "\uFEFF#!c#\r\n\r\n  \r\nlet x = 1\r\n\r\n  \r\n\r\n#!md\r\n\r\n# Title\r\n\r\n"
    val nb = ok(standardNormalizedCodec.parse(src))
    assert(nb.cells.size == 2)
    assert(nb.cells(0).kernel == KernelName.CSharp)
    assert(nb.cells(0).source == "  \nlet x = 1\n\n  ")
    assert(nb.cells(1).kernel == KernelName.Markdown)
    assert(nb.cells(1).source == "# Title")

    val emptyNb = ok(standardNormalizedCodec.parse(""))
    assert(emptyNb.cells.size == 1)
    assert(emptyNb.cells(0).kernel == KernelName.CSharp)
    assert(emptyNb.cells(0).source == "")
  }

  "R171 Lossless mode preserves empty cells, leading/trailing blank lines, and zero-cell empty document" in {
    val codec = standardLosslessCodec
    assert(ok(codec.parse("")).cells.isEmpty)
    assert(ok(codec.parse("\uFEFF")).cells.isEmpty)
    val singleNewline = ok(codec.parse("\n"))
    assert(singleNewline.cells.size == 1 && singleNewline.cells(0).source == "")

    val emptyMd1 = ok(codec.parse("#!md\n"))
    val emptyMd2 = ok(codec.parse("#!md\n\n"))
    val oneBlankMd = ok(codec.parse("#!md\n\n\n"))
    assert(emptyMd1.cells.size == 1 && emptyMd1.cells(0).source == "")
    assert(emptyMd2.cells.size == 1 && emptyMd2.cells(0).source == "")
    assert(oneBlankMd.cells.size == 1 && oneBlankMd.cells(0).source == "\n")

    val cells = Vector(
      ok(codec.cell("\n\nhello\n\n", Some(KernelName.CSharp))),
      ok(codec.cell("", Some(KernelName.Markdown))),
      ok(codec.cell("", Some(KernelName.CSharp)))
    )
    val nb = ok(codec.notebook(cells))
    val rendered = ok(codec.write(nb))
    val reread = ok(codec.parse(rendered))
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
    val nb = ok(standardNormalizedCodec.parse(doc))
    assert(nb.registry.defaultKernel == ok(KernelName.parse("scala")))
    assert(nb.cells.size == 1)
    assert(nb.cells(0).kernel == ok(KernelName.parse("scala")))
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
    val protectedCell = ok(codec.cell("#!meta yaml\nkey: value", Some(KernelName.Markdown)))
    val nbProtected = ok(codec.notebook(Vector(protectedCell)))
    val written = ok(codec.write(nbProtected))
    assert(written.startsWith("#!meta\n\n{}\n"))
    assert(ok(codec.parse(written)) == nbProtected)
  }

  "R173 Embedded registered selectors fail with UnrepresentableSource while unregistered directives stay source" in {
    val codec = standardLosslessCodec
    val safeCell = ok(
      codec.cell("#!import helper.cs\n  #!csharp\nConsole.WriteLine(1);", Some(KernelName.CSharp))
    )
    val safeNb = ok(codec.notebook(Vector(safeCell)))
    assert(ok(codec.parse(ok(codec.write(safeNb)))) == safeNb)
    assert(safeCell.directives.size == 1)
    assert(safeCell.directives.head.name == ok(DirectiveName.parse("import")))
    assert(safeCell.directives.head.arguments == "helper.cs")
    assert(safeCell.directives.head.line == LineNumber.First)

    val badCell = ok(codec.cell("line1\n#!f#\nline3", Some(KernelName.CSharp)))
    val badNb = ok(codec.notebook(Vector(badCell)))
    assert(
      err(codec.write(badNb)) ==
        FormatError.UnrepresentableSource(CellIndex.Zero, LineNumber.unsafe(2))
    )
  }

  "R174 R175 Configured Codec is immutable, supports open KernelDescriptor, and rejects duplicates" in {
    final case class CustomDescriptor(kName: String, alts: Vector[String]) extends KernelDescriptor:
      def kernelInfo: KernelInfo =
        KernelInfo(
          ok(KernelName.parse(kName)),
          alts.map(a => ok(KernelName.parse(a))),
          Some(LanguageName.of("Custom"))
        )

    val base = ok(customCodec(CustomDescriptor("scala", Vector("sc")), SourceMode.Lossless))
    val extended = ok(base.withKernel(CustomDescriptor("rego", Vector("opa"))))
    assert(base.registry.resolve("rego").isEmpty)
    assert(extended.registry.resolve("opa").contains(ok(KernelName.parse("rego"))))
    assert(extended.registry.resolve("md").contains(KernelName.Markdown))
    assert(
      err(extended.withKernel(CustomDescriptor("other", Vector("sc")))) ==
        FormatError.DuplicateKernelName(ok(KernelName.parse("sc")))
    )

    val defaultCell = ok(extended.cell("val x = 1"))
    assert(defaultCell.kernel == ok(KernelName.parse("scala")))
    val nb = ok(
      extended.notebook(
        Vector(defaultCell, ok(extended.cell("allow := true", Some(ok(KernelName.parse("opa"))))))
      )
    )
    val roundtripped = ok(extended.parse(ok(extended.write(nb))))
    assert(roundtripped == nb)
  }
end DibCodecContract
