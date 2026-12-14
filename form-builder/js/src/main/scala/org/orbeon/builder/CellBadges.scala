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

import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.{document, html}


// Manage responsive compaction and label spacing for Form Builder control cell badges (#8217).
object CellBadges {

  import Private.*

  private[builder] final case class BadgeLayoutDecision(
    compact          : Boolean,
    labelReservePxOpt: Option[Double],
    alignLeft        : Boolean
  )

  private[builder] val LabelBadgeGapPx     = 4.0
  private[builder] val SummaryPillWidthPx  = 30.0

  private[builder] val CompactClass        = "fb-badges-compact"
  private[builder] val ExpandedClass       = "fb-badges-expanded"
  private[builder] val AlignLeftClass      = "fb-badges-align-left"
  private[builder] val SummaryClass        = "fb-control-cell-badges-summary"
  private[builder] val LabelReserveCssProp = "--fb-cell-badges-reserve"

  def init(): Unit = {
    // Register before `BlockCache` so any label wrapping caused by badge reserve is reflected in cached rects.
    Position.onOffsetMayHaveChanged(() => update())

    document.addEventListener(DomEventNames.Click, (event: dom.Event) => {
      val target = event.targetT

      target.closestOpt(s".$SummaryClass") match {
        case Some(summaryEl) =>
          summaryEl.closestOpt(".fb-control-cell-badges").foreach { badgesEl =>
            event.preventDefault()
            event.stopPropagation()
            val willExpand = ! badgesEl.hasClass(ExpandedClass)
            closeAllExpanded(exceptOpt = Some(badgesEl))
            badgesEl.toggleClass(ExpandedClass, willExpand)
            badgesEl.setAttribute("aria-expanded", willExpand.toString)
          }
        case None =>
          target.closestOpt(".fb-control-cell-badge") match {
            case Some(badgeEl) =>
              badgeEl.closestOpt(".fb-control-cell-badges").foreach { badgesEl =>
                if (badgesEl.hasClass(ExpandedClass)) {
                  badgesEl.classList.remove(ExpandedClass)
                  badgesEl.setAttribute("aria-expanded", "false")
                }
              }
            case None =>
              if (target.closestOpt(s".fb-control-cell-badges.$ExpandedClass").isEmpty)
                closeAllExpanded(exceptOpt = None)
          }
      }
    }, useCapture = true)

    document.addEventListener(DomEventNames.KeyDown, (event: dom.KeyboardEvent) => {
      event.key match {
        case "Escape" =>
          val hadExpanded = closeAllExpanded(exceptOpt = None)
          Option(document.activeElement).collect { case el: html.Element => el }.foreach { activeEl =>
            if (activeEl.closestOpt(s".fb-control-cell-badges.$CompactClass").isDefined) {
              activeEl.blur()
              if (hadExpanded)
                event.preventDefault()
            }
          }
        case "Enter" | " " =>
          val target = event.targetT
          if (target.hasClass("fb-control-cell-badge")) {
            event.preventDefault()
            target.click()
          } else if (target.hasClass("fb-control-cell-badges") && target.hasClass(CompactClass)) {
            event.preventDefault()
            val willExpand = ! target.hasClass(ExpandedClass)
            closeAllExpanded(exceptOpt = Some(target))
            target.toggleClass(ExpandedClass, willExpand)
            target.setAttribute("aria-expanded", willExpand.toString)
          }
        case _ =>
      }
    })
  }

  def update(): Unit =
    Option(document.body).foreach(syncAll)

  private[builder] def computeBadgeLayout(
    visibleBadgeCount   : Int,
    fullBadgesWidth     : Double,
    summaryWidth        : Double,
    cellInnerWidth      : Double,
    labelBoxWidthOpt    : Option[Double],
    labelContentWidthOpt: Option[Double],
    badgesRight         : Double,
    containerLeft       : Double
  ): BadgeLayoutDecision =
    if (visibleBadgeCount <= 0 || fullBadgesWidth <= 0.0) {
      BadgeLayoutDecision(compact = false, labelReservePxOpt = None, alignLeft = false)
    } else {
      labelBoxWidthOpt match {
        case Some(labelBoxWidth) if labelBoxWidth > 0.0 =>
          val contentWidth = labelContentWidthOpt.getOrElse(0.0)
          val fullCollides =
            fullBadgesWidth > labelBoxWidth ||
              (contentWidth > 0.0 && contentWidth + LabelBadgeGapPx + fullBadgesWidth > labelBoxWidth)
          val compact      = visibleBadgeCount > 1 && fullCollides
          val badgeWidth   = if (compact) summaryWidth else fullBadgesWidth
          val reservePx    = math.min(math.ceil(badgeWidth + LabelBadgeGapPx), math.max(0.0, labelBoxWidth - 1.0))
          val alignLeft    = compact && (badgesRight - fullBadgesWidth < containerLeft)
          BadgeLayoutDecision(
            compact           = compact,
            labelReservePxOpt = Option.when(reservePx > 0.0)(reservePx),
            alignLeft         = alignLeft
          )
        case _ =>
          val compact   = visibleBadgeCount > 1 && cellInnerWidth > 0.0 && fullBadgesWidth > cellInnerWidth
          val alignLeft = compact && (badgesRight - fullBadgesWidth < containerLeft)
          BadgeLayoutDecision(
            compact           = compact,
            labelReservePxOpt = None,
            alignLeft         = alignLeft
          )
      }
    }

