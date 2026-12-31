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

import org.orbeon.builder.HtmlElementCell.*
import org.orbeon.builder.rpc.FormBuilderRpcClient
import org.orbeon.datatypes.Direction
import org.orbeon.oxf.fr.{Cell, ControlOps}
import org.scalajs.dom.html
import org.orbeon.fr.FormRunnerUtils
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.{AjaxClient, XFormsUI}
import org.scalajs.dom
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*


object ControlEditor {

  private val SplitMergeCssClassDirectionOps = List(
    "fb-x-merge" -> Direction.Right -> ((cellId: String) => FormBuilderRpcClient.api.mergeRight(cellId)),
    "fb-x-split" -> Direction.Left  -> ((cellId: String) => FormBuilderRpcClient.api.splitX    (cellId)),
    "fb-y-merge" -> Direction.Down  -> ((cellId: String) => FormBuilderRpcClient.api.mergeDown (cellId)),
    "fb-y-split" -> Direction.Up    -> ((cellId: String) => FormBuilderRpcClient.api.splitY    (cellId))
  )

  private val ControlActionNames             = List("delete", "edit-details", "edit-items", "label-left", "label-top")
  private val CellBadgeTargets               = List(
    ("fb-badge-required",    0, Some("required")),
    ("fb-badge-validations", 1, None),
    ("fb-badge-calculate",   2, Some("calculate")),
    ("fb-badge-default",     2, Some("default")),
    ("fb-badge-visibility",  2, Some("relevant")),
    ("fb-badge-readonly",    2, Some("readonly"))
  )
  private var currentCellOpt : Option[Block] = None

  private val controlEditorLeft : () => Option[html.Element] = memoizeIfFoundOpt(".fb-control-editor-left")
  private val controlEditorRight: () => Option[html.Element] = memoizeIfFoundOpt(".fb-control-editor-right")
  private val controlEditorTop  : () => Option[html.Element] = memoizeIfFoundOpt(".fb-control-editor-top")

  private def controlEditors: List[html.Element] = List(controlEditorLeft(), controlEditorRight(), controlEditorTop()).flatten

  def isSeparateLabelElem(elem: html.Element): Boolean =
    elem.hasClass("xforms-label") &&
      ! elem.hasClass("xforms-control") &&
      ! elem.hasClass("xbl-component")  &&
      elem.hasAttribute("id")           &&
      ControlOps.controlNameFromSeparateLabelIdOpt(elem.id).isDefined

  def isCellEmptyOfControlOrLabel(cellEl: html.Element): Boolean =
    cellEl.childrenT.forall(elem =>
      controlEditors.contains(elem)          ||
      elem.hasClass("gu-transit")            ||
      elem.hasClass("gu-mirror")             ||
      elem.hasClass("fb-control-cell-badges")
    )

  def gridHasSeparateLabelFor(gridEl: html.Element, controlName: String): Boolean =
    BlockCache.separateLabelControlNames(gridEl).contains(controlName)

  def canCellMoveLabelLeft(cellEl: html.Element): Boolean = {
    val controlElemOpt =
      cellEl.childrenT.find(elem =>
        ! controlEditors.contains(elem)          &&
        ! elem.hasClass("gu-transit")            &&
        ! elem.hasClass("fb-control-cell-badges") &&
        elem.hasAttribute("id")                  &&
        ControlOps.controlNameFromIdOpt(elem.id).isDefined
      )

    controlElemOpt.exists { controlEl =>
      val controlName = ControlOps.controlNameFromIdOpt(controlEl.id).get
      canControlMoveLabelLeft(cellEl, controlEl, controlName)
    }
  }

