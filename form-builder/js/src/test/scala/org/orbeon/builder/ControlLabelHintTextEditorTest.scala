/**
  * Copyright (C) 2026 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.builder

import org.orbeon.facades.TinyMce.TinyMceEditor
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike

import scala.scalajs.js


class ControlLabelHintTextEditorTest extends AnyFunSpecLike {

  private def stubVisibleRect(elem: html.Element, heightPx: Double): Unit = {
    val rect = js.Dynamic.literal(
      top    = 0.0,
      bottom = heightPx,
      left   = 0.0,
      right  = 1020.0,
      width  = 1020.0,
      height = heightPx
    )
    elem.asInstanceOf[js.Dynamic].getBoundingClientRect = (() => rect): js.Function0[js.Dynamic]
    elem.asInstanceOf[js.Dynamic].getClientRects        = (() => js.Array(rect)): js.Function0[js.Array[js.Dynamic]]
  }

  private def stubHiddenRect(elem: html.Element): Unit = {
    val rect = js.Dynamic.literal(top = 0.0, bottom = 0.0, left = 0.0, right = 0.0, width = 0.0, height = 0.0)
    elem.asInstanceOf[js.Dynamic].getBoundingClientRect = (() => rect): js.Function0[js.Dynamic]
    elem.asInstanceOf[js.Dynamic].getClientRects        = (() => js.Array[js.Dynamic]()): js.Function0[js.Array[js.Dynamic]]
  }

  describe("ControlLabelHintTextEditor.syncTargetHeightFromEditor") {

    it("preserves exact border-box outer height without double-counting border and padding") {
      val host = dom.document.createElementT("div")
      host.innerHTML =
        """
          |<div id="target" style="box-sizing: border-box; border: 1px solid transparent; padding: 1px;"></div>
          |<div id="editor" style="box-sizing: border-box; border: 1px solid transparent; padding: 1px;"></div>
          |""".stripMargin
      dom.document.body.appendChild(host)
      try {
        val target = host.querySelectorT("#target")
        val editor = host.querySelectorT("#editor")

        stubVisibleRect(editor, 117.78125)

        ControlLabelHintTextEditor.syncTargetHeightFromEditor(target, editor)

        assert(target.style.height == "117.78125px")
      } finally {
        dom.document.body.removeChild(host)
      }
    }

    it("does not overwrite target height while the editor element is hidden") {
      val host = dom.document.createElementT("div")
      host.innerHTML =
        """
          |<div id="target" style="box-sizing: border-box; height: 118px;"></div>
          |<div id="editor" style="display: none;"></div>
          |""".stripMargin
      dom.document.body.appendChild(host)
      try {
        val target = host.querySelectorT("#target")
        val editor = host.querySelectorT("#editor")

        stubHiddenRect(editor)

        ControlLabelHintTextEditor.syncTargetHeightFromEditor(target, editor)

        assert(target.style.height == "118px")
      } finally {
        dom.document.body.removeChild(host)
      }
    }
  }

  describe("ControlLabelHintTextEditor.placeCaretAtPoint") {

    it("sets collapsed selection at clicked text node and notifies editor") {
      val body = dom.document.createElementT("div")
      body.innerHTML = "<div><em>Architecture Day</em></div>"
      dom.document.body.appendChild(body)

      val dynDoc = dom.document.asInstanceOf[js.Dynamic]
      val prevCaretPos   = dynDoc.caretPositionFromPoint
      val prevCaretRange = dynDoc.caretRangeFromPoint

      var capturedRangeOpt: Option[dom.Range] = None
      var nodeChangedCount = 0

      val fakeEditor = js.Dynamic.literal(
        getBody     = (() => body): js.Function0[html.Element],
        nodeChanged = (() => { nodeChangedCount += 1 }): js.Function0[Unit],
        selection   = js.Dynamic.literal(
          setRng = ((r: dom.Range) => { capturedRangeOpt = Some(r) }): js.Function1[dom.Range, Unit]
        )
      ).asInstanceOf[TinyMceEditor]

      try {
        val textNode = body.querySelectorT("em").firstChild
        dynDoc.caretPositionFromPoint =
          ((_: Double, _: Double) => js.Dynamic.literal(offsetNode = textNode, offset = 5)): js.Function2[Double, Double, js.Dynamic]

        ControlLabelHintTextEditor.placeCaretAtPoint(fakeEditor, 200.0, 150.0)

        assert(capturedRangeOpt.exists(r => (r.startContainer eq textNode) && r.startOffset == 5 && r.collapsed))
        assert(nodeChangedCount == 1)

        // Clicking empty space resolving to the editor root itself must leave selection untouched
        capturedRangeOpt = None
        nodeChangedCount = 0
        dynDoc.caretPositionFromPoint =
          ((_: Double, _: Double) => js.Dynamic.literal(offsetNode = body, offset = 0)): js.Function2[Double, Double, js.Dynamic]

        ControlLabelHintTextEditor.placeCaretAtPoint(fakeEditor, 200.0, 180.0)

        assert(capturedRangeOpt.isEmpty)
        assert(nodeChangedCount == 0)
      } finally {
        dynDoc.caretPositionFromPoint = prevCaretPos
        dynDoc.caretRangeFromPoint    = prevCaretRange
        dom.document.body.removeChild(body)
      }
    }
  }
}