  private[builder] def syncAll(root: html.Element): Unit = {
    val allBadgeGroups = root.querySelectorAllT(".fr-grid.fr-editable .fr-grid-td > .fb-control-cell-badges")
    val badgesHidden   = root.querySelectorOpt(".fb-main.fb-hide-cell-badges").isDefined

    if (badgesHidden) {
      for (badgesEl <- allBadgeGroups)
        badgesEl.parentElementOpt.foreach(clearCellState(_, badgesEl))
      return
    }

    val activeEntries =
      allBadgeGroups.flatMap { badgesEl =>
        badgesEl.parentElementOpt.flatMap { cellEl =>
          val visibleBadges =
            if (badgesEl.hasClass("xforms-disabled"))
              Nil
            else
              badgesEl.childrenT.filter(el => el.hasClass("fb-control-cell-badge") && ! el.hasClass("xforms-hidden")).toList

          if (visibleBadges.isEmpty) {
            clearCellState(cellEl, badgesEl)
            None
          } else {
            val summaryTitle = syncSummaryElement(badgesEl, visibleBadges)
            Some(ActiveCell(cellEl, badgesEl, visibleBadges, summaryTitle))
          }
        }
      }

    if (activeEntries.isEmpty)
      return

    // Phase 1 (Write): temporarily clear compact state and label reserve so we measure natural widths in one pass.
    for (entry <- activeEntries) {
      entry.badgesEl.classList.remove(CompactClass)
      entry.badgesEl.classList.remove(AlignLeftClass)
      entry.cellEl.style.removeProperty(LabelReserveCssProp)
    }

    // Phase 2 (Read): read all geometries together to avoid layout thrashing.
    val containerLeft =
      root.querySelectorOpt(".fb-main-inner").map(_.getBoundingClientRect().left).getOrElse(0.0)

    val decisions =
      activeEntries.map { entry =>
        val badgesRect      = entry.badgesEl.getBoundingClientRect()
        val cellRect        = entry.cellEl.getBoundingClientRect()
        val fullBadgesWidth = badgesRect.width
        val badgesRight     = badgesRect.right
        val rightMargin     = math.max(0.0, cellRect.right - badgesRight)
        val cellInnerWidth  = math.max(0.0, cellRect.width - rightMargin * 2.0)

        val labelElOpt = findVisibleTopLabel(entry.cellEl)
        val (labelBoxWidthOpt, labelContentWidthOpt) =
          labelElOpt match {
            case Some(labelEl) =>
              val labelRect = labelEl.getBoundingClientRect()
              (Some(labelRect.width), Some(measureLabelContentWidth(labelEl, labelRect.left)))
            case None =>
              (None, None)
          }

        val decision = computeBadgeLayout(
          visibleBadgeCount    = entry.visibleBadges.size,
          fullBadgesWidth      = fullBadgesWidth,
          summaryWidth         = SummaryPillWidthPx,
          cellInnerWidth       = cellInnerWidth,
          labelBoxWidthOpt     = labelBoxWidthOpt,
          labelContentWidthOpt = labelContentWidthOpt,
          badgesRight          = badgesRight,
          containerLeft        = containerLeft
        )
        (entry, decision)
      }

    // Phase 3 (Write): apply final compact state, focusability, and label reserve in one batch.
    for ((entry, decision) <- decisions) {
      entry.badgesEl.toggleClass(CompactClass, decision.compact)
      entry.badgesEl.toggleClass(AlignLeftClass, decision.alignLeft)

      if (decision.compact) {
        entry.badgesEl.setAttribute("tabindex", "0")
        entry.badgesEl.setAttribute("aria-label", entry.summaryTitle)
        entry.badgesEl.setAttribute("aria-expanded", entry.badgesEl.hasClass(ExpandedClass).toString)
        for (badgeEl <- entry.visibleBadges)
          badgeEl.setAttribute("tabindex", "0")
      } else {
        entry.badgesEl.classList.remove(ExpandedClass)
        entry.badgesEl.removeAttribute("tabindex")
        entry.badgesEl.removeAttribute("aria-label")
        entry.badgesEl.removeAttribute("aria-expanded")
        for (badgeEl <- entry.visibleBadges)
          badgeEl.removeAttribute("tabindex")
      }

      decision.labelReservePxOpt match {
        case Some(px) => entry.cellEl.style.setProperty(LabelReserveCssProp, s"${px.toInt}px")
        case None     => entry.cellEl.style.removeProperty(LabelReserveCssProp)
      }
    }
  }