  private def canControlMoveLabelLeft(cellEl: html.Element, controlEl: html.Element, controlName: String): Boolean =
    cellEl.closestOpt(".fr-grid").exists { gridEl =>
      ! gridEl.hasClass("fr-repeat-single-row")                         &&
      ! isSeparateLabelElem(controlEl)                                  &&
      ! gridHasSeparateLabelFor(gridEl, controlName)                    &&
      ! controlEl.hasClass("xforms-trigger")                            &&
      ! controlEl.hasClass("xbl-fr-hyperlink")                          &&
      controlEl.querySelectorOpt(".xforms-label, label.checkbox").isDefined &&
      (
        HtmlElementCellOps.w(cellEl).getOrElse(1) >= 2 || {
          cellEl.closestOpt(".fr-grid-body").exists { gridBodyEl =>
            val gridModel = BlockCache.gridModel(gridBodyEl)
            Cell.findOriginCell(gridModel, cellEl).exists { originCell =>
              val neighbors = Cell.nonOverflowingNeighbors(gridModel, originCell, Direction.Left)
              neighbors.size == 1 && {
                val leftCell = neighbors.head
                leftCell.y == originCell.y &&
                leftCell.h == originCell.h &&
                leftCell.u.exists(isCellEmptyOfControlOrLabel)
              }
            }
          }
        }
      )
    }

  private var masked                         : Boolean                       = false
  private var pendingRestoreAfterFullUpdateOpt: Option[(String, html.Element)] = None

  // Show/hide editor (avoid hiding & repositioning grid editors on direct cell-to-cell transitions)
  Position.currentContainerTransition(
    containerCache = BlockCache.cellCache,
    onTransition   = {
      case (_, Some(cell)) =>
        currentCellOpt = Some(cell)
        if (! masked)
          showEditors(cell)
      case (Some(_), None) =>
        currentCellOpt = None
        hideEditors()
      case (None, None) =>
    }
  )

  AjaxClient.ajaxResponseReceived.add { _ =>
    if (masked) {
      pendingRestoreAfterFullUpdateOpt = None
    } else {
      val top  = Position.pointerPos.top  + Position.scrollTop
      val left = Position.pointerPos.left + Position.scrollLeft
      pendingRestoreAfterFullUpdateOpt =
        Position.activeCellEditorUnderPointerOpt(top, left).flatMap { editorEl =>
          Position.activeCellEditorCellBlockOpt(top, left)
            .map(_.el.id)
            .filter(_.nonEmpty)
            .map((_, editorEl))
        }
    }
  }

  AjaxClient.ajaxResponseProcessed.add(_ => pendingRestoreAfterFullUpdateOpt = None)

  BlockCache.onAfterCacheUpdated(() => restoreEditorsAfterFullUpdate())

  private def restoreEditorsAfterFullUpdate(): Unit =
    if (! masked)
      pendingRestoreAfterFullUpdateOpt.foreach { case (cellId, editorEl) =>
        if (! editorEl.isConnected || currentCellOpt.exists(! _.el.isConnected)) {
          pendingRestoreAfterFullUpdateOpt = None
          val dialogVisible = dom.document.querySelectorAll("dialog[open]").length > 0
          if (! dialogVisible && ! ContainerDnD.isDragging && ! RowEditor.isDragging && ! ControlDnD.isDragging)
            BlockCache.cellCache.elems
              .find(_.el.id == cellId)
              .foreach { newCell =>
                currentCellOpt = Some(newCell)
                showEditors(newCell)
              }
        }
      }

  def mask(): Unit =
    if (! masked) {
      masked = true
      hideEditors()
    }

  def unmask(): Unit =
    if (masked) {
      masked = false
      currentCellOpt.foreach(showEditors)
    }

  def refreshEditors(): Unit =
    if (! masked)
      currentCellOpt.foreach(showEditors)

