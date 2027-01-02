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
package org.orbeon.fr

import io.circe.generic.auto.*
import io.circe.parser.decode
import io.circe.syntax.*
import org.orbeon.facades.WeakMap
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.AjaxClient
import org.scalajs.dom
import org.scalajs.dom.{ResizeObserver, html}

import scala.collection.mutable
import scala.scalajs.js
import scala.util.Try


object SearchResultsTableSupport {

  import Private.*

  val TableSelector             = ".orbeon .fr-search-results table:not(.fr-table-no-form-data)"
  val EmptyTableSelector        = ".orbeon .fr-search-results table.fr-table-no-form-data"
  val FixedTableClass           = "fr-table-fixed"
  val MeasuringTableClass       = "fr-table-measuring"
  val ColgroupClass             = "fr-table-colgroup"
  val ColResizerClass           = "fr-col-resizer"
  val CellTruncatedClass        = "fr-cell-truncated"
  val ScrollWidthCssVar         = "--fr-cell-scroll-width"
  val PillCollapsedClass        = "fr-pill-collapsed"
  val PillsOverflowTriggerClass = "fr-pills-overflow-trigger"
  val PillsOverflowPopoverClass = "fr-pills-overflow-popover"
  val PillsPopoverTitleClass    = "fr-pills-popover-title"
  val PillsPopoverHeaderClass   = "fr-pills-overflow-popover-header"
  val PillsPopoverBodyClass     = "fr-pills-overflow-popover-body"
  val PillsTrailingBadgeClass   = "fr-pills-trailing-badge"
  val PillsGridClass            = "fr-pills-grid"
  val PillsGridColsCssVar       = "--fr-pills-grid-cols"
  val PopoverOpenClass          = "fr-popover-open"
  val StickyColClass            = "fr-sticky-col"
  val StickyEdgeClass           = "fr-sticky-edge"
  val ScrolledStartClass        = "is-scrolled-start"
  val CanScrollEndClass         = "can-scroll-end"
  val SearchBoxSuffixSelector   =
    ".orbeon .fr-home-search-box > .fr-search-box-suffix, .orbeon .fr-summary-search-box > .fr-search-box-suffix"
  val SearchSuffixPaddingCssVar = "--fr-search-suffix-padding"

  private[fr] def compressWidthsToFit(
    widths       : Vector[Double],
    floors       : Vector[Double],
    manualMask   : Vector[Boolean],
    wrapperWidth : Int
  ): Option[Vector[Double]] = {
    val total  = widths.sum
    val excess = total - wrapperWidth.toDouble
    if (wrapperWidth <= 0 || excess <= 0.0) {
      None
    } else {
      val slacks = widths.indices.map { i =>
        if (manualMask(i)) 0.0 else math.max(0.0, widths(i) - floors(i))
      }
      val totalSlack = slacks.sum
      if (totalSlack < excess) {
        None
      } else {
        val ratio = excess / totalSlack
        val compressed = widths.indices.map { i =>
          if (slacks(i) > 0.0) math.max(floors(i), math.floor(widths(i) - slacks(i) * ratio))
          else widths(i)
        }.toArray

        var diff    = math.round(compressed.sum - wrapperWidth.toDouble).toInt
        var changed = true
        while (diff > 0 && changed) {
          changed = false
          var i = 0
          while (diff > 0 && i < compressed.length) {
            if (! manualMask(i) && compressed(i) > floors(i)) {
              compressed(i) -= 1.0
              diff -= 1
              changed = true
            }
            i += 1
          }
        }
        changed = true
        while (diff < 0 && changed) {
          changed = false
          var i = 0
          while (diff < 0 && i < compressed.length) {
            if (slacks(i) > 0.0 && compressed(i) < widths(i)) {
              compressed(i) += 1.0
              diff += 1
              changed = true
            }
            i += 1
          }
        }

        Some(compressed.toVector)
      }
    }
  }

  private[fr] def adjustWidthsForOverflowPeek(
    widths       : Vector[Double],
    floors       : Vector[Double],
    manualMask   : Vector[Boolean],
    wrapperWidth : Int
  ): Vector[Double] = {
    val n     = widths.length
    val total = widths.sum
    if (n < 2 || wrapperWidth <= 0 || total <= wrapperWidth + 1.0) {
      widths
    } else {
      val MinNextColPeekPx     = 32.0
      val TargetNextColPeekPx  = 42.0
      val FlushOvershootZonePx = 20.0
      val MaxTotalPeekShrinkPx = 72.0
      val TargetOvershootPx    = 36.0

      var cum       = 0.0
      var boundaryK = -1
      var i         = 0
      while (i < n - 1 && boundaryK < 0) {
        cum += widths(i)
        val inUndershootDanger = cum <= wrapperWidth && (wrapperWidth - cum) < MinNextColPeekPx
        val inOvershootDanger  = cum > wrapperWidth  && (cum - wrapperWidth) < FlushOvershootZonePx
        if (inUndershootDanger || inOvershootDanger)
          boundaryK = i
        i += 1
      }

      if (boundaryK < 0) {
        widths
      } else {
        val cumAtK       = widths.take(boundaryK + 1).sum
        val targetCum    = wrapperWidth.toDouble - TargetNextColPeekPx
        val neededShrink = cumAtK - targetCum
        val slacks       = (0 to boundaryK).map { j =>
          if (manualMask(j)) 0.0 else math.max(0.0, widths(j) - floors(j))
        }
        val totalSlack   = slacks.sum

        if (neededShrink > 0.0 && totalSlack >= neededShrink && neededShrink <= MaxTotalPeekShrinkPx) {
          widths.zipWithIndex.map { case (w, j) =>
            if (j <= boundaryK && slacks(j) > 0.0)
              math.round(w - neededShrink * (slacks(j) / totalSlack)).toDouble
            else
              w
          }
        } else {
          // Cannot shrink preceding columns enough; nudge non-manual columns slightly wider so column `boundaryK` visibly clips mid-cell
          val nonManualIndices = (0 to boundaryK).filterNot(manualMask)
          val neededGrow       = (wrapperWidth.toDouble + TargetOvershootPx) - cumAtK
          if (neededGrow > 0.0 && neededGrow <= 56.0 && nonManualIndices.nonEmpty) {
            val perCol = neededGrow / nonManualIndices.size
            widths.zipWithIndex.map { case (w, j) =>
              if (j <= boundaryK && ! manualMask(j))
                math.round(w + perCol).toDouble
              else
                w
            }
          } else {
            widths
          }
        }
      }
    }
  }

  def init(): Unit =
    if (! initialized) {
      initialized = true
      DomSupport.onElementFoundOrAdded(
        dom.document.body,
        TableSelector,
        tableElem => syncTable(tableElem)
      )
      DomSupport.onElementFoundOrAdded(
        dom.document.body,
        SearchBoxSuffixSelector,
        suffixElem => observeAndSyncSearchBoxSuffix(suffixElem)
      )
      dom.document.addEventListener("orbeon:form-loaded", (_: dom.Event) => syncAll())
      AjaxClient.ajaxResponseProcessed.add(_ => syncAll())
      val fonts = dom.document.asInstanceOf[js.Dynamic].fonts
      if (! js.isUndefined(fonts) && fonts != null) {
        if (! js.isUndefined(fonts.ready))
          fonts.ready.`then`((() => syncAll()): js.Function0[Unit])
        if (js.typeOf(fonts.addEventListener) == "function")
          fonts.addEventListener("loadingdone", ((_: js.Any) => syncAll()): js.Function1[js.Any, Unit])
      }
    }

  def markUnlockForNextSync(): Unit = {
    unlockPending = true
    statesByScope.values.foreach(_.isLocked = false)
    clearStoredLockedWidthsForCurrentPath()
  }

  def resetAllStates(clearManual: Boolean = true): Unit = {
    unlockPending = false
    closeActivePillsPopover()
    statesByScope.values.foreach { state =>
      state.wrapperObserver.foreach(_.disconnect())
      state.cellObserver.foreach(_.disconnect())
    }
    statesByScope.clear()
    searchSuffixObserver.foreach(_.disconnect())
    searchSuffixObserver = None
    if (clearManual)
      clearStoredWidthsForCurrentPath(keepManual = false)
    else
      clearStoredLockedWidthsForCurrentPath()
  }

  def syncAll(): Unit = {
    val shouldUnlock = unlockPending
    unlockPending = false
    dom.document
      .querySelectorAllT(EmptyTableSelector)
      .foreach(clearFixedTableLayout)
    dom.document
      .querySelectorAllT(TableSelector)
      .foreach(tableElem => syncTable(tableElem, forceRemeasure = shouldUnlock))
    syncAllSearchBoxSuffixes()
  }

  def syncTable(tableElem: html.Element, forceRemeasure: Boolean = false): Unit =
    if (dom.document.body.contains(tableElem)) {
      if (tableElem.hasClass("fr-table-no-form-data")) {
        clearFixedTableLayout(tableElem)
      } else {
        tableElem.closestOpt(".fr-search-results").foreach { wrapperElem =>
          ensureWrapperAccessibility(wrapperElem)
          val state = getOrCreateTableState(tableElem, wrapperElem)
          if (forceRemeasure)
            state.isLocked = false

          if (isTableLaidOut(wrapperElem, tableElem)) {
            val visibleThs = findVisibleHeaders(tableElem)
            if (visibleThs.nonEmpty) {
              val cols = classifyColumns(visibleThs)
              val sig  = computeColumnSignature(cols)

              val signatureChanged = state.lastSignature.exists(_ != sig)
              if (forceRemeasure || signatureChanged)
                state.isLocked = false

              state.lastSignature = Some(sig)

              if (! state.isLocked) {
                state.clearTransientMeasurementCaches()
                val restoredFromSession =
                  ! forceRemeasure &&
                    hasActiveSearchUrlParam &&
                    tryRestoreLockedWidthsFromSession(sig, state)

                if (! restoredFromSession) {
                  measureInitialWidths(tableElem, cols, state)
                } else {
                  ensureMeasurementMetrics(tableElem, cols, state)
                  ensureActionsColumnFits(tableElem, cols, state)
                }

                state.isLocked = true
                persistToSession(sig, state)
              } else {
                // Measure any column that newly became visible on a later page (such as `.fr-repeat-labels` when a draft row appears)
                val missingCols    = cols.filterNot(c => state.lockedWidths.contains(c.key))
                var widthsAdjusted = false
                if (missingCols.nonEmpty) {
                  measureMissingColumns(tableElem, cols, missingCols, state)
                  widthsAdjusted = true
                }
                if (ensureActionsColumnFits(tableElem, cols, state))
                  widthsAdjusted = true
                if (ensureLabelsColumnFits(tableElem, cols, state))
                  widthsAdjusted = true
                if (widthsAdjusted)
                  persistToSession(sig, state)
              }

              if (tableElem.closestOpt(".card").isEmpty)
                attachResizers(tableElem, cols)
              applyWidthsToColgroup(wrapperElem, tableElem, cols, state)
              observeAndRefreshTruncations(tableElem, state)
            }
          }
        }
      }
    }

  def resetTableWidths(tableElem: html.Element, clearManual: Boolean = false): Unit =
    findTableStateOpt(tableElem).foreach { state =>
      state.isLocked = false
      state.lockedWidths.clear()
      state.clearTransientMeasurementCaches()
      if (clearManual)
        state.manualWidths.clear()
      syncTable(tableElem, forceRemeasure = true)
    }

  private object Private {

    val StorageKeyPrefix         = "orbeon.fr.table.widths:"
    val MinManualWidthPx         = 48.0
    val SelectionMinPx           = 24.0
    val LabelsMinCh              = 11.5
    val MetadataDateCh           = 10.5
    val MetadataUserMinCh        = 13.0
    val MetadataUserMaxCh        = 22.0
    val MetadataStageMinCh       = 14.0
    val MetadataStageMaxCh       = 24.0
    val MetadataHeadroomCh       = 1.0
    val StatusMinCh              = 14.0
    val StatusHeadroomCh         = 1.0
    val VersionMaxCh             = 16.0
    val DynamicEmptyFloorCh      = 12.0
    val DynamicMaxCh             = 28.0
    val DynamicWideThresholdCh   = 30.0
    val DynamicWideMaxCh         = 34.0
    val DynamicFlexMinCh         = 24.0
    val DynamicFlexCapCh         = 32.0
    val DynamicCompactFlexMinCh  = 15.0
    val DynamicCompactFlexCapCh  = 22.0
    val DynamicCompactMaxCh      = 18.0
    val CompactShortColMaxCh     = 16.0
    val DynamicTextHeadroomCh    = 2.5
    val DynamicNumHeadroomCh     = 1.5
    val DynamicCompactHeadroomCh = 1.0
    val FitFlexMinCh             = 16.0
    val FitDynamicMinCh          = 12.0
    val FitMetadataDateMinCh     = 9.0
    val FitMetadataTextMinCh     = 12.0
    val SearchSuffixGapPx        = 8.0
    val DefaultSearchSuffixInset = 6.0
    val PillsMinCh               = 15.0
    val PillsMaxCh               = 19.0
    val DefaultPillsGapPx        = 5.0
    val MaxVersionGridCols       = 5
    val PopoverHoverOpenDelayMs  = 120
    val PopoverHoverCloseDelayMs = 150
    val PopoverViewportMarginPx  = 8.0
    val PopoverVerticalOffsetPx  = 6.0
    val KeyboardStepPx           = 8.0
    val KeyboardShiftStepPx      = 24.0

    val HiddenOrDelimiterClasses = Seq(
      "xforms-repeat-begin-end",
      "xforms-repeat-delimiter",
      "xforms-group-begin-end",
      "xforms-disabled",
      "xforms-hidden"
    )

