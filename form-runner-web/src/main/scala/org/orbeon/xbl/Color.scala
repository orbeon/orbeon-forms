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
package org.orbeon.xbl

import org.log4s.Logger
import org.orbeon.oxf.util.LoggerFactory
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.*
import org.orbeon.xforms.facade.XBLCompanion
import org.scalajs.dom
import org.scalajs.dom.html

import scala.scalajs.js


object Color {

  private val logger: Logger = LoggerFactory.createLogger("org.orbeon.xbl.Color")

  private val EmptyColorClass      = "fr-color-empty"
  private val DefaultPickerColor   = "#000000"
  private val Hex6WithHashRegex    = "^#([0-9a-fA-F]{6})$".r
  private val Hex6WithoutHashRegex = "^([0-9a-fA-F]{6})$".r
  private val Hex3WithHashRegex    = "^#([0-9a-fA-F]{3})$".r
  private val Hex3WithoutHashRegex = "^([0-9a-fA-F]{3})$".r

  private def expandHex3(h3: String): String = {
    val lower = h3.toLowerCase
    s"#${lower(0)}${lower(0)}${lower(1)}${lower(1)}${lower(2)}${lower(2)}"
  }

  def normalizeHexValue(raw: String): String =
    raw.trimAllToOpt match {
      case None                             => ""
      case Some(Hex6WithHashRegex(hex6))    => s"#${hex6.toLowerCase}"
      case Some(Hex6WithoutHashRegex(hex6)) => s"#${hex6.toLowerCase}"
      case Some(Hex3WithHashRegex(hex3))    => expandHex3(hex3)
      case Some(Hex3WithoutHashRegex(hex3)) => expandHex3(hex3)
      case Some(other)                      => other
    }

  def isValidHexColor(value: String): Boolean =
    Hex6WithHashRegex.matches(value)

  XFormsXbl.declareCompanion("fr|color", js.constructorOf[ColorCompanion])

  private class ColorCompanion(containerElem: html.Element) extends XBLCompanion {

    private object EventSupport extends EventListenerSupport

    private var swatchAddonElemOpt  : Option[html.Element]               = None
    private var swatchBtnElemOpt    : Option[html.Button]                = None
    private var swatchPreviewElemOpt: Option[html.Element]               = None
    private var hexInputElemOpt     : Option[html.Input]                 = None
    private var popoverHandleOpt    : Option[ColorPalette.PopoverHandle] = None
    private var pendingPreviewOpt   : Option[String]                     = None
    private var currentValue        : String                             = ""

    override def init(): Unit = {

      logger.debug("init")

      swatchAddonElemOpt   = containerElem.querySelectorOpt(".fr-color-swatch-addon")
      swatchBtnElemOpt     = containerElem.querySelectorOpt("button.fr-color-swatch-btn").map(_.asInstanceOf[html.Button])
      swatchPreviewElemOpt = containerElem.querySelectorOpt(".fr-color-swatch-preview")
      hexInputElemOpt      = containerElem.querySelectorOpt("input.fr-color-hex").map(_.asInstanceOf[html.Input])

      updateDom(currentValue)
      xformsUpdateReadonly(isMarkedReadonly)

      swatchBtnElemOpt.foreach { swatchBtnElem =>
        EventSupport.addListener[dom.MouseEvent](swatchBtnElem, DomEventNames.Click, e => {
          e.stopPropagation()
          if (XFormsUI.modalProgressPanelShown || isMarkedReadonly) {
            e.preventDefault()
          } else {
            toggleColorPopover(swatchBtnElem)
          }
        })
      }

      hexInputElemOpt.foreach { hexInputElem =>
        EventSupport.addListener[dom.Event](hexInputElem, DomEventNames.Input, _ => {
          if (! isMarkedReadonly) {
            val candidate = normalizeHexValue(hexInputElem.value)
            updateSwatchPreview(candidate)
          }
        })

        EventSupport.addListeners(hexInputElem, List(DomEventNames.Change, DomEventNames.FocusOut), (_: dom.Event) => {
          if (! isMarkedReadonly) {
            val normalized = normalizeHexValue(hexInputElem.value)
            updateDom(normalized)
            sendValueToServerIfNeeded(normalized)
          }
        })

        EventSupport.addListener[dom.KeyboardEvent](hexInputElem, DomEventNames.KeyPress, e => {
          if (! isMarkedReadonly && Set(10, 13)(e.keyCode)) {
            e.preventDefault()
            val normalized = normalizeHexValue(hexInputElem.value)
            updateDom(normalized)
            sendValueToServerIfNeeded(normalized)
            AjaxClient.fireEvent(
              AjaxEvent(
                eventName = DomEventNames.DOMActivate,
                targetId  = containerElem.id
              )
            )
          }
        })
      }
    }