  private def showEditors(cell: Block): Unit = {

    def ensureParent(parent: html.Element, child: html.Element): Unit =
      if (child.parentElement ne parent)
        parent.append(child)

    def hideIfVisible(el: html.Element): Unit =
      if (el.style.display != "none")
        el.hide()

    val controlElemWithNames: collection.Seq[(html.Element, String, Boolean)] =
      for {
        elem <- cell.el.childrenT
        if ! controlEditors.contains(elem)
        if ! elem.hasClass("gu-transit")
        if ! elem.hasClass("fb-control-cell-badges")
        if elem.hasAttribute("id")
        isSepLabel = isSeparateLabelElem(elem)
        name <-
          if (isSepLabel)
            ControlOps.controlNameFromSeparateLabelIdOpt(elem.id)
          else
            ControlOps.controlNameFromIdOpt(elem.id)
      } yield
        (elem, name, isSepLabel)

    val firstControlElemWithNameOpt = controlElemWithNames.headOption
    val isViewMode                  = FormRunnerUtils.isViewMode(cell.el)

    // Phase 1: Pure DOM writes (re-parent, update icons/classes/text, show/hide) with zero layout reads
    var shownRightOpt         : Option[html.Element]                   = None
    var shownTopOpt           : Option[html.Element]                   = None
    var shownLeftWithTopOpt   : Option[(html.Element, Double)]         = None
    var shownStandaloneRowOpt : Option[(html.Element, Double, Double)] = None

    // Control/right and top editors are only shown when the cell isn't empty
    if (firstControlElemWithNameOpt.isEmpty) {
      controlEditorRight().foreach(hideIfVisible)
      controlEditorTop().foreach(hideIfVisible)
    }

    firstControlElemWithNameOpt.foreach { case (controlEl, controlName, isSepLabel) =>

      controlEditorRight().foreach { rightEditor =>
        // Right editor: must be appended inside `controlEl` so Dragula sees `.fb-control-handle` as a descendant of `controlEl`
        ensureParent(controlEl, rightEditor)

        val gridElOpt        = cell.el.closestOpt(".fr-grid")
        val hasSeparateLabel = ! isSepLabel && gridElOpt.exists(gridHasSeparateLabelFor(_, controlName))
        val canMoveLeft      = ! isSepLabel && ! isViewMode && canControlMoveLabelLeft(cell.el, controlEl, controlName)
        val canMoveTop       = ! isViewMode && (isSepLabel || hasSeparateLabel)

        // Show/hide itemset icon
        rightEditor
          .querySelectorOpt(".fb-control-edit-items")
          .foreach(_.toggleClass("xforms-disabled", isSepLabel || ! controlEl.hasClass("fb-itemset")))

        // Show/hide label placement icons
        rightEditor
          .querySelectorOpt(".fb-control-label-left")
          .foreach(_.toggleClass("xforms-disabled", ! canMoveLeft))

        rightEditor
          .querySelectorOpt(".fb-control-label-top")
          .foreach(_.toggleClass("xforms-disabled", ! canMoveTop))

        // Hide destructive delete icon on a separate label cell (`.fb-control-label-top` moves it back to top)
        rightEditor
          .querySelectorOpt(".fb-control-delete")
          .foreach(el => if (isViewMode || isSepLabel) el.hide() else el.show())

        rightEditor
          .querySelectorOpt(".fb-control-handle")
          .foreach(el => if (isViewMode) el.hide() else el.show())

        rightEditor.show()
        shownRightOpt = Some(rightEditor)
      }

      controlEditorTop().foreach { topEditor =>
        // Top editor: append to `cell.el` when `isSepLabel` so badge text never pollutes `<label>`'s `innerText`/`innerHTML`
        ensureParent(if (isSepLabel) cell.el else controlEl, topEditor)
        topEditor.toggleClass("fb-is-separate-label", isSepLabel)

        val badgeText =
          if (isSepLabel) {
            val suffix =
              topEditor
                .querySelectorOpt(".fb-separate-label-suffix")
                .flatMap(XFormsUI.getCurrentValue(_).toOption)
                .filter(_.nonEmpty)
                .getOrElse("label")
            s"$controlName ($suffix)"
          } else
            controlName

        topEditor.childrenT.headOption.foreach { labelEl =>
          if (labelEl.textContent != badgeText)
            labelEl.textContent = badgeText
        }
        topEditor.show()
        shownTopOpt = Some(topEditor)
      }
    }

    // Cell/left editor
    if (isViewMode) {
      controlEditorLeft().foreach(hideIfVisible)
    } else {
      controlEditorLeft().foreach { leftEditor =>
        val leftHost =
          firstControlElemWithNameOpt match {
            case Some((el, _, false)) => el
            case _                    => cell.el
          }
        ensureParent(leftHost, leftEditor)

        // Show only applicable split/merge icons (using cached grid model)
        val gridBodyEl        = HtmlElementCellOps.gridForCell(cell.el)
        val allowedDirections = Cell.canChangeSize(BlockCache.gridModel(gridBodyEl), cell.el)
        for (((cssClass, direction), _) <- SplitMergeCssClassDirectionOps) {
          val enabled = allowedDirections.contains(direction)
          leftEditor.querySelectorOpt(s".$cssClass").foreach { icon =>
            icon.toggleClass("disabled", ! enabled)
            icon.style.display = if (enabled) "" else "none"
          }
        }

        // Update horizontal and vertical alignment button states
        updateHorizontalAlignButton(cell.el)
        updateVerticalAlignButton(cell.el)

        val isLeftmostCell = HtmlElementCellOps.x(cell.el).getOrElse(1) == 1
        val leftTop =
          if (isLeftmostCell)
            RowEditor.prepareCombinedRowIconsForCell(cell, leftEditor).getOrElse(cell.top)
          else {
            RowEditor.clearCombinedRowIcons(leftEditor)
            shownStandaloneRowOpt = RowEditor.prepareStandaloneRowEditorForCell()
            cell.top
          }

        leftEditor.show()
        shownLeftWithTopOpt = Some((leftEditor, leftTop))
      }
    }

    // Phases 2 & 3: Single batched layout measurement pass, then pure style writes
    Position.batchMeasureWrite { () =>
      val scrollLeft  = Position.scrollLeft
      val scrollTop   = Position.scrollTop
      val pageXOffset = dom.window.pageXOffset
      val pageYOffset = dom.window.pageYOffset

      val rightMeasureOpt = shownRightOpt.map(Position.measureOffset(_, pageXOffset, pageYOffset))
      val topMeasureOpt   = shownTopOpt.map(Position.measureOffset(_, pageXOffset, pageYOffset))
      val leftMeasureOpt  = shownLeftWithTopOpt.map { case (el, leftTop) =>
        (Position.measureOffset(el, pageXOffset, pageYOffset), leftTop)
      }
      val rowMeasureOpt   = shownStandaloneRowOpt.map { case (el, gridBodyLeft, rowTop) =>
        (Position.measureOffset(el, pageXOffset, pageYOffset), gridBodyLeft, rowTop)
      }

      val rightBlockOpt = rightMeasureOpt.map { m =>
        Block(m.elem, left = cell.left + cell.width, top = cell.top, width = m.width, height = m.height)
      }
      val leftBlockOpt = leftMeasureOpt.map { case (m, leftTop) =>
        Block(m.elem, left = cell.left - m.width, top = leftTop, width = m.width, height = m.height)
      }
      val rowBlockOpt = rowMeasureOpt.map { case (m, gridBodyLeft, rowTop) =>
        Block(m.elem, left = gridBodyLeft - m.width, top = rowTop, width = m.width, height = m.height)
      }

      val applyGridMoveHandleOpt =
        SectionGridEditor.prepareGridMoveHandlePosition(
          allowUnshiftInRightGutter = true,
          rightEditorBlockOverride  = Some(rightBlockOpt)
        )
      val applySectionGridEditorOpt =
        SectionGridEditor.prepareSectionGridEditorPosition(
          allowUnshiftInLeftGutter   = true,
          leftEditorBlockOverride    = Some(leftBlockOpt),
          standaloneRowBlockOverride = Some(rowBlockOpt)
        )

      () => {
        rightMeasureOpt.foreach { m =>
          m.applyOffset(DomSupport.Offset(
            left = cell.left - scrollLeft + cell.width,
            top  = cell.top  - scrollTop
          ))
        }
        topMeasureOpt.foreach { m =>
          m.applyOffset(DomSupport.Offset(
            left = cell.left - scrollLeft,
            top  = cell.top  - scrollTop - m.contentHeight
          ))
        }
        leftMeasureOpt.foreach { case (m, leftTop) =>
          m.applyOffset(DomSupport.Offset(
            left = cell.left - scrollLeft - m.width,
            top  = leftTop   - scrollTop
          ))
        }
        rowMeasureOpt.foreach { case (m, gridBodyLeft, rowTop) =>
          m.applyOffset(DomSupport.Offset(
            left = gridBodyLeft - scrollLeft - m.width,
            top  = rowTop       - scrollTop
          ))
        }
        applyGridMoveHandleOpt.foreach(_())
        applySectionGridEditorOpt.foreach(_())
      }
    }
  }