    val PreservedPillClasses = List(
      "fr-table-pill",
      "fr-version-badge",
      "fr-pill-neutral",
      "fr-pill-muted",
      "fr-pill-success",
      "fr-pill-info",
      "fr-pill-warning",
      "fr-pill-unavailable",
      "fr-pill-active"
    )

    val TruncationCandidateSelector =
      "tbody .fr-summary-cell-value, tbody .fr-form-slug:not(.xforms-hidden), tbody td > a:not(.fr-summary-cell-link):not(.xforms-hidden), tbody td.fr-status, tbody td.fr-title, tbody td.fr-created, tbody td.fr-modified, tbody td.fr-created-by, tbody td.fr-last-modified-by, tbody td.fr-workflow-stage"

    sealed trait ColumnKind
    object ColumnKind {
      case object Selection     extends ColumnKind
      case object Labels        extends ColumnKind
      case object Actions       extends ColumnKind
      case object Status        extends ColumnKind
      case object Version       extends ColumnKind
      case object MetadataDate  extends ColumnKind
      case object MetadataUser  extends ColumnKind
      case object MetadataStage extends ColumnKind
      case object Dynamic       extends ColumnKind
    }

    case class ColumnDescriptor(
      index      : Int,
      key        : String,
      kind       : ColumnKind,
      thElem     : html.Element,
      alignRight : Boolean,
      labelText  : String
    ) {
      def isDataColumn: Boolean =
        kind != ColumnKind.Selection && kind != ColumnKind.Labels && kind != ColumnKind.Actions

      def isResizable: Boolean =
        isDataColumn
    }

    case class StoredWidthPayload(
      signature    : Vector[String],
      lockedWidths : Map[String, Double],
      manualWidths : Map[String, Double]
    )

    case class StickySpec(
      colIndex    : Int,
      naturalLeft : Double,
      stickyStart : Double
    )

    class TableState(
      var scopeKey                : String                                  = "",
      val lockedWidths            : mutable.LinkedHashMap[String, Double]   = mutable.LinkedHashMap.empty,
      val headerMinWidths         : mutable.HashMap[String, Double]         = mutable.HashMap.empty,
      val manualWidths            : mutable.LinkedHashMap[String, Double]   = mutable.LinkedHashMap.empty,
      val versionPillWidthByShape : mutable.HashMap[(Int, Boolean), Double] = mutable.HashMap.empty,
      val triggerWidthByDigits    : mutable.HashMap[Int, Double]            = mutable.HashMap.empty,
      var cachedPillsGapPxOpt     : Option[Double]                          = None,
      var measuredCh              : Double                                  = 0.0,
      var measuredPadPx           : Double                                  = 0.0,
      var memoGeneration          : Int                                     = 0,
      var isLocked                : Boolean                                 = false,
      var lastSignature           : Option[Vector[String]]                  = None,
      var lastWrapperWidth        : Int                                     = 0,
      var stickySpecs             : Vector[StickySpec]                      = Vector.empty,
      var lastActiveStickyEdgeIdx : Option[Int]                             = None,
      var currentTableElem        : Option[html.Element]                    = None,
      var observedWrapper         : Option[html.Element]                    = None,
      var scrollBoundWrapper      : Option[html.Element]                    = None,
      var wrapperObserver         : Option[ResizeObserver]                  = None,
      var cellObserver            : Option[ResizeObserver]                  = None,
      val observedCells           : WeakMap[html.Element, Boolean]          = new WeakMap[html.Element, Boolean]()
    ) {
      def clearTransientMeasurementCaches(): Unit = {
        versionPillWidthByShape.clear()
        triggerWidthByDigits.clear()
        cachedPillsGapPxOpt = None
        memoGeneration += 1
      }
    }

    var initialized          : Boolean                              = false
    var unlockPending        : Boolean                              = false
    val tableStates          : WeakMap[html.Element, TableState]    = new WeakMap[html.Element, TableState]()
    val statesByScope        : mutable.LinkedHashMap[String, TableState] = mutable.LinkedHashMap.empty
    var searchSuffixObserver : Option[ResizeObserver]               = None
    val observedSuffixes     : WeakMap[html.Element, Boolean]       = new WeakMap[html.Element, Boolean]()

    def getOrCreateSearchSuffixObserver(): Option[ResizeObserver] =
      if (! hasResizeObserver) {
        None
      } else {
        if (searchSuffixObserver.isEmpty) {
          searchSuffixObserver = Some(
            new ResizeObserver((entries, _) =>
              entries.foreach { entry =>
                if (entry.target.isInstanceOf[html.Element])
                  syncSearchBoxSuffixPadding(entry.target.asInstanceOf[html.Element])
              }
            )
          )
        }
        searchSuffixObserver
      }

    def observeAndSyncSearchBoxSuffix(suffixElem: html.Element): Unit = {
      if (! observedSuffixes.has(suffixElem)) {
        observedSuffixes.set(suffixElem, true)
        getOrCreateSearchSuffixObserver().foreach(_.observe(suffixElem))
      }
      syncSearchBoxSuffixPadding(suffixElem)
    }

    def syncAllSearchBoxSuffixes(): Unit =
      dom.document
        .querySelectorAllT(SearchBoxSuffixSelector)
        .foreach(observeAndSyncSearchBoxSuffix)

    def syncSearchBoxSuffixPadding(suffixElem: html.Element): Unit =
      Option(suffixElem.parentElement).foreach { boxElem =>
        val suffixW = math.ceil(suffixElem.getBoundingClientRect().width)
        if (suffixW > 0.0) {
          val st = dom.window.getComputedStyle(suffixElem)
          val endInset =
            DomSupport.parseDoubleIgnoreTail(st.getPropertyValue("inset-inline-end"))
              .orElse(DomSupport.parseDoubleIgnoreTail(st.right))
              .getOrElse(DefaultSearchSuffixInset)
          val padPx = math.ceil(suffixW + endInset + SearchSuffixGapPx).toInt
          val value = s"${padPx}px"
          if (boxElem.style.getPropertyValue(SearchSuffixPaddingCssVar) != value)
            boxElem.style.setProperty(SearchSuffixPaddingCssVar, value)
        } else if (boxElem.style.getPropertyValue(SearchSuffixPaddingCssVar).nonEmpty) {
          boxElem.style.removeProperty(SearchSuffixPaddingCssVar)
        }
      }

    def hasResizeObserver: Boolean =
      ! js.isUndefined(dom.window.asInstanceOf[js.Dynamic].ResizeObserver)

    def storageKeyForCurrentPath: String =
      s"$StorageKeyPrefix${dom.window.location.pathname}"

    def storageKeyForScope(scopeKey: String): String =
      if (scopeKey.nonEmpty) s"$StorageKeyPrefix$scopeKey" else storageKeyForCurrentPath

    def logicalTableKey(wrapperElem: html.Element): String = {
      val allWrappers = dom.document.querySelectorAllT(".orbeon .fr-search-results")
      val idx         = math.max(0, allWrappers.indexOf(wrapperElem))
      s"${dom.window.location.pathname}#$idx"
    }

    def hasActiveSearchUrlParam: Boolean = {
      val search = dom.window.location.search
      search.contains("fr-search=") ||
        search.contains("fr-search-app=") ||
        search.contains("fr-search-form=")
    }

    def ensureWrapperAccessibility(wrapperElem: html.Element): Unit = {
      if (wrapperElem.closestOpt(".card").isEmpty && ! wrapperElem.hasAttribute("tabindex"))
        wrapperElem.tabIndex = 0
      if (! wrapperElem.hasAttribute("role"))
        wrapperElem.setAttribute("role", "region")
      if (! wrapperElem.hasAttribute("aria-label") && ! wrapperElem.hasAttribute("aria-labelledby"))
        Option(dom.document.title).flatMap(_.trimAllToOpt).foreach(wrapperElem.setAttribute("aria-label", _))
    }

    def clearFixedTableLayout(tableElem: html.Element): Unit = {
      tableElem.classList.remove(FixedTableClass)
      tableElem.classList.remove(MeasuringTableClass)
      tableElem.style.tableLayout = ""
      tableElem.style.width       = ""
      tableElem.querySelectorOpt(s":scope > colgroup.$ColgroupClass").foreach(_.remove())
      clearStickyFromTable(tableElem)
      tableElem.closestOpt(".fr-search-results").foreach { wrapperElem =>
        wrapperElem.classList.remove(ScrolledStartClass)
        wrapperElem.classList.remove(CanScrollEndClass)
        if (wrapperElem.hasAttribute("tabindex"))
          wrapperElem.removeAttribute("tabindex")
      }
    }

    def isTableLaidOut(wrapperElem: html.Element, tableElem: html.Element): Boolean =
      dom.document.body.contains(tableElem) &&
        tableElem.closestOpt(".xforms-disabled, .xforms-hidden, .xforms-initially-hidden").isEmpty &&
        (wrapperElem.clientWidth > 0 || ! hasResizeObserver)

    def isRenderedElement(elem: html.Element): Boolean =
      ! elem.hasAnyClass(HiddenOrDelimiterClasses*) &&
        dom.window.getComputedStyle(elem).display != "none"

    def findVisibleHeaders(tableElem: html.Element): Vector[html.Element] =
      tableElem
        .querySelectorOpt(":scope > thead > tr:not(.header-groups, .xforms-repeat-begin-end, .xforms-repeat-delimiter, .xforms-group-begin-end, .xforms-disabled, .xforms-hidden)")
        .toVector
        .flatMap(_.childrenT)
        .filter(el => el.localName == "th" && isRenderedElement(el))

    def findVisibleBodyRows(tableElem: html.Element): Vector[html.Element] =
      tableElem
        .querySelectorOpt(":scope > tbody")
        .toVector
        .flatMap(_.childrenT)
        .filter(el => el.localName == "tr" && isRenderedElement(el))

    def findVisibleRowCells(rowElem: html.Element): Vector[html.Element] =
      rowElem
        .childrenT
        .iterator
        .filter(el => el.localName == "td" && isRenderedElement(el))
        .toVector

    def extractHeaderLabelText(thElem: html.Element): String =
      thElem
        .querySelectorOpt("button.btn-link > .xforms-output")
        .orElse(thElem.querySelectorOpt("button.btn-link"))
        .map { el =>
          val clone = el.cloneNodeT(deep = true)
          clone.querySelectorAllT(".caret-container").foreach(_.remove())
          clone.textContent.trimAllToEmpty
        }
        .getOrElse {
          val clone = thElem.cloneNodeT(deep = true)
          clone.querySelectorAllT(".xforms-hidden, .visually-hidden").foreach(_.remove())
          clone.textContent.trimAllToEmpty
        }

    def classifyColumns(visibleThs: Vector[html.Element]): Vector[ColumnDescriptor] = {
      val seenCounts = mutable.HashMap.empty[String, Int]
      def uniqueKey(base: String): String = {
        val count = seenCounts.getOrElse(base, 0)
        seenCounts.put(base, count + 1)
        if (count == 0) base else s"$base#$count"
      }

      var dynCounter = 0
      visibleThs.zipWithIndex.map { case (th, idx) =>
        val (rawKey, kind) =
          if (th.hasAnyClass("fr-repeat-selection-checkbox", "fr-home-select")) {
            "_selection" -> ColumnKind.Selection
          } else if (th.hasClass("fr-repeat-labels")) {
            "_labels" -> ColumnKind.Labels
          } else if (th.hasClass("fr-form-actions")) {
            "_actions" -> ColumnKind.Actions
          } else if (th.hasClass("fr-status")) {
            "meta:status" -> ColumnKind.Status
          } else if (th.hasClass("fr-version")) {
            "meta:version" -> ColumnKind.Version
          } else if (th.hasClass("fr-created")) {
            "meta:created" -> ColumnKind.MetadataDate
          } else if (th.hasAnyClass("fr-last-modified", "fr-modified")) {
            "meta:last-modified" -> ColumnKind.MetadataDate
          } else if (th.hasClass("fr-created-by")) {
            "meta:created-by" -> ColumnKind.MetadataUser
          } else if (th.hasClass("fr-last-modified-by")) {
            "meta:last-modified-by" -> ColumnKind.MetadataUser
          } else if (th.hasClass("fr-workflow-stage")) {
            "meta:workflow-stage" -> ColumnKind.MetadataStage
          } else {
            val dIdx = dynCounter
            dynCounter += 1
            s"dyn:$dIdx" -> ColumnKind.Dynamic
          }

        ColumnDescriptor(
          index      = idx,
          key        = uniqueKey(rawKey),
          kind       = kind,
          thElem     = th,
          alignRight = th.hasAnyClass("fr-align-right", "fr-version", "fr-form-actions"),
          labelText  = extractHeaderLabelText(th)
        )
      }
    }

    // Exclude `_labels` from signature because `.fr-repeat-labels` toggles dynamically per page when drafts appear
    def computeColumnSignature(cols: Vector[ColumnDescriptor]): Vector[String] =
      cols
        .filterNot(_.kind == ColumnKind.Labels)
        .map(c => s"${c.key}:${c.labelText}")

    def findTableStateOpt(tableElem: html.Element): Option[TableState] =
      tableStates
        .get(tableElem)
        .toOption
        .orElse(tableElem.closestOpt(".fr-search-results").flatMap(w => statesByScope.get(logicalTableKey(w))))

