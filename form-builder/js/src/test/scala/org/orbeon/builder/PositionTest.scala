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

  describe("Position.findUnderPointer with outside and overflowing cell icon bars") {

    def withGridDom(body: (html.Element, html.Element, html.Element, html.Element, html.Element, html.Element, html.Element, html.Element) => Unit): Unit = {
      val host = dom.document.createElementT("div")
      host.innerHTML =
        """<div class="fb-main">
          |  <div class="fb-main-inner">
          |    <div class="xbl-fr-section" id="pos-section-1">
          |      <div class="fr-section-title"><span class="fr-section-label">Section 1</span></div>
          |      <div class="fr-section-container">
          |        <div class="xbl-fr-grid" id="pos-grid-1">
          |          <div class="fr-grid fr-editable">
          |            <div class="fr-grid-body" id="pos-grid-1-body">
          |              <div class="fr-grid-td fb-selected" id="pos-cell-1-1">
          |                <div id="pos-control-1-control" class="xforms-control fb-itemset">
          |                  <div class="fb-control-editor-left">
          |                    <div class="fb-control-editor-left-pill">
          |                      <i class="fb-x-merge fa fa-long-arrow-right"></i>
          |                    </div>
          |                  </div>
          |                  <div class="fb-control-editor-right">
          |                    <div class="fb-control-editor-right-pill">
          |                      <i class="fb-control-label-left fa fa-outdent"></i>
          |                    </div>
          |                  </div>
          |                </div>
          |              </div>
          |              <div class="fr-grid-td" id="pos-cell-1-2"></div>
          |              <div class="fr-grid-td" id="pos-cell-2-1"></div>
          |              <div class="fr-grid-td" id="pos-cell-2-2"></div>
          |            </div>
          |          </div>
          |        </div>
          |        <div class="xbl-fr-grid" id="pos-grid-2">
          |          <div class="fr-grid fr-editable">
          |            <div class="fr-grid-body" id="pos-grid-2-body">
          |              <div class="fr-grid-td" id="pos-cell-3-1"></div>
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
        val section1    = host.querySelectorT("#pos-section-1")
        val sectionLbl  = host.querySelectorT(".fr-section-label")
        val grid1       = host.querySelectorT("#pos-grid-1")
        val grid1Body   = host.querySelectorT("#pos-grid-1-body")
        val cell11      = host.querySelectorT("#pos-cell-1-1")
        val cell12      = host.querySelectorT("#pos-cell-1-2")
        val cell21      = host.querySelectorT("#pos-cell-2-1")
        val cell22      = host.querySelectorT("#pos-cell-2-2")
        val grid2       = host.querySelectorT("#pos-grid-2")
        val grid2Body   = host.querySelectorT("#pos-grid-2-body")
        val cell31      = host.querySelectorT("#pos-cell-3-1")
        val leftEditor  = host.querySelectorT(".fb-control-editor-left")
        val leftPill    = host.querySelectorT(".fb-control-editor-left-pill")
        val rightEditor = host.querySelectorT(".fb-control-editor-right")
        val rightPill   = host.querySelectorT(".fb-control-editor-right-pill")

        stubVisibleRect(fbMainInner, left = 0,   top = 0,   width = 900, height = 600)
        stubVisibleRect(section1,    left = 40,  top = 20,  width = 800, height = 400)
        stubVisibleRect(sectionLbl,  left = 40,  top = 20,  width = 800, height = 36)
        // 2x2 grid: cols at left = 104..404 and 405..705; rows at top = 100..192 and 193..285
        stubVisibleRect(grid1,       left = 50,  top = 100, width = 655, height = 185)
        stubVisibleRect(grid1Body,   left = 104, top = 100, width = 601, height = 185)
        stubVisibleRect(cell11,      left = 104, top = 100, width = 300, height = 92)
        stubVisibleRect(cell12,      left = 405, top = 100, width = 300, height = 92)
        stubVisibleRect(cell21,      left = 104, top = 193, width = 300, height = 92)
        stubVisibleRect(cell22,      left = 405, top = 193, width = 300, height = 92)
        // Second grid right below grid-1
        stubVisibleRect(grid2,       left = 50,  top = 295, width = 655, height = 92)
        stubVisibleRect(grid2Body,   left = 104, top = 295, width = 601, height = 92)
        stubVisibleRect(cell31,      left = 104, top = 295, width = 300, height = 92)

        // Outside left editor for cell-1-1: left = 68..104 (28px pill at 68..96 + 8px bridge at 96..104)
        stubVisibleRect(leftEditor,  left = 68,  top = 100, width = 36,  height = 89)
        stubVisibleRect(leftPill,    left = 68,  top = 103, width = 28,  height = 86)

        // Outside 5-icon right editor for cell-1-1: left = 404..440 (8px bridge at 404..412 + 28px pill at 412..440),
        // top = 100..209 (overflows cell-1-1 bottom 192 by 17px into cell-2-2)
        stubVisibleRect(rightEditor, left = 404, top = 100, width = 36,  height = 109)
        stubVisibleRect(rightPill,   left = 412, top = 103, width = 28,  height = 106)

        val _ = BlockCache.cellCache
        Position.notifyOffsetMayHaveChanged()

        body(cell11, cell12, cell21, cell22, grid1, grid2, rightEditor, rightPill)
      } finally {
        dom.document.body.classList.remove("gu-unselectable")
        host.remove()
      }
    }

    it("keeps the owning cell active across the 8px bridge and onto both outside left and right icon bars") {
      withGridDom { (cell11, cell12, _, _, _, _, _, _) =>
        // Outside left palette in the left grid gutter (left = 82, top = 130) + 8px bridge (left = 100)
        assert(Position.findInCache(BlockCache.cellCache, top = 130.0, left = 82.0).isEmpty)
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 130.0, left = 100.0).map(_.el).contains(cell11))
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 130.0, left = 82.0).map(_.el).contains(cell11))
        assert(Position.findUnderPointer(BlockCache.gridBodyCache, top = 130.0, left = 82.0).map(_.el.id).contains("pos-grid-1-body"))

        // Outside right palette overlapping cell-1-2 (8px bridge at left = 408, pill at left = 424)
        assert(Position.findInCache(BlockCache.cellCache, top = 130.0, left = 424.0).map(_.el).contains(cell12))
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 130.0, left = 408.0).map(_.el).contains(cell11))
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 130.0, left = 424.0).map(_.el).contains(cell11))
      }
    }

    it("keeps the owning cell active when hovering an overflowing bottom icon on the outside right icon bar") {
      withGridDom { (cell11, _, _, cell22, _, _, _, _) =>
        // Pointer at top = 202, left = 424 (geometrically inside cell-2-2, on cell-1-1's outside right 5th icon)
        assert(Position.findInCache(BlockCache.cellCache, top = 202.0, left = 424.0).map(_.el).contains(cell22))
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 202.0, left = 424.0).map(_.el).contains(cell11))
        assert(Position.activeCellEditorCellBlockOpt(top = 202.0, left = 424.0).map(_.el).contains(cell11))
      }
    }

    it("switches to the adjacent cell once the pointer moves past the outside icon bar") {
      withGridDom { (_, cell12, cell21, cell22, _, _, _, _) =>
        // Past the right edge of cell-1-1's outside right bar into cell-1-2 (left = 445 > 440)
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 130.0, left = 445.0).map(_.el).contains(cell12))

        // Below cell-1-1's outside right bar into cell-2-2 (top = 215 > 209)
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 215.0, left = 424.0).map(_.el).contains(cell22))

        // Directly below cell-1-1 inside cell-2-1 (left = 250, top = 202)
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 202.0, left = 250.0).map(_.el).contains(cell21))
      }
    }

    it("keeps the owning grid and grid body active when a bottom-row cell icon bar overflows into the next grid") {
      withGridDom { (_, _, cell21, _, grid1, grid2, rightEditor, rightPill) =>
        // Move rightEditor onto cell-2-1 (bottom row of grid-1: top = 193..285) so it overflows to 302 (into grid-2: 295..387)
        cell21.appendChild(rightEditor)
        stubVisibleRect(rightEditor, left = 404, top = 193, width = 36, height = 109)
        stubVisibleRect(rightPill,   left = 412, top = 196, width = 28, height = 106)

        assert(Position.findInCache(BlockCache.sectionGridCache, top = 299.0, left = 424.0).map(_.el).contains(grid2))
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 299.0, left = 424.0).map(_.el).contains(cell21))
        assert(Position.findUnderPointer(BlockCache.sectionGridCache, top = 299.0, left = 424.0).map(_.el).contains(grid1))
        assert(Position.findUnderPointer(BlockCache.gridBodyCache, top = 299.0, left = 424.0).map(_.el.id).contains("pos-grid-1-body"))
      }
    }

    it("ignores the cell icon bars when hidden or while Dragula is dragging") {
      withGridDom { (_, cell12, _, _, _, _, rightEditor, rightPill) =>
        dom.document.body.classList.add("gu-unselectable")
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 130.0, left = 424.0).map(_.el).contains(cell12))
        dom.document.body.classList.remove("gu-unselectable")

        stubHiddenRect(rightEditor)
        stubHiddenRect(rightPill)
        assert(Position.findUnderPointer(BlockCache.cellCache, top = 130.0, left = 424.0).map(_.el).contains(cell12))
      }
    }

    it("keeps the owning grid and grid body active when hovering the standalone row editor pill") {
      withGridDom { (_, cell12, _, _, grid1, _, _, _) =>
        val leftEditor = dom.document.querySelectorT(".fb-control-editor-left")
        val leftPill   = dom.document.querySelectorT(".fb-control-editor-left-pill")
        // Hovering interior cell-1-2 (left = 405..705): left cell pill is next to cell-1-2 (left = 372..405),
        // while standalone `.fb-row-editor` sits at the left edge of grid-1-body (left = 71..104)
        cell12.appendChild(leftEditor)
        stubVisibleRect(leftEditor, left = 372, top = 100, width = 33, height = 89)
        stubVisibleRect(leftPill,   left = 372, top = 103, width = 28, height = 86)

        val rowEditor = dom.document.createElementT("div")
        rowEditor.className = "fb-row-editor"
        val rowPill = dom.document.createElementT("div")
        rowEditor.appendChild(rowPill)
        dom.document.body.appendChild(rowEditor)
        try {
          stubVisibleRect(rowEditor, left = 71, top = 100, width = 33, height = 86)
          stubVisibleRect(rowPill,   left = 71, top = 100, width = 28, height = 86)

          // Ensure RowEditor is initialized, then move pointer inside cell-1-2 so RowEditor records currentGridBodyOpt
          val _ = RowEditor
          Position.pointerPos = Offset(left = 450.0, top = 130.0)
          Position.notifyOffsetMayHaveChanged()

          rowEditor.show()
          stubVisibleRect(rowEditor, left = 71, top = 100, width = 33, height = 86)
          stubVisibleRect(rowPill,   left = 71, top = 100, width = 28, height = 86)

          // Pointer on cell-1-2's outside left cell pill (left = 385) resolves to cell-1-2
          assert(Position.findUnderPointer(BlockCache.cellCache, top = 130.0, left = 385.0).map(_.el).contains(cell12))

          // Pointer on standalone `.fb-row-editor` to the left of grid-1-body (left = 82 < 104):
          // cellCache is None, while gridBodyCache and sectionGridCache remain on grid-1
          assert(Position.findUnderPointer(BlockCache.cellCache, top = 130.0, left = 82.0).isEmpty)
          assert(Position.findUnderPointer(BlockCache.gridBodyCache, top = 130.0, left = 82.0).map(_.el.id).contains("pos-grid-1-body"))
          assert(Position.findUnderPointer(BlockCache.sectionGridCache, top = 130.0, left = 82.0).map(_.el).contains(grid1))
        } finally {
          Position.pointerPos = Offset(left = 0.0, top = 0.0)
          rowEditor.remove()
        }
      }
    }

    it("delivers direct cell-to-cell transitions without an intermediate exit via currentContainerTransition") {
      withGridDom { (cell11, cell12, _, _, _, _, _, _) =>
        val transitions = scala.collection.mutable.ListBuffer.empty[(Option[String], Option[String])]
        Position.currentContainerTransition(
          containerCache = BlockCache.cellCache,
          onTransition   = { (oldOpt, newOpt) =>
            transitions += ((oldOpt.map(_.el.id), newOpt.map(_.el.id)))
          }
        )
        try {
          Position.pointerPos = Offset(left = 200.0, top = 130.0)
          Position.notifyOffsetMayHaveChanged()
          Position.pointerPos = Offset(left = 500.0, top = 130.0)
          Position.notifyOffsetMayHaveChanged()
          Position.pointerPos = Offset(left = 10.0, top = 10.0)
          Position.notifyOffsetMayHaveChanged()

          assert(transitions.toList == List(
            (None,            Some(cell11.id)),
            (Some(cell11.id), Some(cell12.id)),
            (Some(cell12.id), None)
          ))
        } finally {
          Position.pointerPos = Offset(left = 0.0, top = 0.0)
        }
      }
    }
  }
}
