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

import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.{AjaxClient, AjaxEvent, EventNames, Page, XFormsUI}
import org.scalajs.dom
import org.scalajs.dom.html

import scala.annotation.tailrec


object CellSelection {

  private val EditableCellSelector = ".fb-main .fr-grid.fr-editable .fr-grid-td"

  private[builder] def isCellBackgroundTarget(target: html.Element, cellEl: html.Element): Boolean = {
    @tailrec
    def loop(el: html.Element): Boolean =
      if (el eq cellEl)
        true
      else if (
        el.hasClass("xforms-control") ||
        el.hasClass("xbl-component")  ||
        el.hasClass("fr-component-group")
      ) {
        el.parentElementOpt match {
          case Some(parent) => loop(parent)
          case None         => false
        }
      } else
        false

    loop(target)
  }

  private[builder] def findSelectableCell(target: dom.EventTarget): Option[html.Element] =
    Option(target).collect { case el: html.Element => el }.flatMap { targetEl =>
      targetEl
        .closestOpt(EditableCellSelector)
        .filter(cellEl => isCellBackgroundTarget(targetEl, cellEl))
    }

  locally {
    dom.document.addEventListener(
      DomEventNames.Click,
      (event: dom.MouseEvent) => {
        if (! XFormsUI.modalProgressPanelShown && event.button == 0) {
          findSelectableCell(event.target).foreach { cellEl =>
            val form = Page.getAncestorOrSelfHtmlFormFromHtmlElemOrThrow(cellEl)
            AjaxClient.fireEvent(
              AjaxEvent(
                eventName = EventNames.DOMActivate,
                targetId  = cellEl.id,
                form      = Some(form)
              )
            )
          }
        }
      }
    )
  }
}