    def getOrCreateTableState(tableElem: html.Element, wrapperElem: html.Element): TableState = {
      val scopeKey = logicalTableKey(wrapperElem)
      val state =
        tableStates
          .get(tableElem)
          .toOption
          .orElse(statesByScope.get(scopeKey))
          .getOrElse {
            val created = new TableState(scopeKey = scopeKey)
            loadManualWidthsFromSession(created)
            if (hasResizeObserver) {
              val cellObs = new ResizeObserver((entries, _) => {
                val elems =
                  entries.iterator.collect {
                    case entry if entry.target.isInstanceOf[html.Element] =>
                      entry.target.asInstanceOf[html.Element]
                  }.toList
                if (elems.nonEmpty)
                  refreshCellsTruncationsBatch(elems, Some(created), fromResizeObserver = true)
              })
              created.cellObserver = Some(cellObs)
            }
            created
          }

      state.scopeKey         = scopeKey
      state.currentTableElem = Some(tableElem)
      statesByScope.put(scopeKey, state)
      tableStates.set(tableElem, state)

      if (! state.scrollBoundWrapper.contains(wrapperElem)) {
        wrapperElem.addEventListener(
          "scroll",
          (_: dom.Event) =>
            state.currentTableElem.foreach { activeTable =>
              syncScrollAffordances(wrapperElem, activeTable, state, forceEdgeSync = false)
            }
        )
        state.scrollBoundWrapper = Some(wrapperElem)
      }

      if (hasResizeObserver && ! state.observedWrapper.contains(wrapperElem)) {
        state.wrapperObserver.foreach(_.disconnect())
        val wrapObs = new ResizeObserver((_, _) => {
          state.currentTableElem.foreach { activeTable =>
            val w = wrapperElem.clientWidth
            if (w > 0 && isTableLaidOut(wrapperElem, activeTable) && ! activeTable.hasClass("fr-table-no-form-data")) {
              if (! state.isLocked) {
                syncTable(activeTable)
              } else if (w != state.lastWrapperWidth) {
                state.lastWrapperWidth = w
                val cols = classifyColumns(findVisibleHeaders(activeTable))
                if (cols.nonEmpty) {
                  applyWidthsToColgroup(wrapperElem, activeTable, cols, state)
                  observeAndRefreshTruncations(activeTable, state)
                }
              }
            }
          }
        })
        wrapObs.observe(wrapperElem)
        state.observedWrapper = Some(wrapperElem)
        state.wrapperObserver = Some(wrapObs)
      }

      state
    }

    def loadManualWidthsFromSession(state: TableState): Unit =
      readSessionPayloadOpt(state.scopeKey).foreach { payload =>
        payload.manualWidths.foreach { case (k, v) =>
          if (v >= MinManualWidthPx)
            state.manualWidths.put(k, v)
        }
      }

    def tryRestoreLockedWidthsFromSession(sig: Vector[String], state: TableState): Boolean =
      readSessionPayloadOpt(state.scopeKey).exists { payload =>
        val matches = payload.signature == sig && payload.lockedWidths.nonEmpty
        if (matches) {
          state.lockedWidths.clear()
          payload.lockedWidths.foreach { case (k, v) => state.lockedWidths.put(k, v) }
          state.manualWidths.foreach  { case (k, v) => state.lockedWidths.put(k, v) }
        }
        matches
      }

    def persistToSession(sig: Vector[String], state: TableState): Unit =
      Try {
        val payload = StoredWidthPayload(
          signature    = sig,
          lockedWidths = state.lockedWidths.toMap,
          manualWidths = state.manualWidths.toMap
        )
        dom.window.sessionStorage.setItem(storageKeyForScope(state.scopeKey), payload.asJson.noSpaces)
      }

    def clearStoredLockedWidthsForCurrentPath(): Unit =
      clearStoredWidthsForCurrentPath(keepManual = true)

    def clearStoredWidthsForCurrentPath(keepManual: Boolean): Unit =
      Try {
        val prefix = storageKeyForCurrentPath
        val keys   = (0 until dom.window.sessionStorage.length).flatMap(i => Option(dom.window.sessionStorage.key(i)))
          .filter(k => k == prefix || k.startsWith(s"$prefix#"))
        keys.foreach { key =>
          if (keepManual) {
            Option(dom.window.sessionStorage.getItem(key))
              .flatMap(raw => decode[StoredWidthPayload](raw).toOption) match {
                case Some(payload) if payload.manualWidths.nonEmpty =>
                  dom.window.sessionStorage.setItem(key, payload.copy(lockedWidths = Map.empty).asJson.noSpaces)
                case _ =>
                  dom.window.sessionStorage.removeItem(key)
              }
          } else {
            dom.window.sessionStorage.removeItem(key)
          }
        }
      }

    def readSessionPayloadOpt(scopeKey: String): Option[StoredWidthPayload] =
      Try {
        val scopedKey = storageKeyForScope(scopeKey)
        Option(dom.window.sessionStorage.getItem(scopedKey))
          .orElse(if (scopeKey.endsWith("#0")) Option(dom.window.sessionStorage.getItem(storageKeyForCurrentPath)) else None)
      }
        .toOption
        .flatten
        .flatMap(raw => decode[StoredWidthPayload](raw).toOption)

    def horizontalPaddingOf(elem: html.Element): Double = {
      val st = dom.window.getComputedStyle(elem)
      val pl = DomSupport.parseDoubleIgnoreTail(st.paddingLeft).getOrElse(0.0)
      val pr = DomSupport.parseDoubleIgnoreTail(st.paddingRight).getOrElse(0.0)
      pl + pr
    }

    def effectiveCellHorizontalPadding(tdElem: html.Element, fallbackPadPx: Double): Double = {
      val tdPad = horizontalPaddingOf(tdElem)
      if (tdPad > 0.0) {
        tdPad
      } else {
        val linkPad =
          tdElem
            .querySelectorOpt(":scope > a:not(.fr-summary-cell-link):not(.xforms-hidden)")
            .map(horizontalPaddingOf)
            .getOrElse(0.0)
        if (linkPad > 0.0) linkPad else fallbackPadPx
      }
    }

    def measureFontAndPadding(tableElem: html.Element): (Double, Double) = {
      val probe = dom.document.createElement("span").asInstanceOf[html.Element]
      probe.style.cssText = "position:absolute;visibility:hidden;white-space:nowrap;font-variant-numeric:tabular-nums;"
      probe.textContent   = "0000000000"
      tableElem.appendChild(probe)
      val measuredCh = probe.getBoundingClientRect().width / 10.0
      probe.remove()
      val ch = if (measuredCh > 1.0) measuredCh else 8.0

      val sampleCellOpt =
        tableElem.querySelectorOpt(
          "tbody td.fr-td, tbody td.fr-title, tbody td.fr-form-name, tbody td.fr-created, tbody td.fr-modified"
        )
      val padPx =
        sampleCellOpt
          .map(effectiveCellHorizontalPadding(_, 0.0))
          .filter(_ > 0.0)
          .getOrElse(20.0)

      (ch, padPx)
    }

    def measureHeaderMinWidth(thElem: html.Element): Double =
      thElem.querySelectorOpt("button.btn-link") match {
        case Some(btn) =>
          val prevWidth   = btn.style.width
          btn.style.width = "max-content"
          val measured    = math.max(btn.scrollWidth.toDouble, btn.getBoundingClientRect().width)
          btn.style.width = prevWidth
          val raw         = if (measured > 0.0) measured + 8.0 else MinManualWidthPx
          math.ceil(math.max(MinManualWidthPx, raw))
        case None =>
          math.ceil(math.max(SelectionMinPx, thElem.getBoundingClientRect().width))
      }

    // Batch header `pageW` and `max-content` button measurements across all columns to avoid per-column synchronous reflows
    def measureHeaderWidthsBatch(
      cols         : Vector[ColumnDescriptor],
      manualWidths : collection.Map[String, Double]
    ): Map[String, (Double, Double)] = {
      val nonManualCols = cols.filterNot(c => manualWidths.contains(c.key))
      if (nonManualCols.isEmpty) {
        Map.empty
      } else {
        // Read pass 1: natural column widths in `table-layout: auto`
        val pageWidths =
          nonManualCols.map { c =>
            c.key -> math.ceil(c.thElem.getBoundingClientRect().width)
          }.toMap

        val btnEntries =
          nonManualCols.flatMap { c =>
            c.thElem.querySelectorOpt("button.btn-link").map(btn => (c.key, btn, btn.style.width))
          }

        val btnMinWidths =
          if (btnEntries.isEmpty) {
            Map.empty[String, Double]
          } else {
            // Write pass 1: switch all header buttons to `max-content` together
            btnEntries.foreach { case (_, btn, _) => btn.style.width = "max-content" }
            try {
              // Read pass 2: sample all header buttons in one layout pass
              btnEntries.map { case (key, btn, _) =>
                val measured = math.max(btn.scrollWidth.toDouble, btn.getBoundingClientRect().width)
                val raw      = if (measured > 0.0) measured + 8.0 else MinManualWidthPx
                key -> math.ceil(math.max(MinManualWidthPx, raw))
              }.toMap
            } finally {
              // Write pass 2: restore inline widths together
              btnEntries.foreach { case (_, btn, prevWidth) => btn.style.width = prevWidth }
            }
          }

        nonManualCols.map { c =>
          val pageW     = pageWidths(c.key)
          val headerMin = btnMinWidths.getOrElse(c.key, math.ceil(math.max(SelectionMinPx, pageW)))
          c.key -> (pageW, headerMin)
        }.toMap
      }
    }

    def findFlexColumnKeyOpt(cols: Vector[ColumnDescriptor]): Option[String] = {
      val dataCols = cols.filter(_.isDataColumn)
      dataCols
        .find(c => c.thElem.hasAnyClass("fr-title", "fr-col-primary") && ! c.alignRight)
        .orElse(dataCols.findLast(c => c.kind == ColumnKind.Dynamic && ! c.alignRight))
        .orElse(dataCols.findLast(_.kind == ColumnKind.Dynamic))
        .orElse(dataCols.lastOption)
        .map(_.key)
    }

    def areAllColumnCellsBlank(rows: Vector[html.Element], colIndex: Int): Boolean =
      rows.isEmpty || rows.forall { row =>
        val cells = findVisibleRowCells(row)
        cells.lift(colIndex).forall { td =>
          val hasVisualMedia =
            td.querySelectorOpt("img, svg, canvas, .fr-status-pills, .fr-table-pill, .fr-row-actions, [role='checkbox']").isDefined
          (! hasVisualMedia) && td.textContent.trimAllToEmpty.isEmpty
        }
      }

    def measureMaxActionsWidth(rows: Vector[html.Element], colIndex: Int, fallbackPadPx: Double): Double =
      rows.iterator.flatMap { r =>
        findVisibleRowCells(r).lift(colIndex).map { td =>
          val pad    = effectiveCellHorizontalPadding(td, fallbackPadPx)
          val innerW =
            td.querySelectorOpt(".fr-row-actions")
              .map(el => math.max(el.scrollWidth.toDouble, el.getBoundingClientRect().width))
              .getOrElse(0.0)
          if (innerW > 0.0) innerW + pad else 0.0
        }
      }.maxOption.getOrElse(0.0)

    def ensureActionsColumnFits(
      tableElem : html.Element,
      cols      : Vector[ColumnDescriptor],
      state     : TableState
    ): Boolean = {
      val actionCols = cols.filter(_.kind == ColumnKind.Actions)
      if (actionCols.isEmpty) {
        false
      } else {
        val (_, padPx) = measureFontAndPadding(tableElem)
        val rows       = findVisibleBodyRows(tableElem)
        var changed    = false
        actionCols.foreach { col =>
          val actionsW  = measureMaxActionsWidth(rows, col.index, padPx)
          val neededPx  = math.ceil(actionsW + 2.0)
          val currentPx = state.lockedWidths.getOrElse(col.key, 0.0)
          // Only widen when a genuinely wider button combination appears (ignoring minor subpixel rounding)
          if (math.ceil(actionsW) > currentPx) {
            state.lockedWidths.put(col.key, neededPx)
            changed = true
          }
        }
        changed
      }
    }

    def ensureLabelsColumnFits(
      tableElem : html.Element,
      cols      : Vector[ColumnDescriptor],
      state     : TableState
    ): Boolean = {
      val labelCols = cols.filter(_.kind == ColumnKind.Labels)
      if (labelCols.isEmpty) {
        false
      } else {
        val (ch, padPx)    = measureFontAndPadding(tableElem)
        val rows           = findVisibleBodyRows(tableElem)
        val wrapperElemOpt = tableElem.closestOpt(".fr-search-results")
        var changed        = false
        labelCols.foreach { col =>
          val maxCellW =
            rows.iterator.flatMap { r =>
              findVisibleRowCells(r).lift(col.index).map(measureCellIntrinsicWidth(_, padPx, Some(state), wrapperElemOpt))
            }.maxOption.getOrElse(0.0)
          val neededPx  = math.ceil(maxCellW + math.ceil(0.5 * ch))
          val currentPx = state.lockedWidths.getOrElse(col.key, 0.0)
          if (neededPx > currentPx + 4.0) {
            state.lockedWidths.put(col.key, neededPx)
            changed = true
          }
        }
        changed
      }
    }

    def clamp(minVal: Double, value: Double, maxVal: Double): Double =
      math.max(minVal, math.min(maxVal, value))

