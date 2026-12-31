package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.Result
import moonrockz.lander.notebooks.*
import moonrockz.lander.notebooks.conversion.*
import moonrockz.lander.notebooks.dib as sourceDib
import moonrockz.lander.notebooks.files.*
import moonrockz.lander.notebooks.files.dib as dibTree
import moonrockz.lander.notebooks.files.ipynb as ipynbTree
import moonrockz.lander.notebooks.nbformat as nb
import moonrockz.lander.testkit.must

final class NotebooksSteps extends ScalaDsl with EN:

  private def err[E, A](r: Result[E, A]): E =
    r match
      case Result.Failure(e) => e
      case other => sys.error(s"Expected failure, got: $other")

  final private case class DibJourneyState(
      baseCodec: sourceDib.Codec,
      extendedCodec: sourceDib.Codec,
      parsed: sourceDib.Notebook,
      roundTripped: sourceDib.Notebook,
      protectedText: String,
      protectedRoundTrip: sourceDib.Notebook,
      selectorConflict: sourceDib.FormatError,
      yamlHeaderError: sourceDib.FormatError
  )

  final private case class TreeJourneyState(
      tree: FileTree,
      dibText: String,
      ipynbText: String,
      roundTrippedFromIpynb: FileTree,
      reservedErr: dibTree.DibTreeError,
      aliasErr: dibTree.DibTreeError
  )

  final private case class ConvertJourneyState(
      dibToJup: Conversion[nb.Notebook],
      strictErr: ConversionError,
      relaxedRes: Conversion[sourceDib.Notebook],
      unknownErr: ConversionError,
      conflictErr: ConversionError,
      dibNodeCount: Int,
      jupMimeMatches: Int
  )

  private var dibState = Option.empty[DibJourneyState]
  private var treeState = Option.empty[TreeJourneyState]
  private var convertState = Option.empty[ConvertJourneyState]

  When(
    "a developer configures an immutable lossless DIB codec with custom kernel descriptors and parses a BOM-prefixed notebook with nested metadata"
  ) { () =>
    final case class LangDesc(name: String, aliases: Vector[String], lang: String)
        extends sourceDib.KernelDescriptor:
      def kernelInfo: sourceDib.KernelInfo =
        sourceDib.KernelInfo(
          must(sourceDib.KernelName.parse(name)),
          aliases.map(a => must(sourceDib.KernelName.parse(a))),
          Some(sourceDib.LanguageName.of(lang))
        )

    val base = must(sourceDib.Codec.lossless(LangDesc("scala", Vector("sc"), "Scala")))
    val extended = must(base.withKernel(LangDesc("rego", Vector("opa"), "Rego")))

    val raw =
      "\uFEFF#!meta\n\n{\"polyglot_notebook\":{\"kernelInfo\":{\"defaultKernelName\":\"scala\",\"items\":[{\"name\":\"scala\",\"aliases\":[\"sc\"],\"languageName\":\"Scala\"}]}}}\n" +
        "#!sc\n\nval x = 1\n\n" +
        "#!md\n\n" +
        "#!opa\nallow := true\n"
    val parsed = must(extended.parse(raw))
    val roundTripped = must(extended.parse(must(extended.write(parsed))))

    val metaCell = must(extended.cell("#!meta yaml\na: 1", Some(sourceDib.KernelName.Markdown)))
    val metaNb = must(extended.notebook(Vector(metaCell)))
    val protectedText = must(extended.write(metaNb))
    val protectedRoundTrip = must(extended.parse(protectedText))

    val badCell =
      must(extended.cell("ok\n#!opa\nboom", Some(must(sourceDib.KernelName.parse("scala")))))
    val selectorConflict = err(extended.write(must(extended.notebook(Vector(badCell)))))
    val yamlHeaderError = err(extended.parse("#!meta yaml\na: 1\n#!scala\n1\n"))

    dibState = Some(
      DibJourneyState(
        base,
        extended,
        parsed,
        roundTripped,
        protectedText,
        protectedRoundTrip,
        selectorConflict,
        yamlHeaderError
      )
    )
  }

  Then(
    "canonical aliases, empty cells, and leading or trailing blank lines survive lossless write and re-parse unchanged"
  ) { () =>
    val s = dibState.get
    assert(s.parsed.cells.size == 3)
    assert(s.parsed.cells(0).kernel == must(sourceDib.KernelName.parse("scala")))
    assert(s.parsed.cells(0).source == "\nval x = 1\n")
    assert(s.parsed.cells(1).kernel == sourceDib.KernelName.Markdown)
    assert(s.parsed.cells(1).source == "")
    assert(s.parsed.cells(2).kernel == must(sourceDib.KernelName.parse("rego")))
    assert(s.roundTripped == s.parsed)
  }

  And(
    "cells containing column-zero metadata headers emit a protective header while embedded registered selectors fail with UnrepresentableSource"
  ) { () =>
    val s = dibState.get
    assert(s.protectedText.startsWith("#!meta\n\n{}\n"))
    assert(s.protectedRoundTrip.cells.head.source == "#!meta yaml\na: 1")
    assert(
      s.selectorConflict ==
        sourceDib.FormatError.UnrepresentableSource(CellIndex.Zero, must(LineNumber.parse(2)))
    )
  }

  And(
    "unsupported non-JSON metadata headers return UnsupportedMetadataFormat without mutating the base codec"
  ) { () =>
    val s = dibState.get
    assert(
      s.yamlHeaderError ==
        sourceDib.FormatError.UnsupportedMetadataFormat(
          sourceDib.MetadataFormat.Yaml,
          must(LineNumber.parse(2))
        )
    )
    assert(s.baseCodec.registry.resolve("opa").isEmpty)
    assert(
      s.extendedCodec.registry.resolve("opa").contains(must(sourceDib.KernelName.parse("rego")))
    )
  }

  When(
    "a developer builds a validated FileTree with spaced paths, plain text files, and explicit empty directories"
  ) { () =>
    val dibFmt = dibTree.Format.standard
    val ipynbFmt = ipynbTree.Format.default

    val tree = must(
      FileTree.create(
        Vector(
          must(
            dibFmt.file(
              must(TreePath.parse("docs/hello world.md")),
              "# Hello\n",
              Some(sourceDib.KernelName.Markdown)
            )
          ),
          must(
            dibFmt.file(
              must(TreePath.parse("notes.txt")),
              "line1\r\nline2",
              Some(sourceDib.KernelName.Text)
            )
          ),
          must(
            dibFmt.file(
              must(TreePath.parse("src/App.cs")),
              "Console.WriteLine(1);",
              Some(sourceDib.KernelName.CSharp)
            )
          )
        ),
        Vector(must(TreePath.parse("assets/empty dir")))
      )
    )

    val dibText = must(dibFmt.write(tree))
    val ipynbText = must(FileTrees.convertTree(dibText, dibFmt, ipynbFmt))
    val backDib = must(FileTrees.convertTree(ipynbText, ipynbFmt, dibFmt))
    val roundTripped = must(dibFmt.read(backDib))

    val reservedErr = err(
      dibFmt.toNotebook(
        must(
          FileTree.create(
            Vector(TextFile(must(TreePath.parse("bad.txt")), "x", sourceDib.KernelName.Tree))
          )
        )
      )
    )
    val aliasErr = err(
      dibFmt.toNotebook(
        must(
          FileTree.create(
            Vector(
              TextFile(must(TreePath.parse("a.cs")), "x", must(sourceDib.KernelName.parse("c#")))
            )
          )
        )
      )
    )

    treeState =
      Some(TreeJourneyState(tree, dibText, ipynbText, roundTripped, reservedErr, aliasErr))
  }

  Then(
    "TreePath enforces all six portability rules and FileTree infers parent directories while rejecting duplicates and collisions"
  ) { () =>
    assert(err(TreePath.parse("")) == TreeError.InvalidPath("", PathRule.Empty))
    assert(err(TreePath.parse("/root")) == TreeError.InvalidPath("/root", PathRule.Absolute))
    assert(err(TreePath.parse("a\\b")) == TreeError.InvalidPath("a\\b", PathRule.Backslash))
    assert(err(TreePath.parse("a\nb")) == TreeError.InvalidPath("a\nb", PathRule.ControlCharacter))
    assert(err(TreePath.parse("a//b")) == TreeError.InvalidPath("a//b", PathRule.EmptySegment))
    assert(err(TreePath.parse("a/../b")) == TreeError.InvalidPath("a/../b", PathRule.DotSegment))

    val s = treeState.get
    assert(s.tree.directories.contains(must(TreePath.parse("docs"))))
    assert(s.tree.directories.contains(must(TreePath.parse("src"))))
    assert(s.tree.directories.contains(must(TreePath.parse("assets"))))
    val dupFile = s.tree.files.head
    assert(err(FileTree.create(Vector(dupFile, dupFile))) == TreeError.DuplicatePath(dupFile.path))
    val dirCollision = TextFile(must(TreePath.parse("docs")), "x", sourceDib.KernelName.Text)
    assert(
      err(FileTree.create(Vector(dirCollision, dupFile))) ==
        TreeError.FileDirectoryConflict(must(TreePath.parse("docs")))
    )
  }

  And(
    "DIB tree projection writes quoted manifests and files while refusing reserved tree or non-canonical alias kernels"
  ) { () =>
    val s = treeState.get
    assert(s.dibText.contains("#!directory \"assets/empty dir\""))
    assert(s.dibText.contains("#!file \"docs/hello world.md\""))
    assert(
      s.reservedErr ==
        dibTree.DibTreeError.Declaration(
          dibTree.DeclarationError.ReservedKernel(sourceDib.KernelName.Tree)
        )
    )
    assert(
      s.aliasErr ==
        dibTree.DibTreeError.Declaration(
          dibTree.DeclarationError.NonCanonicalKernel(
            sourceDib.AliasKernelName.fromKernelName(must(sourceDib.KernelName.parse("c#"))),
            sourceDib.KernelName.CSharp
          )
        )
    )
  }

  And(
    "FileTrees.convertTree converts DIB to Jupyter VFS v1 and back to DIB with an identical FileTree"
  ) { () =>
    val s = treeState.get
    assert(s.ipynbText.contains("\"vfs\""))
    assert(s.roundTrippedFromIpynb == s.tree)
  }

  When(
    "a developer converts a DIB notebook to Jupyter v4.5 and converts a Jupyter notebook with outputs, IDs, and attachments back to DIB"
  ) { () =>
    val strict = Converter.standard(LossPolicy.Reject)
    val relaxed = Converter.standard(LossPolicy.SourceOnly)

    val dibNb = must(
      sourceDib.Codec.lossless.parse("#!csharp\n#!import helper.cs\n1 + 1\n#!md\n# Title\n")
    )
    val dibToJup = must(strict.toJupyter(dibNb))

    val richJupJson =
      """{
        |  "nbformat": 4,
        |  "nbformat_minor": 5,
        |  "metadata": {"kernelspec": {"name": "csharp", "display_name": "C#"}},
        |  "cells": [
        |    {
        |      "cell_type": "code",
        |      "id": "c-0",
        |      "metadata": {"tags": ["calc"]},
        |      "source": "1 + 1",
        |      "execution_count": 2,
        |      "outputs": [{"output_type": "display_data", "data": {"text/plain": "2"}, "metadata": {}}]
        |    },
        |    {
        |      "cell_type": "markdown",
        |      "id": "c-1",
        |      "metadata": {},
        |      "source": "# Notes",
        |      "attachments": {"a.png": {"image/png": "AAA"}}
        |    }
        |  ]
        |}""".stripMargin
    val richJup = must(nb.NbFormat.parse(richJupJson))

    val strictErr = err(strict.toDib(richJup))
    val relaxedRes = must(relaxed.toDib(richJup))

    val unknownJup = must(
      nb.NbFormat.parse(
        """{"nbformat":4,"nbformat_minor":5,"metadata":{},"cells":[{"cell_type":"custom_future","id":"u0","metadata":{}}]}"""
      )
    )
    val unknownErr = err(relaxed.toDib(unknownJup))

    val conflictJup = must(
      nb.NbFormat.parse(
        """{"nbformat":4,"nbformat_minor":5,"metadata":{},"cells":[{"cell_type":"code","id":"c0","metadata":{},"source":"a\n#!csharp\nb","execution_count":null,"outputs":[]}]}"""
      )
    )
    val conflictErr = err(strict.toDib(conflictJup))

    val dibNodeCount = dibNb.fold(0)((acc, _) => acc + 1)
    val jupMimeMatches = richJup.cellsByMimeType(MimeType.TextPlain).size

    convertState = Some(
      ConvertJourneyState(
        dibToJup,
        strictErr,
        relaxedRes,
        unknownErr,
        conflictErr,
        dibNodeCount,
        jupMimeMatches
      )
    )
  }

  Then(
    "strict LossPolicy.Reject fails with a non-empty loss report while LossPolicy.SourceOnly succeeds with exact loss accounting"
  ) { () =>
    val s = convertState.get
    assert(s.dibToJup.losses.isEmpty)
    assert(s.dibToJup.notebook.cells.size == 2)
    s.strictErr match
      case ConversionError.Lossy(losses) =>
        assert(losses.size == 6)
        assert(losses.toVector.contains(Loss.Outputs(CellIndex.Zero)))
        assert(losses.toVector.contains(Loss.Attachments(must(CellIndex.parse(1)))))
      case other => sys.error(s"Expected Lossy, got $other")
    assert(s.relaxedRes.losses.size == 6)
    assert(s.relaxedRes.notebook.cells.size == 2)
  }

  And(
    "unknown cells fail with UnsupportedCell and embedded selector conflicts fail with UnrepresentableSource before loss rejection"
  ) { () =>
    val s = convertState.get
    assert(
      s.unknownErr ==
        ConversionError.UnsupportedCell(
          CellIndex.Zero,
          must(UnknownCellType.parse("custom_future"))
        )
    )
    assert(
      s.conflictErr ==
        ConversionError.Dib(
          sourceDib.FormatError.UnrepresentableSource(CellIndex.Zero, must(LineNumber.parse(2)))
        )
    )
  }

  And(
    "shared Cursor traversal, NodePath lookup, CellView, and case-sensitive MIME queries work consistently across DIB and nbformat"
  ) { () =>
    val s = convertState.get
    assert(s.dibNodeCount == 4) // root + 2 cells + 1 retained directive
    assert(s.jupMimeMatches == 1)
    val jupCellView = s.dibToJup.notebook.cells.head.toCellView
    val dibCellView = s.relaxedRes.notebook.cells.head.toCellView
    assert(jupCellView.mimeCapability.isDefined)
    assert(dibCellView.mimeCapability.isEmpty)
  }
end NotebooksSteps