  private def canCellHorizontalAlign(cellEl: html.Element): Boolean =
    cellEl.hasClass("fb-can-halign")

  private def canCellHorizontalAlignFull(cellEl: html.Element): Boolean =
    cellEl.hasClass("fb-can-halign-full")

  private def defaultCellHorizontalAlign(cellEl: html.Element): String =
    if (cellEl.hasClass("fb-halign-default-left")) "left" else "full"

  private def cellHorizontalAlign(cellEl: html.Element): String =
    if (cellEl.hasClass("fr-horizontal-align-left"))
      "left"
    else if (cellEl.hasClass("fr-horizontal-align-center"))
      "center"
    else if (cellEl.hasClass("fr-horizontal-align-right"))
      "right"
    else if (cellEl.hasClass("fr-horizontal-align-full"))
      "full"
    else
      defaultCellHorizontalAlign(cellEl)

  private def nextHorizontalAlign(current: String, supportsFull: Boolean): String =
    current match {
      case "left"   => "center"
      case "center" => "right"
      case "right"  => if (supportsFull) "full" else "left"
      case _        => "left"
    }

  private def updateHorizontalAlignButton(cellEl: html.Element): Unit =
    controlEditorLeft().foreach { leftEditor =>
      leftEditor.querySelectorOpt(".fb-cell-halign").foreach { btn =>
        val enabled      = canCellHorizontalAlign(cellEl)
        val defaultAlign = defaultCellHorizontalAlign(cellEl)
        val align        = if (enabled) cellHorizontalAlign(cellEl) else "full"
        val labelKey     = if (enabled) align else "disabled"

        btn.setAttribute("data-halign", align)
        btn.toggleClass("disabled", ! enabled)
        btn.setAttribute("aria-disabled", (! enabled).toString)
        btn.toggleClass("active", enabled && align != defaultAlign)
        leftEditor
          .querySelectorOpt(s".fb-cell-halign-label-$labelKey")
          .flatMap(XFormsUI.getCurrentValue(_).toOption)
          .filter(_.nonEmpty)
          .foreach(btn.title = _)
      }
    }