    def measureInitialWidths(
      tableElem : html.Element,
      cols      : Vector[ColumnDescriptor],
      state     : TableState
    ): Unit = {
      val (ch, padPx)  = measureFontAndPadding(tableElem)
      state.measuredCh    = ch
      state.measuredPadPx = padPx
      val flexKeyOpt   = findFlexColumnKeyOpt(cols)
      val dataColCount = cols.count(_.isDataColumn)

      // Temporarily switch to intrinsic auto sizing so Page 1 column widths can be sampled cleanly
      tableElem.classList.remove(FixedTableClass)
      tableElem.classList.add(MeasuringTableClass)
      tableElem.style.tableLayout = "auto"
      tableElem.style.width       = "auto"
      tableElem.querySelectorOpt(s":scope > colgroup.$ColgroupClass").foreach { cg =>
        cg.childrenT.foreach(_.style.width = "")
      }

      try {
        val bodyRows     = findVisibleBodyRows(tableElem)
        val headerWidths = measureHeaderWidthsBatch(cols, state.manualWidths)
        val wrapperW     = tableElem.closestOpt(".fr-search-results").map(_.clientWidth).getOrElse(0)
        val isCompactBox = wrapperW > 0 && wrapperW < 760
        state.lockedWidths.clear()
        state.headerMinWidths.clear()

        cols.foreach { col =>
          val (pageW, headerMin) =
            headerWidths.getOrElse(
              col.key,
              math.ceil(col.thElem.getBoundingClientRect().width) -> measureHeaderMinWidth(col.thElem)
            )
          state.headerMinWidths.put(col.key, headerMin)

          state.manualWidths.get(col.key) match {
            case Some(manualPx) =>
              state.lockedWidths.put(col.key, manualPx)
            case None =>
              val resolvedPx = col.kind match {
                case ColumnKind.Selection =>
                  math.max(SelectionMinPx, pageW)

                case ColumnKind.Labels =>
                  val minPx = math.max(headerMin, math.ceil(LabelsMinCh * ch + padPx))
                  math.max(minPx, pageW + math.ceil(0.5 * ch))

                case ColumnKind.Actions =>
                  val actionsW = measureMaxActionsWidth(bodyRows, col.index, padPx)
                  math.max(SelectionMinPx, math.max(pageW, math.ceil(actionsW + 2.0)))

                case ColumnKind.Status =>
                  val minPx = math.max(headerMin, math.ceil(StatusMinCh * ch + padPx))
                  val maxPx = math.max(minPx, math.ceil(DynamicMaxCh * ch + padPx))
                  clamp(minPx, pageW + math.ceil(StatusHeadroomCh * ch), maxPx)

                case ColumnKind.Version =>
                  val maxPx = math.max(headerMin, math.ceil(VersionMaxCh * ch + padPx))
                  clamp(headerMin, pageW + math.ceil(DynamicCompactHeadroomCh * ch), maxPx)

                case ColumnKind.MetadataDate =>
                  val target = math.ceil(MetadataDateCh * ch + padPx)
                  math.max(headerMin, math.max(target, pageW))

                case ColumnKind.MetadataUser =>
                  val minPx = math.max(headerMin, math.ceil(MetadataUserMinCh * ch + padPx))
                  val maxPx = math.max(minPx, math.ceil(MetadataUserMaxCh * ch + padPx))
                  clamp(minPx, pageW + math.ceil(MetadataHeadroomCh * ch), maxPx)

                case ColumnKind.MetadataStage =>
                  val minPx = math.max(headerMin, math.ceil(MetadataStageMinCh * ch + padPx))
                  val maxPx = math.max(minPx, math.ceil(MetadataStageMaxCh * ch + padPx))
                  clamp(minPx, pageW + math.ceil(MetadataHeadroomCh * ch), maxPx)

                case ColumnKind.Dynamic if flexKeyOpt.contains(col.key) && dataColCount >= 1 =>
                  val flexMinCh = if (isCompactBox) DynamicCompactFlexMinCh else DynamicFlexMinCh
                  val minPx     = math.max(headerMin, math.ceil(flexMinCh * ch + padPx))
                  val rawCapPx  =
                    if (isCompactBox) math.min(math.ceil(DynamicCompactFlexCapCh * ch + padPx), math.floor(wrapperW * 0.38))
                    else math.ceil(DynamicFlexCapCh * ch + padPx)
                  val capPx     = math.max(minPx, rawCapPx)
                  clamp(minPx, pageW, capPx)

                case ColumnKind.Dynamic =>
                  val allBlank = areAllColumnCellsBlank(bodyRows, col.index)
                  if (allBlank) {
                    math.max(headerMin, math.ceil(DynamicEmptyFloorCh * ch + padPx))
                  } else {
                    val hasAnyStatusPillsOrEmpty =
                      bodyRows.exists { r =>
                        findVisibleRowCells(r).lift(col.index).exists { td =>
                          td.querySelectorOpt(".fr-status-pills, .fr-version-empty").isDefined
                        }
                      }
                    val isStatusPillsCol =
                      hasAnyStatusPillsOrEmpty && bodyRows.forall { r =>
                        findVisibleRowCells(r).lift(col.index).forall { td =>
                          td.textContent.trimAllToEmpty.isEmpty ||
                            td.querySelectorOpt(".fr-status-pills, .fr-version-empty").isDefined
                        }
                      }
                    if (isStatusPillsCol) {
                      val minPx = math.max(headerMin, math.ceil(PillsMinCh * ch + padPx))
                      val maxPx = math.max(minPx, math.ceil(PillsMaxCh * ch + padPx))
                      clamp(minPx, pageW + math.ceil(DynamicCompactHeadroomCh * ch), maxPx)
                    } else {
                      val isCompactWidgetCol =
                        bodyRows.nonEmpty && bodyRows.forall { r =>
                          findVisibleRowCells(r).lift(col.index).forall { td =>
                            td.textContent.trimAllToEmpty.isEmpty ||
                              td.querySelectorOpt("[role='checkbox']").isDefined
                          }
                        }
                      val headroomCh =
                        if (isCompactWidgetCol) DynamicCompactHeadroomCh
                        else if (col.alignRight) DynamicNumHeadroomCh
                        else DynamicTextHeadroomCh
                      val capCh =
                        if (isCompactBox) DynamicCompactMaxCh
                        else if (pageW > DynamicWideThresholdCh * ch + padPx) DynamicWideMaxCh
                        else DynamicMaxCh
                      val maxPx = math.max(headerMin, math.ceil(capCh * ch + padPx))
                      clamp(headerMin, pageW + math.ceil(headroomCh * ch), maxPx)
                    }
                  }
              }

              state.lockedWidths.put(col.key, math.ceil(resolvedPx))
          }
        }
      } finally {
        tableElem.classList.remove(MeasuringTableClass)
      }
    }

    def measureMissingColumns(
      tableElem   : html.Element,
      allCols     : Vector[ColumnDescriptor],
      missingCols : Vector[ColumnDescriptor],
      state       : TableState
    ): Unit = {
      val (ch, padPx)    = measureFontAndPadding(tableElem)
      val rows           = findVisibleBodyRows(tableElem)
      val wrapperElemOpt = tableElem.closestOpt(".fr-search-results")
      val headerWidths   = measureHeaderWidthsBatch(missingCols, Map.empty)

      missingCols.foreach { col =>
        val (_, headerMin) = headerWidths.getOrElse(col.key, 0.0 -> measureHeaderMinWidth(col.thElem))
        state.headerMinWidths.put(col.key, headerMin)
        val maxCellW  =
          rows.iterator.flatMap { r =>
            findVisibleRowCells(r).lift(col.index).map(measureCellIntrinsicWidth(_, padPx, Some(state), wrapperElemOpt))
          }.maxOption.getOrElse(0.0)
        val floorPx  = if (col.kind == ColumnKind.Labels) math.ceil(LabelsMinCh * ch + padPx) else 0.0
        val measured = math.ceil(math.max(math.max(headerMin, floorPx), maxCellW + math.ceil(0.5 * ch)))
        state.lockedWidths.put(col.key, measured)
      }
    }

    def measureCellIntrinsicWidth(
      tdElem         : html.Element,
      fallbackPadPx  : Double,
      stateOpt       : Option[TableState]   = None,
      wrapperElemOpt : Option[html.Element] = None
    ): Double = {
      val padPx = effectiveCellHorizontalPadding(tdElem, fallbackPadPx)
      val innerW =
        tdElem.querySelectorOpt(".fr-status-pills") match {
          case Some(pillsElem) =>
            measureUncollapsedStatusPillsWidth(pillsElem, stateOpt, wrapperElemOpt) +
              trailingBadgeWidthOf(pillsElem, stateOpt, wrapperElemOpt)
          case None =>
            tdElem
              .querySelectorOpt(".fr-summary-cell-value > *")
              .orElse(tdElem.querySelectorOpt(".fr-form-slug:not(.xforms-hidden) > .xforms-output:not(.xforms-disabled)"))
              .orElse(tdElem.querySelectorOpt(":scope > a:not(.fr-summary-cell-link):not(.xforms-hidden) > .xforms-output:not(.xforms-disabled)"))
              .orElse(tdElem.querySelectorOpt(".fr-table-pill:not(.xforms-disabled)"))
              .orElse(tdElem.querySelectorOpt(".xforms-output:not(.xforms-disabled)"))
              .orElse(tdElem.childrenT.find(isRenderedElement))
              .map(el => math.max(el.scrollWidth.toDouble, el.getBoundingClientRect().width))
              .getOrElse(tdElem.scrollWidth.toDouble)
        }
      innerW + padPx
    }

    def ensureColgroup(tableElem: html.Element, count: Int): Vector[html.Element] = {
      val colgroup =
        tableElem.querySelectorOpt(s":scope > colgroup.$ColgroupClass").getOrElse {
          val cg = dom.document.createElement("colgroup").asInstanceOf[html.Element]
          cg.className = ColgroupClass
          tableElem.insertBefore(cg, tableElem.firstChild)
          cg
        }

      while (colgroup.children.length > count)
        colgroup.removeChild(colgroup.lastElementChild)

      while (colgroup.children.length < count)
        colgroup.appendChild(dom.document.createElement("col"))

      colgroup.childrenT.toVector
    }

    def ensureMeasurementMetrics(
      tableElem : html.Element,
      cols      : Vector[ColumnDescriptor],
      state     : TableState
    ): (Double, Double) = {
      val metrics =
        if (state.measuredCh > 0.0) {
          (state.measuredCh, state.measuredPadPx)
        } else {
          val measured = measureFontAndPadding(tableElem)
          state.measuredCh    = measured._1
          state.measuredPadPx = measured._2
          measured
        }
      val missingHeaderCols = cols.filterNot(c => state.headerMinWidths.contains(c.key))
      if (missingHeaderCols.nonEmpty) {
        val measuredHeaders = measureHeaderWidthsBatch(missingHeaderCols, Map.empty)
        missingHeaderCols.foreach { c =>
          val headerMin = measuredHeaders.get(c.key).map(_._2).getOrElse(measureHeaderMinWidth(c.thElem))
          state.headerMinWidths.put(c.key, headerMin)
        }
      }
      metrics
    }

    def fitFloorForColumn(
      col       : ColumnDescriptor,
      rawWidth  : Double,
      isFlex    : Boolean,
      headerMin : Double,
      isManual  : Boolean,
      ch        : Double,
      padPx     : Double
    ): Double =
      if (isManual || ! col.isDataColumn) {
        rawWidth
      } else {
        val kindFloorPx = col.kind match {
          case ColumnKind.Status =>
            math.ceil(StatusMinCh * ch + padPx)
          case ColumnKind.Version =>
            headerMin
          case ColumnKind.MetadataDate =>
            math.ceil(FitMetadataDateMinCh * ch + padPx)
          case ColumnKind.MetadataUser | ColumnKind.MetadataStage =>
            math.ceil(FitMetadataTextMinCh * ch + padPx)
          case ColumnKind.Dynamic if isFlex =>
            math.ceil(FitFlexMinCh * ch + padPx)
          case ColumnKind.Dynamic =>
            math.ceil(FitDynamicMinCh * ch + padPx)
          case _ =>
            rawWidth
        }
        math.min(rawWidth, math.max(MinManualWidthPx, math.max(headerMin, kindFloorPx)))
      }

