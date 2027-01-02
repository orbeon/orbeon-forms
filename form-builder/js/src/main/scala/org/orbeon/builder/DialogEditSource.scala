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

import org.orbeon.web.DomSupport.*
import org.orbeon.xbl.CodeMirror
import org.orbeon.xforms.facade.XBLCompanion
import org.orbeon.xforms.{EventListenerSupport, XFormsXbl}
import org.scalajs.dom.{Event, KeyboardEvent, html}

import scala.scalajs.js


object DialogEditSource {

  XFormsXbl.declareCompanion("fb|dialog-edit-source", js.constructorOf[DialogEditSourceCompanion])

  private class DialogEditSourceCompanion(containerElem: html.Element) extends XBLCompanion {

    private object EventSupport extends EventListenerSupport

    private var isConfirmingDiscard: Boolean = false

    def dialogOpening(): Unit = {
      EventSupport.clearAllListeners()
      setConfirmingDiscard(false)

      containerElem
        .querySelectorOpt(".fb-edit-source-discard-message")
        .map(_.id)
        .filter(_.nonEmpty)
        .foreach { msgId =>
          containerElem.querySelectorOpt(".fb-edit-source-keep-editing-button").foreach(_.setAttribute("aria-describedby", msgId))
          containerElem.querySelectorOpt(".fb-edit-source-discard-button").foreach(_.setAttribute("aria-describedby", msgId))
        }

      dialogElemOpt.foreach(EventSupport.addListener(_, "keydown", handleKeyDown))

      containerElem.querySelectorOpt(".fb-edit-source-keep-editing-button").foreach(
        EventSupport.addListener(_, "click", (_: Event) => dismissDiscardConfirmation(focusEditor = true))
      )

      containerElem.querySelectorOpt(".fb-edit-source-discard-button").foreach(
        EventSupport.addListener(_, "click", (_: Event) => {
          dismissDiscardConfirmation(focusEditor = false)
          containerElem
            .querySelectorOpt(".fb-edit-source-cancel-trigger button, .fb-edit-source-cancel-trigger a")
            .foreach(_.click())
        })
      )

      containerElem.querySelectorOpt(".fb-edit-source-editor").foreach(
        EventSupport.addListener(_, "focusin", (_: Event) => {
          if (isConfirmingDiscard)
            dismissDiscardConfirmation(focusEditor = false)
        })
      )
    }

    def dialogClosing(): Unit = {
      setConfirmingDiscard(false)
      EventSupport.clearAllListeners()
    }

    private def dialogElemOpt: Option[html.Element] =
      containerElem.querySelectorOpt("dialog.fb-edit-source-dialog")

    private def codeMirrorCompanionOpt: Option[CodeMirror.CodeMirrorCompanion] =
      containerElem
        .querySelectorOpt(".xbl-fr-code-mirror")
        .flatMap(XFormsXbl.findExistingInstanceForControl)
        .filter(XFormsXbl.isObjectWithMethod(_, "isModifiedSinceExternalUpdate"))
        .map(_.asInstanceOf[CodeMirror.CodeMirrorCompanion])

    private def hasUnsavedChanges: Boolean =
      codeMirrorCompanionOpt.exists(_.isModifiedSinceExternalUpdate())

    private def setHidden(elem: html.Element, hidden: Boolean): Unit =
      if (hidden) elem.setAttribute("hidden", "")
      else        elem.removeAttribute("hidden")

    private def setConfirmingDiscard(confirming: Boolean): Unit = {
      isConfirmingDiscard = confirming
      dialogElemOpt.foreach(_.toggleClass("fb-edit-source-confirming-discard", confirming))
      containerElem.querySelectorOpt(".fb-edit-source-default-buttons").foreach(setHidden(_, hidden = confirming))
      containerElem.querySelectorOpt(".fb-edit-source-discard-confirm").foreach(setHidden(_, hidden = ! confirming))
    }

    private def showDiscardConfirmation(): Unit = {
      setConfirmingDiscard(true)
      containerElem.querySelectorOpt(".fb-edit-source-keep-editing-button").foreach(_.focus())
    }

    private def dismissDiscardConfirmation(focusEditor: Boolean): Unit = {
      setConfirmingDiscard(false)
      if (focusEditor)
        codeMirrorCompanionOpt.foreach(_.xformsFocus())
    }

    private def handleKeyDown(e: KeyboardEvent): Unit =
      if (e.key == "Escape" && ! e.defaultPrevented) {
        if (isConfirmingDiscard) {
          e.preventDefault()
          e.stopPropagation()
          dismissDiscardConfirmation(focusEditor = true)
        } else if (hasUnsavedChanges) {
          e.preventDefault()
          e.stopPropagation()
          showDiscardConfirmation()
        }
      } else if (isConfirmingDiscard && e.key == "Enter" && (e.metaKey || e.ctrlKey)) {
        e.preventDefault()
        e.stopPropagation()
        dismissDiscardConfirmation(focusEditor = true)
      }
  }
}
