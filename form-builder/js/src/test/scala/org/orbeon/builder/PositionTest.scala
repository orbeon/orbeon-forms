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
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike

import scala.scalajs.js


class PositionTest extends AnyFunSpecLike {

  private def stubVisibleRect(
    elem  : html.Element,
    left  : Double,
    top   : Double,
    width : Double,
    height: Double
  ): Unit = {
    val rect = js.Dynamic.literal(
      left   = left,
      right  = left + width,
      top    = top,
      bottom = top + height,
      width  = width,
      height = height
    )
    elem.asInstanceOf[js.Dynamic].getBoundingClientRect = (() => rect): js.Function0[js.Dynamic]
    elem.asInstanceOf[js.Dynamic].getClientRects        = (() => js.Array(rect)): js.Function0[js.Array[js.Dynamic]]
  }

  private def stubHiddenRect(elem: html.Element): Unit = {
    val rect = js.Dynamic.literal(left = 0.0, right = 0.0, top = 0.0, bottom = 0.0, width = 0.0, height = 0.0)
    elem.asInstanceOf[js.Dynamic].getBoundingClientRect = (() => rect): js.Function0[js.Dynamic]
    elem.asInstanceOf[js.Dynamic].getClientRects        = (() => js.Array[js.Dynamic]()): js.Function0[js.Array[js.Dynamic]]
  }

