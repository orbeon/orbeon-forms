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

import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.EventListenerSupport
import org.scalajs.dom
import org.scalatest.funspec.AnyFunSpecLike


class WPaintTest extends AnyFunSpecLike {

  describe("WPaint.resolveStartStrokeColor") {

    it("returns default high-contrast red when unset, blank, or invalid") {
      assert(WPaint.resolveStartStrokeColor(None)             == WPaint.DefaultStrokeColor)
      assert(WPaint.resolveStartStrokeColor(Some(""))         == WPaint.DefaultStrokeColor)
      assert(WPaint.resolveStartStrokeColor(Some("   "))      == WPaint.DefaultStrokeColor)
      assert(WPaint.resolveStartStrokeColor(Some("not-hex"))  == WPaint.DefaultStrokeColor)
      assert(WPaint.resolveStartStrokeColor(Some("#12345"))   == WPaint.DefaultStrokeColor)
    }

    it("normalizes 6-digit and 3-digit hex colors with or without leading '#'") {
      assert(WPaint.resolveStartStrokeColor(Some("#3B82F6"))  == "#3b82f6")
      assert(WPaint.resolveStartStrokeColor(Some("3B82F6"))   == "#3b82f6")
      assert(WPaint.resolveStartStrokeColor(Some("#0f8"))     == "#00ff88")
      assert(WPaint.resolveStartStrokeColor(Some("  f0a  "))  == "#ff00aa")
    }
  }

  describe("WPaint.computeCanvasDimensions") {

    it("preserves natural dimensions when within MaxCanvasEdge") {
      assert(WPaint.computeCanvasDimensions(800, 600, maxEdge = 2560)   == (800, 600))
      assert(WPaint.computeCanvasDimensions(2560, 1440, maxEdge = 2560) == (2560, 1440))
    }

    it("scales down landscape and portrait images proportionally when exceeding maxEdge") {
      assert(WPaint.computeCanvasDimensions(4000, 3000, maxEdge = 2000) == (2000, 1500))
      assert(WPaint.computeCanvasDimensions(1500, 3000, maxEdge = 2000) == (1000, 2000))
    }

    it("handles zero or negative dimensions safely") {
      assert(WPaint.computeCanvasDimensions(0, 0)     == (1, 1))
      assert(WPaint.computeCanvasDimensions(-10, 200) == (1, 1))
    }
  }

  describe("WPaint.computeArrowGeometry") {

    it("places tip at end, symmetric wings behind tip, and pulls shaftEnd inside head") {
      val start = WPaint.Point(10.0, 50.0)
      val end   = WPaint.Point(110.0, 50.0)
      val geom  = WPaint.computeArrowGeometry(start, end, lineWidth = 4.0)

      assert(geom.tip == end)
      assert(geom.shaftEnd.x < end.x && geom.shaftEnd.x > start.x)
      assert(math.abs(geom.shaftEnd.y - 50.0) < 1e-6)
      assert(math.abs(geom.leftWing.x - geom.rightWing.x) < 1e-6)
      assert(math.abs((50.0 - geom.leftWing.y) - (geom.rightWing.y - 50.0)) < 1e-6)
    }

    it("handles degenerate zero-length arrows without NaN") {
      val pt   = WPaint.Point(25.0, 25.0)
      val geom = WPaint.computeArrowGeometry(pt, pt, lineWidth = 4.0)
      assert(geom.tip == pt)
      assert(! geom.shaftEnd.x.isNaN && ! geom.shaftEnd.y.isNaN)
    }
  }

