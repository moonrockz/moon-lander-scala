package moonrockz.lander.notebooks.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.notebooks.*
import moonrockz.lander.notebooks.dib as sourceDib
import moonrockz.lander.notebooks.nbformat as nb
import scala.collection.mutable

/** Black-box conformance contract for shared navigation, cursors, CellView, and MIME queries. */
abstract class NavigationContract extends Test[Any]:
  def dibCodec: sourceDib.Codec = sourceDib.Codec.lossless
  def parseJupyter(json: String): Result[nb.FormatError, nb.Notebook] = nb.NbFormat.parse(json)

  protected def ok[E, A](r: Result[E, A]): A =
    r.getOrElse(sys.error(s"Unexpected failure: $r"))

  "Shared Cursor, NodePath, Control (Continue/SkipChildren/Stop), and fold work identically on DIB and nbformat" in {
    val dibNb = ok(
      dibCodec.parse(
        "#!csharp\n#!import a.cs\n#!time\n1\n#!md\n# Heading\n"
      )
    )
    val dibRoot = dibNb.root
    val dibCursor = dibNb.cursor
    assert(dibCursor.depth == 0)
    assert(dibCursor.path == NodePath.Root)
    assert(dibCursor.parent.isEmpty)
    val c0 = dibCursor.firstChild.get
    val c1 = c0.nextSibling.get
    assert(c1.previousSibling.map(_.node).contains(c0.node))
    assert(c1.nextSibling.isEmpty)
    assert(c0.path == NodePath.of(0))
    assert(c0.firstChild.get.path == NodePath.of(0, 0))
    assert(dibRoot.at(NodePath.of(0, 1)).contains(c0.lastChild.get.node))
    assert(dibRoot.at(NodePath.of(-1)).isEmpty)
    assert(dibRoot.at(NodePath.of(99)).isEmpty)

    // SkipChildren calls leave on pruned node; Stop halts immediately without pending leaves
    val events = mutable.ArrayBuffer.empty[String]
    sourceDib.Dib.walkCursor(dibRoot)(
      enter = c =>
        events += s"E:${c.path.render}"
        if c.path == NodePath.of(0) then Control.SkipChildren else Control.Continue
      ,
      leave = c => events += s"L:${c.path.render}"
    )
    assert(events.toVector == Vector("E:$", "E:$[0]", "L:$[0]", "E:$[1]", "L:$[1]", "L:$"))

    val stopEvents = mutable.ArrayBuffer.empty[String]
    sourceDib.Dib.walkCursor(dibRoot)(
      enter = c =>
        stopEvents += s"E:${c.path.render}"
        if c.path == NodePath.of(0, 0) then Control.Stop else Control.Continue
      ,
      leave = c => stopEvents += s"L:${c.path.render}"
    )
    assert(stopEvents.toVector == Vector("E:$", "E:$[0]", "E:$[0][0]"))

    // nbformat traversal, lexical attachments, CellView, and case-sensitive MIME queries
    val jupJson =
      """{
        |  "nbformat": 4,
        |  "nbformat_minor": 5,
        |  "metadata": {},
        |  "cells": [
        |    {
        |      "cell_type": "code",
        |      "id": "c0",
        |      "metadata": {},
        |      "source": "1",
        |      "execution_count": 1,
        |      "outputs": [
        |        {"output_type": "display_data", "data": {"application/json": null, "text/plain": ["a", "b"]}, "metadata": {}}
        |      ]
        |    },
        |    {
        |      "cell_type": "markdown",
        |      "id": "c1",
        |      "metadata": {},
        |      "source": "hi",
        |      "attachments": {
        |        "z.png": {"image/png": "ZZZ"},
        |        "a.png": {"image/png": "AAA"}
        |      }
        |    }
        |  ]
        |}""".stripMargin
    val jup = ok(parseJupyter(jupJson))
    val attChildren = jup.root.at(NodePath.of(1)).get.children
    assert(
      attChildren.map(_.kind) == Vector(
        NodeKind.Attachment(AttachmentName.of("a.png")),
        NodeKind.Attachment(AttachmentName.of("z.png"))
      )
    )
    assert(jup.cellsByMimeType(MimeType.ApplicationJson).size == 1)
    assert(jup.cellsByMimeType(MimeType.of("TEXT/PLAIN")).isEmpty)
    assert(jup.cellsByMimeType(MimeType.of("image/png")).size == 1)

    // Heterogeneous CellView collection across DIB and nbformat
    val views: Vector[CellView] = Vector(dibNb.cells.head.toCellView, jup.cells.head.toCellView)
    assert(views(0).mimeCapability.isEmpty)
    assert(views(1).mimeCapability.exists(_.hasMimeType(MimeType.TextPlain)))
  }
end NavigationContract
