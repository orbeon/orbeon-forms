/**
 * Copyright (C) 2017 Orbeon, Inc.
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

import enumeratum.EnumEntry.Hyphencase
import enumeratum.{Enum, EnumEntry}
import org.orbeon.builder.HtmlElementCell.*
import org.orbeon.builder.rpc.FormBuilderRpcClient
import org.orbeon.datatypes.{AboveBelow, Orientation}
import org.orbeon.fr.DropIndicatorDnD.*
import org.orbeon.fr.FormRunnerUtils
import org.orbeon.oxf.fr.{Cell, ControlOps}
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*

import scala.collection.immutable


object RowEditor {

  case class RowTrack(rowIndex0: Int, top: Double, bottom: Double)

  case class RowState(
    gridEl     : html.Element,
    frGridEl   : html.Element,
    gridBodyEl : html.Element,
    rowIndex0  : Int,
    rowTop     : Double,
    rowBottom  : Double,
    canDelete  : Boolean,
    canMove    : Boolean
  )

  private var currentGridBodyOpt       : Option[Block]                                            = None
  private var activeRowStateOpt        : Option[RowState]                                         = None
  private var masked                   : Boolean                                                  = false
  private var hasRowDndHover           : Boolean                                                  = false
  private var rowDndHoverFrameOpt      : Option[html.Element]                                     = None
  private var rowInsertIndicatorOpt    : Option[html.Element]                                     = None
  private var cachedRowEditorOpt           : Option[html.Element]                                         = None
  private var standaloneRowShownKeyOpt     : Option[(html.Element, Int, Double, Double, Boolean, Boolean)] = None
  private var standalonePreparedInFrame    : Boolean                                                      = false

  private def rowEditorContainerOpt : Option[html.Element] =
    cachedRowEditorOpt match {
      case some @ Some(el) if el.isConnected => some
      case _ =>
        val found = dom.document.querySelectorOpt(".fb-row-editor")
        cachedRowEditorOpt = found
        found
    }

  private def hideStandaloneRowEditor(): Unit = {
    standaloneRowShownKeyOpt = None
    rowEditorContainerOpt.foreach { editor =>
      if (editor.style.display != "none")
        editor.hide()
    }
  }

  def isDragging: Boolean = RowDnD.controller.isDragging

  private[builder] def isStandaloneRowEditorForGrid(sectionGridEl: html.Element): Boolean =
    currentGridBodyOpt.exists(b => b.el.isConnected && sectionGridEl.contains(b.el))

  private[builder] def activeStandaloneRowEditorGridBodyOpt(top: Double, left: Double): Option[html.Element] =
    if ((dom.document.body ne null) && dom.document.body.hasClass("gu-unselectable"))
      None
    else
      for {
        editor     <- rowEditorContainerOpt
        if editor.isConnected && editor.style.display != "none" && editor.isVisible && editor.childrenT.headOption.exists(_.isVisible)
        if Position.isPosInsideBlock(Block(editor), top, left)
        gridBody   <- currentGridBodyOpt.map(_.el).filter(_.isConnected)
      } yield gridBody

  private[builder] def standaloneRowEditorBlockForGridOpt(sectionGridEl: html.Element): Option[Block] =
    for {
      editor   <- rowEditorContainerOpt
      if editor.isConnected && editor.style.display != "none" && editor.isVisible
      gridBody <- currentGridBodyOpt.map(_.el).filter(_.isConnected)
      if sectionGridEl.contains(gridBody)
    } yield Block(editor)

  private def withCurrentGridBody[T](f: Block => T): Option[T] =
    currentGridBodyOpt.flatMap { currentGridBody =>
      // Check the current grid is still in the document, as we might have an outdated reference in case we read it in
      // `onUnderPointerChange`, since the current grid is also updated in another listener to `onUnderPointerChange`
      currentGridBody.el.isConnected.option(f(currentGridBody))
    }

  sealed trait RowAction extends EnumEntry with Hyphencase {
    def classNameSelector = s".fb-row-$entryName"
  }
  object RowAction extends Enum[RowAction] {
    val values: immutable.IndexedSeq[RowAction] = findValues
    case object InsertAbove extends RowAction
    case object Delete      extends RowAction
    case object InsertBelow extends RowAction
  }

  import RowAction.*

  def mask(): Unit = {
    masked = true
    clearRowDndHover()
    hideStandaloneRowEditor()
  }

  def unmask(): Unit = {
    masked = false
    refreshStandaloneRowEditor()
  }

  private def computeRowTracks(gridBodyEl: html.Element, gridBodyTop: Double): List[RowTrack] = {
    val (heights, gap) = BlockCache.tracksAndGap(gridBodyEl, Orientation.Horizontal)
    var cursor         = gridBodyTop
    heights.zipWithIndex.map { case (h, idx) =>
      val top    = cursor
      val bottom = top + h
      cursor     = bottom + gap
      RowTrack(idx, top, bottom)
    }
  }

  private def findTrackForTop(tracks: List[RowTrack], top: Double): Option[RowTrack] =
    tracks.find { track =>
      track.top <= top && top <= track.bottom
    }.orElse {
      // Bridge small `row-gap` spaces between adjacent tracks
      if (tracks.nonEmpty && top >= tracks.head.top && top <= tracks.last.bottom)
        tracks.minByOption(t => Math.min(Math.abs(top - t.top), Math.abs(top - t.bottom)))
      else
        None
    }

  private def buildRowState(gridBodyEl: html.Element, track: RowTrack, totalRows: Int): Option[RowState] =
    gridBodyEl.closestOpt(BlockCache.GridSelector).flatMap { gridEl =>
      gridBodyEl.closestOpt(".fr-grid").map { frGridEl =>
        val canDelete = totalRows > 1 && frGridEl.hasClass("fb-can-delete-row")
        val canMove   = totalRows > 1 && BlockCache.rowBands(gridBodyEl).size > 1
        RowState(
          gridEl     = gridEl,
          frGridEl   = frGridEl,
          gridBodyEl = gridBodyEl,
          rowIndex0  = track.rowIndex0,
          rowTop     = track.top,
          rowBottom  = track.bottom,
          canDelete  = canDelete,
          canMove    = canMove
        )
      }
    }

  private def gridBodiesOf(frGridEl: html.Element): collection.Seq[html.Element] =
    frGridEl.querySelectorAllT(BlockCache.GridBodySelector).filter(_.closestOpt(".fr-grid").contains(frGridEl))

  private def syncRowIconsInContainer(containerEl: html.Element, stateOpt: Option[RowState]): Unit = {
    def setDisplay(selector: String, visible: Boolean): Unit =
      containerEl.querySelectorAllT(selector).foreach(_.style.display = if (visible) "" else "none")

    stateOpt match {
      case Some(state) =>
        val gridBodyIndex0 = gridBodiesOf(state.frGridEl).indexOf(state.gridBodyEl)
        containerEl.querySelectorAllT(".fb-row-handle").foreach { handle =>
          handle.style.display = if (state.canMove) "" else "none"
          handle.dataset("orbeonGridId")         = state.gridEl.id
          handle.dataset("orbeonRowIndex0")      = state.rowIndex0.toString
          handle.dataset("orbeonGridBodyIndex0") = gridBodyIndex0.toString
        }
        setDisplay(InsertAbove.classNameSelector, visible = true)
        setDisplay(Delete.classNameSelector,      visible = state.canDelete)
        setDisplay(InsertBelow.classNameSelector, visible = true)
        setDisplay(".fb-editor-divider",          visible = true)

      case None =>
        setDisplay(".fb-row-handle",              visible = false)
        setDisplay(InsertAbove.classNameSelector, visible = false)
        setDisplay(Delete.classNameSelector,      visible = false)
        setDisplay(InsertBelow.classNameSelector, visible = false)
        setDisplay(".fb-editor-divider",          visible = false)
    }
  }

  private[builder] def prepareCombinedRowIconsForCell(
    cell              : Block,
    leftCellEditorEl  : html.Element
  ): Option[Double] =
    cell.el.closestOpt(BlockCache.GridBodySelector).flatMap { gridBodyEl =>
      val gridBodyTop =
        BlockCache.gridBodyCache.elems
          .find(_.el eq gridBodyEl)
          .map(_.top)
          .getOrElse(Position.adjustedOffset(gridBodyEl).top)
      val tracks      = computeRowTracks(gridBodyEl, gridBodyTop)
      val cellY0      = HtmlElementCellOps.y(cell.el).getOrElse(1) - 1
      val cellH       = HtmlElementCellOps.h(cell.el).getOrElse(1)
      val cellTracks  = tracks.filter(t => t.rowIndex0 >= cellY0 && t.rowIndex0 < cellY0 + cellH)
      val pointerTop  = Position.pointerPos.top + Position.scrollTop

      val targetTrackOpt =
        if (cellTracks.size <= 1)
          cellTracks.headOption.orElse(tracks.lift(cellY0))
        else
          findTrackForTop(cellTracks, pointerTop).orElse(cellTracks.headOption)

      val stateOpt = targetTrackOpt.flatMap(buildRowState(gridBodyEl, _, tracks.size))
      activeRowStateOpt = stateOpt
      syncRowIconsInContainer(leftCellEditorEl, stateOpt)
      hideStandaloneRowEditor()
      stateOpt.map(_.rowTop)
    }

  private[builder] def clearCombinedRowIcons(leftCellEditorEl: html.Element): Unit =
    syncRowIconsInContainer(leftCellEditorEl, None)

  private sealed trait RowHoverMode
  private object RowHoverMode {
    case object HighlightMove                     extends RowHoverMode
    case object HighlightDelete                   extends RowHoverMode
    case class  InsertLine(aboveBelow: AboveBelow) extends RowHoverMode
  }

  def clearRowDndHover(): Unit = {
    if (! hasRowDndHover)
      return
    hasRowDndHover = false
    dom.document.querySelectorAllT(".fr-grid-td.fb-row-dnd-hover").foreach(_.classList.remove("fb-row-dnd-hover"))
    dom.document.querySelectorAllT(".fr-grid-td.fb-row-delete-cell-hover").foreach(_.classList.remove("fb-row-delete-cell-hover"))
    dom.document.querySelectorAllT(".fr-grid.fb-row-dnd-hover").foreach(_.classList.remove("fb-row-dnd-hover"))
    dom.document.querySelectorAllT(".fr-grid.fb-row-insert-hover").foreach(_.classList.remove("fb-row-insert-hover"))
    rowDndHoverFrameOpt.foreach(_.remove())
    rowDndHoverFrameOpt = None
    rowInsertIndicatorOpt.foreach(_.remove())
    rowInsertIndicatorOpt = None
  }

  private def hasSpanningCellOnRow(gridBodyEl: html.Element, rowIndex0: Int): Boolean =
    gridBodyEl.childrenT(".fr-grid-td").exists { cellEl =>
      val y0 = HtmlElementCellOps.y(cellEl).getOrElse(1) - 1
      val h  = HtmlElementCellOps.h(cellEl).getOrElse(1)
      h > 1 && y0 <= rowIndex0 && rowIndex0 < y0 + h
    }

  private def bandForRowOpt(gridBodyEl: html.Element, rowIndex0: Int): Option[Cell.RowBand] =
    BlockCache.rowBands(gridBodyEl).find(_.contains(rowIndex0))

  private def bandBoundsOpt(
    state: RowState,
    band : Cell.RowBand,
    cells: List[html.Element]
  ): Option[(Double, Double, Double, Double)] =
    if (band.height == 1 && cells.nonEmpty) {
      val rects = cells.map(_.getBoundingClientRect())
      Some((
        rects.map(_.left).min,
        rects.map(_.top).min,
        rects.map(_.right).max,
        rects.map(_.bottom).max
      ))
    } else {
      val gridBodyRect = state.gridBodyEl.getBoundingClientRect()
      val tracks       = computeRowTracks(state.gridBodyEl, gridBodyRect.top + state.gridBodyEl.clientTop)
      tracks.lift(band.startRow0).flatMap { firstTrack =>
        tracks.lift(band.endRow0).map { lastTrack =>
          val left = gridBodyRect.left + state.gridBodyEl.clientLeft
          (left, firstTrack.top, left + state.gridBodyEl.clientWidth, lastTrack.bottom)
        }
      }
    }

  private def rowBoundsOpt(state: RowState, cells: List[html.Element]): Option[(Double, Double, Double, Double)] =
    if (! hasSpanningCellOnRow(state.gridBodyEl, state.rowIndex0) && cells.nonEmpty) {
      val rects = cells.map(_.getBoundingClientRect())
      Some((
        rects.map(_.left).min,
        rects.map(_.top).min,
        rects.map(_.right).max,
        rects.map(_.bottom).max
      ))
    } else {
      val gridBodyRect = state.gridBodyEl.getBoundingClientRect()
      val tracks       = computeRowTracks(state.gridBodyEl, gridBodyRect.top + state.gridBodyEl.clientTop)
      tracks.lift(state.rowIndex0).map { track =>
        val left = gridBodyRect.left + state.gridBodyEl.clientLeft
        (left, track.top, left + state.gridBodyEl.clientWidth, track.bottom)
      }
    }

  private def appendRowHoverFrame(
    frGridEl : html.Element,
    minLeft  : Double,
    minTop   : Double,
    maxRight : Double,
    maxBottom: Double
  ): Unit = {
    val frame = dom.document.createElementT("div")
    frame.classList.add("fb-row-dnd-hover-frame")
    frGridEl.append(frame)
    frame.setOffset(DomSupport.Offset(
      left = minLeft + dom.window.pageXOffset,
      top  = minTop  + dom.window.pageYOffset
    ))
    frame.style.width  = s"${maxRight - minLeft}px"
    frame.style.height = s"${maxBottom - minTop}px"
    rowDndHoverFrameOpt = Some(frame)
  }

  private def setRowHover(modeOpt: Option[RowHoverMode]): Unit = {
    clearRowDndHover()
    modeOpt.foreach { mode =>
      activeRowStateOpt.foreach { state =>
        hasRowDndHover = true
        mode match {
          case RowHoverMode.HighlightMove =>
            val band  = bandForRowOpt(state.gridBodyEl, state.rowIndex0).getOrElse(Cell.RowBand(state.rowIndex0, state.rowIndex0))
            val cells = rowCellsInBand(state.gridBodyEl, band)
            bandBoundsOpt(state, band, cells).foreach { case (minLeft, minTop, maxRight, maxBottom) =>
              state.frGridEl.classList.add("fb-row-dnd-hover")
              cells.foreach(_.classList.add("fb-row-dnd-hover"))
              appendRowHoverFrame(state.frGridEl, minLeft, minTop, maxRight, maxBottom)
            }

          case RowHoverMode.HighlightDelete =>
            val cells = rowCellsStartingOnRow(state.gridBodyEl, state.rowIndex0)
            if (hasSpanningCellOnRow(state.gridBodyEl, state.rowIndex0) && cells.nonEmpty) {
              state.frGridEl.classList.add("fb-row-dnd-hover")
              cells.foreach { cellEl =>
                cellEl.classList.add("fb-row-dnd-hover")
                cellEl.classList.add("fb-row-delete-cell-hover")
              }
            } else {
              rowBoundsOpt(state, cells).foreach { case (minLeft, minTop, maxRight, maxBottom) =>
                state.frGridEl.classList.add("fb-row-dnd-hover")
                cells.foreach(_.classList.add("fb-row-dnd-hover"))
                appendRowHoverFrame(state.frGridEl, minLeft, minTop, maxRight, maxBottom)
              }
            }

          case RowHoverMode.InsertLine(aboveBelow) =>
            val cells = rowCellsStartingOnRow(state.gridBodyEl, state.rowIndex0)
            rowBoundsOpt(state, cells).foreach { case (minLeft, minTop, maxRight, maxBottom) =>
              state.frGridEl.classList.add("fb-row-insert-hover")
              val boundaryY = aboveBelow match {
                case AboveBelow.Above => minTop
                case AboveBelow.Below => maxBottom
              }
              val indicator = createDropIndicator(overlayHostEl(state.gridEl), List("fb-canvas-dnd"))
              updateDropIndicator(
                indicator,
                Some(IndicatorLine(left = minLeft, boundaryY = boundaryY, width = maxRight - minLeft, isNoop = false))
              )
              rowInsertIndicatorOpt = Some(indicator)
            }
        }
      }
    }
  }

  private def rowCellsInBand(gridBodyEl: html.Element, band: Cell.RowBand): List[html.Element] =
    gridBodyEl.childrenT(".fr-grid-td").toList
      .filter { cellEl =>
        val y0 = HtmlElementCellOps.y(cellEl).getOrElse(1) - 1
        band.contains(y0)
      }
      .sortBy { cellEl =>
        (HtmlElementCellOps.y(cellEl).getOrElse(1), HtmlElementCellOps.x(cellEl).getOrElse(1))
      }

  private def rowCellsStartingOnRow(gridBodyEl: html.Element, rowIndex0: Int): List[html.Element] =
    gridBodyEl.childrenT(".fr-grid-td").toList.filter { cellEl =>
      val y0 = HtmlElementCellOps.y(cellEl).getOrElse(1) - 1
      y0 == rowIndex0
    }

  Position.currentContainerChanged(
    containerCache = BlockCache.gridBodyCache,
    wasCurrent     = (_: Block) => {
      clearRowDndHover()
      hideStandaloneRowEditor()
      currentGridBodyOpt = None
      SectionGridEditor.updateSectionGridEditorPosition(allowUnshiftInLeftGutter = false)
    },
    becomesCurrent = (sectionGridBody: Block) => currentGridBodyOpt = Some(sectionGridBody)
  )

  Position.onOffsetMayHaveChanged(() => standaloneRowShownKeyOpt = None)

  // Prepares the standalone row editor DOM during `ControlEditor.showEditors` (non-leftmost cells)
  // without forcing layout; returns `(editor, gridBodyLeft, rowTop)` if the caller should position it.
  private[builder] def prepareStandaloneRowEditorForCell(): Option[(html.Element, Double, Double)] = {
    if (masked || isDragging || ContainerDnD.isDragging || ControlDnD.isDragging) {
      hideStandaloneRowEditor()
      return None
    }

    val pointerTop  = Position.pointerPos.top  + Position.scrollTop
    val pointerLeft = Position.pointerPos.left + Position.scrollLeft

    withCurrentGridBody { currentGridBody =>
      if (FormRunnerUtils.isViewMode(currentGridBody.el)) {
        hideStandaloneRowEditor()
        None
      } else {
        val effectiveTop =
          Position.activeCellEditorCellBlockOpt(pointerTop, pointerLeft)
            .filter(cellBlock => currentGridBody.el.contains(cellBlock.el))
            .map { cellBlock =>
              val maxTop = Math.max(cellBlock.top, cellBlock.top + cellBlock.height - 1)
              Math.min(Math.max(pointerTop, cellBlock.top), maxTop)
            }
            .getOrElse(pointerTop)

        val tracks   = computeRowTracks(currentGridBody.el, currentGridBody.top)
        val stateOpt = findTrackForTop(tracks, effectiveTop).flatMap(buildRowState(currentGridBody.el, _, tracks.size))

        activeRowStateOpt = stateOpt

        stateOpt match {
          case Some(state) =>
            rowEditorContainerOpt.map { editor =>
              val key = (state.gridBodyEl, state.rowIndex0, state.rowTop, currentGridBody.left, state.canDelete, state.canMove)
              if (! standaloneRowShownKeyOpt.contains(key) || editor.style.display == "none") {
                syncRowIconsInContainer(editor, Some(state))
                editor.show()
                standaloneRowShownKeyOpt = Some(key)
              }
              if (Position.isInPointerFrame)
                standalonePreparedInFrame = true
              (editor, currentGridBody.left, state.rowTop)
            }
          case None =>
            hideStandaloneRowEditor()
            None
        }
      }
    }.flatten
  }

  def refreshStandaloneRowEditor(): Unit = {
    if (standalonePreparedInFrame) {
      standalonePreparedInFrame = false
      return
    }
    if (masked || isDragging || ContainerDnD.isDragging || ControlDnD.isDragging) {
      hideStandaloneRowEditor()
      return
    }

    val pointerTop  = Position.pointerPos.top  + Position.scrollTop
    val pointerLeft = Position.pointerPos.left + Position.scrollLeft

    if (ControlEditor.isLeftmostCurrentCell) {
      hideStandaloneRowEditor()
      // For multi-row (`h > 1`) leftmost cells, keep the combined pill aligned with the hovered row track
      if (! ControlEditor.isPointerInsideLeftEditor(pointerTop, pointerLeft)) {
        for {
          cell       <- ControlEditor.currentCellBlockOpt
          if HtmlElementCellOps.h(cell.el).getOrElse(1) > 1
          gridBodyEl <- cell.el.closestOpt(BlockCache.GridBodySelector)
          gridBodyTop = BlockCache.gridBodyCache.elems.find(_.el eq gridBodyEl).map(_.top).getOrElse(Position.adjustedOffset(gridBodyEl).top)
          tracks     =  computeRowTracks(gridBodyEl, gridBodyTop)
          track      <- findTrackForTop(tracks, pointerTop)
          if ! activeRowStateOpt.exists(_.rowIndex0 == track.rowIndex0)
        } locally {
          ControlEditor.refreshEditors()
        }
      }
      return
    }

    withCurrentGridBody { currentGridBody =>
      if (FormRunnerUtils.isViewMode(currentGridBody.el)) {
        hideStandaloneRowEditor()
      } else {
        // Keep the active row locked while the pointer is inside the standalone row pill itself
        val onStandaloneRowPill =
          rowEditorContainerOpt.exists(el => el.style.display != "none" && el.isVisible && Position.isPosInsideBlock(Block(el), pointerTop, pointerLeft))

        if (! onStandaloneRowPill) {
          val insideGridBody =
            Position.isPosInsideBlock(currentGridBody, pointerTop, pointerLeft) ||
            Position.activeCellEditorCellBlockOpt(pointerTop, pointerLeft).exists(c => currentGridBody.el.contains(c.el))

          if (! insideGridBody) {
            clearRowDndHover()
            hideStandaloneRowEditor()
            SectionGridEditor.updateSectionGridEditorPosition(allowUnshiftInLeftGutter = false)
          } else {
            val effectiveTop =
              Position.activeCellEditorCellBlockOpt(pointerTop, pointerLeft)
                .filter(cellBlock => currentGridBody.el.contains(cellBlock.el))
                .map { cellBlock =>
                  val maxTop = Math.max(cellBlock.top, cellBlock.top + cellBlock.height - 1)
                  Math.min(Math.max(pointerTop, cellBlock.top), maxTop)
                }
                .getOrElse(pointerTop)

            val tracks   = computeRowTracks(currentGridBody.el, currentGridBody.top)
            val stateOpt = findTrackForTop(tracks, effectiveTop).flatMap(buildRowState(currentGridBody.el, _, tracks.size))

            activeRowStateOpt = stateOpt

            stateOpt match {
              case Some(state) =>
                rowEditorContainerOpt.foreach { editor =>
                  val key = (state.gridBodyEl, state.rowIndex0, state.rowTop, currentGridBody.left, state.canDelete, state.canMove)
                  if (! standaloneRowShownKeyOpt.contains(key) || editor.style.display == "none") {
                    syncRowIconsInContainer(editor, Some(state))
                    editor.show()
                    standaloneRowShownKeyOpt = Some(key)

                    // Batch reads for both standalone row editor and section/grid editor before writes
                    val scrollLeft    = Position.scrollLeft
                    val scrollTop     = Position.scrollTop
                    val pageXOffset   = dom.window.pageXOffset
                    val pageYOffset   = dom.window.pageYOffset
                    val rowMeasure    = Position.measureOffset(editor, pageXOffset, pageYOffset)
                    val rowLeft       = currentGridBody.left - rowMeasure.width
                    val rowBlock      = Block(editor, left = rowLeft, top = state.rowTop, width = rowMeasure.width, height = rowMeasure.height)
                    val applySecOpt   =
                      SectionGridEditor.prepareSectionGridEditorPosition(
                        allowUnshiftInLeftGutter   = true,
                        standaloneRowBlockOverride = Some(Some(rowBlock))
                      )
                    rowMeasure.applyOffset(
                      DomSupport.Offset(
                        left = rowLeft      - scrollLeft,
                        top  = state.rowTop - scrollTop
                      )
                    )
                    applySecOpt.foreach(_())
                  }
                }

              case None =>
                hideStandaloneRowEditor()
                SectionGridEditor.updateSectionGridEditorPosition(allowUnshiftInLeftGutter = false)
            }
          }
        }
      }
    }
  }

  // Position row editor after container/cell listeners have updated `currentCellOpt`
  Position.onAfterUnderPointerChange(() => refreshStandaloneRowEditor())

  private[builder] def rowActionForEventTargetOpt(target: dom.EventTarget): Option[RowAction] =
    Option(target)
      .collect { case el: dom.Element => el }
      .flatMap(targetEl => RowAction.values.find(action => targetEl.closestOpt(action.classNameSelector).isDefined))

  // Row insert/delete clicks (works for both standalone `.fb-row-editor` and combined `.fb-control-editor-left`)
  dom.document.addEventListener(
    "click",
    (clickEvent: dom.Event) => {
      rowActionForEventTargetOpt(clickEvent.target).foreach { action =>
        clickEvent.preventDefault()
        clickEvent.stopPropagation()
        activeRowStateOpt
          .filter(_.gridEl.isConnected)
          .foreach { state =>
            val controlId = state.gridEl.id
            val rowPos1   = state.rowIndex0 + 1
            val client    = FormBuilderRpcClient.api

            action match {
              case InsertAbove =>
                clearRowDndHover()
                client.rowInsert(controlId, rowPos1, AboveBelow.Above.entryName)
              case Delete      =>
                if (state.canDelete) {
                  clearRowDndHover()
                  client.rowDelete(controlId, rowPos1)
                }
              case InsertBelow =>
                clearRowDndHover()
                client.rowInsert(controlId, rowPos1, AboveBelow.Below.entryName)
            }
          }
      }
    },
    useCapture = true
  )

  private val RowHoverTriggerSelector =
    s".fb-row-handle, ${InsertAbove.classNameSelector}, ${Delete.classNameSelector}, ${InsertBelow.classNameSelector}"

  private def rowHoverTriggerOpt(target: dom.EventTarget): Option[dom.Element] =
    Option(target).collect { case el: dom.Element => el }.flatMap(_.closestOpt(RowHoverTriggerSelector))

  private def rowHoverModeForTrigger(trigger: dom.Element): RowHoverMode =
    if (trigger.matches(InsertAbove.classNameSelector))
      RowHoverMode.InsertLine(AboveBelow.Above)
    else if (trigger.matches(InsertBelow.classNameSelector))
      RowHoverMode.InsertLine(AboveBelow.Below)
    else if (trigger.matches(Delete.classNameSelector))
      RowHoverMode.HighlightDelete
    else
      RowHoverMode.HighlightMove

  // Highlight target row when hovering `.fb-row-handle` or `.fb-row-delete`, or show insertion bar for insert row actions
  dom.document.addEventListener(
    "mouseover",
    (e: dom.MouseEvent) =>
      if (! isDragging)
        rowHoverTriggerOpt(e.target)
          .filter(trigger => ! rowHoverTriggerOpt(e.relatedTarget).contains(trigger))
          .foreach(trigger => setRowHover(Some(rowHoverModeForTrigger(trigger))))
  )
  dom.document.addEventListener(
    "mouseout",
    (e: dom.MouseEvent) =>
      if (rowHoverTriggerOpt(e.target).exists(trigger => ! rowHoverTriggerOpt(e.relatedTarget).contains(trigger)))
        setRowHover(None)
  )

  // Pointer-based Row Drag-and-Drop
  private object RowDnD {

    case class DragContext(
      gridEl           : html.Element,
      frGridEl         : html.Element,
      gridBodyEl       : html.Element,
      draggedRowIndex0 : Int
    )

    private var currentBands        : IndexedSeq[Cell.RowBand] = IndexedSeq.empty
    private var draggedBandIdx      : Int                      = -1
    private var dropTargets         : List[LinearDropTarget]   = Nil
    private var activeDropTargetOpt : Option[LinearDropTarget] = None
    private var ghostElOpt          : Option[html.Element]     = None
    private var dimmedCells         : List[html.Element]       = Nil

    val controller: PointerDragController[DragContext] =
      new PointerDragController[DragContext](
        overlayAnchorEl     = _.gridEl,
        scrollContainerOpt  = ctx => dom.document.querySelectorOpt(".fb-main").orElse(findVerticalScrollContainerOpt(ctx.gridEl)),
        allowWindowScroll   = _ => true,
        suppressClickOnDrop = true,
        indicatorClasses    = _ => List("fb-canvas-dnd"),
        onStartDrag         = startDrag,
        onDragMove          = updateGhostAndIndicator,
        onScrolled          = recomputeDropTargets,
        onDrop              = performDrop,
        onCleanup           = (_, _) => cleanupVisuals()
      )

    dom.document.addEventListener(
      "pointerdown",
      (event: dom.PointerEvent) => {
        if (event.button == 0 && ! controller.isActiveOrPending && ! ContainerDnD.isDragging && ! ControlDnD.isDragging) {
          for {
            handleEl  <- Option(event.target).collect { case el: dom.Element => el }.flatMap(_.closestOpt(".fb-row-handle")).collect { case el: html.Element => el }
            state     <- resolveDragContextOpt(handleEl)
            if ! FormRunnerUtils.isViewMode(state.gridEl)
          } locally {
            event.preventDefault()
            controller.beginPending(
              event        = event,
              captureElOpt = Some(handleEl),
              state        = state
            )
          }
        }
      }
    )

    private def resolveDragContextOpt(handleEl: html.Element): Option[DragContext] = {
      val fromDatasetOpt =
        for {
          gridId     <- handleEl.dataset.get("orbeonGridId")
          rowIdxStr  <- handleEl.dataset.get("orbeonRowIndex0")
          rowIndex0  <- rowIdxStr.toIntOption
          gridEl     <- dom.document.getElementByIdOpt(gridId)
          frGridEl   <- gridEl.childrenT(".fr-grid").headOption
          gridBodies =  gridBodiesOf(frGridEl)
          gridBodyEl <- handleEl.dataset
                          .get("orbeonGridBodyIndex0")
                          .flatMap(_.toIntOption)
                          .flatMap(gridBodies.lift)
                          .orElse(gridBodies.headOption)
        } yield DragContext(gridEl, frGridEl, gridBodyEl, rowIndex0)

      fromDatasetOpt.orElse {
        activeRowStateOpt
          .filter(s => s.gridEl.isConnected && s.gridBodyEl.isConnected)
          .map(s => DragContext(s.gridEl, s.frGridEl, s.gridBodyEl, s.rowIndex0))
      }
    }

    private def recomputeDropTargets(ctx: DragContext): Unit = {
      val gridModel    = Cell.analyze12ColumnGridAndFillHoles(ctx.gridBodyEl, simplify = false, transpose = false)
      val bands        = Cell.rowBands(gridModel.cells)
      val bandIdx      = bands.indexWhere(_.contains(ctx.draggedRowIndex0))
      val gridBodyRect = ctx.gridBodyEl.getBoundingClientRect()
      val tracks       = computeRowTracks(ctx.gridBodyEl, gridBodyRect.top + ctx.gridBodyEl.clientTop)

      currentBands   = bands
      draggedBandIdx = bandIdx

      if (bands.size < 2 || bandIdx < 0 || tracks.size < gridModel.cells.size) {
        dropTargets = Nil
      } else {
        val bandBounds =
          bands.map(b => (tracks(b.startRow0).top, tracks(b.endRow0).bottom))

        dropTargets =
          computeLinearDropTargetsFromRects(
            containerLeft      = gridBodyRect.left + ctx.gridBodyEl.clientLeft,
            containerWidth     = ctx.gridBodyEl.clientWidth,
            itemTopsAndBottoms = bandBounds,
            movableIndices     = bands.indices,
            draggedIndex       = bandIdx
          )
      }
    }

    private def rowGhostLabel(gridBodyEl: html.Element, band: Cell.RowBand): String = {
      val cells = rowCellsInBand(gridBodyEl, band)
      val names =
        cells.flatMap { cellEl =>
          cellEl.childrenT.collectFirst {
            case el if el.hasAttribute("id") && ControlOps.controlNameFromControlOrLabelIdOpt(el.id).isDefined =>
              el.querySelectorOpt(".xforms-label")
                .map(_.textContent.trimAllToEmpty)
                .filter(_.nonEmpty)
                .orElse(
                  if (ControlEditor.isSeparateLabelElem(el))
                    el.textContent.trimAllToOpt
                  else
                    None
                )
                .orElse(ControlOps.controlNameFromControlOrLabelIdOpt(el.id))
                .getOrElse("")
          }.filter(_.nonEmpty)
        }

      val prefix =
        if (band.startRow0 == band.endRow0)
          s"#${band.startRow0 + 1}"
        else
          s"#${band.startRow0 + 1}–${band.endRow0 + 1}"

      if (names.isEmpty)
        prefix
      else {
        val shown  = names.take(2).mkString(", ")
        val suffix = if (names.size > 2) s" +${names.size - 2}" else ""
        s"$prefix · $shown$suffix"
      }
    }

    private def startDrag(ctx: DragContext): Boolean = {
      recomputeDropTargets(ctx)
      if (! dropTargets.exists(! _.isOriginalPosition) || ! currentBands.indices.contains(draggedBandIdx)) {
        dropTargets    = Nil
        currentBands   = IndexedSeq.empty
        draggedBandIdx = -1
        false
      } else {
        clearRowDndHover()
        ControlEditor.mask()
        RowEditor.mask()
        SectionGridEditor.sectionGridEditorContainerOpt.foreach(_.hide())
        SectionGridEditor.gridMoveHandleContainerOpt.foreach(_.hide())
        QuickInsert.hideCellButton()

        val draggedBand = currentBands(draggedBandIdx)
        ctx.frGridEl.classList.add("fb-row-dnd-dragging")
        dimmedCells = rowCellsInBand(ctx.gridBodyEl, draggedBand)
        dimmedCells.foreach(_.classList.add(SourceClass))

        ghostElOpt = Some(
          createPillGhost(
            hostEl       = overlayHostEl(ctx.gridEl),
            iconClass    = "fa-grip-vertical",
            labelText    = rowGhostLabel(ctx.gridBodyEl, draggedBand),
            extraClasses = List("fb-canvas-dnd")
          )
        )
        true
      }
    }

    private def updateGhostAndIndicator(ctx: DragContext, clientX: Double, clientY: Double): Option[IndicatorLine] = {
      ghostElOpt.foreach(updatePillGhost(_, clientX, clientY))
      activeDropTargetOpt = dropTargets.minByOption(t => Math.abs(clientY - t.boundaryY))
      activeDropTargetOpt.map(_.toIndicatorLine)
    }

    private def performDrop(ctx: DragContext): Unit =
      for {
        target        <- activeDropTargetOpt
        targetBandIdx <- target.targetIndexOpt
        if currentBands.indices.contains(draggedBandIdx) &&
           currentBands.indices.contains(targetBandIdx)  &&
           targetBandIdx != draggedBandIdx
      } locally {
        FormBuilderRpcClient.api.rowMove(
          ctx.gridEl.id,
          currentBands(draggedBandIdx).startRow0,
          currentBands(targetBandIdx).startRow0
        )
      }

    private def cleanupVisuals(): Unit = {
      dom.document.querySelectorAllT(".fr-grid.fb-row-dnd-dragging").foreach(_.classList.remove("fb-row-dnd-dragging"))
      dimmedCells.foreach(_.classList.remove(SourceClass))
      dimmedCells = Nil
      ghostElOpt.foreach(_.remove())
      ghostElOpt = None
      currentBands = IndexedSeq.empty
      draggedBandIdx = -1
      dropTargets = Nil
      activeDropTargetOpt = None
      RowEditor.unmask()
      ControlEditor.unmask()
      Position.notifyOffsetMayHaveChanged()
    }
  }
}