  private def cellVerticalAlign(cellEl: html.Element): String =
    if (cellEl.hasClass("fr-vertical-align-middle"))
      "middle"
    else if (cellEl.hasClass("fr-vertical-align-bottom"))
      "bottom"
    else
      "top"

  private def nextVerticalAlign(current: String): String =
    current match {
      case "top"    => "middle"
      case "middle" => "bottom"
      case _        => "top"
    }

  private def updateVerticalAlignButton(cellEl: html.Element): Unit =
    controlEditorLeft().foreach { leftEditor =>
      leftEditor.querySelectorOpt(".fb-cell-valign").foreach { btn =>
        val align = cellVerticalAlign(cellEl)
        btn.setAttribute("data-valign", align)
        btn.toggleClass("active", align != "top")
        leftEditor
          .querySelectorOpt(s".fb-cell-valign-label-$align")
          .flatMap(XFormsUI.getCurrentValue(_).toOption)
          .filter(_.nonEmpty)
          .foreach(btn.title = _)
      }
    }

  private def hideEditors(): Unit = {
    val pointerTop  = Position.pointerPos.top  + Position.scrollTop
    val pointerLeft = Position.pointerPos.left + Position.scrollLeft
    if (RowEditor.activeStandaloneRowEditorGridBodyOpt(pointerTop, pointerLeft).isEmpty)
      RowEditor.clearRowDndHover()
    controlEditorLeft().foreach(el => if (el.style.display != "none") el.hide())
    controlEditorRight().foreach(el => if (el.style.display != "none") el.hide())
    controlEditorTop().foreach(el => if (el.style.display != "none") el.hide())
    val applyGridMoveHandleOpt    = SectionGridEditor.prepareGridMoveHandlePosition(allowUnshiftInRightGutter = false)
    val applySectionGridEditorOpt = SectionGridEditor.prepareSectionGridEditorPosition(allowUnshiftInLeftGutter = false)
    applyGridMoveHandleOpt.foreach(_())
    applySectionGridEditorOpt.foreach(_())
  }

