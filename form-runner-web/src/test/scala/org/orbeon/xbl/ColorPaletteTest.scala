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

import org.orbeon.facades.TinyMce.TinyMceConfig
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalatest.funspec.AnyFunSpecLike

import scala.scalajs.js


class ColorPaletteTest extends AnyFunSpecLike {

  describe("ColorPalette.DefaultColors") {

    it("provides 24 valid unique hex colors with human-readable names") {
      assert(ColorPalette.DefaultColors.size == 24)
      assert(ColorPalette.DefaultColors.map(_.hex).distinct.size == 24)
      assert(ColorPalette.DefaultColors.forall(c => Color.isValidHexColor(c.hex)))
      assert(ColorPalette.DefaultColors.forall(c => c.name.nonEmpty && c.name != c.hex))
      assert(ColorPalette.DefaultColors.exists(_.hex == "#000000"))
      assert(ColorPalette.DefaultColors.exists(_.hex == "#ffffff"))
      assert(ColorPalette.DefaultColors.exists(_.hex == ColorPalette.DefaultStrokeColor))
    }
  }

  describe("ColorPalette.parseColorPalette") {

    it("falls back to the 24-color default palette when unset, blank, or invalid") {
      assert(ColorPalette.parseColorPalette(None)                == ColorPalette.DefaultColors)
      assert(ColorPalette.parseColorPalette(Some(""))            == ColorPalette.DefaultColors)
      assert(ColorPalette.parseColorPalette(Some("   "))         == ColorPalette.DefaultColors)
      assert(ColorPalette.parseColorPalette(Some("red #12345"))  == ColorPalette.DefaultColors)
    }

    it("normalizes, deduplicates, preserves order, and resolves known names") {
      val parsed = ColorPalette.parseColorPalette(Some(" #EF4444, fff, #000000 #ef4444 #123abc invalid "))
      assert(parsed == List(
        ColorPalette.PaletteColor("#ef4444", "Red"),
        ColorPalette.PaletteColor("#ffffff", "White"),
        ColorPalette.PaletteColor("#000000", "Black"),
        ColorPalette.PaletteColor("#123abc", "#123abc")
      ))
    }
  }

  describe("ColorPalette.computeColumns") {

    it("selects clean rectangular grid column counts") {
      assert(ColorPalette.computeColumns(24) == 6)
      assert(ColorPalette.computeColumns(18) == 6)
      assert(ColorPalette.computeColumns(12) == 6)
      assert(ColorPalette.computeColumns(32) == 8)
      assert(ColorPalette.computeColumns(16) == 8)
      assert(ColorPalette.computeColumns(10) == 5)
      assert(ColorPalette.computeColumns(4)  == 4)
      assert(ColorPalette.computeColumns(0)  == 6)
    }
  }

  describe("ColorPalette.isLightColor") {

    it("distinguishes light and dark colors for readable checkmark contrast") {
      assert(! ColorPalette.isLightColor("#000000"))
      assert(! ColorPalette.isLightColor("#b91c1c"))
      assert(! ColorPalette.isLightColor("#1d4ed8"))
      assert(ColorPalette.isLightColor("#ffffff"))
      assert(ColorPalette.isLightColor("#fef08a"))
      assert(ColorPalette.isLightColor("#d1d5db"))
    }
  }

  describe("TinyMCE.applyDefaultColorPalette") {

    it("populates color_map and color_cols from palette when not explicitly configured") {
      val cfg = new TinyMceConfig {}
      TinyMCE.applyDefaultColorPalette(cfg, None)

      assert(cfg.color_map.toOption.exists(_.length == 48))
      assert(cfg.color_map.toOption.exists(m => m(0) == "#000000" && m(1) == "Black"))
      assert(cfg.color_cols.toOption.contains(6))
    }

    it("uses custom color-palette attribute when provided") {
      val cfg = new TinyMceConfig {}
      TinyMCE.applyDefaultColorPalette(cfg, Some("#ef4444 #3b82f6 #123456"))

      assert(cfg.color_map.toOption.map(_.toList).contains(List(
        "#EF4444", "Red",
        "#3B82F6", "Blue",
        "#123456", "#123456"
      )))
      assert(cfg.color_cols.toOption.contains(3))
    }

    it("preserves explicit color_map and color_cols in user HugeRTE config") {
      val customMap = js.Array("#111111", "Custom")
      val cfg = new TinyMceConfig {
        color_map  = customMap
        color_cols = 4
      }
      TinyMCE.applyDefaultColorPalette(cfg, Some("#ef4444 #3b82f6"))

      assert(cfg.color_map.toOption.map(_.toList).contains(List("#111111", "Custom")))
      assert(cfg.color_cols.toOption.contains(4))
    }
  }

