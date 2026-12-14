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

import org.orbeon.builder.CellBadges.BadgeLayoutDecision
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike


class CellBadgesTest extends AnyFunSpecLike {

  describe("CellBadges.computeBadgeLayout") {

    it("must keep badges expanded when label and full badges fit on one line") {
      val decision = CellBadges.computeBadgeLayout(
        visibleBadgeCount    = 3,
        fullBadgesWidth      = 84.0,
        summaryWidth         = 30.0,
        cellInnerWidth       = 175.0,
        labelBoxWidthOpt     = Some(175.0),
        labelContentWidthOpt = Some(52.0),
        badgesRight          = 300.0,
        containerLeft        = 100.0
      )

      assert(decision == BadgeLayoutDecision(compact = false, labelReservePxOpt = Some(88.0), alignLeft = false))
    }

    it("must compact 2+ badges into a summary pill when they would collide with the label") {
      val decision = CellBadges.computeBadgeLayout(
        visibleBadgeCount    = 3,
        fullBadgesWidth      = 84.0,
        summaryWidth         = 30.0,
        cellInnerWidth       = 110.0,
        labelBoxWidthOpt     = Some(110.0),
        labelContentWidthOpt = Some(52.0),
        badgesRight          = 300.0,
        containerLeft        = 100.0
      )

      assert(decision == BadgeLayoutDecision(compact = true, labelReservePxOpt = Some(34.0), alignLeft = false))
    }

    it("must keep a single badge expanded and reserve space so long labels wrap instead of overlapping") {
      val decision = CellBadges.computeBadgeLayout(
        visibleBadgeCount    = 1,
        fullBadgesWidth      = 22.0,
        summaryWidth         = 30.0,
        cellInnerWidth       = 110.0,
        labelBoxWidthOpt     = Some(110.0),
        labelContentWidthOpt = Some(105.0),
        badgesRight          = 300.0,
        containerLeft        = 100.0
      )

      assert(decision == BadgeLayoutDecision(compact = false, labelReservePxOpt = Some(26.0), alignLeft = false))
    }

    it("must keep badges expanded in label-less cells (single-row repeats / separate labels) when they fit") {
      val decision = CellBadges.computeBadgeLayout(
        visibleBadgeCount    = 3,
        fullBadgesWidth      = 84.0,
        summaryWidth         = 32.0,
        cellInnerWidth       = 110.0,
        labelBoxWidthOpt     = None,
        labelContentWidthOpt = None,
        badgesRight          = 300.0,
        containerLeft        = 100.0
      )

      assert(decision == BadgeLayoutDecision(compact = false, labelReservePxOpt = None, alignLeft = false))
    }

    it("must compact badges in label-less cells when they exceed the cell inner width") {
      val decision = CellBadges.computeBadgeLayout(
        visibleBadgeCount    = 3,
        fullBadgesWidth      = 84.0,
        summaryWidth         = 32.0,
        cellInnerWidth       = 64.0,
        labelBoxWidthOpt     = None,
        labelContentWidthOpt = None,
        badgesRight          = 300.0,
        containerLeft        = 100.0
      )

      assert(decision == BadgeLayoutDecision(compact = true, labelReservePxOpt = None, alignLeft = false))
    }

    it("must align expanded tray to the left when expanding leftward would clip past the container left edge") {
      val decision = CellBadges.computeBadgeLayout(
        visibleBadgeCount    = 4,
        fullBadgesWidth      = 120.0,
        summaryWidth         = 30.0,
        cellInnerWidth       = 80.0,
        labelBoxWidthOpt     = Some(80.0),
        labelContentWidthOpt = Some(50.0),
        badgesRight          = 180.0,
        containerLeft        = 100.0
      )

      assert(decision == BadgeLayoutDecision(compact = true, labelReservePxOpt = Some(34.0), alignLeft = true))
    }
  }

