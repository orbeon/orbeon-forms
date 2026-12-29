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
import org.orbeon.xforms.CleanDocumentBody
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike

import scala.scalajs.js


class PopoverSelectPickerTest extends AnyFunSpecLike with CleanDocumentBody {

  // jsdom has no layout, no `matchMedia`, and no `scrollIntoView()`: provide what the picker calls
  locally {
    val window = dom.window.asInstanceOf[js.Dynamic]
    if (js.isUndefined(window.matchMedia))
      window.matchMedia = ((_: String) => js.Dynamic.literal(matches = false)): js.Function1[String, js.Dynamic]
    if (js.isUndefined(window.requestAnimationFrame))
      window.requestAnimationFrame = ((callback: js.Function1[Double, Unit]) => { callback(0); 0 }): js.Function1[js.Function1[Double, Unit], Int]
    val elementPrototype = js.Dynamic.global.Element.prototype
    if (js.isUndefined(elementPrototype.scrollIntoView))
      elementPrototype.scrollIntoView = (() => ()): js.Function0[Unit]
  }

  override protected def afterEach(): Unit =
    try PopoverSelectPicker.close(restoreFocus = false)
    finally super.afterEach()

  private val Items =
    List("Apple", "Banana", "Cherry").map(label => PopoverSelectPicker.Item(value = label.toLowerCase, label = label))

  // Returns the popover
  private def openPicker(clearLabel: String = "Clear"): html.Element = {
    dom.document.body.innerHTML =
      """<span id="host">
        |  <span id="label">Fruit</span>
        |  <button id="trigger" type="button" role="combobox" aria-labelledby="label"></button>
        |</span>""".stripMargin
    PopoverSelectPicker.open(
      PopoverSelectPicker.Config(
        triggerBtn        = dom.document.getElementByIdT("trigger"),
        hostContainer     = dom.document.getElementByIdT("host"),
        searchPlaceholder = "Search…",
        emptyMessage      = "No matching choices",
        allLabel          = "All",
        clearLabel        = clearLabel,
        items             = Items,
        onSelect          = _ => ()
      )
    )
    dom.document.querySelectorT(".fr-select1-picker-popover")
  }

  describe("Searchable dropdown popover") {

    it("must use the given label for the button which clears the search field") {
      val popover = openPicker(clearLabel = "Effacer")
      assert(popover.querySelectorT(".fr-process-picker-clear-btn").getAttribute("aria-label") == "Effacer")
    }

    it("must name the listbox after the control") {
      val popover = openPicker()
      assert(popover.querySelectorT("[role=listbox]").getAttribute("aria-labelledby") == "label")
    }

    it("must restore focus to the trigger when closing via Escape or Tab") {
      for (keyName <- List("Escape", "Tab")) {
        val popover = openPicker()
        val trigger = dom.document.getElementByIdT("trigger")
        popover.dispatchEvent(
          new dom.KeyboardEvent("keydown", new dom.KeyboardEventInit { key = keyName; bubbles = true; cancelable = true })
        )
        assert(! PopoverSelectPicker.isOpenFor(trigger))
        assert(dom.document.querySelector(".fr-select1-picker-popover") == null)
        assert(dom.document.activeElement == trigger)
      }
    }
  }

  describe("Searchable dropdown trigger") {

    it("must expose required, and invalid only once visited, as the native controls do") {
      dom.document.body.innerHTML =
        """<span id="container" class="xbl-component"><button id="trigger" type="button" role="combobox"></button></span>"""
      val container = dom.document.getElementByIdT("container")
      val trigger   = dom.document.getElementByIdT("trigger")

      def ariaAfterSync(classes: String): (Option[String], Option[String]) = {
        container.className = s"xbl-component $classes"
        PopoverSelectPicker.syncTriggerRequiredAndInvalid(container, trigger)
        (trigger.attValueOpt("aria-required"), trigger.attValueOpt("aria-invalid"))
      }

      assert(ariaAfterSync("")                                              == (None,         None))
      assert(ariaAfterSync("xforms-required xforms-invalid")                == (Some("true"), None))
      assert(ariaAfterSync("xforms-required xforms-invalid xforms-visited") == (Some("true"), Some("true")))
      assert(ariaAfterSync("xforms-required xforms-visited")                == (Some("true"), None))
      assert(ariaAfterSync("xforms-visited")                                == (None,         None))
    }
  }
}