  private object Private {

    final case class ActiveCell(
      cellEl       : html.Element,
      badgesEl     : html.Element,
      visibleBadges: List[html.Element],
      summaryTitle : String
    )

    def clearCellState(cellEl: html.Element, badgesEl: html.Element): Unit = {
      badgesEl.classList.remove(CompactClass)
      badgesEl.classList.remove(ExpandedClass)
      badgesEl.classList.remove(AlignLeftClass)
      badgesEl.removeAttribute("tabindex")
      badgesEl.removeAttribute("aria-label")
      badgesEl.removeAttribute("aria-expanded")
      for (badgeEl <- badgesEl.childrenT if badgeEl.hasClass("fb-control-cell-badge"))
        badgeEl.removeAttribute("tabindex")
      cellEl.style.removeProperty(LabelReserveCssProp)
    }

    def closeAllExpanded(exceptOpt: Option[html.Element]): Boolean = {
      var closedAny = false
      for {
        el <- document.querySelectorAllT(s".fb-control-cell-badges.$ExpandedClass")
        if ! exceptOpt.contains(el)
      } {
        el.classList.remove(ExpandedClass)
        el.setAttribute("aria-expanded", "false")
        closedAny = true
      }
      closedAny
    }

    def syncSummaryElement(badgesEl: html.Element, visibleBadges: List[html.Element]): String = {
      val summaryEl =
        badgesEl.childrenT
          .find(_.hasClass(SummaryClass))
          .getOrElse {
            val el = document.createElementT("span")
            el.className = SummaryClass
            el.setAttribute("role", "button")
            badgesEl.appendChild(el)
            el
          }

      val hasFormula =
        visibleBadges.exists(_.querySelectorOpt(".fb-badge-fx:not(.xforms-hidden)").isDefined)

      val title =
        visibleBadges
          .flatMap(el => Option(el.getAttribute("title")).flatMap(_.trimAllToOpt))
          .mkString("\n")

      val countText = visibleBadges.size.toString
      val iconKind  = if (hasFormula) "fx" else "sliders"

      if (
        summaryEl.getAttribute("data-fb-summary-icon") != iconKind ||
        summaryEl.getAttribute("data-fb-summary-count") != countText
      ) {
        summaryEl.textContent = ""
        val iconEl =
          if (hasFormula) {
            val fx = document.createElementT("span")
            fx.className = "fb-badge-fx"
            fx.textContent = "fx"
            fx
          } else {
            val icon = document.createElementT("i")
            icon.className = "fa fa-sliders"
            icon.setAttribute("aria-hidden", "true")
            icon
          }
        val countEl = document.createElementT("span")
        countEl.className = "fb-badge-count"
        countEl.textContent = countText
        summaryEl.append(iconEl, countEl)
        summaryEl.setAttribute("data-fb-summary-icon", iconKind)
        summaryEl.setAttribute("data-fb-summary-count", countText)
      }

      if (summaryEl.getAttribute("title") != title)
        summaryEl.setAttribute("title", title)
      if (summaryEl.getAttribute("aria-label") != title)
        summaryEl.setAttribute("aria-label", title)

      title
    }

    def findVisibleTopLabel(cellEl: html.Element): Option[html.Element] =
      cellEl.childrenT
        .find(el =>
          ! el.hasClass("fb-control-cell-badges") &&
          ! el.hasClass("fb-control-editor-left") &&
          ! el.hasClass("fb-control-editor-right") &&
          ! el.hasClass("fb-control-editor-top") &&
          ! el.hasClass("gu-transit") &&
          ! el.hasClass("gu-mirror") &&
          (el.hasClass("xbl-component") || el.hasClass("xforms-control") || el.hasClass("xforms-group"))
        )
        .flatMap(_.childrenT.find(_.hasClass("xforms-label")))
        .filter(labelEl => labelEl.offsetWidth > 0 && labelEl.offsetHeight > 0)

    def measureLabelContentWidth(labelEl: html.Element, labelLeft: Double): Double = {
      val range = document.createRange()
      range.selectNodeContents(labelEl)
      val rects = range.getClientRects()
      var maxWidth = 0.0
      var i = 0
      while (i < rects.length) {
        val r = rects(i)
        if (r.width > 0.0) {
          val rightExtent = r.right - labelLeft
          if (rightExtent > maxWidth)
            maxWidth = rightExtent
        }
        i += 1
      }
      maxWidth
    }
  }
}
