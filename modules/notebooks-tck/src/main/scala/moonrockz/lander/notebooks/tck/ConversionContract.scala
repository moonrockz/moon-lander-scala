package moonrockz.lander.notebooks.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.notebooks.*
import moonrockz.lander.notebooks.conversion.*
import moonrockz.lander.notebooks.dib as sourceDib
import moonrockz.lander.notebooks.nbformat as nb

/** Black-box conformance contract for source notebook conversion (`R180`–`R183`). */
abstract class ConversionContract extends Test[Any]:
  def strictConverter: Converter = Converter.standard(LossPolicy.Reject)
  def sourceOnlyConverter: Converter = Converter.standard(LossPolicy.SourceOnly)

  protected def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  protected def err[E, A](r: Result[E, A]): E =
    r match
      case Result.Failure(e) => e
      case other => sys.error(s"Expected failure, got: $other")

  "R180 R181 DIB -> Jupyter preserves empty cells, kernel metadata, and plain text as raw cells" in {
    val conv = ok(
      strictConverter.withKernel(
        sourceDib.KernelInfo(
          ok(sourceDib.KernelName.parse("scala")),
          Vector(ok(sourceDib.KernelName.parse("sc"))),
          Some(sourceDib.LanguageName.of("Scala"))
        )
      )
    )
    val codec = ok(
      sourceDib.Codec.lossless
        .withKernel(sourceDib.KernelInfo(sourceDib.KernelName.Text))
        .flatMap(
          _.withKernel(
            sourceDib.KernelInfo(
              ok(sourceDib.KernelName.parse("scala")),
              Vector(ok(sourceDib.KernelName.parse("sc")))
            )
          )
        )
    )
    val dibNb = ok(
      codec.notebook(
        Vector(
          ok(codec.cell("# Title", Some(sourceDib.KernelName.Markdown))),
          ok(codec.cell("", Some(sourceDib.KernelName.Text))),
          ok(codec.cell("val n = 1", Some(ok(sourceDib.KernelName.parse("sc")))))
        )
      )
    )
    val res = ok(conv.toJupyter(dibNb))
    assert(res.losses.isEmpty)
    assert(res.notebook.cells.size == 3)
    assert(res.notebook.cells(0).kind == CellKind.Markdown)
    assert(res.notebook.cells(1).kind == CellKind.Raw)
    assert(res.notebook.cells(2).kind == CellKind.Code)
    assert(res.notebook.cells(0).id.contains(ok(nb.CellId.parse("cell-0"))))
    assert(ok(nb.NbFormat.parse(res.text)) == res.notebook)
  }

  "R182 LossPolicy.Reject fails with NonEmptyChunk[Loss] while SourceOnly converts with full loss report" in {
    val rawIpynb =
      """{
        |  "nbformat": 4,
        |  "nbformat_minor": 5,
        |  "x_root_ext": true,
        |  "metadata": {"kernelspec": {"name": "csharp", "display_name": "C#"}},
        |  "cells": [
        |    {
        |      "cell_type": "code",
        |      "id": "c-0",
        |      "metadata": {"tags": ["demo"]},
        |      "source": ["1 + 1"],
        |      "execution_count": 3,
        |      "outputs": [{"output_type": "stream", "name": "stdout", "text": "2\n"}],
        |      "x_cell_ext": 1
        |    },
        |    {
        |      "cell_type": "markdown",
        |      "id": "c-1",
        |      "metadata": {},
        |      "source": "# Doc",
        |      "attachments": {"a.txt": {"text/plain": "hi"}}
        |    }
        |  ]
        |}""".stripMargin
    val jup = ok(nb.NbFormat.parse(rawIpynb))

    val strictErr = err(strictConverter.toDib(jup))
    strictErr match
      case ConversionError.Lossy(losses) =>
        val vec = losses.toVector
        assert(vec.contains(Loss.NotebookExtensions))
        assert(vec.contains(Loss.CellIdentity(CellIndex.Zero)))
        assert(vec.contains(Loss.CellMetadata(CellIndex.Zero)))
        assert(vec.contains(Loss.CellExtensions(CellIndex.Zero)))
        assert(vec.contains(Loss.ExecutionCount(CellIndex.Zero)))
        assert(vec.contains(Loss.Outputs(CellIndex.Zero)))
        assert(vec.contains(Loss.Attachments(CellIndex.unsafe(1))))
      case other => fail(s"Expected Lossy, got $other")

    val relaxed = ok(sourceOnlyConverter.toDib(jup))
    assert(relaxed.losses.size == 8)
    assert(relaxed.notebook.cells.size == 2)
    assert(relaxed.notebook.cells(0).kernel == sourceDib.KernelName.CSharp)
    assert(relaxed.notebook.cells(1).kernel == sourceDib.KernelName.Markdown)
  }

  "R183 Unknown cells fail with UnsupportedCell and UnrepresentableSource precedes Lossy" in {
    val unknownCellJson =
      """{
        |  "nbformat": 4,
        |  "nbformat_minor": 5,
        |  "metadata": {},
        |  "cells": [{"cell_type": "future_widget", "id": "u-0", "metadata": {}, "payload": 1}]
        |}""".stripMargin
    val unknownNb = ok(nb.NbFormat.parse(unknownCellJson))
    assert(
      err(sourceOnlyConverter.toDib(unknownNb)) ==
        ConversionError.UnsupportedCell(CellIndex.Zero, ok(UnknownCellType.parse("future_widget")))
    )

    // Code cell with embedded #!csharp selector AND cell ID: UnrepresentableSource wins over Lossy
    val conflictJson =
      """{
        |  "nbformat": 4,
        |  "nbformat_minor": 5,
        |  "metadata": {},
        |  "cells": [
        |    {
        |      "cell_type": "code",
        |      "id": "c-0",
        |      "metadata": {},
        |      "source": "ok\n#!csharp\nsplit",
        |      "execution_count": null,
        |      "outputs": []
        |    }
        |  ]
        |}""".stripMargin
    val conflictNb = ok(nb.NbFormat.parse(conflictJson))
    assert(
      err(strictConverter.toDib(conflictNb)) ==
        ConversionError.Dib(
          sourceDib.FormatError.UnrepresentableSource(CellIndex.Zero, LineNumber.unsafe(2))
        )
    )
  }
end ConversionContract