  describe("ColorPalette.openPopover") {

    it("renders swatches, marks active color, navigates with arrow keys, and commits selection") {
      val host = dom.document.createDivElement
      val trigger = dom.document.createButtonElement
      trigger.`type` = "button"
      trigger.setAttribute("aria-label", "Choose color")
      host.appendChild(trigger)
      dom.document.body.appendChild(host)

      var selected: Option[Option[String]] = None
      var closedCount = 0

      try {
        val handle = ColorPalette.openPopover(
          hostElem            = host,
          triggerBtn          = trigger,
          colors              = ColorPalette.DefaultColors,
          currentColorOpt     = Some("#3b82f6"),
          fallbackNativeColor = "#000000",
          clearLabelOpt       = Some("No fill"),
          customColorLabel    = "Custom color",
          showHexInput        = true,
          onPreview           = _ => (),
          onSelect            = v => selected = Some(v),
          onClose             = () => closedCount += 1
        )

        assert(trigger.getAttribute("aria-expanded") == "true")
        val swatches = handle.popoverEl.querySelectorAllT("button.fr-color-palette-swatch")
        assert(swatches.size == 24)
        assert(swatches.count(_.getAttribute("aria-pressed") == "true") == 1)
        assert(handle.popoverEl.querySelectorOpt("button.fr-color-palette-clear-btn").isDefined)
        assert(handle.popoverEl.querySelectorOpt("input.fr-color-palette-hex").isDefined)

        // Active swatch (#3b82f6 is index 16) receives focus on open
        assert(dom.document.activeElement eq swatches(16))

        def pressKey(keyName: String): Unit = {
          val ev = new dom.KeyboardEvent(
            DomEventNames.KeyDown,
            new dom.KeyboardEventInit {
              this.key   = keyName
              bubbles    = true
              cancelable = true
            }
          )
          dom.document.activeElement.dispatchEvent(ev)
        }

        pressKey("ArrowRight")
        assert(dom.document.activeElement eq swatches(17))

        pressKey("ArrowUp")
        assert(dom.document.activeElement eq swatches(11))

        // Clicking a swatch selects it and closes the popover
        swatches(0).asInstanceOf[dom.html.Button].click()
        assert(selected.contains(Some("#000000")))
        assert(closedCount == 1)
        assert(trigger.getAttribute("aria-expanded") == "false")
        assert(host.querySelectorOpt(".fr-color-palette-popover").isEmpty)
      } finally {
        dom.document.body.removeChild(host)
      }
    }

    it("renders custom color label without hex input when showHexInput is false") {
      val host = dom.document.createDivElement
      val trigger = dom.document.createButtonElement
      trigger.`type` = "button"
      host.appendChild(trigger)
      dom.document.body.appendChild(host)

      try {
        val handle = ColorPalette.openPopover(
          hostElem            = host,
          triggerBtn          = trigger,
          colors              = ColorPalette.DefaultColors,
          currentColorOpt     = None,
          fallbackNativeColor = "#000000",
          clearLabelOpt       = None,
          customColorLabel    = "Custom color",
          showHexInput        = false,
          onPreview           = _ => (),
          onSelect            = _ => ()
        )

        assert(handle.popoverEl.querySelectorOpt("button.fr-color-palette-clear-btn").isEmpty)
        assert(handle.popoverEl.querySelectorOpt("input.fr-color-palette-hex").isEmpty)
        assert(handle.popoverEl.querySelectorOpt("label.fr-color-palette-custom-label").isDefined)
        assert(handle.popoverEl.querySelectorOpt("input.fr-color-palette-native").isDefined)
        assert(
          handle.popoverEl
            .querySelectorOpt("span.fr-color-palette-custom-swatch")
            .exists(_.getAttribute("data-custom-active") == "false")
        )

        handle.close(restoreFocus = false)
        assert(host.querySelectorOpt(".fr-color-palette-popover").isEmpty)
      } finally {
        dom.document.body.removeChild(host)
      }
    }

    it("highlights the custom swatch with contrasting checkmark only when a non-palette color is active") {
      val host = dom.document.createDivElement
      val trigger = dom.document.createButtonElement
      trigger.`type` = "button"
      host.appendChild(trigger)
      dom.document.body.appendChild(host)

      try {
        val handle = ColorPalette.openPopover(
          hostElem            = host,
          triggerBtn          = trigger,
          colors              = ColorPalette.DefaultColors,
          currentColorOpt     = Some("#123456"),
          fallbackNativeColor = "#000000",
          clearLabelOpt       = None,
          customColorLabel    = "Custom color",
          showHexInput        = true,
          onPreview           = _ => (),
          onSelect            = _ => ()
        )

        val swatches     = handle.popoverEl.querySelectorAllT("button.fr-color-palette-swatch")
        val customSwatch = handle.popoverEl.querySelectorT("span.fr-color-palette-custom-swatch")
        val customVisual = handle.popoverEl.querySelectorT("span.fr-color-palette-custom-visual")
        val nativeInput  = handle.popoverEl.querySelectorT("input.fr-color-palette-native").asInstanceOf[dom.html.Input]
        val hexInput     = handle.popoverEl.querySelectorT("input.fr-color-palette-hex").asInstanceOf[dom.html.Input]

        // Off-palette dark color: no palette swatch active, custom swatch highlighted with white checkmark and focused
        assert(swatches.forall(_.getAttribute("aria-pressed") == "false"))
        assert(customSwatch.getAttribute("data-custom-active") == "true")
        assert(customVisual.style.backgroundColor.nonEmpty)
        assert(customVisual.style.color == "rgb(255, 255, 255)" || customVisual.style.color == "#ffffff")
        assert(nativeInput.title == "Custom color (#123456)")
        assert(dom.document.activeElement eq nativeInput)

        // Typing a light off-palette color switches checkmark contrast to black
        hexInput.value = "#f0f8ff"
        hexInput.dispatchEvent(new dom.Event(DomEventNames.Input))
        assert(customSwatch.getAttribute("data-custom-active") == "true")
        assert(customVisual.style.color == "rgb(0, 0, 0)" || customVisual.style.color == "#000000")
        assert(nativeInput.title == "Custom color (#f0f8ff)")

        // Typing a palette color clears the custom swatch highlight and activates the palette swatch
        hexInput.value = "#ef4444"
        hexInput.dispatchEvent(new dom.Event(DomEventNames.Input))
        assert(customSwatch.getAttribute("data-custom-active") == "false")
        assert(customVisual.style.backgroundColor.isEmpty)
        assert(nativeInput.title == "Custom color")
        assert(swatches.count(_.getAttribute("aria-pressed") == "true") == 1)

        handle.close(restoreFocus = false)
      } finally {
        dom.document.body.removeChild(host)
      }
    }
  }
}
