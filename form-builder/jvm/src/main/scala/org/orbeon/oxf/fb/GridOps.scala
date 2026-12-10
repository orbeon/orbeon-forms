/**
 * Copyright (C) 2011 Orbeon, Inc.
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
package org.orbeon.oxf.fb

import org.orbeon.datatypes.Orientation.Horizontal
import org.orbeon.datatypes.{AboveBelow, Direction}
import org.orbeon.oxf.fb.UndoAction.*
import org.orbeon.oxf.fr.Cell.{findOriginCell, nonOverflowingNeighbors}
import org.orbeon.oxf.fr.FormRunner.*
import org.orbeon.oxf.fr.NodeInfoCell.*
import org.orbeon.oxf.fr.{Cell, FormRunner, FormRunnerDocContext, GridModel}
import org.orbeon.oxf.util.CollectionUtils.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.NodeInfoFactory.attributeInfo
import org.orbeon.oxf.xforms.action.XFormsAPI.*
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*

import scala.util.Try


/*
 * Form Builder: operations on grids.
 */
object GridOps {
  case class HorizontalAlignCapability(
    supportsAlign: Boolean,
    supportsFull : Boolean,
    defaultAlign : String
  ) {
    def capabilityName: String =
      if (! supportsAlign) "none"
      else if (supportsFull) "flexible"
      else "natural"

    def isAllowed(value: String): Boolean =
      supportsAlign && (
        value == "left"   ||
        value == "center" ||
        value == "right"  ||
        (supportsFull && value == "full")
      )
  }
}

trait GridOps extends ContainerOps {

  import GridOps.HorizontalAlignCapability

  val AllowedVerticalAlignValues  : Set[String] = Set("top", "middle", "bottom")
  val AllowedHorizontalAlignValues: Set[String] = Set("left", "center", "right", "full")

  def cellVerticalAlign(cellElem: NodeInfo): Option[String] =
    cellElem.attValueOpt("vertical-align").flatMap(_.trimAllToOpt).filter(_ != "top").filter(AllowedVerticalAlignValues)

  def setCellVerticalAlign(
    cellElem        : NodeInfo,
    verticalAlignOpt: Option[String]
  )(implicit
    ctx             : FormBuilderDocContext
  ): Option[UndoAction] = {
    val normalizedOpt =
      verticalAlignOpt.flatMap(_.trimAllToOpt).filter(_ != "top").filter(AllowedVerticalAlignValues)
    val previousOpt = cellVerticalAlign(cellElem)

    if (normalizedOpt == previousOpt) {
      None
    } else {
      normalizedOpt match {
        case Some(v) =>
          insert(into = cellElem, origin = attributeInfo("vertical-align", v))
        case None =>
          delete(cellElem /@ "vertical-align")
      }
      Some(CellVerticalAlign(cellElem.id, previousOpt))
    }
  }

  def cellHorizontalAlignCapability(cellElem: NodeInfo)(implicit ctx: FormBuilderDocContext): HorizontalAlignCapability =
    cellElem.firstChildOpt(*) match {
      case None =>
        HorizontalAlignCapability(supportsAlign = false, supportsFull = false, defaultAlign = "full")
      case Some(childElem) if FormRunner.isSeparateLhhaElem(childElem) =>
        HorizontalAlignCapability(supportsAlign = true, supportsFull = false, defaultAlign = "left")
      case Some(childElem) =>
        FormBuilder.horizontalAlignCapabilityFromBinding(FormBuilder.bindingForControlElementWithDatatype(childElem))
    }

  def cellHorizontalAlign(cellElem: NodeInfo): Option[String] =
    cellElem.attValueOpt("horizontal-align").flatMap(_.trimAllToOpt).filter(AllowedHorizontalAlignValues)

  def effectiveCellHorizontalAlign(cellElem: NodeInfo)(implicit ctx: FormBuilderDocContext): String = {
    val cap = cellHorizontalAlignCapability(cellElem)
    cellHorizontalAlign(cellElem).filter(cap.isAllowed).getOrElse(cap.defaultAlign)
  }

  def setCellHorizontalAlign(
    cellElem          : NodeInfo,
    horizontalAlignOpt: Option[String]
  )(implicit
    ctx               : FormBuilderDocContext
  ): Option[UndoAction] = {
    val cap = cellHorizontalAlignCapability(cellElem)
    val normalizedOpt =
      horizontalAlignOpt
        .flatMap(_.trimAllToOpt)
        .filter(cap.isAllowed)
        .filter(_ != cap.defaultAlign)
    val previousOpt = cellHorizontalAlign(cellElem)

    if (normalizedOpt == previousOpt) {
      None
    } else {
      normalizedOpt match {
        case Some(v) =>
          insert(into = cellElem, origin = attributeInfo("horizontal-align", v))
        case None =>
          delete(cellElem /@ "horizontal-align")
      }
      Some(CellHorizontalAlign(cellElem.id, previousOpt))
    }
  }

  def normalizeCellHorizontalAlign(cellElem: NodeInfo)(implicit ctx: FormBuilderDocContext): Unit =
    setCellHorizontalAlign(cellElem, cellHorizontalAlign(cellElem))