    def applyWidthsToColgroup(
      wrapperElem : html.Element,
      tableElem   : html.Element,
      cols        : Vector[ColumnDescriptor],
      state       : TableState
    ): Unit = {
      val colElems     = ensureColgroup(tableElem, cols.length)
      val wrapperWidth = wrapperElem.clientWidth
      state.lastWrapperWidth = wrapperWidth

      val flexKeyOpt = findFlexColumnKeyOpt(cols)
      val manualFlex = flexKeyOpt.exists(state.manualWidths.contains)
      val rawWidths  = cols.map(c => math.round(state.lockedWidths.getOrElse(c.key, 100.0)).toDouble)
      val totalMin   = rawWidths.sum

      val fitsNaturally = wrapperWidth > 0 && ! manualFlex && totalMin <= wrapperWidth
      val compressedOpt =
        if (fitsNaturally || wrapperWidth <= 0 || manualFlex) {
          None
        } else {
          val (ch, padPx) = ensureMeasurementMetrics(tableElem, cols, state)
          val fitFloors = cols.zip(rawWidths).map { case (c, w) =>
            fitFloorForColumn(
              col       = c,
              rawWidth  = w,
              isFlex    = flexKeyOpt.contains(c.key),
              headerMin = state.headerMinWidths.getOrElse(c.key, MinManualWidthPx),
              isManual  = state.manualWidths.contains(c.key),
              ch        = ch,
              padPx     = padPx
            )
          }
          val manualMask = cols.map(c => state.manualWidths.contains(c.key) || ! c.isDataColumn)
          compressWidthsToFit(rawWidths, fitFloors, manualMask, wrapperWidth)
        }

      val fitsContainer = fitsNaturally || compressedOpt.isDefined

      val appliedWidths: Vector[Double] =
        if (fitsNaturally) {
          val nonFlexSum = cols.zip(rawWidths).collect { case (c, w) if ! flexKeyOpt.contains(c.key) => w }.sum
          cols.zip(rawWidths).map { case (c, w) =>
            if (flexKeyOpt.contains(c.key)) math.max(w, wrapperWidth.toDouble - nonFlexSum)
            else w
          }
        } else {
          compressedOpt.getOrElse {
            val floors = cols.zip(rawWidths).map { case (c, w) =>
              val hMin = state.headerMinWidths.getOrElse(c.key, MinManualWidthPx)
              if (! c.isDataColumn) w
              else math.max(MinManualWidthPx, math.max(hMin, math.floor(w * 0.78)))
            }
            val manualMask = cols.map(c => state.manualWidths.contains(c.key) || ! c.isDataColumn)
            adjustWidthsForOverflowPeek(rawWidths, floors, manualMask, wrapperWidth)
          }
        }

      cols.zip(colElems).zip(appliedWidths).foreach { case ((col, colElem), appliedPx) =>
        colElem.setAttribute("data-fr-col", col.key)
        val px = math.round(appliedPx)
        if (fitsContainer && flexKeyOpt.contains(col.key))
          colElem.style.width = "auto"
        else
          colElem.style.width = s"${px}px"

        col.thElem
          .querySelectorOpt(s":scope > .$ColResizerClass")
          .foreach(_.setAttribute("aria-valuenow", px.toString))
      }

      val totalApplied = appliedWidths.sum
      tableElem.style.width =
        if (fitsContainer || wrapperWidth <= 0 && ! manualFlex) "100%"
        else s"${math.round(totalApplied)}px"

      tableElem.style.tableLayout = "fixed"
      tableElem.classList.add(FixedTableClass)

      applyStickyColumns(wrapperElem, tableElem, cols, appliedWidths, fitsContainer, state)
      syncScrollAffordances(wrapperElem, tableElem, state, forceEdgeSync = true)
    }

    def allBodyRowElements(tableElem: html.Element): Vector[html.Element] =
      tableElem
        .querySelectorOpt(":scope > tbody")
        .toVector
        .flatMap(_.childrenT)
        .filter(el => el.localName == "tr" && ! el.hasAnyClass(HiddenOrDelimiterClasses*))

    def visibleOrExtraCellsInRow(rowElem: html.Element): Vector[html.Element] =
      rowElem
        .childrenT
        .iterator
        .filter(el => el.localName == "td" && ! el.hasAnyClass(HiddenOrDelimiterClasses*))
        .toVector

    def clearStickyFromTable(tableElem: html.Element): Unit =
      tableElem
        .querySelectorAllT(s"th.$StickyColClass, td.$StickyColClass, th.$StickyEdgeClass, td.$StickyEdgeClass")
        .foreach { el =>
          el.classList.remove(StickyColClass)
          el.classList.remove(StickyEdgeClass)
          el.style.removeProperty("inset-inline-start")
        }

    def applyStickyColumns(
      wrapperElem   : html.Element,
      tableElem     : html.Element,
      cols          : Vector[ColumnDescriptor],
      appliedWidths : Vector[Double],
      fitsContainer : Boolean,
      state         : TableState
    ): Unit = {
      val wrapperWidth = wrapperElem.clientWidth
      val totalApplied = appliedWidths.sum
      val overflows    = ! fitsContainer && wrapperWidth >= 360 && totalApplied > wrapperWidth + 1.5

      val candidateStickyCols: Vector[ColumnDescriptor] =
        if (! overflows) {
          Vector.empty
        } else {
          val leadingChrome = cols.takeWhile(c => c.kind == ColumnKind.Selection || c.kind == ColumnKind.Labels)
          val primaryOpt    = cols.find(c => c.thElem.hasAnyClass("fr-col-primary", "fr-title"))
          val combined      = (leadingChrome ++ primaryOpt).distinctBy(_.index).sortBy(_.index)
          val stickySum     = combined.map(c => appliedWidths(c.index)).sum
          if (stickySum <= wrapperWidth * 0.55) combined
          else if (leadingChrome.nonEmpty && leadingChrome.map(c => appliedWidths(c.index)).sum <= wrapperWidth * 0.3) leadingChrome
          else Vector.empty
        }

      var stickyAccum = 0.0
      val specs = candidateStickyCols.map { col =>
        val naturalLeft = appliedWidths.take(col.index).sum
        val spec        = StickySpec(col.index, naturalLeft, stickyAccum)
        stickyAccum += appliedWidths(col.index)
        spec
      }
      val specByIndex = specs.map(s => s.colIndex -> s).toMap
      state.stickySpecs = specs

      val rows = allBodyRowElements(tableElem)
      cols.foreach { col =>
        val cellsForCol = col.thElem +: rows.flatMap(r => visibleOrExtraCellsInRow(r).lift(col.index))
        specByIndex.get(col.index) match {
          case Some(spec) =>
            val offsetStr = s"${math.round(spec.stickyStart)}px"
            cellsForCol.foreach { cell =>
              if (! cell.hasClass(StickyColClass))
                cell.classList.add(StickyColClass)
              if (cell.style.getPropertyValue("inset-inline-start") != offsetStr)
                cell.style.setProperty("inset-inline-start", offsetStr)
            }
          case None =>
            cellsForCol.foreach { cell =>
              if (cell.hasClass(StickyColClass))
                cell.classList.remove(StickyColClass)
              if (cell.hasClass(StickyEdgeClass))
                cell.classList.remove(StickyEdgeClass)
              if (cell.style.getPropertyValue("inset-inline-start").nonEmpty)
                cell.style.removeProperty("inset-inline-start")
            }
        }
      }
    }

    def syncScrollAffordances(
      wrapperElem   : html.Element,
      tableElem     : html.Element,
      state         : TableState,
      forceEdgeSync : Boolean
    ): Unit = {
      val cw            = wrapperElem.clientWidth
      val sw            = wrapperElem.scrollWidth
      val sl            = math.abs(wrapperElem.scrollLeft)
      val canScrollH    = cw > 0 && sw > cw + 1
      val scrolledStart = canScrollH && sl > 1.0
      val canScrollEnd  = canScrollH && (sl + cw) < (sw - 1.5)

      val activeEdgeIdxOpt =
        if (scrolledStart && state.stickySpecs.nonEmpty)
          state.stickySpecs.filter(s => sl >= (s.naturalLeft - s.stickyStart - 1.5)).lastOption.map(_.colIndex)
        else
          None

      if (wrapperElem.hasClass(ScrolledStartClass) != scrolledStart)
        wrapperElem.toggleClass(ScrolledStartClass, scrolledStart)
      if (wrapperElem.hasClass(CanScrollEndClass) != canScrollEnd)
        wrapperElem.toggleClass(CanScrollEndClass, canScrollEnd)

      if (wrapperElem.closestOpt(".card").isDefined) {
        if (canScrollH) {
          if (! wrapperElem.hasAttribute("tabindex") || wrapperElem.tabIndex != 0)
            wrapperElem.tabIndex = 0
        } else if (wrapperElem.hasAttribute("tabindex")) {
          wrapperElem.removeAttribute("tabindex")
        }
      }

      if (forceEdgeSync || state.lastActiveStickyEdgeIdx != activeEdgeIdxOpt) {
        val prevIdxOpt = state.lastActiveStickyEdgeIdx
        state.lastActiveStickyEdgeIdx = activeEdgeIdxOpt
        val visibleThs = findVisibleHeaders(tableElem)
        val rows       = allBodyRowElements(tableElem)

        def setEdgeForCol(colIdx: Int, active: Boolean): Unit = {
          val cells = visibleThs.lift(colIdx).toVector ++ rows.flatMap(r => visibleOrExtraCellsInRow(r).lift(colIdx))
          cells.foreach { cell =>
            if (cell.hasClass(StickyEdgeClass) != active)
              cell.toggleClass(StickyEdgeClass, active)
          }
        }

        if (forceEdgeSync) {
          state.stickySpecs.foreach(s => setEdgeForCol(s.colIndex, activeEdgeIdxOpt.contains(s.colIndex)))
        } else {
          prevIdxOpt.filterNot(activeEdgeIdxOpt.contains).foreach(setEdgeForCol(_, active = false))
          activeEdgeIdxOpt.foreach(setEdgeForCol(_, active = true))
        }
      }
    }

    def attachResizers(
      tableElem : html.Element,
      cols      : Vector[ColumnDescriptor]
    ): Unit =
      cols.filter(_.isResizable).foreach { col =>
        val th          = col.thElem
        val existingOpt = th.querySelectorOpt(s":scope > .$ColResizerClass")
        val handle = existingOpt.getOrElse {
          val h = dom.document.createElement("div").asInstanceOf[html.Element]
          h.className = ColResizerClass
          h.tabIndex  = 0
          h.setAttribute("role",             "separator")
          h.setAttribute("aria-orientation", "vertical")
          h.setAttribute("aria-valuemin",    MinManualWidthPx.toInt.toString)
          wireResizerEvents(tableElem, h)
          th.appendChild(h)
          h
        }
        handle.setAttribute("data-fr-col-key", col.key)

        th.querySelectorOpt("button.btn-link > .xforms-output, button.btn-link")
          .foreach { labelElem =>
            val labelId = DomSupport.generateIdIfNeeded(labelElem)
            handle.setAttribute("aria-labelledby", labelId)
          }
      }

    def wireResizerEvents(tableElem: html.Element, handleElem: html.Element): Unit = {
      handleElem.addEventListener("click", (e: dom.MouseEvent) => {
        e.preventDefault()
        e.stopPropagation()
      })

      handleElem.addEventListener("pointerdown", (e: dom.PointerEvent) =>
        if (e.button == 0) {
          e.preventDefault()
          e.stopPropagation()

          for {
            colKey      <- handleElem.attValueOpt("data-fr-col-key")
            thElem      <- handleElem.closestOpt("th")
            wrapperElem <- tableElem.closestOpt(".fr-search-results")
            state       <- findTableStateOpt(tableElem)
          } locally {
            val startX     = e.clientX
            val startWidth = thElem.getBoundingClientRect().width
            handleElem.classList.add("fr-dragging")
            Try(handleElem.setPointerCapture(e.pointerId))

            lazy val onMove: js.Function1[dom.PointerEvent, Unit] = (ev: dom.PointerEvent) => {
              val nextW = math.max(MinManualWidthPx, math.round(startWidth + (ev.clientX - startX)).toDouble)
              setManualColumnWidth(wrapperElem, tableElem, state, colKey, nextW)
            }

            lazy val onUp: js.Function1[dom.PointerEvent, Unit] = (ev: dom.PointerEvent) => {
              handleElem.classList.remove("fr-dragging")
              Try(if (handleElem.hasPointerCapture(ev.pointerId)) handleElem.releasePointerCapture(ev.pointerId))
              handleElem.removeEventListener("pointermove",   onMove)
              handleElem.removeEventListener("pointerup",     onUp)
              handleElem.removeEventListener("pointercancel", onUp)
              state.lastSignature.foreach(persistToSession(_, state))
              observeAndRefreshTruncations(tableElem, state)
            }

            handleElem.addEventListener("pointermove",   onMove)
            handleElem.addEventListener("pointerup",     onUp)
            handleElem.addEventListener("pointercancel", onUp)
          }
        }
      )

      handleElem.addEventListener("dblclick", (e: dom.MouseEvent) => {
        e.preventDefault()
        e.stopPropagation()
        for {
          colKey      <- handleElem.attValueOpt("data-fr-col-key")
          wrapperElem <- tableElem.closestOpt(".fr-search-results")
          state       <- findTableStateOpt(tableElem)
        } locally {
          autoFitColumnToCurrentPage(wrapperElem, tableElem, state, colKey)
        }
      })

      handleElem.addEventListener("keydown", (e: dom.KeyboardEvent) =>
        if (e.key == "ArrowLeft" || e.key == "ArrowRight") {
          e.preventDefault()
          e.stopPropagation()
          for {
            colKey      <- handleElem.attValueOpt("data-fr-col-key")
            thElem      <- handleElem.closestOpt("th")
            wrapperElem <- tableElem.closestOpt(".fr-search-results")
            state       <- findTableStateOpt(tableElem)
          } locally {
            val step     = if (e.shiftKey) KeyboardShiftStepPx else KeyboardStepPx
            val delta    = if (e.key == "ArrowRight") step else -step
            val currentW =
              Option(thElem.getBoundingClientRect().width)
                .filter(_ > 0.0)
                .orElse(state.lockedWidths.get(colKey))
                .getOrElse(120.0)
            val nextW = math.max(MinManualWidthPx, math.round(currentW + delta).toDouble)
            setManualColumnWidth(wrapperElem, tableElem, state, colKey, nextW)
            state.lastSignature.foreach(persistToSession(_, state))
            observeAndRefreshTruncations(tableElem, state)
          }
        }
      )
    }

    def setManualColumnWidth(
      wrapperElem : html.Element,
      tableElem   : html.Element,
      state       : TableState,
      colKey      : String,
      widthPx     : Double
    ): Unit = {
      val cols = classifyColumns(findVisibleHeaders(tableElem))
      // Materialize actual rendered width of any `auto` flex column before dragging another column if needed
      cols.foreach { c =>
        if (! state.lockedWidths.contains(c.key))
          state.lockedWidths.put(c.key, math.ceil(c.thElem.getBoundingClientRect().width))
      }
      state.manualWidths.put(colKey, widthPx)
      state.lockedWidths.put(colKey, widthPx)
      applyWidthsToColgroup(wrapperElem, tableElem, cols, state)
    }

