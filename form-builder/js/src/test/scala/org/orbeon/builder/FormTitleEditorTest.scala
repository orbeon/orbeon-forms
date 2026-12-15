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

import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike

import scala.collection.mutable.ListBuffer
import scala.scalajs.js


class FormTitleEditorTest extends AnyFunSpecLike {

  private def buildHost(initialTitle: String): html.Element = {
    val host = dom.document.createElementT("div")
    host.innerHTML =
      s"""
         |<div class="fb-messages">
         |  <span class="fb-message-enter-form-title">Click to enter a form title</span>
         |  <span class="fb-message-type-form-title">Type your form title</span>
         |  <span class="fb-message-form-title-label">Form Title</span>
         |</div>
         |<div class="fb-navbar navbar">
         |  <h1 id="top-navbar-title" class="fr-navbar-title">
         |    <span class="xforms-output"><span class="xforms-output-output">Form Builder</span></span>
         |  </h1>
         |</div>
         |<div class="fb-main">
         |  <div class="fb-main-inner">
         |    <div class="navbar navbar-inverse">
         |      <div class="navbar-inner">
         |        <div class="container">
         |          <h1 id="form-area-title" class="fr-navbar-title">
         |            <span class="xforms-control xforms-output"><span class="xforms-output-output">$initialTitle</span></span>
         |          </h1>
         |        </div>
         |      </div>
         |    </div>
         |  </div>
         |</div>
         |""".stripMargin
    dom.document.body.appendChild(host)
    host
  }

  private def dispatchKeyDown(
    target     : html.Element,
    key        : String,
    isComposing: Boolean = false,
    keyCode    : Int     = 0,
    timeStampOpt: Option[Double] = None
  ): dom.KeyboardEvent = {
    val init = js.Dynamic.literal(
      key         = key,
      bubbles     = true,
      cancelable  = true,
      isComposing = isComposing,
      keyCode     = keyCode
    ).asInstanceOf[dom.KeyboardEventInit]
    val ev = new dom.KeyboardEvent("keydown", init)
    timeStampOpt.foreach { ts =>
      js.Object.defineProperty(ev, "timeStamp", js.Dynamic.literal(value = ts).asInstanceOf[js.PropertyDescriptor])
    }
    target.dispatchEvent(ev)
    ev
  }

  describe("FormTitleEditor.syncFormTitle") {

    it("marks only the form-area navbar title editable, tracks empty state, and disables in view mode") {
      val host = buildHost("Auto Insurance Claim")
      try {
        FormTitleEditor.syncFormTitle(host)

        val topTitle  = host.querySelectorT("#top-navbar-title")
        val formTitle = host.querySelectorT("#form-area-title")

        assert(! topTitle.hasClass(FormTitleEditor.EditableClass))
        assert(topTitle.getAttribute(FormTitleEditor.TitlePlaceholderAttr) == null)

        assert(formTitle.hasClass(FormTitleEditor.EditableClass))
        assert(! formTitle.hasClass(FormTitleEditor.EmptyClass))
        assert(formTitle.getAttribute(FormTitleEditor.TitlePlaceholderAttr) == "Click to enter a form title")
        assert(formTitle.getAttribute("tabindex") == "0")

        // Empty title gets empty class
        formTitle.querySelectorT(".xforms-output-output").textContent = "   "
        FormTitleEditor.syncFormTitle(host)
        assert(formTitle.hasClass(FormTitleEditor.EmptyClass))

        // Language update updates placeholder attribute
        host.querySelectorT(".fb-message-enter-form-title").textContent = "Cliquez pour entrer un titre de formulaire"
        FormTitleEditor.syncFormTitle(host)
        assert(formTitle.getAttribute(FormTitleEditor.TitlePlaceholderAttr) == "Cliquez pour entrer un titre de formulaire")

        // View mode removes editable classes, placeholder attribute, and tabindex
        host.classList.add("fr-mode-view")
        FormTitleEditor.syncFormTitle(host)
        assert(! formTitle.hasClass(FormTitleEditor.EditableClass))
        assert(! formTitle.hasClass(FormTitleEditor.EmptyClass))
        assert(formTitle.getAttribute(FormTitleEditor.TitlePlaceholderAttr) == null)
        assert(formTitle.getAttribute("tabindex") == null)
      } finally {
        dom.document.body.removeChild(host)
      }
    }
  }

