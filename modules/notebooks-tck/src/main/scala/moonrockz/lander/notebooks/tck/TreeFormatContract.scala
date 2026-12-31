package moonrockz.lander.notebooks.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.notebooks.*
import moonrockz.lander.notebooks.dib.{KernelInfo, KernelName}
import moonrockz.lander.notebooks.files.*
import moonrockz.lander.notebooks.files.dib as dibTree
import moonrockz.lander.notebooks.files.ipynb as ipynbTree
import moonrockz.lander.testkit.must

/** Black-box conformance contract for virtual notebook file trees (`R176`–`R179`). */
abstract class TreeFormatContract extends Test[Any]:
  def dibTreeFormat: dibTree.Format = dibTree.Format.standard
  def ipynbTreeFormat: ipynbTree.Format = ipynbTree.Format.default

  protected def err[E, A](r: Result[E, A]): E =
    r match
      case Result.Failure(e) => e
      case other => sys.error(s"Expected failure, got: $other")

  "R176 TreePath enforces all six portability rules and FileTree infers parents while rejecting collisions" in {
    assert(err(TreePath.parse("")) == TreeError.InvalidPath("", PathRule.Empty))
    assert(err(TreePath.parse("/abs")) == TreeError.InvalidPath("/abs", PathRule.Absolute))
    assert(err(TreePath.parse("C:/win")) == TreeError.InvalidPath("C:/win", PathRule.Absolute))
    assert(err(TreePath.parse("a\\b")) == TreeError.InvalidPath("a\\b", PathRule.Backslash))
    assert(err(TreePath.parse("a\nb")) == TreeError.InvalidPath("a\nb", PathRule.ControlCharacter))
    assert(
      err(TreePath.parse("a\u0000b")) == TreeError.InvalidPath(
        "a\u0000b",
        PathRule.ControlCharacter
      )
    )
    assert(err(TreePath.parse("a//b")) == TreeError.InvalidPath("a//b", PathRule.EmptySegment))
    assert(err(TreePath.parse("a/")) == TreeError.InvalidPath("a/", PathRule.EmptySegment))
    assert(err(TreePath.parse("./a")) == TreeError.InvalidPath("./a", PathRule.DotSegment))
    assert(err(TreePath.parse("a/../b")) == TreeError.InvalidPath("a/../b", PathRule.DotSegment))

    val p = must(TreePath.parse("src/main/App.scala"))
    assert(p.parent.contains(must(TreePath.parse("src/main"))))
    assert(p.parent.flatMap(_.parent).contains(must(TreePath.parse("src"))))
    assert(p.parent.flatMap(_.parent).flatMap(_.parent).isEmpty)

    val emptyDir = must(TreePath.parse("empty/sub"))
    val f = TextFile(p, "line1\r\nline2\rline3", KernelName.Text)
    assert(f.source == "line1\nline2\nline3")
    val tree = must(FileTree.create(Vector(f), Vector(emptyDir, emptyDir)))
    assert(tree.explicitDirectories == Vector(emptyDir))
    assert(tree.directories.contains(must(TreePath.parse("src"))))
    assert(tree.directories.contains(must(TreePath.parse("src/main"))))
    assert(tree.directories.contains(must(TreePath.parse("empty"))))
    assert(tree.file(p).contains(f))

    // Duplicate file and file/directory collision rejected
    assert(err(FileTree.create(Vector(f, f))) == TreeError.DuplicatePath(p))
    val parentFile = TextFile(must(TreePath.parse("src")), "oops", KernelName.Text)
    assert(
      err(FileTree.create(Vector(parentFile, f))) == TreeError.FileDirectoryConflict(
        must(TreePath.parse("src"))
      )
    )
  }

  "R177 DIB tree format projects #!file and #!tree manifests, preserves quoted paths, and rejects bad kernels" in {
    val fmt = must(dibTreeFormat.withKernel(KernelInfo(must(KernelName.parse("scala")))))
    val spaced = must(TreePath.parse("docs/hello world.md"))
    val emptyDir = must(TreePath.parse("assets/empty dir"))
    val tree = must(
      FileTree.create(
        Vector(
          must(fmt.file(spaced, "\n# Notes\n\n#!import later\n", Some(KernelName.Md))),
          must(fmt.file(must(TreePath.parse("plain.txt")), "", Some(KernelName.Text)))
        ),
        Vector(emptyDir)
      )
    )
    val dibText = must(fmt.write(tree))
    val reread = must(fmt.read(dibText))
    assert(reread == tree)

    // Reserved `tree` kernel and non-canonical alias refused on export
    val reservedTree =
      must(FileTree.create(Vector(TextFile(must(TreePath.parse("bad.txt")), "x", KernelName.Tree))))
    assert(
      err(fmt.toNotebook(reservedTree)) ==
        dibTree.DibTreeError.Declaration(dibTree.DeclarationError.ReservedKernel(KernelName.Tree))
    )
    val aliasTree = must(
      FileTree.create(
        Vector(TextFile(must(TreePath.parse("alias.cs")), "x", must(KernelName.parse("c#"))))
      )
    )
    assert(
      err(fmt.toNotebook(aliasTree)) ==
        dibTree.DibTreeError.Declaration(
          dibTree.DeclarationError.NonCanonicalKernel(
            moonrockz.lander.notebooks.dib.AliasKernelName
              .fromKernelName(must(KernelName.parse("c#"))),
            KernelName.CSharp
          )
        )
    )
  }

  "R178 R179 Jupyter VFS v1 format round-trips and FileTrees.convertTree bridges DIB and ipynb losslessly" in {
    val fmtDib = dibTreeFormat
    val fmtIpynb = ipynbTreeFormat
    val tree = must(
      FileTree.create(
        Vector(
          must(
            fmtDib.file(must(TreePath.parse("README.md")), "# Hello\n", Some(KernelName.Markdown))
          ),
          must(fmtDib.file(must(TreePath.parse("notes.txt")), "plain\n\n", Some(KernelName.Text))),
          must(
            fmtDib.file(
              must(TreePath.parse("src/Program.cs")),
              "Console.WriteLine(1);",
              Some(KernelName.CSharp)
            )
          )
        ),
        Vector(must(TreePath.parse("empty")))
      )
    )

    val dibDoc = must(fmtDib.write(tree))
    val ipynbDoc = must(FileTrees.convertTree(dibDoc, fmtDib, fmtIpynb))
    val backDib = must(FileTrees.convertTree(ipynbDoc, fmtIpynb, fmtDib))
    assert(must(fmtDib.read(backDib)) == tree)
    assert(must(fmtIpynb.read(ipynbDoc)) == tree)
  }
end TreeFormatContract