  private[builder] def isLeftmostCurrentCell: Boolean =
    ! masked && currentCellOpt.exists(c => HtmlElementCellOps.x(c.el).getOrElse(1) == 1)

  private[builder] def currentCellBlockOpt: Option[Block] =
    if (masked) None else currentCellOpt

  private[builder] def isPointerInsideLeftEditor(top: Double, left: Double): Boolean =
    controlEditorLeft().exists { editor =>
      editor.isConnected && editor.style.display != "none" && editor.isVisible && Position.isPosInsideBlock(Block(editor), top, left)
    }

  private[builder] def leftEditorBlockInGridOpt(sectionGridEl: html.Element): Option[Block] =
    controlEditorLeft()
      .filter(editor => editor.isConnected && editor.style.display != "none" && editor.isVisible && sectionGridEl.contains(editor))
      .map(Block(_))

  private[builder] def rightEditorRightEdgeAtGridTopOpt(
    gridContainerEl : html.Element,
    handleHeight    : Double
  ): Option[Double] =
    controlEditorRight()
      .filter(editor => editor.isConnected && editor.style.display != "none" && editor.isVisible && gridContainerEl.contains(editor))
      .flatMap { editor =>
        val editorBlock = Block(editor)
        val gridOffset  = Position.adjustedOffset(gridContainerEl)
        if (editorBlock.top < gridOffset.top + handleHeight)
          Some(editorBlock.left + editorBlock.width)
        else
          None
      }

  def detachRightEditorIfInside(elem: html.Element): Unit =
    controlEditorRight().filter(elem.contains).foreach { rightEditor =>
      rightEditor.hide()
      elem.parentElementOpt.foreach(_.append(rightEditor))
    }

  private def findControlElemInCell(cellEl: html.Element): Option[html.Element] =
    cellEl.childrenT.find(elem =>
      ! controlEditors.contains(elem)          &&
      ! elem.hasClass("gu-transit")            &&
      ! elem.hasClass("gu-mirror")             &&
      ! elem.hasClass("fb-control-cell-badges") &&
      elem.hasAttribute("id")
    )