    def autoFitColumnToCurrentPage(
      wrapperElem : html.Element,
      tableElem   : html.Element,
      state       : TableState,
      colKey      : String
    ): Unit = {
      val cols = classifyColumns(findVisibleHeaders(tableElem))
      cols.find(_.key == colKey).foreach { col =>
        val (_, padPx) = measureFontAndPadding(tableElem)
        val headerMin  = measureHeaderMinWidth(col.thElem)
        val rows       = findVisibleBodyRows(tableElem)
        val maxBodyW   =
          rows.iterator.flatMap { r =>
            findVisibleRowCells(r).lift(col.index).map(measureCellIntrinsicWidth(_, padPx, Some(state), Some(wrapperElem)))
          }.maxOption.getOrElse(0.0)

        val fittedPx = math.ceil(math.max(headerMin, maxBodyW + 4.0))
        state.manualWidths.remove(colKey)
        state.lockedWidths.put(colKey, fittedPx)
        applyWidthsToColgroup(wrapperElem, tableElem, cols, state)
        state.lastSignature.foreach(persistToSession(_, state))
        observeAndRefreshTruncations(tableElem, state)
      }
    }

    sealed trait CellTruncationPlan
    object CellTruncationPlan {
      case object NoOp extends CellTruncationPlan

      case class TextCellPlan(
        elem                 : html.Element,
        isTruncated          : Boolean,
        hiddenPx             : Int,
        shouldAddTabIndex    : Boolean,
        shouldRemoveTabIndex : Boolean
      ) extends CellTruncationPlan

      case class StatusPillsRestorePlan(
        cellElem     : html.Element,
        pillsElem    : html.Element,
        pills        : Vector[html.Element],
        availWidthPx : Int,
        generation   : Int
      ) extends CellTruncationPlan

      case class StatusPillsCollapsePlan(
        cellElem            : html.Element,
        pillsElem           : html.Element,
        pills               : Vector[html.Element],
        availWidthPx        : Int,
        visibleSet          : Set[Int],
        hiddenCount         : Int,
        triggerAfterLeading : Boolean,
        generation          : Int
      ) extends CellTruncationPlan
    }

    case class PillsLayoutMemo(
      availWidthPx : Int,
      childCount   : Int,
      firstChild   : dom.Element,
      lastChild    : dom.Element,
      generation   : Int
    )

    def observeAndRefreshTruncations(tableElem: html.Element, state: TableState): Unit = {
      activePopoverTriggerOpt.foreach { trigger =>
        if (! dom.document.body.contains(trigger) || isElemHidden(trigger))
          closeActivePillsPopover()
      }

      val candidates =
        tableElem
          .querySelectorAllT(TruncationCandidateSelector)
          .iterator
          .filterNot { el =>
            (el.localName == "td" &&
              el.querySelectorOpt(":scope > a:not(.fr-summary-cell-link):not(.xforms-hidden), :scope > .fr-form-slug:not(.xforms-hidden)").isDefined) ||
            (el.localName == "a" &&
              el.querySelectorOpt(":scope > .fr-form-slug:not(.xforms-hidden)").isDefined) ||
            (el.hasClass("fr-form-slug") &&
              el.closestOpt(".fr-summary-cell-value").isDefined)
          }
          .toList

      refreshCellsTruncationsBatch(candidates, Some(state), fromResizeObserver = false)

      candidates.foreach { el =>
        if (! state.observedCells.has(el)) {
          state.observedCells.set(el, true)
          state.cellObserver.foreach(_.observe(el))
        }
      }
    }

    // Batch all DOM layout reads across `cells` first, then apply all DOM class/style/attribute writes together
    def refreshCellsTruncationsBatch(
      cells              : List[html.Element],
      stateOpt           : Option[TableState],
      fromResizeObserver : Boolean
    ): Unit =
      if (cells.nonEmpty) {
        val wrapperElemOpt =
          stateOpt
            .flatMap(_.currentTableElem)
            .orElse(cells.headOption)
            .flatMap(_.closestOpt(".fr-search-results"))

        // Pre-warm `+N` trigger widths once per `TableState` using an out-of-flow probe before starting the read pass
        if (stateOpt.exists(_.triggerWidthByDigits.isEmpty) && cells.exists(_.querySelectorOpt(".fr-status-pills").isDefined))
          warmOverflowTriggerWidths(wrapperElemOpt, stateOpt)

        // Phase 1: Pure DOM reads across all candidate cells (no interleaved DOM writes)
        val plans = cells.map(planSingleCellTruncation(_, stateOpt, wrapperElemOpt, fromResizeObserver))

        // Phase 2: Pure DOM writes across all candidate cells (no interleaved layout reads)
        var openPopoverRefreshOpt: Option[(html.Element, html.Element)] = None

        plans.foreach {
          case CellTruncationPlan.NoOp =>

          case CellTruncationPlan.TextCellPlan(elem, isTruncated, hiddenPx, shouldAddTabIndex, shouldRemoveTabIndex) =>
            if (elem.hasClass(CellTruncatedClass) != isTruncated)
              elem.toggleClass(CellTruncatedClass, isTruncated)
            if (isTruncated) {
              val hiddenStr = hiddenPx.toString
              if (elem.style.getPropertyValue(ScrollWidthCssVar) != hiddenStr)
                elem.style.setProperty(ScrollWidthCssVar, hiddenStr)
              if (shouldAddTabIndex)
                elem.tabIndex = 0
            } else {
              if (elem.style.getPropertyValue(ScrollWidthCssVar).nonEmpty)
                elem.style.removeProperty(ScrollWidthCssVar)
              if (shouldRemoveTabIndex)
                elem.removeAttribute("tabindex")
            }

          case CellTruncationPlan.StatusPillsRestorePlan(cellElem, pillsElem, pills, availWidthPx, generation) =>
            clearCellTextTruncationAttrs(cellElem)
            restoreAllStatusPills(pillsElem, pills)
            recordPillsLayoutMemo(pillsElem, availWidthPx, generation)

          case CellTruncationPlan.StatusPillsCollapsePlan(cellElem, pillsElem, pills, availWidthPx, visibleSet, hiddenCount, triggerAfterLeading, generation) =>
            clearCellTextTruncationAttrs(cellElem)
            val triggerBtn = getOrCreateOverflowTrigger(pillsElem)

            var idx = 0
            val len = pills.length
            while (idx < len) {
              val pill = pills(idx)
              if (visibleSet.contains(idx)) {
                if (pill.hasClass(PillCollapsedClass))
                  pill.classList.remove(PillCollapsedClass)
                val targetOrder = if (triggerAfterLeading || idx == 0) "0" else "2"
                if (pill.style.getPropertyValue("order") != targetOrder)
                  pill.style.setProperty("order", targetOrder)
              } else {
                if (! pill.hasClass(PillCollapsedClass))
                  pill.classList.add(PillCollapsedClass)
              }
              idx += 1
            }

            if (isElemHidden(triggerBtn))
              setElemHidden(triggerBtn, hide = false)
            val triggerLabel = s"+$hiddenCount"
            if (triggerBtn.textContent != triggerLabel)
              triggerBtn.textContent = triggerLabel
            if (triggerBtn.style.getPropertyValue("order") != "1")
              triggerBtn.style.setProperty("order", "1")

            recordPillsLayoutMemo(pillsElem, availWidthPx, generation)

            if (activePopoverTriggerOpt.contains(triggerBtn))
              openPopoverRefreshOpt = Some(triggerBtn -> pillsElem)
        }

        // Refresh open popover (if any) after all table cell writes have completed
        openPopoverRefreshOpt.foreach { case (triggerBtn, pillsElem) =>
          activePopoverElemOpt.foreach { pop =>
            renderPopoverPills(pop, pillsElem)
            positionPopover(triggerBtn, pop)
          }
        }
      }

    def clearCellTextTruncationAttrs(elem: html.Element): Unit = {
      if (elem.hasClass(CellTruncatedClass))
        elem.classList.remove(CellTruncatedClass)
      if (elem.style.getPropertyValue(ScrollWidthCssVar).nonEmpty)
        elem.style.removeProperty(ScrollWidthCssVar)
      if (elem.attValueOpt("tabindex").contains("0"))
        elem.removeAttribute("tabindex")
    }

    def recordPillsLayoutMemo(pillsElem: html.Element, availWidthPx: Int, generation: Int): Unit =
      pillsLayoutMemo.set(
        pillsElem,
        PillsLayoutMemo(
          availWidthPx = availWidthPx,
          childCount   = pillsElem.childElementCount,
          firstChild   = pillsElem.firstElementChild,
          lastChild    = pillsElem.lastElementChild,
          generation   = generation
        )
      )

    def planSingleCellTruncation(
      elem               : html.Element,
      stateOpt           : Option[TableState],
      wrapperElemOpt     : Option[html.Element],
      fromResizeObserver : Boolean
    ): CellTruncationPlan =
      elem.querySelectorOpt(".fr-status-pills") match {
        case Some(pillsElem) =>
          val rawCellWidth = rawStatusPillsContainerWidth(pillsElem)
          val trailingW    = if (rawCellWidth > 0.0) trailingBadgeWidthOf(pillsElem, stateOpt, wrapperElemOpt) else 0.0
          val availWidth   = if (rawCellWidth > 0.0) math.max(0.0, rawCellWidth - trailingW) else 0.0
          val availWidthPx = math.round(availWidth).toInt
          val generation   = stateOpt.map(_.memoGeneration).getOrElse(0)
          val canUseMemo   = fromResizeObserver || pillsElem.closestOpt(".xforms-mediatype-text-html").isDefined

          val isUnchanged =
            canUseMemo &&
              ! elem.hasClass(CellTruncatedClass) &&
              pillsLayoutMemo.get(pillsElem).toOption.exists { memo =>
                memo.availWidthPx == availWidthPx &&
                  memo.generation == generation &&
                  memo.childCount == pillsElem.childElementCount &&
                  (memo.firstChild eq pillsElem.firstElementChild) &&
                  (memo.lastChild eq pillsElem.lastElementChild)
              }

          if (isUnchanged) {
            CellTruncationPlan.NoOp
          } else {
            val pills = originalPillsOf(pillsElem)
            val n     = pills.length
            if (n <= 1 || rawCellWidth <= 0.0) {
              CellTruncationPlan.StatusPillsRestorePlan(elem, pillsElem, pills, availWidthPx, generation)
            } else {
              val widths       = pills.map(resolvePillNaturalWidth(_, stateOpt, wrapperElemOpt))
              val gap          = readFlexGapPx(pillsElem, stateOpt)
              val naturalTotal = widths.sum + (n - 1) * gap

              if (naturalTotal <= availWidth + 0.5) {
                CellTruncationPlan.StatusPillsRestorePlan(elem, pillsElem, pills, availWidthPx, generation)
              } else {
                val isVersionPills = pills.forall(_.hasClass("fr-version-badge"))
                val chosenIndices: Vector[Int] =
                  if (isVersionPills) {
                    // Span / latest-preserving selection (`O(k)` upward scan where `k` is the max pills fitting `availWidth`):
                    // 1. Keep `P_0` + latest `m - 1` pills (`[v1] [+k] ... [v_n]`) for largest fitting `m >= 2`
                    // 2. Else keep latest pill `P_{n-1}` (`[+(n-1)] [v_n]`)
                    // 3. Else collapse all into `[+n]`
                    var m       = 2
                    var tailSum = 0.0
                    var bestM   = -1
                    while (m <= n - 1) {
                      tailSum += widths(n - (m - 1))
                      val pillsAndGapsW = widths(0) + tailSum + m * gap
                      if (pillsAndGapsW > availWidth + 0.5) {
                        m = n // Monotonic lower bound exceeded: no larger `m` can fit
                      } else {
                        val hiddenCount = n - m
                        val triggerW    = triggerWidthForHiddenCount(wrapperElemOpt, stateOpt, hiddenCount)
                        if (pillsAndGapsW + triggerW <= availWidth + 0.5)
                          bestM = m
                        m += 1
                      }
                    }

                    if (bestM >= 2) {
                      0 +: ((n - (bestM - 1)) until n).toVector
                    } else {
                      val latestTriggerW = triggerWidthForHiddenCount(wrapperElemOpt, stateOpt, n - 1)
                      if (widths(n - 1) + latestTriggerW + gap <= availWidth + 0.5) Vector(n - 1)
                      else Vector.empty
                    }
                  } else {
                    // Leading / priority-preserving selection for non-version status pills (e.g. `[Available] [Library] [Newer]`):
                    // Keep the largest leading prefix `P_0 .. P_{m-1}` that fits alongside `[+(n-m)]`, else collapse all into `[+n]`
                    var m         = 1
                    var prefixSum = 0.0
                    var bestM     = 0
                    while (m <= n - 1) {
                      prefixSum += widths(m - 1)
                      val pillsAndGapsW = prefixSum + m * gap
                      if (pillsAndGapsW > availWidth + 0.5) {
                        m = n // Monotonic lower bound exceeded: no larger `m` can fit
                      } else {
                        val hiddenCount = n - m
                        val triggerW    = triggerWidthForHiddenCount(wrapperElemOpt, stateOpt, hiddenCount)
                        if (pillsAndGapsW + triggerW <= availWidth + 0.5)
                          bestM = m
                        m += 1
                      }
                    }

                    (0 until bestM).toVector
                  }

                val visibleSet  = chosenIndices.toSet
                val hiddenCount = n - visibleSet.size
                CellTruncationPlan.StatusPillsCollapsePlan(
                  cellElem            = elem,
                  pillsElem           = pillsElem,
                  pills               = pills,
                  availWidthPx        = availWidthPx,
                  visibleSet          = visibleSet,
                  hiddenCount         = hiddenCount,
                  triggerAfterLeading = ! isVersionPills,
                  generation          = generation
                )
              }
            }
          }

        case None =>
          val cw          = elem.clientWidth
          val hiddenPx    = math.ceil((elem.scrollWidth - cw).toDouble).toInt
          val isTruncated = cw > 0 && hiddenPx > 1
          val wasTrunc    = elem.hasClass(CellTruncatedClass)

          if (! isTruncated && ! wasTrunc && elem.style.getPropertyValue(ScrollWidthCssVar).isEmpty && ! elem.attValueOpt("tabindex").contains("0")) {
            CellTruncationPlan.NoOp
          } else if (isTruncated) {
            val alreadyFocusableOrLinked =
              elem.localName == "a" ||
                elem.closestOpt("a:not(.xforms-hidden)").isDefined ||
                elem.closestOpt("td").flatMap(_.querySelectorOpt("a.fr-summary-cell-link:not(.xforms-hidden)")).isDefined
            val shouldAddTabIndex = ! alreadyFocusableOrLinked && ! elem.hasAttribute("tabindex")
            CellTruncationPlan.TextCellPlan(elem, isTruncated = true, hiddenPx = hiddenPx, shouldAddTabIndex = shouldAddTabIndex, shouldRemoveTabIndex = false)
          } else {
            val shouldRemoveTabIndex = elem.attValueOpt("tabindex").contains("0")
            CellTruncationPlan.TextCellPlan(elem, isTruncated = false, hiddenPx = 0, shouldAddTabIndex = false, shouldRemoveTabIndex = shouldRemoveTabIndex)
          }
      }