  describe("FormTitleEditor inline editing lifecycle") {

    it("commits on Enter and blur, skips no-op commits, cancels on Escape, and respects IME composition") {
      val host    = buildHost("Auto Insurance Claim")
      val commits = ListBuffer.empty[String]
      try {
        FormTitleEditor.syncFormTitle(host)
        val formTitle = host.querySelectorT("#form-area-title")
        val outputEl  = formTitle.querySelectorT(".xforms-output-output")

        // 1. Start edit and commit a new title with Enter
        FormTitleEditor.startEdit(formTitle, host, caretOffsetOpt = Some(4), onCommit = commits += _)
        assert(formTitle.hasClass(FormTitleEditor.EditingClass))
        assert(formTitle.getAttribute("tabindex") == null)

        val inputEl = formTitle.querySelectorT(s"input.${FormTitleEditor.InputClass}").asInstanceOf[html.Input]
        assert(inputEl.value == "Auto Insurance Claim")
        assert(inputEl.placeholder == "Type your form title")
        assert(inputEl.getAttribute("aria-label") == "Form Title")
        assert(inputEl.selectionStart == 4)
        assert(inputEl.selectionEnd == 4)

        // IME composing Enter must NOT end edit or commit
        inputEl.value = "Auto Claim"
        dispatchKeyDown(inputEl, "Enter", isComposing = true)
        assert(formTitle.hasClass(FormTitleEditor.EditingClass))
        assert(commits.isEmpty)

        // Safari keyCode 229 Enter must NOT end edit or commit
        dispatchKeyDown(inputEl, "Enter", isComposing = false, keyCode = 229)
        assert(formTitle.hasClass(FormTitleEditor.EditingClass))
        assert(commits.isEmpty)

        // Safari out-of-order compositionend within 50ms window must NOT commit
        val compEnd = new dom.Event("compositionend")
        js.Object.defineProperty(compEnd, "timeStamp", js.Dynamic.literal(value = 1000.0).asInstanceOf[js.PropertyDescriptor])
        inputEl.dispatchEvent(compEnd)
        dispatchKeyDown(inputEl, "Enter", isComposing = false, keyCode = 13, timeStampOpt = Some(1020.0))
        assert(formTitle.hasClass(FormTitleEditor.EditingClass))
        assert(commits.isEmpty)

        // Normal Enter after composition window commits and exits editing state
        dispatchKeyDown(inputEl, "Enter", isComposing = false, keyCode = 13, timeStampOpt = Some(1100.0))
        assert(! formTitle.hasClass(FormTitleEditor.EditingClass))
        assert(formTitle.getAttribute("tabindex") == "0")
        assert(outputEl.textContent == "Auto Claim")
        assert(commits.toList == List("Auto Claim"))

        // 2. Escape reverts edits without invoking commit callback
        FormTitleEditor.startEdit(formTitle, host, onCommit = commits += _)
        inputEl.value = "Discarded Title"
        dispatchKeyDown(inputEl, "Escape")
        assert(! formTitle.hasClass(FormTitleEditor.EditingClass))
        assert(outputEl.textContent == "Auto Claim")
        assert(commits.toList == List("Auto Claim"))

        // 3. Blur with unchanged value exits cleanly without invoking commit callback
        FormTitleEditor.startEdit(formTitle, host, onCommit = commits += _)
        inputEl.dispatchEvent(new dom.Event("blur"))
        assert(! formTitle.hasClass(FormTitleEditor.EditingClass))
        assert(commits.toList == List("Auto Claim"))

        // 4. Blur after clearing value marks title empty and commits empty string
        FormTitleEditor.startEdit(formTitle, host, onCommit = commits += _)
        inputEl.value = ""
        inputEl.dispatchEvent(new dom.Event("blur"))
        assert(formTitle.hasClass(FormTitleEditor.EmptyClass))
        assert(outputEl.textContent == "")
        assert(commits.toList == List("Auto Claim", ""))
      } finally {
        dom.document.body.removeChild(host)
      }
    }
  }

  describe("FormTitleEditor.computeClickedTextOffset") {

    it("resolves clicked character offset inside the output text node and ignores outside nodes") {
      val host     = buildHost("Auto Insurance Claim")
      val dynDoc   = dom.document.asInstanceOf[js.Dynamic]
      val prevPos  = dynDoc.caretPositionFromPoint
      val prevRng  = dynDoc.caretRangeFromPoint
      try {
        val formTitle = host.querySelectorT("#form-area-title")
        val outputEl  = formTitle.querySelectorT(".xforms-output-output")
        val textNode  = outputEl.firstChild

        dynDoc.caretPositionFromPoint =
          ((_: Double, _: Double) => js.Dynamic.literal(offsetNode = textNode, offset = 5)): js.Function2[Double, Double, js.Dynamic]
        assert(FormTitleEditor.computeClickedTextOffset(outputEl, 120.0, 40.0).contains(5))

        // Clicking outside the text node (on the h1 container itself) returns None so caret defaults to end
        dynDoc.caretPositionFromPoint =
          ((_: Double, _: Double) => js.Dynamic.literal(offsetNode = formTitle, offset = 0)): js.Function2[Double, Double, js.Dynamic]
        assert(FormTitleEditor.computeClickedTextOffset(outputEl, 450.0, 40.0).isEmpty)
      } finally {
        dynDoc.caretPositionFromPoint = prevPos
        dynDoc.caretRangeFromPoint    = prevRng
        dom.document.body.removeChild(host)
      }
    }
  }
}
