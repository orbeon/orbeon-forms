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
package org.orbeon.xbl

import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike


class HighlightBackdropTest extends AnyFunSpecLike {

  describe("Value shown by the highlights") {

    val Value = "/fr/{\r\n  fr:app-name()\n}/summary"

    def highlightedText(field: String): String = {
      val container = dom.document.createDivElement
      container.innerHTML =
        s"""
           |<div class="test-wrapper">
           |  <div class="test-backdrop"><div class="test-highlights"></div></div>
           |  $field
           |</div>
           |""".stripMargin
      dom.document.body.appendChild(container)
      try {
        HighlightBackdrop(container, "test").updateHighlights(identity, Some(Value))
        container.querySelectorT(".test-highlights").textContent
      } finally
        container.remove()
    }

    it("is on one line for an input, like the value which the browser shows") {
      assert(highlightedText("<input type='text'>") == "/fr/{  fr:app-name()}/summary")
    }

    it("keeps its lines for a textarea") {
      assert(highlightedText("<textarea></textarea>").linesIterator.size == 3)
    }
  }
}
