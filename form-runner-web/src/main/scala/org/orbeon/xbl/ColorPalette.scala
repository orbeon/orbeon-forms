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

import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.EventListenerSupport
import org.scalajs.dom
import org.scalajs.dom.html

import scala.collection.mutable
import scala.scalajs.js


object ColorPalette {

  import Private.*

  case class PaletteColor(hex: String, name: String)

  trait PopoverHandle {
    def triggerBtn: html.Button
    def popoverEl : html.Div
    def close(restoreFocus: Boolean): Unit
  }

  val DefaultStrokeColor: String = "#ef4444"

  // 24-color (6x4) default palette:
  //   Row 1: Neutrals (Black -> White)
  //   Row 2: Dark (WCAG AA >= 4.5:1 on white, suited for rich text foreground & bright images)
  //   Row 3: Vivid (base hues, suited for image annotations & general picks)
  //   Row 4: Light (highlight tints, >= 14:1 contrast with black text)
  // English names match `tinymce-i18n` keys so HugeRTE translates them automatically.
  val DefaultColors: List[PaletteColor] = List(
    // Neutrals
    PaletteColor("#000000", "Black"),
    PaletteColor("#374151", "Dark Gray"),
    PaletteColor("#6b7280", "Gray"),
    PaletteColor("#9ca3af", "Medium Gray"),
    PaletteColor("#d1d5db", "Light Gray"),
    PaletteColor("#ffffff", "White"),
    // Dark
    PaletteColor("#b91c1c", "Dark Red"),
    PaletteColor("#c2410c", "Dark Orange"),
    PaletteColor("#a16207", "Dark Yellow"),
    PaletteColor("#15803d", "Dark Green"),
    PaletteColor("#1d4ed8", "Dark Blue"),
    PaletteColor("#7e22ce", "Dark Purple"),
    // Vivid
    PaletteColor("#ef4444", "Red"),
    PaletteColor("#f97316", "Orange"),
    PaletteColor("#eab308", "Yellow"),
    PaletteColor("#22c55e", "Green"),
    PaletteColor("#3b82f6", "Blue"),
    PaletteColor("#a855f7", "Purple"),
    // Light
    PaletteColor("#fecaca", "Light Red"),
    PaletteColor("#fed7aa", "Light Orange"),
    PaletteColor("#fef08a", "Light Yellow"),
    PaletteColor("#bbf7d0", "Light Green"),
    PaletteColor("#bfdbfe", "Light Blue"),
    PaletteColor("#e9d5ff", "Light Purple")
  )

  val KnownColorNames: Map[String, String] =
    DefaultColors.iterator.map(c => c.hex -> c.name).toMap

  def parseColorPalette(rawOpt: Option[String]): List[PaletteColor] = {
    val parsed =
      rawOpt
        .flatMap(_.trimAllToOpt)
        .map { raw =>
          val seen = mutable.LinkedHashSet.empty[String]
          raw.replace(',', ' ').splitTo[List]().foreach { token =>
            val normalized = Color.normalizeHexValue(token)
            if (Color.isValidHexColor(normalized))
              seen += normalized
          }
          seen.iterator.map(hex => PaletteColor(hex, KnownColorNames.getOrElse(hex, hex))).toList
        }
        .getOrElse(Nil)

    if (parsed.nonEmpty) parsed else DefaultColors
  }

  def computeColumns(count: Int): Int =
    if (count <= 0)
      6
    else if (count <= 6)
      count
    else if (count % 6 == 0 && count <= 30)
      6
    else if (count % 8 == 0)
      8
    else if (count % 5 == 0)
      5
    else if (count % 7 == 0)
      7
    else
      math.max(5, math.min(8, math.ceil(math.sqrt(count.toDouble)).toInt))

  // Relative luminance per WCAG 2.x; threshold ~0.1791 guarantees higher contrast for black vs white foreground.
  def isLightColor(hex: String): Boolean =
    if (! Color.isValidHexColor(hex)) {
      false
    } else {
      def linearize(channel: Int): Double = {
        val srgb = channel.toDouble / 255.0
        if (srgb <= 0.03928) srgb / 12.92 else math.pow((srgb + 0.055) / 1.055, 2.4)
      }
      val r = Integer.parseInt(hex.substring(1, 3), 16)
      val g = Integer.parseInt(hex.substring(3, 5), 16)
      val b = Integer.parseInt(hex.substring(5, 7), 16)
      val luminance = 0.2126 * linearize(r) + 0.7152 * linearize(g) + 0.0722 * linearize(b)
      luminance > 0.1791287847
    }

  def toTinyMceColorMap(colors: List[PaletteColor]): js.Array[String] = {
    val result = new js.Array[String]()
    colors.foreach { c =>
      result.push(c.hex.toUpperCase)
      result.push(c.name)
    }
    result
  }

