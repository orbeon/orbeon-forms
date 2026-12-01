/**
  * Copyright (C) 2017 Orbeon, Inc.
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

import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.{AjaxClient, AjaxEvent, DocumentAPI, Help, XFormsUI}
import org.scalajs.dom
import org.scalajs.dom.html

import scala.scalajs.js


object DialogItemset {

  import Private.*

  private[builder] def suggestValueFromLabel(label: String): Option[String] =
    label.trimAllToOpt map (_.replaceAll("""\s+""", "-").toLowerCase)

  private[builder] def findToggleableCheckedRadio(target: dom.EventTarget): Option[(html.Input, html.Element)] =
    target match {
      case elem: html.Element =>
        val radioOpt =
          elem match {
            case input: html.Input if input.`type` == "radio" =>
              Some(input)
            case _ =>
              elem.closestOpt("label.radio").flatMap(_.querySelectorOpt("input[type='radio']")).collect {
                case input: html.Input => input
              }
          }

        radioOpt.flatMap { radio =>
          radio
            .closestOpt(DefaultRadioControlSelector)
            .filter { select1Control =>
              radio.checked &&
              ! radio.disabled &&
              ! select1Control.hasAnyClass("xforms-readonly", "xforms-disabled")
            }
            .map(select1Control => (radio, select1Control))
        }
      case _ =>
        None
    }

  locally {
    var checkedRadioOnPointerDown: Option[html.Input] = None

    // Automatically set a corresponding value when the user changes a label
    dom.document.addEventListener("change", (event: dom.Event) =>
      event.targetT.closestOpt(LabelInputSelector).foreach { labelInput =>

        labelInput.closestT(".fr-grid-tr").querySelectorOpt(".fb-itemset-value-input:not(.xforms-disabled)").foreach { valueXFormsInput =>
          if (DocumentAPI.getValue(valueXFormsInput).toOption.exists(_.isAllBlank)) {
            DocumentAPI
              .getValue(labelInput)
              .toOption
              .flatMap(suggestValueFromLabel)
              .foreach { suggestedValue =>
                DocumentAPI.setValue(valueXFormsInput, suggestedValue)
              }
          }
        }
      }
    )

    // Record whether a Default radio was already checked on pointerdown so clicking it again unselects it
    dom.document.addEventListener("pointerdown", (event: dom.Event) =>
      checkedRadioOnPointerDown = findToggleableCheckedRadio(event.target).map(_._1)
    )

    dom.document.addEventListener("click", (event: dom.Event) => {
      val clickedRadioOpt = findToggleableCheckedRadio(event.target)
      val wasChecked      = clickedRadioOpt.exists { case (radio, _) => checkedRadioOnPointerDown.contains(radio) }
      checkedRadioOnPointerDown = None

      if (wasChecked) {
        clickedRadioOpt.foreach { case (radio, select1Control) =>
          clearDefaultRadio(radio, select1Control)
        }
      } else {
        // Close the More menu when clicking an enabled menu action (but keep it open when clicking inline help icons)
        event.target match {
          case elem: html.Element =>
            val isHelpClick = elem.hasClass("xforms-help") || elem.closestOpt(".xforms-help").isDefined
            if (! isHelpClick) {
              elem.closestOpt(MoreMenuActionSelector).foreach { actionBtn =>
                val isDisabled =
                  actionBtn.asInstanceOf[html.Button].disabled ||
                  actionBtn.closestOpt("li.disabled").isDefined
                if (! isDisabled)
                  actionBtn.closestOpt(MoreMenuSelector).foreach(hideMoreMenu)
              }
            }
          case _ =>
        }
      }
    })

    // Keyboard unselect for focused Default radio (Space, Backspace, Delete)
    dom.document.addEventListener("keydown", (event: dom.KeyboardEvent) =>
      if (event.key == " " || event.key == "Backspace" || event.key == "Delete") {
        event.target match {
          case input: html.Input if input.`type` == "radio" =>
            findToggleableCheckedRadio(input).foreach { case (radio, select1Control) =>
              event.preventDefault()
              clearDefaultRadio(radio, select1Control)
            }
          case _ =>
        }
      }
    )

    // Hide any help popover opened from inside the More menu when the menu closes
    dom.document.addEventListener("hidden.bs.dropdown", (event: dom.Event) =>
      event.target match {
        case elem: html.Element =>
          elem.closestOpt(MoreMenuSelector).foreach { moreMenu =>
            moreMenu.closestOpt(DialogSelector).foreach { dialogElem =>
              js.timers.setTimeout(0) {
                if (moreMenu.querySelectorOpt(".dropdown-menu.show").isEmpty)
                  Help.hideHelpPopoversIn(dialogElem)
              }
            }
          }
        case _ =>
      }
    )
  }

  private object Private {

    val DialogSelector              = ".xforms-dialog.fb-dialog-itemsets"
    val LabelInputSelector          = s"$DialogSelector .fb-itemset-label-input"
    val DefaultRadioControlSelector = s"$DialogSelector .fb-itemset-selected .xforms-select1-appearance-full"
    val MoreMenuSelector            = s"$DialogSelector .fb-itemset-more-menu"
    val MoreMenuActionSelector      = s"$MoreMenuSelector .dropdown-menu button.btn-link"

    def clearDefaultRadio(radio: html.Input, select1Control: html.Element): Unit = {
      radio.checked = false
      XFormsUI.setRadioCheckboxClasses(select1Control)
      radio.closestOpt(".xbl-fb-dialog-itemsets").foreach { dialogComponent =>
        AjaxClient.fireEvent(
          AjaxEvent(
            eventName = "fb-clear-value",
            targetId  = dialogComponent.id
          )
        )
      }
    }

    def hideMoreMenu(moreMenu: html.Element): Unit =
      moreMenu.querySelectorOpt(".fb-itemset-more-button").foreach { toggleBtn =>
        val orbeon = js.Dynamic.global.selectDynamic("ORBEON")
        if (! js.isUndefined(orbeon)) {
          val bootstrap = orbeon.selectDynamic("bootstrap")
          if (! js.isUndefined(bootstrap)) {
            val dropdownCtor = bootstrap.selectDynamic("Dropdown")
            if (! js.isUndefined(dropdownCtor)) {
              val instance = dropdownCtor.getInstance(toggleBtn)
              if (instance != null && ! js.isUndefined(instance))
                instance.hide()
            }
          }
        }
      }
  }
}