  describe("CellBadges.syncAll") {

    it("must create and update the summary pill with formula vs non-formula icon, count, and tooltip, and clean up when disabled or hidden") {
      val host = dom.document.createElementT("div")
      host.innerHTML =
        """
          |<div class="fb-main">
          |  <div class="fb-main-inner">
          |    <div class="fr-grid fr-editable">
          |      <div class="fr-grid-body">
          |        <div id="cell-1" class="fr-grid-td">
          |          <span class="xbl-component">
          |            <label class="xforms-label">Subtotal</label>
          |          </span>
          |          <span id="badges-1" class="xforms-group fb-control-cell-badges">
          |            <span class="fb-control-cell-badge fb-badge-readonly" role="button" title="Read-Only: Yes">
          |              <i class="fa fa-lock"></i>
          |              <span class="fb-badge-fx xforms-hidden">fx</span>
          |            </span>
          |            <span class="fb-control-cell-badge fb-badge-validations" role="button" title="Validations (1)">
          |              <i class="fa fa-check-circle"></i>
          |            </span>
          |            <span class="fb-control-cell-badge fb-badge-calculate" role="button" title="Calculated Value: sum($line-total)">
          |              <span class="fb-badge-fx">= fx</span>
          |            </span>
          |            <span class="fb-control-cell-badge fb-badge-default xforms-hidden" role="button" title="">
          |              <span class="fb-badge-fx">⇥ fx</span>
          |            </span>
          |          </span>
          |        </div>
          |        <div id="cell-2" class="fr-grid-td">
          |          <span class="xbl-component">
          |            <label class="xforms-label">Status</label>
          |          </span>
          |          <span id="badges-2" class="xforms-group fb-control-cell-badges">
          |            <span class="fb-control-cell-badge fb-badge-readonly" role="button" title="Read-Only: Yes">
          |              <i class="fa fa-lock"></i>
          |              <span class="fb-badge-fx xforms-hidden">fx</span>
          |            </span>
          |            <span class="fb-control-cell-badge fb-badge-validations" role="button" title="Validations (2)">
          |              <i class="fa fa-check-circle"></i>
          |            </span>
          |          </span>
          |        </div>
          |      </div>
          |    </div>
          |  </div>
          |</div>
          |""".stripMargin

      CellBadges.syncAll(host)

      val badges1  = host.querySelectorT("#badges-1")
      val summary1 = badges1.querySelectorOpt(s".${CellBadges.SummaryClass}")
      assert(summary1.isDefined)
      assert(summary1.get.querySelectorOpt(".fb-badge-fx").exists(_.textContent == "fx"))
      assert(summary1.get.querySelectorOpt(".fb-badge-count").exists(_.textContent == "3"))
      assert(summary1.get.getAttribute("title") == "Read-Only: Yes\nValidations (1)\nCalculated Value: sum($line-total)")

      val badges2  = host.querySelectorT("#badges-2")
      val summary2 = badges2.querySelectorOpt(s".${CellBadges.SummaryClass}")
      assert(summary2.isDefined)
      assert(summary2.get.querySelectorOpt("i.fa-sliders").isDefined)
      assert(summary2.get.querySelectorOpt(".fb-badge-count").exists(_.textContent == "2"))
      assert(summary2.get.getAttribute("title") == "Read-Only: Yes\nValidations (2)")

      // Simulate disabling badges on cell 1
      val cell1 = host.querySelectorT("#cell-1")
      badges1.classList.add(CellBadges.CompactClass)
      badges1.classList.add(CellBadges.ExpandedClass)
      cell1.style.setProperty(CellBadges.LabelReserveCssProp, "38px")
      badges1.classList.add("xforms-disabled")

      CellBadges.syncAll(host)

      assert(! badges1.hasClass(CellBadges.CompactClass))
      assert(! badges1.hasClass(CellBadges.ExpandedClass))
      assert(cell1.style.getPropertyValue(CellBadges.LabelReserveCssProp) == "")

      // Simulate globally hiding badges
      val fbMain = host.querySelectorT(".fb-main")
      val cell2  = host.querySelectorT("#cell-2")
      badges2.classList.add(CellBadges.CompactClass)
      cell2.style.setProperty(CellBadges.LabelReserveCssProp, "38px")
      fbMain.classList.add("fb-hide-cell-badges")

      CellBadges.syncAll(host)

      assert(! badges2.hasClass(CellBadges.CompactClass))
      assert(cell2.style.getPropertyValue(CellBadges.LabelReserveCssProp) == "")
    }
  }
}
