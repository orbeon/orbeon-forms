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


class DialogItemsetTest extends AnyFunSpecLike {

  describe("DialogItemset.suggestValueFromLabel") {

    it("normalizes whitespace and lowercases labels") {
      assert(DialogItemset.suggestValueFromLabel("First Choice") == Some("first-choice"))
      assert(DialogItemset.suggestValueFromLabel("  Multiple   Spaces  ") == Some("multiple-spaces"))
      assert(DialogItemset.suggestValueFromLabel("   ").isEmpty)
    }
  }

  describe("DialogItemset.findToggleableCheckedRadio") {

    def withRadioDom(
      checked      : Boolean,
      disabled     : Boolean = false,
      controlClass : String  = "xforms-select1 xforms-select1-appearance-full"
    )(block: (html.Input, html.Label) => Unit): Unit = {
      val container = dom.document.createElement("div").asInstanceOf[html.Div]
      container.innerHTML =
        s"""<div id="dialog-itemsets" class="xbl-component xbl-fb-dialog-itemsets">
           |  <dialog class="xforms-dialog fb-dialog-itemsets">
           |    <div class="fb-itemset-selected">
           |      <span class="$controlClass">
           |        <label class="radio">
           |          <input type="radio" name="default-choice" value="1">
           |        </label>
           |      </span>
           |    </div>
           |  </dialog>
           |</div>""".stripMargin
      dom.document.body.appendChild(container)
      try {
        val radio = container.querySelector("input[type='radio']").asInstanceOf[html.Input]
        val label = container.querySelector("label.radio").asInstanceOf[html.Label]
        radio.checked  = checked
        radio.disabled = disabled
        block(radio, label)
      } finally {
        dom.document.body.removeChild(container)
      }
    }

    it("finds a checked, enabled radio directly and via its label") {
      withRadioDom(checked = true) { (radio, label) =>
        assert(DialogItemset.findToggleableCheckedRadio(radio).map(_._1).contains(radio))
        assert(DialogItemset.findToggleableCheckedRadio(label).map(_._1).contains(radio))
      }
    }

    it("returns None for an unchecked radio") {
      withRadioDom(checked = false) { (radio, label) =>
        assert(DialogItemset.findToggleableCheckedRadio(radio).isEmpty)
        assert(DialogItemset.findToggleableCheckedRadio(label).isEmpty)
      }
    }

    it("returns None for a disabled or readonly radio") {
      withRadioDom(checked = true, disabled = true) { (radio, _) =>
        assert(DialogItemset.findToggleableCheckedRadio(radio).isEmpty)
      }
      withRadioDom(checked = true, controlClass = "xforms-select1 xforms-select1-appearance-full xforms-readonly") { (radio, _) =>
        assert(DialogItemset.findToggleableCheckedRadio(radio).isEmpty)
      }
    }
  }
}
