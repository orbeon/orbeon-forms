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

import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike


class DynamicChoicesPlaceholderTest extends AnyFunSpecLike {

  describe("DynamicChoicesPlaceholder.syncAll") {

    it("must populate localized labels onto `.xforms-items` and clear them when switched back to static choices") {
      val host = dom.document.createElement("div").asInstanceOf[html.Div]
      host.innerHTML =
        """
          |<div class="fb-messages">
          |  <span class="fb-message-choices-dataset">Choices from dataset</span>
          |  <span class="fb-message-choices-repeat">Choices from repeat</span>
          |  <span class="fb-message-choices-xpath">Choices from XPath</span>
          |</div>
          |<div class="fb-main">
          |  <span id="seg-ctrl" class="xbl-component xbl-fr-segmented-select1" data-fb-choices-source="dataset" data-fb-choices-detail="us-states">
          |    <span class="xforms-control xforms-select1 xforms-select1-appearance-full">
          |      <span id="seg-items" class="xforms-items"></span>
          |    </span>
          |  </span>
          |  <span id="cards-ctrl" class="xbl-component xbl-fr-cards-select1" data-fb-choices-source="repeat" data-fb-choices-detail="speakers">
          |    <span class="xforms-control xforms-select1 xforms-select1-appearance-full">
          |      <span id="cards-items" class="xforms-items"></span>
          |    </span>
          |  </span>
          |  <span id="radio-ctrl" class="xforms-control xforms-select1 xforms-select1-appearance-full" data-fb-choices-source="xpath" data-fb-choices-detail="">
          |    <span id="radio-items" class="xforms-items"></span>
          |  </span>
          |</div>
          |""".stripMargin

      DynamicChoicesPlaceholder.syncAll(host)

      val segItems   = host.querySelector("#seg-items").asInstanceOf[html.Element]
      val cardsItems = host.querySelector("#cards-items").asInstanceOf[html.Element]
      val radioItems = host.querySelector("#radio-items").asInstanceOf[html.Element]

      assert(segItems.getAttribute("data-fb-choices-label")   == "Choices from dataset: us-states")
      assert(segItems.getAttribute("title")                   == "Choices from dataset: us-states")
      assert(cardsItems.getAttribute("data-fb-choices-label") == "Choices from repeat: speakers")
      assert(radioItems.getAttribute("data-fb-choices-label") == "Choices from XPath")

      // Simulate switching `seg-ctrl` back to a static list
      val segCtrl = host.querySelector("#seg-ctrl").asInstanceOf[html.Element]
      segCtrl.removeAttribute("data-fb-choices-source")
      segCtrl.removeAttribute("data-fb-choices-detail")

      DynamicChoicesPlaceholder.syncAll(host)

      assert(! segItems.hasAttribute("data-fb-choices-label"))
      assert(! segItems.hasAttribute("title"))
      assert(cardsItems.getAttribute("data-fb-choices-label") == "Choices from repeat: speakers")
    }
  }
}
