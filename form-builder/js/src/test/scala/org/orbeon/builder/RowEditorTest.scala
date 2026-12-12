/**
 * Copyright (C) 2026 Orbeon, Inc.
 *
 * This program is free software; you can redistribute it and/or modify it under the terms of the
 * GNU Lesser General Public License as published by the Free Software Foundation; either version
 * 2.1 of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
 */
package org.orbeon.builder

import org.orbeon.builder.RowEditor.RowAction
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalatest.funspec.AnyFunSpecLike


class RowEditorTest extends AnyFunSpecLike {

  describe("RowEditor.rowActionForEventTargetOpt") {

    it("resolves row actions when the click target is the span or a nested SVG element") {
      val host = dom.document.createElementT("div")
      host.innerHTML =
        """<div class="fb-control-editor-left">
          |  <div>
          |    <span class="fb-row-action fb-row-insert-above">
          |      <svg viewBox="0 0 12 12" width="12" height="12" aria-hidden="true">
          |        <path d="M5.25 0.75H6.75V2.75Z"/>
          |        <rect x="1.25" y="7.75" width="9.5" height="3"/>
          |      </svg>
          |    </span>
          |    <span class="fb-row-action fb-row-delete">
          |      <svg viewBox="0 0 12 12" width="12" height="12" aria-hidden="true">
          |        <rect x="1" y="3.25" width="10" height="5.5"/>
          |      </svg>
          |    </span>
          |    <span class="fb-row-action fb-row-insert-below">
          |      <svg viewBox="0 0 12 12" width="12" height="12" aria-hidden="true">
          |        <path d="M5.25 5.75H6.75V7.75Z"/>
          |      </svg>
          |    </span>
          |  </div>
          |</div>""".stripMargin
      dom.document.body.appendChild(host)
      try {
        val insertAboveSpan = host.querySelector(".fb-row-insert-above")
        val insertAboveSvg  = host.querySelector(".fb-row-insert-above svg")
        val insertAbovePath = host.querySelector(".fb-row-insert-above path")
        val insertAboveRect = host.querySelector(".fb-row-insert-above rect")
        val deleteRect      = host.querySelector(".fb-row-delete rect")
        val insertBelowPath = host.querySelector(".fb-row-insert-below path")

        assert(insertAboveSvg.isInstanceOf[dom.Element])
        assert(! insertAboveSvg.isInstanceOf[dom.html.Element])
        assert(! insertAbovePath.isInstanceOf[dom.html.Element])

        assert(RowEditor.rowActionForEventTargetOpt(insertAboveSpan).contains(RowAction.InsertAbove))
        assert(RowEditor.rowActionForEventTargetOpt(insertAboveSvg).contains(RowAction.InsertAbove))
        assert(RowEditor.rowActionForEventTargetOpt(insertAbovePath).contains(RowAction.InsertAbove))
        assert(RowEditor.rowActionForEventTargetOpt(insertAboveRect).contains(RowAction.InsertAbove))
        assert(RowEditor.rowActionForEventTargetOpt(deleteRect).contains(RowAction.Delete))
        assert(RowEditor.rowActionForEventTargetOpt(insertBelowPath).contains(RowAction.InsertBelow))
        assert(RowEditor.rowActionForEventTargetOpt(host).isEmpty)
      } finally {
        host.remove()
      }
    }
  }
}