  describe("WPaint.installToolbarRovingTabIndex") {

    it("manages single tab stop and arrow/Home/End navigation across toolbar buttons") {
      val host = dom.document.createDivElement
      dom.document.body.appendChild(host)

      object Events extends EventListenerSupport

      try {
        val toolbar = dom.document.createDivElement
        toolbar.className = "fr-wpaint-toolbar"
        toolbar.setAttribute("role", "toolbar")

        val btns = (1 to 4).map { idx =>
          val b = dom.document.createButtonElement
          b.`type`    = "button"
          b.className = "fr-wpaint-btn"
          b.textContent = s"Tool $idx"
          toolbar.appendChild(b)
          b
        }
        host.appendChild(toolbar)

        WPaint.installToolbarRovingTabIndex(toolbar, Events)

        assert(btns.map(_.tabIndex) == Vector(0, -1, -1, -1))
        btns(0).focus()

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
        assert(btns.map(_.tabIndex) == Vector(-1, 0, -1, -1))
        assert(dom.document.activeElement eq btns(1))

        pressKey("End")
        assert(btns.map(_.tabIndex) == Vector(-1, -1, -1, 0))
        assert(dom.document.activeElement eq btns(3))

        // Wrap around from last to first
        pressKey("ArrowRight")
        assert(btns.map(_.tabIndex) == Vector(0, -1, -1, -1))
        assert(dom.document.activeElement eq btns(0))

        // Wrap around from first to last
        pressKey("ArrowLeft")
        assert(btns.map(_.tabIndex) == Vector(-1, -1, -1, 0))
        assert(dom.document.activeElement eq btns(3))

        pressKey("Home")
        assert(btns.map(_.tabIndex) == Vector(0, -1, -1, -1))
        assert(dom.document.activeElement eq btns(0))
      } finally {
        Events.clearAllListeners()
        dom.document.body.removeChild(host)
      }
    }
  }

  describe("WPaint.syncToolbarLabelsFromRoot") {

    it("updates button titles and ARIA labels when language data-r-* attributes change") {
      val root = dom.document.createDivElement
      root.setAttribute("data-r-toolbar", "Annotation tools")
      root.setAttribute("data-r-tools", "Drawing tools")
      root.setAttribute("data-r-pen", "Pen")
      root.setAttribute("data-r-stroke-color", "Stroke color")
      root.setAttribute("data-r-undo", "Undo")

      val toolbar = dom.document.createDivElement
      val toolsGroup = dom.document.createDivElement
      toolsGroup.className = "fr-wpaint-group-tools"
      val penBtn = dom.document.createButtonElement
      penBtn.setAttribute("data-tool", "pen")
      toolsGroup.appendChild(penBtn)

      val strokeBtn = dom.document.createButtonElement
      strokeBtn.setAttribute("data-action", "stroke-color")
      val undoBtn = dom.document.createButtonElement
      undoBtn.setAttribute("data-action", "undo")

      toolbar.appendChild(toolsGroup)
      toolbar.appendChild(strokeBtn)
      toolbar.appendChild(undoBtn)

      WPaint.syncToolbarLabelsFromRoot(toolbar, root)
      assert(toolbar.getAttribute("aria-label") == "Annotation tools")
      assert(toolsGroup.getAttribute("aria-label") == "Drawing tools")
      assert(penBtn.title == "Pen")
      assert(penBtn.getAttribute("aria-label") == "Pen")
      assert(strokeBtn.title == "Stroke color")
      assert(undoBtn.title == "Undo")

      // Switch language attributes from English to French
      root.setAttribute("data-r-toolbar", "Outils d'annotation")
      root.setAttribute("data-r-tools", "Outils de dessin")
      root.setAttribute("data-r-pen", "Stylo")
      root.setAttribute("data-r-stroke-color", "Couleur du trait")
      root.setAttribute("data-r-undo", "Annuler")

      WPaint.syncToolbarLabelsFromRoot(toolbar, root)
      assert(toolbar.getAttribute("aria-label") == "Outils d'annotation")
      assert(toolsGroup.getAttribute("aria-label") == "Outils de dessin")
      assert(penBtn.title == "Stylo")
      assert(penBtn.getAttribute("aria-label") == "Stylo")
      assert(strokeBtn.title == "Couleur du trait")
      assert(undoBtn.title == "Annuler")
    }
  }
}
