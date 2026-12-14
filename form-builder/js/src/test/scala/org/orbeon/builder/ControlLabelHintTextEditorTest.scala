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

  describe("ControlLabelHintTextEditor.syncTriggerPlaceholders") {

    it("sets localized placeholder on editable grid cell buttons only and strips it in view mode") {
      val host = dom.document.createElementT("div")
      host.innerHTML =
        """
          |<div class="fb-messages">
          |  <span class="fb-message-enter-label">Click to enter a label</span>
          |</div>
          |<div class="fb-toolbox">
          |  <span class="xforms-trigger"><button id="toolbox-btn" class="btn"></button></span>
          |</div>
          |<div class="fb-main">
          |  <div class="fr-grid fr-editable">
          |    <div class="fr-grid-td">
          |      <span class="xforms-control xforms-trigger xforms-trigger-appearance-full">
          |        <button id="full-btn" class="btn"></button>
          |      </span>
          |    </div>
          |    <div class="fr-grid-td">
          |      <span class="xforms-control xforms-trigger xforms-trigger-appearance-minimal">
          |        <button id="link-btn" class="btn-link"></button>
          |      </span>
          |    </div>
          |    <div class="fr-grid-td">
          |      <div class="xbl-component xbl-fr-yesno-input">
          |        <span class="xforms-trigger"><button id="nested-btn" class="btn"></button></span>
          |      </div>
          |    </div>
          |  </div>
          |  <div class="fr-grid">
          |    <div class="fr-grid-td">
          |      <span class="xforms-control xforms-trigger">
          |        <button id="readonly-grid-btn" class="btn"></button>
          |      </span>
          |    </div>
          |  </div>
          |</div>
          |""".stripMargin
      dom.document.body.appendChild(host)
      try {
        ControlLabelHintTextEditor.syncTriggerPlaceholders(host)

        val fullBtn         = host.querySelectorT("#full-btn")
        val linkBtn         = host.querySelectorT("#link-btn")
        val nestedBtn       = host.querySelectorT("#nested-btn")
        val readonlyGridBtn = host.querySelectorT("#readonly-grid-btn")
        val toolboxBtn      = host.querySelectorT("#toolbox-btn")

        assert(fullBtn.getAttribute("data-fb-label-placeholder") == "Click to enter a label")
        assert(linkBtn.getAttribute("data-fb-label-placeholder") == "Click to enter a label")
        assert(nestedBtn.getAttribute("data-fb-label-placeholder") == null)
        assert(readonlyGridBtn.getAttribute("data-fb-label-placeholder") == null)
        assert(toolboxBtn.getAttribute("data-fb-label-placeholder") == null)

        assert(ControlLabelHintTextEditor.isTriggerButton(fullBtn))
        assert(ControlLabelHintTextEditor.isTriggerButton(linkBtn))
        assert(! ControlLabelHintTextEditor.isTriggerButton(nestedBtn))
        assert(! ControlLabelHintTextEditor.isTriggerButton(readonlyGridBtn))
        assert(! ControlLabelHintTextEditor.isTriggerButton(toolboxBtn))

        // Language change updates placeholder
        host.querySelectorT(".fb-message-enter-label").textContent = "Cliquez pour saisir un libellé"
        ControlLabelHintTextEditor.syncTriggerPlaceholders(host)
        assert(fullBtn.getAttribute("data-fb-label-placeholder") == "Cliquez pour saisir un libellé")

        // View mode removes placeholder
        host.classList.add("fr-mode-view")
        ControlLabelHintTextEditor.syncTriggerPlaceholders(host)
        assert(fullBtn.getAttribute("data-fb-label-placeholder") == null)
        assert(linkBtn.getAttribute("data-fb-label-placeholder") == null)
      } finally {
        dom.document.body.removeChild(host)
      }
    }
  }

  describe("ControlLabelHintTextEditor.computeTriggerEditorBounds") {

    it("sizes and anchors the inline editor cleanly across all horizontal alignments") {
      // Left-aligned narrow button expands to minimum width starting at button left
      assert(
        ControlLabelHintTextEditor.computeTriggerEditorBounds(
          buttonLeft     = 10.0,
          buttonWidth    = 45.0,
          cellInnerLeft  = 10.0,
          cellInnerWidth = 400.0,
          align          = "left"
        ) == (10.0, 220.0)
      )

      // Center-aligned narrow button stays centered over the button
      assert(
        ControlLabelHintTextEditor.computeTriggerEditorBounds(
          buttonLeft     = 187.5,
          buttonWidth    = 45.0,
          cellInnerLeft  = 10.0,
          cellInnerWidth = 400.0,
          align          = "center"
        ) == (100.0, 220.0)
      )

      // Right-aligned narrow button aligns right edge with button without overflowing cell
      assert(
        ControlLabelHintTextEditor.computeTriggerEditorBounds(
          buttonLeft     = 365.0,
          buttonWidth    = 45.0,
          cellInnerLeft  = 10.0,
          cellInnerWidth = 400.0,
          align          = "right"
        ) == (190.0, 220.0)
      )

      // Full-width button clamps to cell inner width
      assert(
        ControlLabelHintTextEditor.computeTriggerEditorBounds(
          buttonLeft     = 10.0,
          buttonWidth    = 400.0,
          cellInnerLeft  = 10.0,
          cellInnerWidth = 400.0,
          align          = "full"
        ) == (10.0, 400.0)
      )

      // Narrow cell clamps width to cell inner width and left to cell inner left
      assert(
        ControlLabelHintTextEditor.computeTriggerEditorBounds(
          buttonLeft     = 30.0,
          buttonWidth    = 60.0,
          cellInnerLeft  = 10.0,
          cellInnerWidth = 120.0,
          align          = "center"
        ) == (10.0, 120.0)
      )

      // Wider button reserves extra room for the HTML checkbox
      assert(
        ControlLabelHintTextEditor.computeTriggerEditorBounds(
          buttonLeft     = 10.0,
          buttonWidth    = 250.0,
          cellInnerLeft  = 10.0,
          cellInnerWidth = 400.0,
          align          = "left"
        ) == (10.0, 278.0)
      )
    }
  }
}