  describe("Position.findUnderPointer with overflowing cell icon bar") {

    def withTwoRowGridDom(body: (html.Element, html.Element, html.Element, html.Element, html.Element, html.Element) => Unit): Unit = {
      val host = dom.document.createElementT("div")
      host.innerHTML =
        """<div class="fb-main">
          |  <div class="fb-main-inner">
          |    <div class="xbl-fr-section" id="section-1">
          |      <div class="fr-section-title"><span class="fr-section-label">Section 1</span></div>
          |      <div class="fr-section-container">
          |        <div class="xbl-fr-grid" id="grid-1">
          |          <div class="fr-grid fr-editable">
          |            <div class="fr-grid-body" id="grid-1-body">
          |              <div class="fr-grid-td fb-selected" id="cell-1">
          |                <div id="control-1-control" class="xforms-control fb-itemset">
          |                  <div class="fb-control-editor-right">
          |                    <div class="fb-control-editor-right-pill">
          |                      <i class="fb-control-label-left fa fa-outdent"></i>
          |                    </div>
          |                  </div>
          |                </div>
          |              </div>
          |              <div class="fr-grid-td" id="cell-2"></div>
          |            </div>
          |          </div>
          |        </div>
          |        <div class="xbl-fr-grid" id="grid-2">
          |          <div class="fr-grid fr-editable">
          |            <div class="fr-grid-body" id="grid-2-body">
          |              <div class="fr-grid-td" id="cell-3"></div>
          |            </div>
          |          </div>
          |        </div>
          |      </div>
          |    </div>
          |  </div>
          |</div>""".stripMargin
      dom.document.body.appendChild(host)
      try {
        val fbMainInner = host.querySelectorT(".fb-main-inner")
        val section1    = host.querySelectorT("#section-1")
        val sectionLbl  = host.querySelectorT(".fr-section-label")
        val grid1       = host.querySelectorT("#grid-1")
        val grid1Body   = host.querySelectorT("#grid-1-body")
        val cell1       = host.querySelectorT("#cell-1")
        val cell2       = host.querySelectorT("#cell-2")
        val grid2       = host.querySelectorT("#grid-2")
        val grid2Body   = host.querySelectorT("#grid-2-body")
        val cell3       = host.querySelectorT("#cell-3")
        val rightEditor = host.querySelectorT(".fb-control-editor-right")
        val rightPill   = host.querySelectorT(".fb-control-editor-right-pill")

        stubVisibleRect(fbMainInner, left = 0,   top = 0,   width = 800, height = 600)
        stubVisibleRect(section1,    left = 40,  top = 20,  width = 720, height = 400)
        stubVisibleRect(sectionLbl,  left = 40,  top = 20,  width = 720, height = 36)
        // Row 1 (cell-1): top = 100..192 (92px tall); Row 2 (cell-2): top = 193..285 (1px grid-gap)
        stubVisibleRect(grid1,       left = 70,  top = 100, width = 600, height = 185)
        stubVisibleRect(grid1Body,   left = 70,  top = 100, width = 600, height = 185)
        stubVisibleRect(cell1,       left = 70,  top = 100, width = 300, height = 92)
        stubVisibleRect(cell2,       left = 70,  top = 193, width = 300, height = 92)
        // Second grid right below grid-1
        stubVisibleRect(grid2,       left = 70,  top = 295, width = 600, height = 92)
        stubVisibleRect(grid2Body,   left = 70,  top = 295, width = 600, height = 92)
        stubVisibleRect(cell3,       left = 70,  top = 295, width = 300, height = 92)
        // 5-icon right editor pill: 28px wide (left = 339..367, 3px inset from cell-1 right = 370),
        // 106px tall starting at top = 103 -> bottom = 209 (overflows cell-1 bottom 192 by 17px into cell-2)
        stubVisibleRect(rightEditor, left = 339, top = 100, width = 31,  height = 109)
        stubVisibleRect(rightPill,   left = 339, top = 103, width = 28,  height = 106)

        val _ = BlockCache.cellCache
        Position.notifyOffsetMayHaveChanged()

        body(cell1, cell2, grid1, grid2, rightEditor, rightPill)
      } finally {
        dom.document.body.classList.remove("gu-unselectable")
        host.remove()
      }
    }

    it("keeps the owning cell active when hovering an overflowing icon in the right cell icon bar") {
      withTwoRowGridDom { (cell1, cell2, _, _, _, _) =>
        // Pointer in the 1px gap between cell-1 (100..192) and cell-2 (193..285), inside the overflowing 5th icon
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 192.5, left = 353.0).map(_.el).contains(cell1))

        // Pointer well inside cell-2 vertically (top = 202), horizontally on the overflowing 5th icon (left = 353)
        assert(Position.findInCache(BlockCache.cellCache, top = 202.0, left = 353.0).map(_.el).contains(cell2))
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 202.0, left = 353.0).map(_.el).contains(cell1))
        assert(Position.activeCellEditorCellBlockOpt(top = 202.0, left = 353.0).map(_.el).contains(cell1))
      }
    }

    it("switches to the cell below as soon as the pointer leaves the overflowing icon bar pill") {
      withTwoRowGridDom { (_, cell2, _, _, _, _) =>
        // Left of the pill at the same vertical position (top = 202, left = 320) -> cell-2
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 202.0, left = 320.0).map(_.el).contains(cell2))

        // Below the pill (top = 215, left = 353) -> cell-2
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 215.0, left = 353.0).map(_.el).contains(cell2))

        // In the 3px outer spacing to the right of the pill below cell-1 (top = 202, left = 369) -> cell-2
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 202.0, left = 369.0).map(_.el).contains(cell2))
      }
    }

    it("keeps the owning grid and grid body active when a bottom-row cell icon bar overflows into the next grid") {
      withTwoRowGridDom { (_, cell2, grid1, grid2, rightEditor, rightPill) =>
        // Move rightEditor into cell-2 (bottom row of grid-1: 193..285) so it overflows to 302 (into grid-2: 295..387)
        cell2.appendChild(rightEditor)
        stubVisibleRect(rightEditor, left = 339, top = 193, width = 31, height = 109)
        stubVisibleRect(rightPill,   left = 339, top = 196, width = 28, height = 106)

        // At top = 299 (inside grid-2 / cell-3 geometrically, but on cell-2's overflowing 5th icon):
        assert(Position.findInCache(BlockCache.sectionGridCache, top = 299.0, left = 353.0).map(_.el).contains(grid2))
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 299.0, left = 353.0).map(_.el).contains(cell2))
        assert(Position.findUnderPointer(BlockCache.sectionGridCache, top = 299.0, left = 353.0).map(_.el).contains(grid1))
        assert(Position.findUnderPointer(BlockCache.gridBodyCache, top = 299.0, left = 353.0).map(_.el.id).contains("grid-1-body"))
      }
    }

    it("ignores the cell icon bar when hidden or while Dragula is dragging") {
      withTwoRowGridDom { (_, cell2, _, _, rightEditor, rightPill) =>
        // During Dragula drag (.gu-unselectable on body)
        dom.document.body.classList.add("gu-unselectable")
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 202.0, left = 353.0).map(_.el).contains(cell2))
        dom.document.body.classList.remove("gu-unselectable")

        // When hidden
        stubHiddenRect(rightEditor)
        stubHiddenRect(rightPill)
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 202.0, left = 353.0).map(_.el).contains(cell2))
      }
    }
  }
}
