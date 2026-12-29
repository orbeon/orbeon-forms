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


class ProcessActionPickerTest extends AnyFunSpecLike with CleanDocumentBody {

  locally {
    val window = dom.window.asInstanceOf[js.Dynamic]
    if (js.isUndefined(window.matchMedia))
      window.matchMedia = ((_: String) => js.Dynamic.literal(matches = false)): js.Function1[String, js.Dynamic]
    if (js.isUndefined(window.requestAnimationFrame))
      window.requestAnimationFrame = ((callback: js.Function1[Double, Unit]) => { callback(0); 0 }): js.Function1[js.Function1[Double, Unit], Int]
    val elementPrototype = js.Dynamic.global.Element.prototype
    if (js.isUndefined(elementPrototype.scrollIntoView))
      elementPrototype.scrollIntoView = (() => ()): js.Function0[Unit]

    // Ensure `ProcessActionPicker` listeners are registered
    ProcessActionPicker
  }

  override protected def afterEach(): Unit =
    try PopoverSelectPicker.close(restoreFocus = false)
    finally super.afterEach()

  private def setupEditorDom(actionName: String = ""): (html.Element, html.Button, html.Input) = {
    dom.document.body.innerHTML =
      s"""<div class="xbl-fr-dialog-process-editor">
         |  <div class="fr-process-action-catalog"
         |       data-placeholder="Search actions…"
         |       data-empty-message="No matching actions"
         |       data-all-label="All"
         |       data-clear-label="Clear">
         |    <span data-cat-id="data" data-cat-short="Data" data-cat-label="Data"></span>
         |    <span data-action-name="save" data-action-label="Save" data-action-category="data" data-action-keywords=""></span>
         |    <span data-action-name="validate" data-action-label="Validate" data-action-category="data" data-action-keywords=""></span>
         |  </div>
         |  <div class="fr-process-action-picker-field"
         |       data-orbeon-action-name="$actionName"
         |       data-orbeon-has-def="${actionName.nonEmpty}"
         |       data-orbeon-readonly="false">
         |    <button type="button" class="fr-process-action-trigger" aria-expanded="false">
         |      <span class="fr-process-action-trigger-label"><output>Select an action…</output></span>
         |      <span class="fr-process-action-trigger-token"><output>$actionName</output></span>
         |    </button>
         |    <span class="xforms-control xforms-input fr-process-action-hidden-input">
         |      <input type="text" class="xforms-input-input" value="$actionName"/>
         |    </span>
         |  </div>
         |  <input id="other-input" type="text"/>
         |</div>""".stripMargin

    val fieldEl     = dom.document.querySelectorT(".fr-process-action-picker-field")
    val triggerBtn  = dom.document.querySelectorT(".fr-process-action-trigger").asInstanceOf[html.Button]
    val hiddenInput = dom.document.querySelectorT(".fr-process-action-hidden-input input").asInstanceOf[html.Input]
    (fieldEl, triggerBtn, hiddenInput)
  }

  describe("Process action picker focus and popover lifecycle") {

    it("must auto-open the picker on hidden input focus without bubbling focusout to document") {
      val (_, triggerBtn, hiddenInput) = setupEditorDom(actionName = "")

      var documentFocusOutCount = 0
      val docFocusOutListener: js.Function1[dom.FocusEvent, Unit] = (ev: dom.FocusEvent) => {
        if (ev.target == hiddenInput)
          documentFocusOutCount += 1
      }
      dom.document.addEventListener("focusout", docFocusOutListener)
      try {
        hiddenInput.focus()

        assert(PopoverSelectPicker.isOpenFor(triggerBtn))
        assert(documentFocusOutCount == 0)
        assert(dom.document.activeElement == dom.document.querySelectorT(".fr-process-picker-search-input"))
      } finally {
        dom.document.removeEventListener("focusout", docFocusOutListener)
      }
    }

    it("must close cleanly on Escape without re-opening the picker") {
      val (_, triggerBtn, hiddenInput) = setupEditorDom(actionName = "")

      hiddenInput.focus()
      assert(PopoverSelectPicker.isOpenFor(triggerBtn))

      val popoverEl = dom.document.querySelectorT(".fr-process-action-popover")
      popoverEl.dispatchEvent(new dom.KeyboardEvent("keydown", new dom.KeyboardEventInit { key = "Escape"; bubbles = true; cancelable = true }))

      assert(! PopoverSelectPicker.isOpenFor(triggerBtn))
      assert(dom.document.querySelector(".fr-process-action-popover") == null)
      assert(dom.document.activeElement == triggerBtn)
    }

    it("must close cleanly and commit the chosen action without re-opening the picker") {
      val (fieldEl, triggerBtn, hiddenInput) = setupEditorDom(actionName = "")

      hiddenInput.focus()
      assert(PopoverSelectPicker.isOpenFor(triggerBtn))

      val saveOption = dom.document.querySelectorAllT(".fr-process-picker-item").head
      saveOption.click()

      assert(! PopoverSelectPicker.isOpenFor(triggerBtn))
      assert(dom.document.querySelector(".fr-process-action-popover") == null)
      assert(dom.document.activeElement == triggerBtn)
      assert(fieldEl.attValueOpt("data-orbeon-action-name").contains("save"))
      assert(triggerBtn.querySelectorT(".fr-process-action-trigger-label output").textContent == "Save")
      assert(triggerBtn.querySelectorT(".fr-process-action-trigger-token output").textContent == "save")
    }

    it("must still propagate focusout when leaving the hidden input for an unrelated element") {
      val (_, _, hiddenInput) = setupEditorDom(actionName = "save")
      val otherInput          = dom.document.getElementByIdT("other-input")

      var documentFocusOutCount = 0
      val docFocusOutListener: js.Function1[dom.FocusEvent, Unit] = (ev: dom.FocusEvent) => {
        if (ev.target == hiddenInput)
          documentFocusOutCount += 1
      }
      dom.document.addEventListener("focusout", docFocusOutListener)
      try {
        hiddenInput.dispatchEvent(
          new dom.FocusEvent("focusout", new dom.FocusEventInit { relatedTarget = otherInput; bubbles = true })
        )
        assert(documentFocusOutCount == 1)
      } finally {
        dom.document.removeEventListener("focusout", docFocusOutListener)
      }
    }
  }
}