  def canDeleteGrid(gridElem: NodeInfo): Boolean =
    canDeleteContainer(gridElem)

  def annotateGridsAndCells(bodyElem: NodeInfo)(implicit ctx: FormBuilderDocContext): Unit = {

    val grids = bodyElem descendantOrSelf GridTest

    addMissingCellIds(grids)
    addMissingGridIds(grids)
  }

  def addMissingGridIds(bodyElem: NodeInfo)(implicit ctx: FormBuilderDocContext): Unit =
    addMissingGridIds(bodyElem descendantOrSelf GridTest)

  private def addMissingCellIds(grids: collection.Seq[NodeInfo])(implicit ctx: FormBuilderDocContext): Unit = {

    val toAnnotate = grids descendant CellTest filterNot (_.hasId)
    val ids        = nextTmpIds(count = toAnnotate.size).iterator

    toAnnotate foreach (ensureAttribute(_, "id", ids.next()))
  }

  private def addMissingGridIds(grids: collection.Seq[NodeInfo])(implicit ctx: FormBuilderDocContext): Unit = {

    val toAnnotate = grids filterNot (_.hasId)
    val ids        = nextIds("grid", toAnnotate.size).iterator

    toAnnotate foreach (ensureAttribute(_, "id", ids.next()))
  }

  // Get the first enclosing repeated grid or legacy repeat
  def getContainingGrid(descendantOrSelf: NodeInfo, includeSelf: Boolean = false): NodeInfo =
    findAncestorContainersLeafToRoot(descendantOrSelf, includeSelf) filter IsGrid head

  def rowInsertBelow(gridElem: NodeInfo, rowPos: Int)(implicit ctx: FormBuilderDocContext): (NodeInfo, Option[UndoAction]) =
    withDebugGridOperation("insert row below") {

      val allCells       = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false).cells
      val adjustedRowPos = rowPos % allCells.size // modulo as index sent by client can be in repeated grid

      // Increment height of origin cells that don't end at the current row
      collectDistinctOriginCellsSpanningAfter(allCells, adjustedRowPos) foreach { cell =>
        NodeInfoCellOps.updateH(cell.td, cell.h + 1)
      }

      // Increment the position of all cells on subsequent rows
      allCells.view.slice(adjustedRowPos + 1, allCells.size).flatten foreach {
        case Cell(Some(u), None, _, y, _, _) => NodeInfoCellOps.updateY(u, y + 1)
        case _ =>
      }

      // Insert a cell in the new row
      // NOTE: This is not very efficient. We should be able to just iterate back in the grid.
      val precedingCellOpt = allCells.slice(0, adjustedRowPos + 1).flatten.reverse collectFirst {
        case Cell(Some(u), None, _, _, _, _) => u
      }

      // Cells that end at the current row
      val distinctCellsEndingAtCurrentRow =
        allCells(adjustedRowPos) collect {
          case c @ Cell(Some(u), _, _, _, 1, _) => c
        } keepDistinctBy (_.u)

      val idsIt =
        nextTmpIds(count = distinctCellsEndingAtCurrentRow.size).iterator

      val newCells =
        distinctCellsEndingAtCurrentRow map { cell =>
          <fr:c
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
            id={idsIt.next()}
            x={cell.x.toString}
            y={adjustedRowPos + 2 toString}
            w={cell.w.toString}/>: NodeInfo
        }

      val insertedNode =
        insert(into = Nil, after = precedingCellOpt.toList, origin = newCells).headOption.orNull
      // `.orNull` is bad, but `insert()` is not always able to return the inserted item at this time

