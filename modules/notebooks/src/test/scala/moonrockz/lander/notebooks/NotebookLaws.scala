package moonrockz.lander.notebooks

import kyo.Result
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.notebooks.dib as sourceDib
import moonrockz.lander.notebooks.files.*
import moonrockz.lander.notebooks.files.dib as dibTree
import moonrockz.lander.notebooks.files.ipynb as ipynbTree
import moonrockz.lander.notebooks.nbformat as nb

class NotebookLaws extends PropertyTest[Any]:
  private def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  private def intRange(maxExclusive: Int): Gen[Int] =
    Gen.int.map(i => (i & 0x7fffffff) % maxExclusive)

  private val safeSegChars: Vector[Char] =
    Vector('a', 'b', 'c', '0', '9', '-', '_', ' ')

  private val segmentGen: Gen[String] =
    for
      len <- intRange(6).map(_ + 1)
      chars <- Gen.list(Gen.oneOf(safeSegChars*))
    yield
      val raw = chars.take(len).mkString
      if raw == "." || raw == ".." || raw.isEmpty then "f" else raw

  private val treePathGen: Gen[TreePath] =
    for
      depth <- intRange(4).map(_ + 1)
      segs <- Gen.list(segmentGen)
    yield
      val joined = segs.take(depth).mkString("/")
      ok(TreePath.parse(if joined.isEmpty then "a" else joined))

  private val safeLineGen: Gen[String] =
    for
      len <- intRange(12)
      chars <- Gen.list(Gen.oneOf('a', 'b', '1', ' ', '\t', '-', '_'))
    yield chars.take(len).mkString

  private val safeSourceGen: Gen[String] =
    for
      count <- intRange(5)
      lines <- Gen.list(safeLineGen)
    yield lines.take(count).mkString("\n")

  private val standardKernelGen: Gen[sourceDib.KernelName] =
    Gen.oneOf(
      sourceDib.KernelName.CSharp,
      sourceDib.KernelName.FSharp,
      sourceDib.KernelName.Markdown,
      sourceDib.KernelName.Sql
    )

  "R176 TreePath.parse is idempotent and parent depth strictly decreases" -
    forAll(treePathGen) { path =>
      assert(ok(TreePath.parse(path.value)) == path)
      path.parent.foreach { p =>
        assert(p.value.length < path.value.length)
        assert(path.value.startsWith(p.value + "/"))
      }
    }

  "R171 Lossless DIB Codec write -> parse is an exact round-trip for arbitrary safe cells including empty cells" -
    forAll(safeSourceGen, safeSourceGen, standardKernelGen, standardKernelGen) { (s1, s2, k1, k2) =>
      val codec = sourceDib.Codec.lossless
      val cells = Vector(ok(codec.cell(s1, Some(k1))), ok(codec.cell(s2, Some(k2))))
      val nb = ok(codec.notebook(cells))
      val written = ok(codec.write(nb))
      val reparsed = ok(codec.parse(written))
      assert(reparsed == nb)
      assert(ok(codec.write(reparsed)) == written)
    }

  "R179 FileTrees.convertTree DIB -> ipynb -> DIB preserves the FileTree exactly" -
    forAll(
      safeSourceGen,
      safeSourceGen,
      Gen.oneOf(
        sourceDib.KernelName.CSharp,
        sourceDib.KernelName.Markdown,
        sourceDib.KernelName.Text
      )
    ) { (s1, s2, k1) =>
      val dibFmt = dibTree.Format.standard
      val ipynbFmt = ipynbTree.Format.default
      val tree = ok(
        FileTree.create(
          Vector(
            ok(dibFmt.file(ok(TreePath.parse("dir/file one.txt")), s1, Some(k1))),
            ok(dibFmt.file(ok(TreePath.parse("root.md")), s2, Some(sourceDib.KernelName.Markdown)))
          ),
          Vector(ok(TreePath.parse("empty/sub")))
        )
      )
      val dibDoc = ok(dibFmt.write(tree))
      val ipynbDoc = ok(FileTrees.convertTree(dibDoc, dibFmt, ipynbFmt))
      val backDib = ok(FileTrees.convertTree(ipynbDoc, ipynbFmt, dibFmt))
      assert(ok(dibFmt.read(backDib)) == tree)
    }

  "nbformat v4.5 render -> parse is an exact round-trip for code, markdown, and raw cells" -
    forAll(safeSourceGen, intRange(100)) { (src, ec) =>
      val c0 = ok(
        nb.Cell.create(
          nb.CellContent.Code(src, Some(ok(nb.ExecutionCount.fromInt(ec))), Vector.empty),
          Some(ok(nb.CellId.parse("c-0")))
        )
      )
      val c1 =
        ok(nb.Cell.create(nb.CellContent.Markdown(src, None), Some(ok(nb.CellId.parse("c-1")))))
      val c2 = ok(nb.Cell.create(nb.CellContent.Raw(src, None), Some(ok(nb.CellId.parse("c-2")))))
      val doc = ok(nb.Notebook.create(Vector(c0, c1, c2)))
      val rendered = doc.render
      assert(ok(nb.NbFormat.parse(rendered)) == doc)
    }

  "Shared Cursor fold and Navigation.at agree on every visited node" -
    forAll(safeSourceGen, safeSourceGen) { (s1, s2) =>
      val codec = sourceDib.Codec.lossless
      val nb = ok(
        codec.notebook(
          Vector(
            ok(codec.cell("#!import x\n" + s1, Some(sourceDib.KernelName.CSharp))),
            ok(codec.cell(s2, Some(sourceDib.KernelName.Markdown)))
          )
        )
      )
      val root = nb.root
      val checked = nb.fold(true) { (acc, cursor) =>
        acc && root.at(cursor.path).contains(cursor.node)
      }
      assert(checked)
    }
end NotebookLaws