  // Control actions
  ControlActionNames.foreach { actionName =>
    val actionEl = controlEditorRight().flatMap(_.querySelectorOpt(s".fb-control-$actionName"))
    actionEl.foreach(_.addEventListener("click", (event: dom.Event) => {
      event.preventDefault()
      event.stopPropagation()
      currentCellOpt.foreach { currentCell =>
        findControlElemInCell(currentCell.el).foreach { targetElem =>
          val controlId = targetElem.id

          actionName match {
            case "delete"       => FormBuilderRpcClient.api.controlDelete       (controlId = controlId)
            case "edit-details" => FormBuilderRpcClient.api.controlEditDetails  (controlId = controlId, initialTabOpt = None, focusFormulaOpt = None)
            case "edit-items"   => FormBuilderRpcClient.api.controlEditItems    (controlId = controlId)
            case "label-left"   => FormBuilderRpcClient.api.controlMoveLabelLeft(controlId = controlId)
            case "label-top"    => FormBuilderRpcClient.api.controlMoveLabelTop (controlId = controlId)
          }
        }
      }
    }))
  }

  dom.document.addEventListener("click", (event: dom.Event) => {
    event.targetT
      .closestOpt(".fb-control-cell-badge")
      .foreach { badgeEl =>
        for {
          cellEl               <- badgeEl.closestOpt(".fr-grid-td")
          controlEl            <- findControlElemInCell(cellEl)
          (_, tab, formulaOpt) <- CellBadgeTargets.find { case (cssClass, _, _) => badgeEl.hasClass(cssClass) }
        } {
          event.preventDefault()
          event.stopPropagation()
          FormBuilderRpcClient.api.controlEditDetails(
            controlId       = controlEl.id,
            initialTabOpt   = Some(tab),
            focusFormulaOpt = formulaOpt
          )
        }
      }
  }, useCapture = true)

  // Expand/shrink actions
  for (((cssClass, _), ops) <- SplitMergeCssClassDirectionOps) {
    val iconElOpt = controlEditorLeft().flatMap(_.querySelectorOpt(s".$cssClass"))
    iconElOpt.foreach { iconEl =>
      iconEl.addEventListener("click", (_: dom.Event) => {
        if (! iconEl.hasClass("disabled"))
          currentCellOpt.foreach { currentCell =>
            ops(currentCell.el.id)
          }
      }
      )
    }
  }

  // Cell horizontal alignment action
  controlEditorLeft().flatMap(_.querySelectorOpt(".fb-cell-halign")).foreach { btnEl =>
    btnEl.addEventListener("click", (event: dom.Event) => {
      event.preventDefault()
      event.stopPropagation()
      if (! btnEl.hasClass("disabled"))
        currentCellOpt.foreach { currentCell =>
          val supportsFull = canCellHorizontalAlignFull(currentCell.el)
          val next         = nextHorizontalAlign(cellHorizontalAlign(currentCell.el), supportsFull)
          FormBuilderRpcClient.api.cellSetHorizontalAlign(currentCell.el.id, next).foreach { _ =>
            currentCellOpt.foreach(c => updateHorizontalAlignButton(c.el))
          }
        }
    })
  }

  // Cell vertical alignment action
  controlEditorLeft().flatMap(_.querySelectorOpt(".fb-cell-valign")).foreach { btnEl =>
    btnEl.addEventListener("click", (event: dom.Event) => {
      event.preventDefault()
      event.stopPropagation()
      currentCellOpt.foreach { currentCell =>
        val next = nextVerticalAlign(cellVerticalAlign(currentCell.el))
        FormBuilderRpcClient.api.cellSetVerticalAlign(currentCell.el.id, next).foreach { _ =>
          currentCellOpt.foreach(c => updateVerticalAlignButton(c.el))
        }
      }
    })
  }

  // Keep a reference when found, as elements can be removed from the DOM, for instance by full updates
  private def memoizeIfFoundOpt(selector: String): () => Option[html.Element] = {
    var memoOpt: Option[html.Element] = None
    () =>
      memoOpt match {
        case some @ Some(memo) if memo.isConnected => some
        case existingOpt =>
          dom.document.querySelectorOpt(selector) match {
            case found @ Some(_) =>
              memoOpt = found
              found
            case None =>
              existingOpt
          }
      }
  }
}