      (insertedNode, Some(InsertRow(gridElem.id, adjustedRowPos, AboveBelow.Below)))
    }

  def rowInsertAbove(gridElem: NodeInfo, rowPos: Int)(implicit ctx: FormBuilderDocContext): (NodeInfo, Option[UndoAction]) = {

    val allCells       = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false).cells
    val adjustedRowPos = rowPos % allCells.size // modulo as index sent by client can be in repeated grid

    if (adjustedRowPos >= 1)
      rowInsertBelow(gridElem, rowPos - 1)
    else
      withDebugGridOperation("insert first row above") {

        // Move all cells down one notch
        allCells.iterator.flatten foreach {
          case Cell(Some(u), None, _, y, _, _) => NodeInfoCellOps.updateY(u, y + 1)
          case _ =>
        }

        // Insert new first row
        val cellsStartingOnFirstRow =
          allCells.head collect {
            case c @ Cell(Some(u), None, _, _, _, _) => c
          }

        val idsIt =
          nextTmpIds(count = cellsStartingOnFirstRow.size).iterator

        val newCells =
          cellsStartingOnFirstRow map { cell =>
            <fr:c
              xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
              id={idsIt.next()}
              x={cell.x.toString}
              y="1"
              w={cell.w.toString}/>: NodeInfo
          }

        val firstCellOpt = allCells.iterator.flatten.nextOption() flatMap (_.u)

        val insertedNode =
          insert(into = List(gridElem), before = firstCellOpt.toList, origin = newCells).headOption.orNull
          // `.orNull` is bad, but `insert()` is not always able to return the inserted item at this time

        (insertedNode, Some(InsertRow(gridElem.id, adjustedRowPos, AboveBelow.Above)))
      }
  }

  private def collectDistinctOriginCellsSpanningAfter[Underlying](cells: List[List[Cell[Underlying]]], rowPos: Int): List[Cell[Underlying]] =
    cells(rowPos) collect {
      case c @ Cell(Some(u), _, _, _, h, _) if h > 1 => c
    } keepDistinctBy (_.u)

  private def collectDistinctOriginCellsSpanningBefore[Underlying](cells: List[List[Cell[Underlying]]], rowPos: Int): List[Underlying] =
    cells(rowPos) collect {
      case Cell(Some(u), Some(origin), _, y, _, _) if origin.y < y => u
    } distinct

  def canDeleteRow(gridId: String, rowPos: Int)(implicit ctx: FormBuilderDocContext): Boolean = {

    require(rowPos >= 0)

    val gridElem       = containerById(gridId)
    val allCells       = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false).cells
    val adjustedRowPos = rowPos % allCells.size

    allCells.lengthCompare(1) > 0 && adjustedRowPos < allCells.size
  }

  def rowMove(
    gridId     : String,
    fromRowPos0: Int,
    toRowPos0  : Int
  )(implicit
    ctx        : FormBuilderDocContext
  ): Option[UndoAction] = {

    require(fromRowPos0 >= 0)
    require(toRowPos0 >= 0)

    val gridElem     = containerById(gridId)
    val gridModel    = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false)
    val allCells     = gridModel.cells
    val adjustedFrom0 = fromRowPos0 % allCells.size
    val adjustedTo0   = toRowPos0   % allCells.size

    def isSingleHeightCell(cell: Cell[NodeInfo]): Boolean =
      cell match {
        case Cell(Some(_), None,         _, _, 1, _)                  => true  // start of single-height cell
        case Cell(Some(_), Some(origin), _, y, 1, _) if origin.y == y => true  // part of single-height cell
        case _                                                        => false // everything else
      }

    // For now, we allow the move/swap only if:
    // - cells are single-height cells
    // - or if not, matching cells on both rows have the same origin cell
    // We shouldn't have holes, so no `u == None` for either cell.
    def compatibleMove =
      allCells(adjustedFrom0)
        .zip(allCells(adjustedTo0))
        .forall {
          case (
              fromCell,
              toCell
            ) if isSingleHeightCell(fromCell) && isSingleHeightCell(toCell) => true
          case (
              Cell(Some(_),        Some(fromCellOrigin),                      _, _, _, _),
              Cell(Some(_),        Some(toCellOrigin),                        _, _, _, _)
            ) => fromCellOrigin.u eq toCellOrigin.u
          case (
              Cell(Some(_),        Some(Cell(Some(fromNode), _, _, _, _, _)), _, _, _, _),
              Cell(Some(toNode),   None,                                      _, _, _, _)
            ) => fromNode == toNode
          case (
              Cell(Some(fromNode), None,                                      _, _, _, _),
              Cell(Some(_),        Some(Cell(Some(toNode), _, _, _, _, _)),   _, _, _, _)
            ) => fromNode == toNode
          case _ =>
            false
        }

    (adjustedFrom0 < allCells.size && adjustedTo0 < allCells.size && adjustedFrom0 != adjustedTo0 && compatibleMove) flatOption
      withDebugGridOperation("move row") {

        val undo = MoveRow(gridId, fromRowPos0, toRowPos0)

        def updateY(from0: Int, to0: Int): Unit =
          allCells(from0).foreach {
          case Cell(Some(u), None, _, _, 1, _) => NodeInfoCellOps.updateY(u, to0 + 1)
          case _ =>
        }

        updateY(adjustedFrom0, adjustedTo0)
        updateY(adjustedTo0, adjustedFrom0)

        // We want the underlying elements to be in the correct order in the XML, so re-sort all cells
        locally {
          val sortedOriginCells =
            Cell.originCells(
              Cell.sort(
                Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false),
                firstOrientation = Horizontal // no need to transpose (`Vertical`) as that's done at runtime only
              )
            ).toList

          val sortedElems = sortedOriginCells.flatMap(_.u)

          delete(sortedElems)
          insert(into = gridElem, after = gridElem / *, origin = sortedElems)
        }

        // Reorder binds
        val controlNamesInDocOrder = reorderBindsForGrid(gridElem)

        // Reorder holders
        // With repeated content, there can be multiple holders per control
        locally {
          val dataHolders =
            controlNamesInDocOrder.map(findDataHolders)

          // If the form is well-formed, the number of holders by parent should be consistent, but here we write
          // defensively and just go group by group. `findDataHolders()` guarantees the returned nodes have a parent
          // so we don't worry about that.
          val holdersByParent =
            dataHolders
              .view
              .flatten
              .groupBy(_.parentOption)
              .collect { case (Some(parentHolder), holders) => (parentHolder, holders.toList) }

          // All controls must have the same number of holders
          if (holdersByParent.map(_._2.size).toList.distinct.size > 1)
            warn(s"found inconsistent number of holders by parent")

          holdersByParent.foreach { case (parentHolder, holders) =>

            val allHoldersInOrder =
              controlNamesInDocOrder.flatMap(n => holders.find(_.localname == n))

            delete(allHoldersInOrder)
            insert(into = parentHolder, after = parentHolder / *, origin = allHoldersInOrder)
          }
        }

        Some(undo)
      }
  }

  def rowDelete(gridId: String, rowPos: Int)(implicit ctx: FormBuilderDocContext): Option[UndoAction] = {

    require(rowPos >= 0)

    val gridElem       = containerById(gridId)
    val allCells       = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false).cells
    val adjustedRowPos = rowPos % allCells.size

    (allCells.lengthCompare(1) > 0 && adjustedRowPos < allCells.size) flatOption
      withDebugGridOperation("delete row") {

        val undo = ToolboxOps.controlOrContainerElemToXcv(gridElem) map (DeleteRow(gridId, _, adjustedRowPos))

        // Reduce height of cells which start on a previous row
        val distinctOriginCellsSpanning = collectDistinctOriginCellsSpanningBefore(allCells, adjustedRowPos)

        distinctOriginCellsSpanning foreach (cell => NodeInfoCellOps.updateH(cell, NodeInfoCellOps.h(cell).getOrElse(1) - 1))

        // Decrement the position of all cells on subsequent rows
        allCells.view.slice(adjustedRowPos + 1, allCells.size).flatten foreach {
          case Cell(Some(u), None, _, y, _, _) => NodeInfoCellOps.updateY(u, y - 1)
          case _ =>
        }

        val cellsToDelete =
          allCells(adjustedRowPos) collect {
            case Cell(Some(u), None, _, _, _, _) => u
          }

        // Find the new cell to select if we are removing the currently selected cell
        val newCellToSelect = findNewCellToSelect(cellsToDelete)

        val cellsToDeleteSet = cellsToDelete.toSet

        // Handle separate labels spanning into or out of the deleted row so no dangling `@for` remains
        cellsToDelete.foreach { cell =>
          cell.firstChildOpt(*).foreach { elem =>
            if (FormRunner.isSeparateLhhaElem(elem)) {
              val targetOpt =
                elem.attValueOpt("for").flatMap(forId => findInViewTryIndex(forId))
              targetOpt.filter(t => ! cellsToDeleteSet(t.parentUnsafe)).foreach { targetControl =>
                FormBuilder.moveControlLabelToTop(targetControl, mergeAdjacentIfLeft = false)
              }
            } else {
              FormRunner.findSeparateLabelForControl(elem)
                .filter(l => ! cellsToDeleteSet(l.parentUnsafe))
                .foreach(delete(_))
            }
          }
        }

        // Delete all controls in the row
        cellsToDelete foreach (deleteControlWithinCell(_))

        // Delete row and its content
        delete(cellsToDelete)

        // If a repeated grid shrank down to a single row, move any remaining separate labels back to top
        if (FormRunner.isRepeat(gridElem) && allCells.size - 1 <= 1)
          FormBuilder.moveGridLabelsToTop(gridElem)

        // Update templates
        updateTemplatesCheckContainers(findAncestorRepeatNames(gridElem, includeSelf = true).to(Set))

        // Adjust selected cell if needed
        newCellToSelect foreach { cell =>
          if ((gridElem / CellTest).contains(cell))
            selectCell(cell)
          else
            (gridElem / CellTest).headOption.foreach(selectCell)
        }

        undo
      }
  }

  // Whether this is the last grid in the section
  // NOTE: Use this until we implement the new selection system allowing moving stuff around freely
  def isLastGridInSection(grid: NodeInfo): Boolean =
    childrenGrids(findAncestorContainersLeafToRoot(grid).head).lengthCompare(1) == 0

  private def selectedCellVar(implicit ctx: FormBuilderDocContext) =
    ctx.formBuilderModel.get.unsafeGetVariableAsNodeInfo("selected-cell")

  private def startingCellVar(implicit ctx: FormBuilderDocContext) =
    ctx.formBuilderModel.get.unsafeGetVariableAsNodeInfo("starting-cell")

  // Find the currently selected grid cell if any
  def findSelectedCell(implicit ctx: FormBuilderDocContext): Option[NodeInfo] =
    findInViewTryIndex(selectedCellVar.stringValue)

  def findStartingCell(implicit ctx: FormBuilderDocContext): Option[NodeInfo] =
    findInViewTryIndex(startingCellVar.stringValue)

  // Make the given grid cell selected
  def selectCell(newCellElem: NodeInfo)(implicit ctx: FormBuilderDocContext): Unit =
    setvalue(selectedCellVar, newCellElem.id)

  def selectStartCell(newCellElem: NodeInfo)(implicit ctx: FormBuilderDocContext): Unit =
    setvalue(startingCellVar, newCellElem.id)

  def selectCellForControlName(controlName: String)(implicit ctx: FormBuilderDocContext): Unit =
    FormRunner.findControlByName(controlName)
      .toList
      .flatMap(_ parent CellTest)
      .foreach(selectCell)

  def selectStartCellForControlName(controlName: String)(implicit ctx: FormBuilderDocContext): Unit =
    FormRunner.findControlByName(controlName)
      .toList
      .flatMap(_ parent CellTest)
      .foreach(e => setvalue(startingCellVar, e.id))

  // Whether a call to ensureEmptyCell() will succeed
  // For now say we'll always succeed as we'll fill gaps and insert a row as needed.
  // TODO: Remove once no longer needed.
  def willEnsureEmptyCellSucceed(implicit ctx: FormBuilderDocContext): Boolean =
    findSelectedCell.isDefined

  // Try to ensure that there is an empty cell after the current location, inserting a new row if possible
  def ensureEmptyCell()(implicit ctx: FormBuilderDocContext): Option[NodeInfo] =
    findSelectedCell flatMap { currentCellNode =>
      if (currentCellNode.hasChildElement) {
        // There is an element in the current cell, figure out what to do

        // - start with `currentCell`
        // - find closest following available space with width `MinimumWidth`
        //   - could be size of `currentCell`, or a fixed value, or dependent on control type
        // - if found, then insert new cell at the right spot
        // - if none, then insert new row below OR at end of grid

        val gridElem     = getContainingGrid(currentCellNode)
        val gridModel    = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false)
        val currentCell  = Cell.findOriginCell(gridModel, currentCellNode).get
        val MinimumWidth = currentCell.w

        val availableCellOpt = {
          gridModel.cells.iterator.flatten dropWhile (_ != currentCell) drop 1 collect {
            case c @ Cell(Some(cellNode), None, _, _, _, _) if ! cellNode.hasChildElement => c
          }
        }.nextOption()

        val newCell =
          availableCellOpt match {
            case Some(Cell(Some(cellNode), _, _, _, _, _)) => Some(cellNode)
            case _                                         => Option(rowInsertBelow(gridElem, currentCell.y - 1)._1)
          }

         newCell |!> selectCell
      } else
        Some(currentCellNode)
    }

  def ensureCellWithPositionAndSize(
    gridElem: NodeInfo,
    x       : Int,
    y       : Int,
    width   : Int,
    height  : Int
  )(implicit
    ctx     : FormBuilderDocContext
  ): Try[Cell[NodeInfo]] = Try {

    val gridWidth = NodeInfoCellOps.maxGridWidth(gridElem)

    // TODO: Would be good to have a configurable limit for grid height as well, and maybe total controls, etc.
    if (x < 1 || y < 1 || width < 1 || height < 1 || x + width - 1 > gridWidth)
      throw new IllegalArgumentException(s"Position x=$x, y=$y, width=$width, height=$height is out of bounds for grid width $gridWidth")

    // Ensure the grid has enough rows for the requested y + height - 1
    val targetRowCount = y + height - 1

    var gridModel = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false)

    def reanalizeGrid(): Unit =
      gridModel = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false)

    while (gridModel.height < targetRowCount) {
      FormBuilder.rowInsertBelow(gridElem, gridModel.height - 1)
      reanalizeGrid()
    }

    val containsControl =
      (x until x + width).exists { x =>
        (y until y + height).exists { y =>
          gridModel.cellAt(x, y).u.exists(_.hasChildElement)
        }
      }

    if (containsControl)
      throw new IllegalArgumentException(s"Position x=$x, y=$y, width=$width, height=$height overlaps with an existing control")

    val startCellOrigin = Cell.selfCellOrOrigin(gridModel.cellAt(x, y))

    if (startCellOrigin.x == x && startCellOrigin.y == y && startCellOrigin.w == width && startCellOrigin.h == height) {
      // Cell exists and has right x/y/w/h
      // Ok, just select cell
      startCellOrigin
    } else {
      // Cell doesn't match so split and merge

      val firstX = x
      val firstY = y
      val lastX = x + width - 1
      val lastY = y + height - 1

      // Create splits along borders and inside
      // We do the inside as well, otherwise we can have trouble merging the cells
      for (y <- firstY to lastY) {
        for (x <- firstX to lastX) {
          var originCell: Cell[NodeInfo] = Cell.selfCellOrOrigin(gridModel.cellAt(x, y))
          if (originCell.y != y) {
            assert(originCell.y < y)
            split(originCell.td, Direction.Up, Some(y - originCell.y))
            reanalizeGrid()
            originCell = Cell.selfCellOrOrigin(gridModel.cellAt(x, y))
          }
          if (originCell.lastY != y) {
            assert(originCell.lastY > y)
            split(originCell.td, Direction.Up, Some(1))
            reanalizeGrid()
            originCell = Cell.selfCellOrOrigin(gridModel.cellAt(x, y))
          }
          if (originCell.x != x) {
            assert(originCell.x < x)
            split(originCell.td, Direction.Left, Some(x - originCell.x))
            reanalizeGrid()
            originCell = Cell.selfCellOrOrigin(gridModel.cellAt(x, y))
          }
          if (originCell.lastX != x) {
            assert(originCell.lastX > x)
            split(originCell.td, Direction.Left, Some(1))
            reanalizeGrid()
          }
        }
      }

      // Merge inside area
      for (y <- firstY to lastY) {
        val originCell = Cell.selfCellOrOrigin(gridModel.cellAt(firstX, y))
        (1 until width).foreach { _ =>
          merge(originCell.td, Direction.Right)
        }
      }
      val originCell = Cell.selfCellOrOrigin(gridModel.cellAt(firstX, firstY))
      (1 until height).foreach { _ =>
        merge(originCell.td, Direction.Down)
      }
      originCell
    }
  }

  // @min/@max can be simple AVTs, i.e. AVTs which cover the whole attribute, e.g. "{my-min}"
  // The main reason to do this instead of making @min/@max plain XPath expressions is that @max also supports the
  // literal "none" (and "unbounded" for backward compatibility).
  // NOTE: This doesn't check that the expression is syntactically correct, in particular it doesn't check that
  // curly brackets are absent or escaped within the AVT.
  private val SimpleAVTRegex = """^\{(.+)\}$""".r

  def trimSimpleAVT(s: String): String = s match {
    case SimpleAVTRegex(v) => v.replace("{{", "{").replace("}}", "}")
    case v                 => v
  }

  private val NoMaximum = Set("none")

  // NOTE: Value can be a simple AVT
  def getNormalizedMax(doc: NodeInfo, gridName: String)(implicit ctx: FormRunnerDocContext): Option[String] =
    FormRunner.findControlByName(gridName) flatMap (_ attValueOpt "max") filterNot NoMaximum map trimSimpleAVT

  def getNormalizedMin(doc: NodeInfo, gridName: String)(implicit ctx: FormRunnerDocContext): String =
    FormRunner.findControlByName(gridName) flatMap (_ attValueOpt "min") map trimSimpleAVT getOrElse "0"

  def getNormalizedFreeze(doc: NodeInfo, gridName: String)(implicit ctx: FormRunnerDocContext): String =
    FormRunner.findControlByName(gridName) flatMap (_ attValueOpt "freeze") map trimSimpleAVT getOrElse "0"

  // Convert a min/max/freeze value to a value suitable to be written to the @min/@max/@freeze attributes.
  //
  // - blank value                -> None
  // - non-positive integer value -> None
  // - positive integer value     -> Some(int: String)
  // - any other value            -> Some("{expression}")
  //
  def minMaxFreezeForAttribute(s: String): Option[String] = s.trimAllToOpt flatMap { value =>
    try {
      val int = value.toInt
      int > 0 option int.toString
    } catch {
      case _: NumberFormatException =>
        val escaped = value.replace("{", "{{").replace("}", "}}")
        Some(s"{$escaped}")
    }
  }

  def merge(
    cellElem    : NodeInfo,
    direction   : Direction
  )(
    implicit ctx: FormBuilderDocContext
  ): Option[UndoAction] =
    Cell.canChangeSize(cellElem).contains(direction) flatOption {
      val cells = Cell.analyze12ColumnGridAndFillHoles(getContainingGrid(cellElem) , simplify = false, transpose = false)
      findOriginCell(cells, cellElem) map { originCell =>
        val neighbors = nonOverflowingNeighbors(cells, originCell, direction)
        val originalSize =
          direction match {
            case Direction.Right =>
              val size = originCell.w
              NodeInfoCellOps.updateW(cellElem, size + neighbors.head.w)
              size
            case Direction.Down =>
              val size = originCell.h
              NodeInfoCellOps.updateH(cellElem, size + neighbors.head.h)
              size
            case _ =>
              throw new IllegalStateException
          }
        neighbors.foreach(_.u.foreach { neighborCellElem =>
          deleteControlWithinCell(neighborCellElem)
          delete(neighborCellElem)
        })

        MergeCell(originCell.u.get.id, Direction.mirror(direction), originalSize)
      }
    }

  def split(
    cellElem    : NodeInfo,
    direction   : Direction,
    size        : Option[Int]
  )(
    implicit ctx: FormBuilderDocContext
  ): Option[UndoAction] =
    Cell.canChangeSize(cellElem).contains(direction) flatOption {
      val gridModel = Cell.analyze12ColumnGridAndFillHoles(getContainingGrid(cellElem) , simplify = false, transpose = false)
      findOriginCell(gridModel, cellElem) map { originCell =>

        direction match {
          case Direction.Left =>
            val newCellW = size getOrElse (originCell.w + 1) / 2
            NodeInfoCellOps.updateW(cellElem, newCellW)
            insertCellAtBestPosition(gridModel, nextTmpId(), originCell.x + newCellW, originCell.y, originCell.w - newCellW, originCell.h)
          case Direction.Up =>
            val newCellH = size getOrElse (originCell.h + 1) / 2
            NodeInfoCellOps.updateH(cellElem, newCellH)
            insertCellAtBestPosition(gridModel, nextTmpId(), originCell.x, originCell.y + newCellH, originCell.w, originCell.h - newCellH)
          case _ =>
            throw new IllegalStateException
          }

        SplitCell(originCell.u.get.id, Direction.mirror(direction))
      }
    }

  def moveWall(
    cellElem     : NodeInfo,
    startSide    : Direction,
    target       : Int
  )(
    implicit ctx : FormBuilderDocContext
  ): Option[UndoAction] = {
    val cells = Cell.analyze12ColumnGridAndFillHoles(getContainingGrid(cellElem) , simplify = false, transpose = false)
    Cell.findOriginCell(cells, cellElem) map { originCell =>

      def moveCellWall(
        cell   : Cell[NodeInfo],
        side   : Direction,
        target : Int
      ): Int = {
        cell match {
          case Cell(Some(u), _, x, y, h, w) =>
            val (newX, newW, newY, newH, initial) = side match {
              case Direction.Left  => (target + 1 , w - (target + 1 - x) , y          , h                    , x - 1)
              case Direction.Right => (x          , target + 1 - x       , y          , h                    , x + w - 1)
              case Direction.Up    => (x          , w                    , target + 1 , h - (target + 1 - y) , y - 1)
              case Direction.Down  => (x          , w                    , y          , target + 1 - y       , y + h - 1)
            }
            if (x != newX) NodeInfoCellOps.updateX(u, newX)
            if (w != newW) NodeInfoCellOps.updateW(u, newW)
            if (y != newY) NodeInfoCellOps.updateY(u, newY)
            if (h != newH) NodeInfoCellOps.updateH(u, newH)
            initial
          case _ => throw new IllegalStateException
        }
      }

      val initialPosition = moveCellWall(originCell, startSide, target)

      val neighbors = Cell.findOriginNeighbors(originCell, startSide, cells)
      val mirrorSide = Direction.mirror(startSide)
      neighbors.foreach(moveCellWall(_, mirrorSide, target))

      // Return undo information
      MoveWall(originCell.u.get.id, startSide, initialPosition)
    }
  }

  def deleteGridByIdIfPossible(gridId: String)(implicit ctx: FormBuilderDocContext): Option[UndoAction] =
    findContainerById(gridId) flatMap
      (_ => deleteContainerById(canDeleteContainer, gridId))

  def canDeleteRow(gridElem: NodeInfo): Boolean =
    Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false).cells.lengthCompare(1) > 0

  // Find the new td to select if we are removing the currently selected td
  def findNewCellToSelect(cellsToDelete: collection.Seq[NodeInfo])(implicit ctx: FormBuilderDocContext): Option[NodeInfo] =
    findSelectedCell match {
      case Some(selectedCell) if cellsToDelete contains selectedCell =>

        def findCells(find: Test => collection.Seq[NodeInfo], selectedCell: NodeInfo) =
          find(CellTest)                                                            intersect
          (findAncestorContainersLeafToRoot(selectedCell).last descendant CellTest) filterNot
          (cellsToDelete contains _)                                                headOption

        // Prefer trying following before preceding, as things move up and left when deleting
        // NOTE: Could improve this by favoring things "at same level", e.g. stay in grid if possible, then
        // stay in section, etc.
        findCells(selectedCell following _, selectedCell) orElse
          findCells(selectedCell preceding  _, selectedCell)
      case _ =>
        None
    }

  sealed trait ColumnMigrationType
  case object To24ColumnMigrationType extends ColumnMigrationType
  case object To12ColumnMigrationType extends ColumnMigrationType

  def migrateGridColumns(
    gridElem : NodeInfo,
    from     : Int,
    to       : Int
  ): Option[UndoAction] =
    findGridColumnMigrationType(gridElem, from, to) map { columnMigrationType =>

      val migrationFunction =
        columnMigrationType match {
          case To24ColumnMigrationType =>
            (u: NodeInfo, x: Int, w: Int) => {
              NodeInfoCellOps.updateX(u, (x - 1) * 2 + 1)
              NodeInfoCellOps.updateW(u, w * 2)
            }
          case To12ColumnMigrationType =>
            (u: NodeInfo, x: Int, w: Int) => {
                NodeInfoCellOps.updateX(u, (x - 1) / 2 + 1)
                NodeInfoCellOps.updateW(u, w / 2)
            }
        }

      collectAllOriginCells(gridElem) foreach migrationFunction.tupled

      MigrateGridColumns(gridElem.id, from, to)
    }

  def findGridColumnMigrationType(
    gridElem : NodeInfo,
    from     : Int,
    to       : Int
  ): Option[ColumnMigrationType] =
    (from, to) match {
      case (12, 24) => Some(To24ColumnMigrationType)
      case (24, 12) =>
        collectAllOriginCells(gridElem) forall {
          case (_, x, w) => w % 2 == 0 && (x - 1) % 2 == 0
        } option To12ColumnMigrationType
      case _ => None
    }

  private def collectAllOriginCells(gridElem: NodeInfo): Iterator[(NodeInfo, Int, Int)] =
    Cell.originCells(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false)) collect {
      case Cell(Some(u), None, x, _, _, w) => (u, x, w)
    }

  private def insertCellAtBestPosition(
    gridModel : GridModel[NodeInfo],
    id        : String,
    x         : Int,
    y         : Int,
    w         : Int,
    h         : Int
  ): Option[NodeInfo] = {

    val originCells = Cell.originCells(gridModel).toList

    require(originCells.nonEmpty)

    def lt(x1: Int, y1: Int, x2: Int, y2: Int) =
      y1 < y2 || (y1 == y2 && x1 < x2)

    val newCell: NodeInfo =
      <fr:c
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
        id={id}
        x={x.toString}
        y={y.toString}
        w={w.toString}
        h={h.toString}/>

    val firstCell = originCells.head
    val lastCell  = originCells.last

    if (lt(x, y, firstCell.x, firstCell.y)) {
      // Insert before the first cell
      insert(into = Nil, before = firstCell.u.toList, origin = newCell).headOption
    } else if (lt(lastCell.x, lastCell.y, x, y)) {
      // Insert after the last cell
      insert(into = Nil, after = lastCell.u.toList, origin = newCell).headOption
    } else {
      // Insert between two cells

      // If we get here and the size is 1, it means that `firstCell.x == x && firstCell.y == y`, which
      // is not allowed as there cannot be two cells originating at the same coordinate.
      require(originCells.lengthCompare(1) > 0)

      val afterCellOpt =
        originCells.sliding(2) collectFirst {
          case Seq(c1, c2)  if lt(c1.x, c1.y, x, y) && lt(x, y, c2.x, c2.y) => c1
        }

      insert(into = Nil, after = (afterCellOpt flatMap (_.u)).toList, origin = newCell).headOption
    }
  }

  def findCellsByDirection(
    currentCellElem : NodeInfo,
    startCellElemOpt: Option[NodeInfo],
    direction       : Direction,
    allowEmptyCell  : Boolean
  )(implicit
    ctx             : FormBuilderDocContext
  ): Seq[NodeInfo] =
    direction match {
      case Direction.Left | Direction.Right =>

        val prevOrNextCells =
          if (direction == Direction.Left)
            currentCellElem preceding CellTest
          else
            currentCellElem following CellTest

        // Make sure we don't go outside the body when looking for cells
        // https://github.com/orbeon/orbeon-forms/issues/5073
        val prevOrNextCellsInBody =
          prevOrNextCells takeWhile (_ ancestor * exists (_ isSameNodeInfo ctx.bodyElem))

        if (allowEmptyCell)
          prevOrNextCellsInBody
        else
          prevOrNextCellsInBody filter (_.hasChildElement)

      case Direction.Up | Direction.Down =>

        val currentGridElem  = FormRunner.findAncestorContainersLeafToRoot(currentCellElem).head // there must be one
        val currentGridModel = Cell.analyze12ColumnGridAndFillHoles(currentGridElem, simplify = false, transpose = false)

        val selectedCell =
          Cell.findOriginCell(currentGridModel, currentCellElem)
            .getOrElse(throw new IllegalStateException("Selected cell not found"))

        def normalizedCellX24(m: GridModel[NodeInfo], c: Cell[NodeInfo]): Int =
          (c.x - 1) * 24 / m.maxGridWidth + 1

        // The id of the grid cell that should be used as a starting point is passed to us. We analyze the grid in which
        // it is found in order to find its `x` coordinate. If we don't find the starting cell for some reason, we use
        // the selected cell.
        val startCellX24 =
          startCellElemOpt.flatMap { startCellElem =>

            val startCellGridElem  = FormRunner.findAncestorContainersLeafToRoot(startCellElem).head // there must be one
            val startCellGridModel = Cell.analyze12ColumnGridAndFillHoles(startCellGridElem, simplify = false, transpose = false)

            Cell.findOriginCell(startCellGridModel, startCellElem)
              .map(normalizedCellX24(startCellGridModel, _))
          }
          .getOrElse(normalizedCellX24(currentGridModel, selectedCell))

        // Instead of using `includeSelf = true` below, since we already have the `GridModel` for the current cell, we
        // create the initial `LazyList` here. This way we don't have to analyze the grid again. In addition, we start
        // with a different position when we are in the current grid.
        val currentGridModelWithStartY: LazyList[(GridModel[NodeInfo], Int)] =
          LazyList((currentGridModel, selectedCell.y))

        def otherGridElems: LazyList[NodeInfo] =
          if (direction == Direction.Up)
            FormRunner.precedingOrSelfContainers(currentGridElem, includeSelf = false).filter(FormRunner.IsGrid)
          else
            FormRunner.followingOrSelfContainers(currentGridElem, includeSelf = false).filter(FormRunner.IsGrid)

        def otherGridModelWithStartY: LazyList[(GridModel[NodeInfo], Int)] =
          otherGridElems.map { gridElem =>
            val gridModel = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false)
            (gridModel, if (direction == Direction.Up) gridModel.height else 1)
          }

        def findInGridModel(gridModel: GridModel[NodeInfo], startY: Int): List[Cell[NodeInfo]] =
          (
            if (direction == Direction.Up)
              (1 to startY).reverse
            else
              startY to gridModel.height
          )
          .map(gridModel.originalCellAt((startCellX24 - 1) * gridModel.maxGridWidth / 24 + 1, _))
          .keepDistinctBy(_.td) // due to rowspans, multiple rows might point to the same origin cell; only keep one

        (currentGridModelWithStartY ++ otherGridModelWithStartY)
          .flatMap((findInGridModel _).tupled)
          .drop(1) // drop the current cell
          .map(_.td)
    }
}