    // ***** Status / version pills `+N` overflow & anchored popover ***************************************************

    val pillWidthsCache                        = new WeakMap[html.Element, Double]()
    val pillsLayoutMemo                        = new WeakMap[html.Element, PillsLayoutMemo]()
    var popoverListenersInstalled : Boolean    = false
    var activePopoverTriggerOpt   : Option[html.Element] = None
    var activePopoverElemOpt      : Option[html.Element] = None
    var activePopoverPinned       : Boolean    = false
    var hoverOpenTimerOpt         : Option[Int] = None
    var hoverCloseTimerOpt        : Option[Int] = None

    def originalPillsOf(pillsElem: html.Element): Vector[html.Element] =
      pillsElem
        .childrenT
        .iterator
        .filter { el =>
          ! el.hasClass(PillsOverflowTriggerClass) &&
            ! el.hasClass("visually-hidden") &&
            ! el.hasAnyClass(HiddenOrDelimiterClasses*)
        }
        .toVector

    def isElemHidden(elem: html.Element): Boolean =
      elem.hasAttribute("hidden")

    def setElemHidden(elem: html.Element, hide: Boolean): Unit =
      if (hide) elem.setAttribute("hidden", "")
      else elem.removeAttribute("hidden")

    def readFlexGapPx(pillsElem: html.Element, stateOpt: Option[TableState] = None): Double =
      stateOpt.flatMap(_.cachedPillsGapPxOpt).getOrElse {
        val st       = dom.window.getComputedStyle(pillsElem)
        val resolved =
          Option(st.getPropertyValue("column-gap")).flatMap(DomSupport.parseDoubleIgnoreTail)
            .orElse(Option(st.getPropertyValue("gap")).flatMap(DomSupport.parseDoubleIgnoreTail))
            .filter(_ > 0.0)
            .getOrElse(DefaultPillsGapPx)
        stateOpt.foreach(_.cachedPillsGapPxOpt = Some(resolved))
        resolved
      }

    def appendVisiblePillText(node: dom.Node, sb: StringBuilder): Unit =
      node.childNodes.foreach {
        case childElem: html.Element =>
          if (! childElem.hasClass("visually-hidden") && ! childElem.hasAnyClass(HiddenOrDelimiterClasses*))
            appendVisiblePillText(childElem, sb)
        case textNode if textNode.nodeType == dom.Node.TEXT_NODE =>
          sb.append(textNode.textContent)
        case _ =>
      }

    def visibleLabelLengthOfPill(pillElem: html.Element): Int = {
      val sb = new StringBuilder
      appendVisiblePillText(pillElem, sb)
      sb.result().trimAllToEmpty.length
    }

    def fallbackPillWidthForLength(charLen: Int): Double =
      math.max(28.0, charLen * 7.5 + 18.0)

    def measureOffFlowCloneWidth(pillElem: html.Element, wrapperElemOpt: Option[html.Element]): Double = {
      val host      = wrapperElemOpt.orElse(Option(dom.document.body))
      val container = dom.document.createElement("div").asInstanceOf[html.Element]
      container.style.cssText = "position:absolute;visibility:hidden;pointer-events:none;left:-9999px;top:0;width:0;height:0;overflow:visible;"
      val clone = pillElem.cloneNodeT(deep = true)
      clone.classList.remove(PillCollapsedClass)
      clone.removeAttribute("id")
      clone.querySelectorAllT("[id]").foreach(_.removeAttribute("id"))
      container.appendChild(clone)
      host.foreach(_.appendChild(container))
      val measured =
        try math.max(clone.getBoundingClientRect().width, clone.offsetWidth.toDouble)
        finally container.remove()
      measured
    }

    def resolvePillNaturalWidth(
      pillElem       : html.Element,
      stateOpt       : Option[TableState]   = None,
      wrapperElemOpt : Option[html.Element] = None
    ): Double =
      pillWidthsCache.get(pillElem).toOption.getOrElse {
        val isVersionBadge = pillElem.hasClass("fr-version-badge")
        lazy val charLen   = visibleLabelLengthOfPill(pillElem)
        lazy val shapeKey  = charLen -> pillElem.hasClass("fr-pill-unavailable")

        val fromShapeOpt =
          if (isVersionBadge) stateOpt.flatMap(_.versionPillWidthByShape.get(shapeKey))
          else None

        fromShapeOpt match {
          case Some(cachedShapeW) =>
            pillWidthsCache.set(pillElem, cachedShapeW)
            cachedShapeW

          case None =>
            val measured =
              if (! pillElem.hasClass(PillCollapsedClass))
                math.max(pillElem.getBoundingClientRect().width, pillElem.offsetWidth.toDouble)
              else
                measureOffFlowCloneWidth(pillElem, wrapperElemOpt)

            if (measured > 0.0) {
              pillWidthsCache.set(pillElem, measured)
              if (isVersionBadge)
                stateOpt.foreach(_.versionPillWidthByShape.put(shapeKey, measured))
              measured
            } else {
              fallbackPillWidthForLength(charLen)
            }
        }
      }

    def measureUncollapsedStatusPillsWidth(
      pillsElem      : html.Element,
      stateOpt       : Option[TableState]   = None,
      wrapperElemOpt : Option[html.Element] = None
    ): Double = {
      val pills = originalPillsOf(pillsElem)
      if (pills.isEmpty) {
        0.0
      } else {
        val gap = readFlexGapPx(pillsElem, stateOpt)
        pills.map(resolvePillNaturalWidth(_, stateOpt, wrapperElemOpt)).sum + math.max(0, pills.length - 1) * gap
      }
    }

    def trailingBadgeWidthOf(
      pillsElem      : html.Element,
      stateOpt       : Option[TableState]   = None,
      wrapperElemOpt : Option[html.Element] = None
    ): Double =
      Option(pillsElem.parentElement).flatMap(_.querySelectorOpt(s":scope > .$PillsTrailingBadgeClass")) match {
        case Some(badge) if ! badge.hasAnyClass(HiddenOrDelimiterClasses*) && ! isElemHidden(badge) =>
          val badgeW = resolvePillNaturalWidth(badge, stateOpt, wrapperElemOpt)
          if (badgeW > 0.0) badgeW + readFlexGapPx(pillsElem, stateOpt)
          else 0.0
        case _ =>
          0.0
      }

    def rawStatusPillsContainerWidth(pillsElem: html.Element): Double =
      pillsElem.closestOpt(".fr-summary-cell-value") match {
        case Some(cellVal) =>
          if (cellVal.clientWidth > 0) cellVal.clientWidth.toDouble
          else cellVal.getBoundingClientRect().width
        case None =>
          pillsElem.closestOpt("td") match {
            case Some(td) =>
              val cw = if (td.clientWidth > 0) td.clientWidth.toDouble else td.getBoundingClientRect().width
              if (cw > 0.0) math.max(0.0, cw - horizontalPaddingOf(td)) else 0.0
            case None =>
              0.0
          }
      }

    def fallbackTriggerWidthForDigits(digits: Int): Double =
      if (digits <= 1) 34.0
      else if (digits == 2) 42.0
      else 42.0 + (digits - 2) * 7.5

    def warmOverflowTriggerWidths(
      wrapperElemOpt : Option[html.Element],
      stateOpt       : Option[TableState],
      extraDigitsOpt : Option[Int] = None
    ): Map[Int, Double] = {
      val digitsToMeasure = (Set(1, 2, 3) ++ extraDigitsOpt).toVector.sorted
      val hostOpt         = wrapperElemOpt.orElse(Option(dom.document.body))
      val container       = dom.document.createElement("div").asInstanceOf[html.Element]
      container.style.cssText = "position:absolute;visibility:hidden;pointer-events:none;left:-9999px;top:0;width:0;height:0;overflow:visible;"

      val buttons = digitsToMeasure.map { d =>
        val btn = dom.document.createElement("button").asInstanceOf[html.Element]
        btn.setAttribute("type", "button")
        btn.className   = s"fr-table-pill fr-version-badge fr-pill-neutral $PillsOverflowTriggerClass"
        btn.textContent = "+" + ("8" * d)
        container.appendChild(btn)
        d -> btn
      }

      hostOpt.foreach(_.appendChild(container))
      val results =
        try {
          buttons.map { case (d, btn) =>
            val measured = math.max(btn.getBoundingClientRect().width, btn.offsetWidth.toDouble)
            val resolved = if (measured > 0.0) measured else fallbackTriggerWidthForDigits(d)
            stateOpt.foreach(_.triggerWidthByDigits.put(d, resolved))
            d -> resolved
          }.toMap
        } finally {
          container.remove()
        }

      results
    }

    def triggerWidthForHiddenCount(
      wrapperElemOpt : Option[html.Element],
      stateOpt       : Option[TableState],
      hiddenCount    : Int
    ): Double = {
      val digits = math.max(1, hiddenCount.toString.length)
      stateOpt.flatMap(_.triggerWidthByDigits.get(digits)).getOrElse {
        warmOverflowTriggerWidths(wrapperElemOpt, stateOpt, extraDigitsOpt = Some(digits))
          .getOrElse(digits, fallbackTriggerWidthForDigits(digits))
      }
    }

    def restoreAllStatusPills(pillsElem: html.Element, pills: Vector[html.Element]): Unit = {
      pills.foreach { pill =>
        if (pill.hasClass(PillCollapsedClass))
          pill.classList.remove(PillCollapsedClass)
        if (pill.style.getPropertyValue("order").nonEmpty)
          pill.style.removeProperty("order")
      }
      pillsElem.querySelectorOpt(s":scope > .$PillsOverflowTriggerClass").foreach { btn =>
        if (activePopoverTriggerOpt.contains(btn))
          closeActivePillsPopover()
        if (! isElemHidden(btn))
          setElemHidden(btn, hide = true)
      }
    }

    def getOrCreateOverflowTrigger(pillsElem: html.Element): html.Element =
      pillsElem.querySelectorOpt(s":scope > .$PillsOverflowTriggerClass").getOrElse {
        ensurePopoverGlobalListeners()
        val btn = dom.document.createElement("button").asInstanceOf[html.Element]
        btn.setAttribute("type",          "button")
        btn.setAttribute("aria-expanded", "false")
        btn.className = s"fr-table-pill fr-version-badge fr-pill-neutral $PillsOverflowTriggerClass"
        setElemHidden(btn, hide = true)
        wireOverflowTriggerEvents(btn, pillsElem)
        pillsElem.appendChild(btn)
        btn
      }