  lazy val hasNativePopover: Boolean = {
    val proto: js.Dynamic = js.Dynamic.global.HTMLElement.prototype
    if (js.isUndefined(proto))
      false
    else
      proto.asInstanceOf[js.Object].hasOwnProperty("popover")
  }

  def positionPopover(triggerBtn: html.Element, popoverEl: html.Element): Unit = {
    val triggerRect = triggerBtn.getBoundingClientRect()
    val popRect     = popoverEl.getBoundingClientRect()
    val vw          = dom.window.innerWidth
    val vh          = dom.window.innerHeight

    val spaceBelow = vh - triggerRect.bottom - TriggerGapPx - ViewportMarginPx
    val spaceAbove = triggerRect.top - TriggerGapPx - ViewportMarginPx
    val topPx =
      if (spaceBelow >= popRect.height || spaceBelow >= spaceAbove)
        triggerRect.bottom + TriggerGapPx
      else
        math.max(ViewportMarginPx, triggerRect.top - popRect.height - TriggerGapPx)

    val maxLeft = math.max(ViewportMarginPx, vw - popRect.width - ViewportMarginPx)
    val leftPx  = math.max(ViewportMarginPx, math.min(triggerRect.left, maxLeft))

    popoverEl.style.left = s"${leftPx}px"
    popoverEl.style.top  = s"${topPx}px"
  }