    override def destroy(): Unit = {
      logger.debug("destroy")
      closePopover(restoreFocus = false)
      EventSupport.clearAllListeners()
      swatchAddonElemOpt   = None
      swatchBtnElemOpt     = None
      swatchPreviewElemOpt = None
      hexInputElemOpt      = None
    }

    override def xformsGetValue(): String =
      currentValue

    override def xformsUpdateValue(newValue: String): js.UndefOr[Nothing] = {
      val normalized = normalizeHexValue(newValue)
      currentValue = normalized
      updateDom(normalized)
      js.undefined
    }

    override def xformsUpdateReadonly(readonly: Boolean): Unit = {
      logger.debug(s"xformsUpdateReadonly: $readonly")
      if (readonly)
        closePopover(restoreFocus = false)
      swatchBtnElemOpt.foreach(_.disabled = readonly)
      hexInputElemOpt.foreach(_.readOnly = readonly)
    }

    override def xformsFocus(): Unit = {
      logger.debug("xformsFocus")
      hexInputElemOpt.foreach(_.focus())
    }

    private def toggleColorPopover(triggerBtn: html.Button): Unit =
      if (popoverHandleOpt.isDefined) {
        closePopover(restoreFocus = true)
      } else {
        val colors = ColorPalette.parseColorPalette(triggerBtn.attValueOpt("data-color-palette"))
        val customColorLabel =
          triggerBtn.attValueOpt("data-r-custom-color").flatMap(_.trimAllToOpt).getOrElse("Custom color")

        pendingPreviewOpt = None

        val handle = ColorPalette.openPopover(
          hostElem            = containerElem,
          triggerBtn          = triggerBtn,
          colors              = colors,
          currentColorOpt     = Option(currentValue).filter(isValidHexColor),
          fallbackNativeColor = DefaultPickerColor,
          clearLabelOpt       = None,
          customColorLabel    = customColorLabel,
          showHexInput        = false,
          onPreview           = picked => {
            if (! XFormsUI.modalProgressPanelShown && ! isMarkedReadonly) {
              pendingPreviewOpt = Some(picked)
              hexInputElemOpt.foreach(_.value = picked)
              updateSwatchPreview(picked)
            }
          },
          onSelect            = pickedOpt => {
            if (! XFormsUI.modalProgressPanelShown && ! isMarkedReadonly) {
              pendingPreviewOpt = None
              val picked = pickedOpt.getOrElse("")
              updateDom(picked)
              sendValueToServerIfNeeded(picked)
            }
          },
          onClose             = () => {
            popoverHandleOpt = None
            pendingPreviewOpt.foreach { pending =>
              pendingPreviewOpt = None
              if (! XFormsUI.modalProgressPanelShown && ! isMarkedReadonly) {
                updateDom(pending)
                sendValueToServerIfNeeded(pending)
              }
            }
          }
        )
        popoverHandleOpt = Some(handle)
      }

    private def closePopover(restoreFocus: Boolean): Unit =
      popoverHandleOpt.foreach { handle =>
        popoverHandleOpt = None
        handle.close(restoreFocus)
      }

    private def updateSwatchPreview(value: String): Unit =
      if (isValidHexColor(value)) {
        swatchPreviewElemOpt.foreach(_.style.backgroundColor = value.toLowerCase)
        swatchAddonElemOpt.foreach(_.classList.remove(EmptyColorClass))
      } else {
        swatchPreviewElemOpt.foreach(_.style.backgroundColor = "")
        swatchAddonElemOpt.foreach(_.classList.add(EmptyColorClass))
      }

    private def updateDom(value: String): Unit = {
      hexInputElemOpt.foreach { hexInputElem =>
        if (hexInputElem.value != value)
          hexInputElem.value = value
      }
      updateSwatchPreview(value)
    }

    private def sendValueToServerIfNeeded(newValue: String): Unit =
      if (newValue != currentValue) {
        currentValue = newValue
        AjaxClient.fireEvent(
          AjaxEvent(
            eventName  = EventNames.XXFormsValue,
            targetId   = containerElem.id,
            properties = Map("value" -> newValue)
          )
        )
      }
  }
}