    def wireOverflowTriggerEvents(triggerBtn: html.Element, pillsElem: html.Element): Unit = {
      triggerBtn.addEventListener("pointerenter", (e: dom.PointerEvent) =>
        if (e.pointerType != "touch") {
          cancelPopoverCloseTimer()
          if (! activePopoverTriggerOpt.contains(triggerBtn)) {
            cancelPopoverOpenTimer()
            // Switch immediately if moving directly from another open `+N` trigger; otherwise delay briefly
            if (activePopoverTriggerOpt.isDefined && ! activePopoverPinned) {
              openPillsPopover(triggerBtn, pillsElem, pinned = false)
            } else if (activePopoverTriggerOpt.isEmpty) {
              hoverOpenTimerOpt = Some(
                dom.window.setTimeout(
                  () => {
                    hoverOpenTimerOpt = None
                    if (dom.document.body.contains(triggerBtn) && ! isElemHidden(triggerBtn))
                      openPillsPopover(triggerBtn, pillsElem, pinned = false)
                  },
                  PopoverHoverOpenDelayMs
                )
              )
            }
          }
        }
      )

      triggerBtn.addEventListener("pointerleave", (e: dom.PointerEvent) =>
        if (e.pointerType != "touch") {
          cancelPopoverOpenTimer()
          if (activePopoverTriggerOpt.contains(triggerBtn) && ! activePopoverPinned && ! isFocusVisible(triggerBtn))
            schedulePopoverClose()
        }
      )

      triggerBtn.addEventListener("focusin", (_: dom.FocusEvent) =>
        if (isFocusVisible(triggerBtn) && ! activePopoverTriggerOpt.contains(triggerBtn)) {
          cancelPopoverCloseTimer()
          openPillsPopover(triggerBtn, pillsElem, pinned = false)
        }
      )

      triggerBtn.addEventListener("focusout", (e: dom.FocusEvent) =>
        if (activePopoverTriggerOpt.contains(triggerBtn) && ! activePopoverPinned) {
          val nextTargetOpt = Option(e.relatedTarget).collect { case n: dom.Node => n }
          val staysInside   =
            nextTargetOpt.exists(n => triggerBtn.contains(n) || activePopoverElemOpt.exists(_.contains(n)))
          if (! staysInside)
            closeActivePillsPopover()
        }
      )

      triggerBtn.addEventListener("click", (e: dom.MouseEvent) => {
        e.preventDefault()
        e.stopPropagation()
        cancelPopoverOpenTimer()
        cancelPopoverCloseTimer()
        val openedByKeyboard = e.detail == 0
        if (activePopoverTriggerOpt.contains(triggerBtn)) {
          if (activePopoverPinned) {
            closeActivePillsPopover()
          } else {
            // Opened on hover/focus right before click: pin it open rather than immediately closing it
            activePopoverPinned = true
            if (openedByKeyboard)
              activePopoverElemOpt.flatMap(_.querySelectorOpt("a[href], button")).foreach(_.focus())
          }
        } else {
          openPillsPopover(triggerBtn, pillsElem, pinned = true)
          if (openedByKeyboard)
            activePopoverElemOpt.flatMap(_.querySelectorOpt("a[href], button")).foreach(_.focus())
        }
      })
    }

    def isFocusVisible(elem: html.Element): Boolean =
      Try(elem.matches(":focus-visible")).getOrElse(dom.document.activeElement eq elem)

    def cancelPopoverOpenTimer(): Unit = {
      hoverOpenTimerOpt.foreach(dom.window.clearTimeout)
      hoverOpenTimerOpt = None
    }

    def cancelPopoverCloseTimer(): Unit = {
      hoverCloseTimerOpt.foreach(dom.window.clearTimeout)
      hoverCloseTimerOpt = None
    }

    def schedulePopoverClose(): Unit = {
      cancelPopoverCloseTimer()
      hoverCloseTimerOpt = Some(
        dom.window.setTimeout(
          () => {
            hoverCloseTimerOpt = None
            if (! activePopoverPinned)
              closeActivePillsPopover()
          },
          PopoverHoverCloseDelayMs
        )
      )
    }

    def ensurePopoverGlobalListeners(): Unit =
      if (! popoverListenersInstalled) {
        popoverListenersInstalled = true

        dom.document.addEventListener(
          "keydown",
          (e: dom.KeyboardEvent) =>
            if (e.key == "Escape" && activePopoverTriggerOpt.isDefined) {
              e.stopPropagation()
              val triggerToRestore =
                activePopoverTriggerOpt.filter(_ =>
                  Option(dom.document.activeElement).exists(ae => activePopoverElemOpt.exists(_.contains(ae)))
                )
              closeActivePillsPopover()
              triggerToRestore.foreach(_.focus())
            },
          useCapture = true
        )

        dom.document.addEventListener(
          "pointerdown",
          (e: dom.PointerEvent) =>
            if (activePopoverTriggerOpt.isDefined) {
              val targetOpt = Option(e.target).collect { case n: dom.Node => n }
              val insideTrigger = targetOpt.exists(n => activePopoverTriggerOpt.exists(_.contains(n)))
              val insidePopover = targetOpt.exists(n => activePopoverElemOpt.exists(_.contains(n)))
              if (! insideTrigger && ! insidePopover)
                closeActivePillsPopover()
            },
          useCapture = true
        )

        dom.window.addEventListener(
          "scroll",
          (_: dom.Event) =>
            for {
              trigger <- activePopoverTriggerOpt
              popover <- activePopoverElemOpt
            } locally {
              if (! dom.document.body.contains(trigger) || isElemHidden(trigger))
                closeActivePillsPopover()
              else
                positionPopover(trigger, popover)
            },
          useCapture = true
        )

        dom.window.addEventListener(
          "resize",
          (_: dom.Event) =>
            for {
              trigger <- activePopoverTriggerOpt
              popover <- activePopoverElemOpt
            } locally {
              if (! dom.document.body.contains(trigger) || isElemHidden(trigger))
                closeActivePillsPopover()
              else
                positionPopover(trigger, popover)
            }
        )
      }

    def getOrCreateWrapperPopover(wrapperElem: html.Element): html.Element =
      wrapperElem.querySelectorOpt(s":scope > .$PillsOverflowPopoverClass").getOrElse {
        val pop = dom.document.createElement("div").asInstanceOf[html.Element]
        pop.className = PillsOverflowPopoverClass
        val popId     = DomSupport.generateIdIfNeeded(pop)
        pop.id        = popId
        pop.setAttribute("popover", "manual")
        pop.setAttribute("role",    "tooltip")

        pop.addEventListener("pointerenter", (_: dom.PointerEvent) => cancelPopoverCloseTimer())
        pop.addEventListener("pointerleave", (e: dom.PointerEvent) =>
          if (e.pointerType != "touch" && ! activePopoverPinned)
            schedulePopoverClose()
        )
        pop.addEventListener("focusout", (e: dom.FocusEvent) =>
          if (activePopoverElemOpt.contains(pop) && ! activePopoverPinned) {
            val nextTargetOpt = Option(e.relatedTarget).collect { case n: dom.Node => n }
            val staysInside   =
              nextTargetOpt.exists(n => pop.contains(n) || activePopoverTriggerOpt.exists(_.contains(n)))
            if (! staysInside)
              closeActivePillsPopover()
          }
        )
        pop.addEventListener("toggle", (e: dom.Event) =>
          if (Option(e.asInstanceOf[js.Dynamic].newState).contains("closed") && activePopoverElemOpt.contains(pop))
            closeActivePillsPopover()
        )

        wrapperElem.appendChild(pop)
        pop
      }

    def cloneCleanPillNodes(source: dom.Node, destParent: dom.Element): Unit =
      source.childNodes.foreach {
        case childElem: html.Element =>
          if (! childElem.hasAnyClass(HiddenOrDelimiterClasses*)) {
            val tagName =
              if (childElem.localName == "button" || childElem.localName == "a") "span"
              else childElem.localName
            val copy    = dom.document.createElement(tagName).asInstanceOf[html.Element]
            if (childElem.hasClass("visually-hidden"))
              copy.className = "visually-hidden"
            cloneCleanPillNodes(childElem, copy)
            destParent.appendChild(copy)
          }
        case textNode if textNode.nodeType == dom.Node.TEXT_NODE =>
          destParent.appendChild(dom.document.createTextNode(textNode.textContent))
        case _ =>
      }

    def renderPopoverPills(popoverElem: html.Element, pillsElem: html.Element): Unit = {
      popoverElem.innerHTML = ""

      val popoverTitleOpt =
        pillsElem.querySelectorOpt(s":scope > .$PillsPopoverTitleClass")
          .flatMap(_.textContent.trimAllToOpt)
          .orElse(pillsElem.attValueOpt("data-popover-title").flatMap(_.trimAllToOpt))

      popoverTitleOpt.foreach { titleText =>
        val header = dom.document.createElement("div").asInstanceOf[html.Element]
        header.className   = PillsPopoverHeaderClass
        header.textContent = titleText
        popoverElem.appendChild(header)
      }

      val pills          = originalPillsOf(pillsElem)
      val body           = dom.document.createElement("div").asInstanceOf[html.Element]
      val useUniformGrid = pills.nonEmpty && pills.forall(_.hasClass("fr-version-badge"))
      body.className =
        if (useUniformGrid) s"$PillsPopoverBodyClass $PillsGridClass"
        else PillsPopoverBodyClass
      if (useUniformGrid)
        body.style.setProperty(PillsGridColsCssVar, math.max(1, math.min(MaxVersionGridCols, pills.length)).toString)

      var hasInteractive = false

      pills.foreach { pill =>
        val origBtnOpt =
          if (pill.localName == "button") Some(pill)
          else pill.querySelectorOpt("button")
        val origLinkOpt =
          if (origBtnOpt.isDefined) None
          else if (pill.localName == "a" && pill.hasAttribute("href")) Some(pill)
          else pill.querySelectorOpt("a[href]")

        val matchedClasses = PreservedPillClasses.filter(pill.hasClass)
        val badgeClasses   =
          if (matchedClasses.contains("fr-table-pill")) matchedClasses
          else "fr-table-pill" :: matchedClasses

        val badgeTag =
          if (origBtnOpt.isDefined) "button"
          else if (origLinkOpt.isDefined) "a"
          else "span"
        val badge = dom.document.createElement(badgeTag).asInstanceOf[html.Element]
        if (origBtnOpt.isDefined) {
          hasInteractive = true
          badge.setAttribute("type", "button")
          origBtnOpt.flatMap(_.attValueOpt("aria-pressed")).foreach(badge.setAttribute("aria-pressed", _))
        } else {
          origLinkOpt.foreach { origLink =>
            hasInteractive = true
            origLink.attValueOpt("href").foreach(badge.setAttribute("href", _))
            origLink.attValueOpt("target").foreach(badge.setAttribute("target", _))
            origLink.attValueOpt("rel").foreach(badge.setAttribute("rel", _))
          }
        }
        badge.className = badgeClasses.mkString(" ")

        pill.attValueOpt("title")
          .orElse(origBtnOpt.flatMap(_.attValueOpt("title")))
          .orElse(origLinkOpt.flatMap(_.attValueOpt("title")))
          .foreach(badge.setAttribute("title", _))

        val contentRoot = origBtnOpt.orElse(origLinkOpt).getOrElse(pill)
        cloneCleanPillNodes(contentRoot, badge)

        origBtnOpt.foreach { origBtn =>
          badge.addEventListener("click", (e: dom.MouseEvent) => {
            e.preventDefault()
            e.stopPropagation()
            closeActivePillsPopover()
            origBtn.click()
          })
        }
        origLinkOpt.foreach { _ =>
          badge.addEventListener("click", (_: dom.MouseEvent) => {
            closeActivePillsPopover()
          })
        }

        body.appendChild(badge)
      }

      if (hasInteractive) {
        popoverElem.setAttribute("role", "group")
        popoverTitleOpt match {
          case Some(titleText) => popoverElem.setAttribute("aria-label", titleText)
          case None            => popoverElem.removeAttribute("aria-label")
        }
      } else {
        popoverElem.setAttribute("role", "tooltip")
        popoverElem.removeAttribute("aria-label")
      }

      popoverElem.appendChild(body)
    }

    def positionPopover(triggerBtn: html.Element, popoverElem: html.Element): Unit = {
      val trigRect = triggerBtn.getBoundingClientRect()
      val popRect  = popoverElem.getBoundingClientRect()
      val vw       = if (dom.window.innerWidth > 0) dom.window.innerWidth.toDouble else 1024.0
      val vh       = if (dom.window.innerHeight > 0) dom.window.innerHeight.toDouble else 768.0
      val popW     = if (popRect.width > 0.0) popRect.width else 180.0
      val popH     = if (popRect.height > 0.0) popRect.height else 44.0

      val maxLeft  = math.max(PopoverViewportMarginPx, vw - popW - PopoverViewportMarginPx)
      val leftPx   = math.round(clamp(PopoverViewportMarginPx, trigRect.left, maxLeft))

      val belowTop = trigRect.bottom + PopoverVerticalOffsetPx
      val aboveTop = trigRect.top - popH - PopoverVerticalOffsetPx
      val topPx    =
        if (belowTop + popH > vh - PopoverViewportMarginPx && aboveTop >= PopoverViewportMarginPx)
          math.round(aboveTop)
        else
          math.round(math.max(PopoverViewportMarginPx, belowTop))

      popoverElem.style.left = s"${leftPx}px"
      popoverElem.style.top  = s"${topPx}px"
    }

    def openPillsPopover(triggerBtn: html.Element, pillsElem: html.Element, pinned: Boolean): Unit =
      pillsElem.closestOpt(".fr-search-results").foreach { wrapperElem =>
        if (! activePopoverTriggerOpt.contains(triggerBtn))
          closeActivePillsPopover()

        val popoverElem = getOrCreateWrapperPopover(wrapperElem)
        renderPopoverPills(popoverElem, pillsElem)

        activePopoverTriggerOpt = Some(triggerBtn)
        activePopoverElemOpt    = Some(popoverElem)
        activePopoverPinned     = pinned

        triggerBtn.setAttribute("aria-controls", popoverElem.id)
        triggerBtn.setAttribute("aria-expanded", "true")

        popoverElem.classList.add(PopoverOpenClass)
        val dynPop = popoverElem.asInstanceOf[js.Dynamic]
        if (! js.isUndefined(dynPop.showPopover))
          Try(dynPop.showPopover())

        positionPopover(triggerBtn, popoverElem)
      }

    def closeActivePillsPopover(): Unit = {
      cancelPopoverOpenTimer()
      cancelPopoverCloseTimer()
      activePopoverTriggerOpt.foreach(_.setAttribute("aria-expanded", "false"))
      activePopoverElemOpt.foreach { pop =>
        pop.classList.remove(PopoverOpenClass)
        val dynPop = pop.asInstanceOf[js.Dynamic]
        if (! js.isUndefined(dynPop.hidePopover))
          Try(dynPop.hidePopover())
      }
      activePopoverTriggerOpt = None
      activePopoverElemOpt    = None
      activePopoverPinned     = false
    }
  }
}