  def openPopover(
    hostElem            : html.Element,
    triggerBtn          : html.Button,
    colors              : List[PaletteColor],
    currentColorOpt     : Option[String],
    fallbackNativeColor : String,
    clearLabelOpt       : Option[String],
    customColorLabel    : String,
    showHexInput        : Boolean,
    onPreview           : String => Unit,
    onSelect            : Option[String] => Unit,
    onClose             : () => Unit = () => (),
    headerElemOpt       : Option[html.Element] = None
  ): PopoverHandle = {

    val popoverEvents = new EventListenerSupport {}
    val popoverEl     = dom.document.createDivElement
    popoverEl.className = "fr-color-palette-popover"
    popoverEl.setAttribute("role", "dialog")
    popoverEl.setAttribute("aria-label", triggerBtn.attValueOpt("aria-label").getOrElse(customColorLabel))
    if (hasNativePopover)
      popoverEl.setAttribute("popover", "auto")

    var isClosed = false
    var selectedOpt: Option[String] = currentColorOpt.map(_.toLowerCase)
    var clearBtnOpt: Option[html.Button] = None
    val swatchBtns = mutable.ArrayBuffer.empty[(String, html.Button)]

    val triggerBtnRef = triggerBtn
    val popoverElRef  = popoverEl

    lazy val handle: PopoverHandle = new PopoverHandle {
      val triggerBtn: html.Button = triggerBtnRef
      val popoverEl : html.Div    = popoverElRef

      def close(restoreFocus: Boolean): Unit =
        if (! isClosed) {
          isClosed = true
          popoverEvents.clearAllListeners()
          triggerBtn.setAttribute("aria-expanded", "false")
          if (hasNativePopover) {
            try {
              if (popoverEl.matches(":popover-open"))
                popoverEl.asInstanceOf[js.Dynamic].hidePopover()
            } catch {
              case _: Throwable => ()
            }
          }
          if (popoverEl.parentNode != null)
            popoverEl.parentNode.removeChild(popoverEl)
          onClose()
          if (restoreFocus && dom.document.contains(triggerBtn))
            triggerBtn.focus()
        }
    }

    val nativeInput = dom.document.createInputElement
    nativeInput.`type`    = "color"
    nativeInput.className = "fr-color-palette-native"
    nativeInput.setAttribute("aria-label", customColorLabel)
    nativeInput.title     = customColorLabel
    nativeInput.value     = selectedOpt.getOrElse(fallbackNativeColor)

    val customSwatch = dom.document.createElementT("span")
    customSwatch.className = "fr-color-palette-custom-swatch"

    val customVisual = dom.document.createElementT("span")
    customVisual.className = "fr-color-palette-custom-visual"
    customVisual.setAttribute("aria-hidden", "true")
    customVisual.innerHTML = CheckmarkSvg

    customSwatch.appendChild(nativeInput)
    customSwatch.appendChild(customVisual)

    val hexInputOpt: Option[html.Input] =
      if (showHexInput) {
        val hexInput = dom.document.createInputElement
        hexInput.`type`      = "text"
        hexInput.className   = "fr-color-palette-hex"
        hexInput.maxLength   = 7
        hexInput.placeholder = "#000000"
        hexInput.setAttribute("aria-label", customColorLabel)
        hexInput.value = selectedOpt.getOrElse("")
        Some(hexInput)
      } else {
        None
      }

    def activeCustomColorOpt: Option[String] =
      selectedOpt.filter(sel => ! colors.exists(_.hex.equalsIgnoreCase(sel)))

    def refreshPressedStates(): Unit = {
      clearBtnOpt.foreach(_.setAttribute("aria-pressed", selectedOpt.isEmpty.toString))
      swatchBtns.foreach { case (hex, b) =>
        b.setAttribute("aria-pressed", selectedOpt.exists(_.equalsIgnoreCase(hex)).toString)
      }
      activeCustomColorOpt match {
        case Some(customHex) =>
          customSwatch.setAttribute("data-custom-active", "true")
          customVisual.style.backgroundColor = customHex
          customVisual.style.color           = if (isLightColor(customHex)) "#000000" else "#ffffff"
          nativeInput.title                  = s"$customColorLabel ($customHex)"
        case None =>
          customSwatch.setAttribute("data-custom-active", "false")
          customVisual.style.backgroundColor = ""
          customVisual.style.color           = ""
          nativeInput.title                  = customColorLabel
      }
      selectedOpt.foreach { hex =>
        nativeInput.value = hex
        hexInputOpt.foreach { hexInput =>
          if (! (dom.document.activeElement eq hexInput))
            hexInput.value = hex
        }
      }
    }

    // Colors of the caller first, such as those of a theme
    headerElemOpt.foreach(popoverEl.appendChild)

    clearLabelOpt.foreach { clearLabel =>
      val clearBtn = dom.document.createButtonElement
      clearBtn.`type`    = "button"
      clearBtn.className = "fr-color-palette-clear-btn"

      val swatch = dom.document.createElementT("span")
      swatch.className = "fr-color-palette-clear-swatch"
      swatch.setAttribute("aria-hidden", "true")

      val txt = dom.document.createElementT("span")
      txt.textContent = clearLabel

      clearBtn.appendChild(swatch)
      clearBtn.appendChild(txt)
      popoverEvents.addListener(
        clearBtn,
        DomEventNames.Click,
        (_: dom.MouseEvent) => {
          selectedOpt = None
          hexInputOpt.foreach(_.value = "")
          refreshPressedStates()
          onSelect(None)
          handle.close(restoreFocus = true)
        }
      )
      popoverEl.appendChild(clearBtn)
      clearBtnOpt = Some(clearBtn)
    }

    val cols = computeColumns(colors.size)
    val grid = dom.document.createDivElement
    grid.className = "fr-color-palette-grid"
    grid.style.setProperty("--fr-color-palette-cols", cols.toString)

    colors.foreach { case PaletteColor(hex, name) =>
      val b = dom.document.createButtonElement
      b.`type`                = "button"
      b.className             = "fr-color-palette-swatch"
      b.style.backgroundColor = hex
      b.style.color           = if (isLightColor(hex)) "#000000" else "#ffffff"
      b.title                 = if (name == hex) hex else s"$name ($hex)"
      b.setAttribute("aria-label", name)
      b.innerHTML             = CheckmarkSvg

      popoverEvents.addListener(
        b,
        DomEventNames.Click,
        (_: dom.MouseEvent) => {
          selectedOpt = Some(hex)
          refreshPressedStates()
          onSelect(Some(hex))
          handle.close(restoreFocus = true)
        }
      )
      grid.appendChild(b)
      swatchBtns += ((hex, b))
    }

    // Arrow key navigation within the swatch grid
    popoverEvents.addListener(
      grid,
      DomEventNames.KeyDown,
      (ev: dom.KeyboardEvent) => {
        val btns = swatchBtns.map(_._2)
        val idx  = btns.indexWhere(_ eq dom.document.activeElement)
        if (idx >= 0 && btns.nonEmpty) {
          val isRtl = dom.window.getComputedStyle(grid).direction == "rtl"
          val nextIdxOpt =
            ev.key match {
              case "ArrowRight" => Some((idx + (if (isRtl) -1 else 1) + btns.length) % btns.length)
              case "ArrowLeft"  => Some((idx + (if (isRtl) 1 else -1) + btns.length) % btns.length)
              case "ArrowDown"  => Some(if (idx + cols < btns.length) idx + cols else idx % cols)
              case "ArrowUp"    =>
                Some(
                  if (idx - cols >= 0) {
                    idx - cols
                  } else {
                    val col = idx % cols
                    val lastRowStart = ((btns.length - 1) / cols) * cols
                    val candidate = lastRowStart + col
                    if (candidate < btns.length) candidate else math.max(0, candidate - cols)
                  }
                )
              case "Home"       => Some(0)
              case "End"        => Some(btns.length - 1)
              case _            => None
            }
          nextIdxOpt.foreach { nextIdx =>
            ev.preventDefault()
            btns(nextIdx).focus()
          }
        }
      }
    )

    popoverEl.appendChild(grid)

    val customRow = dom.document.createDivElement
    customRow.className = "fr-color-palette-custom-row"

    popoverEvents.addListener(
      nativeInput,
      DomEventNames.Input,
      (_: dom.Event) => {
        val picked = nativeInput.value.toLowerCase
        selectedOpt = Some(picked)
        hexInputOpt.foreach(_.value = picked)
        refreshPressedStates()
        onPreview(picked)
      }
    )

    popoverEvents.addListener(
      nativeInput,
      DomEventNames.Change,
      (_: dom.Event) => {
        val picked = nativeInput.value.toLowerCase
        selectedOpt = Some(picked)
        hexInputOpt.foreach(_.value = picked)
        refreshPressedStates()
        onSelect(Some(picked))
      }
    )

    hexInputOpt match {
      case Some(hexInput) =>
        popoverEvents.addListener(
          hexInput,
          DomEventNames.Input,
          (_: dom.Event) => {
            val candidate = Color.normalizeHexValue(hexInput.value)
            if (Color.isValidHexColor(candidate)) {
              selectedOpt = Some(candidate)
              refreshPressedStates()
              onSelect(Some(candidate))
            }
          }
        )

        popoverEvents.addListener(
          hexInput,
          DomEventNames.KeyDown,
          (ev: dom.KeyboardEvent) =>
            if (ev.key == "Enter") {
              ev.preventDefault()
              val candidate = Color.normalizeHexValue(hexInput.value)
              if (Color.isValidHexColor(candidate)) {
                selectedOpt    = Some(candidate)
                hexInput.value = candidate
                onSelect(Some(candidate))
                handle.close(restoreFocus = true)
              }
            }
        )

        customRow.appendChild(customSwatch)
        customRow.appendChild(hexInput)

      case None =>
        val customLabel = dom.document.createElement("label").asInstanceOf[html.Label]
        customLabel.className = "fr-color-palette-custom-label"
        val customText = dom.document.createElementT("span")
        customText.className   = "fr-color-palette-custom-text"
        customText.textContent = customColorLabel
        customLabel.appendChild(customSwatch)
        customLabel.appendChild(customText)
        customRow.appendChild(customLabel)
    }

    popoverEl.appendChild(customRow)
    refreshPressedStates()

    hostElem.appendChild(popoverEl)
    triggerBtn.setAttribute("aria-expanded", "true")

    if (hasNativePopover) {
      popoverEvents.addListener(
        popoverEl,
        "toggle",
        (ev: dom.Event) => {
          val newState = ev.asInstanceOf[js.Dynamic].newState.asInstanceOf[js.UndefOr[String]].getOrElse("")
          if (newState == "closed")
            handle.close(restoreFocus = false)
        }
      )
      popoverEl.asInstanceOf[js.Dynamic].showPopover()
    } else {
      popoverEvents.addListener(
        popoverEl,
        DomEventNames.KeyDown,
        (ev: dom.KeyboardEvent) =>
          if (ev.key == "Escape") {
            ev.preventDefault()
            handle.close(restoreFocus = true)
          }
      )
    }

    popoverEvents.addListener(
      dom.document,
      DomEventNames.Click,
      (ev: dom.MouseEvent) =>
        ev.targetOpt.foreach { target =>
          if (! popoverEl.contains(target) && ! triggerBtn.contains(target))
            handle.close(restoreFocus = false)
        }
    )

    popoverEvents.addListener(
      dom.window,
      "resize",
      (_: dom.Event) => positionPopover(triggerBtn, popoverEl)
    )

    popoverEvents.addListener(
      dom.document,
      "scroll",
      (ev: dom.Event) => {
        val inside = ev.targetOpt.exists(popoverEl.contains)
        if (! inside) {
          if (triggerBtn.isVisible)
            positionPopover(triggerBtn, popoverEl)
          else
            handle.close(restoreFocus = false)
        }
      },
      useCapture = true
    )

    positionPopover(triggerBtn, popoverEl)
    popoverEl
      .querySelectorOpt("button[aria-pressed='true']")
      .orElse(if (activeCustomColorOpt.isDefined) Some(nativeInput) else None)
      .orElse(popoverEl.querySelectorOpt("button, input"))
      .foreach(_.focus())

    handle
  }

  private object Private {
    val ViewportMarginPx = 8.0
    val TriggerGapPx     = 4.0

    val CheckmarkSvg: String =
      """<svg class="fr-color-palette-check" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="3.2 8.4 6.5 11.7 12.8 4.8"/></svg>"""
  }
}
