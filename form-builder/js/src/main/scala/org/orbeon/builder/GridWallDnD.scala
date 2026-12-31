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
import org.orbeon.datatypes.{Direction, Orientation}
import org.orbeon.facades.{Dragula, DragulaOptions}
import org.orbeon.oxf.fr.{Cell, WallPosition}
import org.scalajs.dom.html
import org.scalajs.dom
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*
import org.orbeon.fr.FormRunnerUtils
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*

import scala.collection.mutable
import scala.scalajs.js
import scala.util.chaining.*


// Allows form authors to move the grid cell walls to resize cells
object GridWallDnD {

  private val DatasetIndexKey = "index"

  private var hideWallsFn: () => Unit = () => ()
  def hideWalls(): Unit = hideWallsFn()

  private implicit class CellBlockOps(private val cell: Block) extends AnyVal {
    def x          : Int          = cell.el.dataset.get("frX").get.toInt
    def y          : Int          = cell.el.dataset.get("frY").get.toInt
    def w          : Int          = cell.el.dataset.get("frW").map(_.toInt).getOrElse(1)
    def h          : Int          = cell.el.dataset.get("frH").map(_.toInt).getOrElse(1)
    def underlying : html.Element = cell.el
  }

  locally {

    val WallContainerClass  = "fb-grid-dnd-wall-container"
    val WallVerticalClass   = "fb-grid-dnd-wall-vertical"
    val WallHorizontalClass = "fb-grid-dnd-wall-horizontal"
    val WallTargetClass     = "fb-grid-dnd-wall-target"
    val WallSideLeftClass   = "fb-grid-dnd-wall-side-left"
    val WallSideRightClass  = "fb-grid-dnd-wall-side-right"
    val WallSideUpClass     = "fb-grid-dnd-wall-side-up"
    val WallSideDownClass   = "fb-grid-dnd-wall-side-down"
    val WallHandleClass     = "fb-grid-dnd-wall-handle"
    val WallShadowClass     = "fb-grid-dnd-wall-shadow"
    val WallDropClass       = "fb-grid-dnd-wall-drop"
    val WallVeilClass       = "fb-grid-dnd-wall-veil"

    case class StartCell(block: Block, startSide: Direction, startIndex: Int)

    var currentCellOpt : Option[Block]     = None
    var startCellOpt   : Option[StartCell] = None

    // Keep track of the current cell and show draggable walls
    locally {
      Position.currentContainerTransition(
        containerCache = BlockCache.cellCache,
        onTransition   = { (oldCellOpt, newCellOpt) =>
          if (oldCellOpt.isDefined && ! DndShadow.isDragging)
            DndWall.hideAll(unmaskControlEditor = false)
          currentCellOpt = newCellOpt
          newCellOpt.foreach { cell =>
            val isViewMode = FormRunnerUtils.isViewMode(cell.el)
            if (! DndShadow.isDragging && ! isViewMode)
              DndSides.show(cell)
          }
        }
      )
    }

    object DndSides {

      def show(cell: Block): Unit = {
        val gridBody  = HtmlElementCellOps.gridForCell(cell.underlying)
        val gridModel = BlockCache.gridModel(gridBody)
        val walls     = Cell.movableWalls(gridModel, cell.underlying)
        val specs =
          walls.map { case (direction, wallPosition) =>
            val wallOrientation = DndWall.wallOrientation(direction)
            val index = direction match {
              case Direction.Left  => cell.x          - 1
              case Direction.Right => cell.x + cell.w - 1
              case Direction.Up    => cell.y          - 1
              case Direction.Down  => cell.y + cell.h - 1
            }
            val side = wallPosition match {
              case WallPosition.Side   => Some(direction)
              case WallPosition.Middle => None
            }
            DndWall.WallSpec(index, wallOrientation, side)
          }
        DndWall.showMany(specs)
      }
    }

    // Blocks signaling where cell borders can be dragged from and to
    object DndWall {

      case class WallSpec(index: Int, orientation: Orientation, side: Option[Direction])

      private val walls                            = new mutable.ListBuffer[html.Element]
      private var dropTarget: Option[html.Element] = None

      def showMany(specs: List[WallSpec]): Unit =
        if (specs.nonEmpty)
          currentCellOpt.foreach { currentCell =>
            val frGridBody = currentCell.el.ancestorOrSelfElem(BlockCache.GridBodySelector, includeSelf = false).nextOption().get
            val frGrid     = frGridBody.parentElement

            // Phase 1: Create and append all wall elements in a single DOM mutation
            val fragment = dom.document.createDocumentFragment()
            val created =
              specs.map { spec =>
                val orientationClass =
                  spec.orientation match {
                    case Orientation.Vertical   => WallVerticalClass
                    case Orientation.Horizontal => WallHorizontalClass
                  }

                val dndHandleElem =
                  dom.document.createElementT("div")
                    .tap(_.classList.add(WallHandleClass))

                val dndContainerElem =
                  dom.document.createElementT("div")
                    .tap(_.classList.add(WallContainerClass))
                    .tap(_.classList.add(orientationClass))
                    .tap { el =>
                      if (DndShadow.isDragging)
                        el.classList.add(WallTargetClass)
                      spec.side.foreach {
                        case Direction.Left  => el.classList.add(WallSideLeftClass)
                        case Direction.Right => el.classList.add(WallSideRightClass)
                        case Direction.Up    => el.classList.add(WallSideUpClass)
                        case Direction.Down  => el.classList.add(WallSideDownClass)
                      }
                    }
                    .tap(_.dataset += DatasetIndexKey -> spec.index.toString)
                    .tap(_.appendChild(dndHandleElem))

                fragment.appendChild(dndContainerElem)
                walls.append(dndContainerElem)
                (spec, dndContainerElem)
              }
            frGrid.appendChild(fragment)

            // Phases 2 & 3: Single batched layout measurement pass (shared across frame), then pure style writes
            Position.batchMeasureWrite { () =>
              val pageXOffset    = dom.window.pageXOffset
              val pageYOffset    = dom.window.pageYOffset
              val scrollTop      = Position.scrollTop
              val frGridBodyRect = frGridBody.getBoundingClientRect()
              val gridBodyLeft   = frGridBodyRect.left + pageXOffset
              val gridBodyTop    = frGridBodyRect.top  + pageYOffset

              lazy val verticalTracksAndGap   = BlockCache.tracksAndGap(frGridBody, Orientation.Vertical)
              lazy val horizontalTracksAndGap = BlockCache.tracksAndGap(frGridBody, Orientation.Horizontal)

              val measured =
                created.map { case (spec, elem) =>
                  val measure = Position.measureOffset(elem, pageXOffset, pageYOffset, includeBoxMetrics = true)
                  val (tracks, gapSize) = spec.orientation match {
                    case Orientation.Vertical   => verticalTracksAndGap
                    case Orientation.Horizontal => horizontalTracksAndGap
                  }
                  (spec, measure, tracks, gapSize)
                }

              () => {
                measured.foreach { case (spec, measure, tracks, gapSize) =>
                  val wallThickness =
                    spec.orientation match {
                      case Orientation.Vertical   => measure.contentWidth
                      case Orientation.Horizontal => measure.contentHeight
                    }
                  val sideSlide =
                    spec.side match {
                      case Some(Direction.Left  | Direction.Up  ) => 0d
                      case Some(Direction.Right | Direction.Down) => wallThickness
                      case None                                   => wallThickness / 2
                    }
                  val gridSlide =
                    spec.orientation match {
                      case Orientation.Horizontal => gridBodyTop
                      case Orientation.Vertical   => gridBodyLeft
                    }
                  val tracksSlide = tracks.take(spec.index).sum
                  val gapSlide =
                    if (spec.index > 0) {
                      val gapCount = spec.side match {
                        case Some(Direction.Left  | Direction.Up  ) => spec.index.toDouble
                        case Some(Direction.Right | Direction.Down) => (spec.index - 1).toDouble
                        case None                                   => spec.index - 0.5
                      }
                      gapCount * gapSize
                    } else
                      0d
                  val trackOffset = gridSlide + tracksSlide - sideSlide + gapSlide

                  measure.applyOffset(DomSupport.Offset(
                    left = spec.orientation match {
                      case Orientation.Vertical   => trackOffset
                      case Orientation.Horizontal => currentCell.left
                    },
                    top  = spec.orientation match {
                      case Orientation.Vertical   => currentCell.top - scrollTop
                      case Orientation.Horizontal => trackOffset
                    }
                  ))
                  spec.orientation match {
                    case Orientation.Vertical   => measure.applyContentHeight(currentCell.height)
                    case Orientation.Horizontal => measure.applyContentWidth (currentCell.width)
                  }
                }
              }
            }
          }

      def hideAll(unmaskControlEditor: Boolean = true): Unit = {
        walls.foreach(_.remove())
        walls.clear()
        dropTarget = None
        if (unmaskControlEditor && ! DndShadow.isDragging)
          ControlEditor.unmask()
      }

      hideWallsFn = () => hideAll(unmaskControlEditor = false)

      def wallOrientation(direction: Direction): Orientation =
        direction match {
          case Direction.Left | Direction.Right => Orientation.Vertical
          case Direction.Up   | Direction.Down  => Orientation.Horizontal
        }

      def markClosestAsDropTarget(pointerPosition: Double, position: html.Element => Double): Unit = {

        val closestContainer: Option[html.Element] = {
          def distance(container: html.Element): Double = Math.abs(position(container) - pointerPosition)
          case class BestContainer(container: html.Element, distance: Double)
          walls.foldLeft(None: Option[BestContainer]) { (bestSoFarOpt, container) =>
            val currentDistance = distance(container)
            val keepBestSoFar = bestSoFarOpt.exists(_.distance <= currentDistance)
            if (keepBestSoFar) bestSoFarOpt else Some(BestContainer(container, currentDistance))
          }.map(_.container)
        }

        dropTarget.foreach(_.classList.remove(WallDropClass))
        dropTarget = closestContainer
        dropTarget.foreach(_.classList.add(WallDropClass))
      }

      def getDropTarget: Option[html.Element] = dropTarget
    }

    // Block showing during the dragging operation
    object DndShadow {

      var dndVeilOpt   : Option[html.Element] = None
      var dndShadowOpt : Option[html.Element] = None

      def isDragging: Boolean = dndShadowOpt.isDefined

      def show(containerElem: html.Element): Unit = {

        val frGridElem = containerElem.parentElement
        val orientationClass =
          if (containerElem.hasClass(WallVerticalClass)) WallVerticalClass else WallHorizontalClass

        // Create veil
        val dndVeilElem =
          dom.document.createElementT("div")
            .tap(_.classList.add(WallVeilClass))
            .tap(_.classList.add(orientationClass))

        dndVeilOpt = Some(dndVeilElem)
        frGridElem.appendChild(dndVeilElem)

        dndVeilElem.setOffset(frGridElem.getOffset)
        dndVeilElem.setWidth(frGridElem.contentWidthOrZero)
        dndVeilElem.setHeight(frGridElem.contentHeightOrZero)

        // Create shadow element, position and size the shadow over source container
        val dndShadowElem =
          dom.document.createElementT("div")
            .tap(_.classList.add(WallShadowClass))
            .tap(_.classList.add(orientationClass))

        dndShadowOpt = Some(dndShadowElem)
        frGridElem.appendChild(dndShadowElem)
        dndShadowElem.setOffset(containerElem.getOffset)
        dndShadowElem.setWidth(containerElem.contentWidthOrZero)
        dndShadowElem.setHeight(containerElem.contentHeightOrZero)
      }

      def hide(): Unit = {
        dndVeilOpt.foreach(_.remove())
        dndVeilOpt = None
        dndShadowOpt.foreach(_.remove())
        dndShadowOpt = None
      }

      def updateShadowPositionAndDropTarget(): Unit =
        dndShadowOpt.foreach { dndShadowElem =>
          startCellOpt.foreach { case StartCell(_, startSide, _) =>
            DndWall.wallOrientation(startSide) match {
              case Orientation.Vertical =>
                val newLeft = Position.pointerPos.left - (dndShadowElem.contentWidthOrZero / 2)
                val newShadowOffset = dndShadowElem.getOffset.copy(left = newLeft)
                dndShadowElem.setOffset(newShadowOffset)
                DndWall.markClosestAsDropTarget(newLeft, _.getOffset.left)
              case Orientation.Horizontal =>
                val newTop = Position.pointerPos.top - (dndShadowElem.contentHeightOrZero / 2)
                val newShadowOffset = dndShadowElem.getOffset.copy(top = newTop)
                dndShadowElem.setOffset(newShadowOffset)
                DndWall.markClosestAsDropTarget(newTop, _.getOffset.top)
            }
          }
        }

      Position.onUnderPointerChange(() => updateShadowPositionAndDropTarget())
    }

    // Handle D&D
    locally {
      val drake = Dragula(
        js.Array(),
        new DragulaOptions {
          override def isContainer(el: html.Element): js.UndefOr[Boolean] =
            el.hasClass(WallContainerClass)

          override def moves(el: html.Element, source: html.Element, handle: html.Element, sibling: html.Element): js.UndefOr[Boolean] =
            handle.hasClass(WallHandleClass)

          override def accepts(el: html.Element, target: html.Element, source: html.Element, sibling: html.Element): js.UndefOr[Boolean] =
            target.hasClass(WallContainerClass)
        }
      )

      drake.onDrag { (_, source) =>
        currentCellOpt.foreach { currentCell =>
          val startSide = {
            val wallIndex = source.dataset.get(DatasetIndexKey).get.toInt
            val isVertical = source.hasClass(WallVerticalClass)
            if (isVertical) if (wallIndex == currentCell.x - 1) Direction.Left else Direction.Right
            else            if (wallIndex == currentCell.y - 1) Direction.Up   else Direction.Down
          }
          Cell.cellWallPossibleDropTargets(currentCell.underlying, startSide).foreach { possibleTargets =>
            startCellOpt = Some(StartCell(currentCell, startSide, possibleTargets.statusQuo))
            DndShadow.show(source)
            DndWall.hideAll()
            ControlEditor.mask()
            val wallOrientation = DndWall.wallOrientation(startSide)
            DndWall.showMany(possibleTargets.all.map(DndWall.WallSpec(_, wallOrientation, None)))
            DndShadow.updateShadowPositionAndDropTarget()
          }
        }
      }

      drake.onDragend { _ =>
        DndWall.getDropTarget.foreach { dropTarget =>
          startCellOpt.foreach { case StartCell(block, startSide, startIndex) =>
            val targetIndex  = dropTarget.dataset.get(DatasetIndexKey).get.toInt
            if (targetIndex != startIndex)
              FormBuilderRpcClient.api.moveWall(block.el.id, startSide, targetIndex)
          }
        }
        startCellOpt = None
        DndShadow.hide()
        DndWall.hideAll()
        currentCellOpt.foreach(DndSides.show)
      }
    }
  }
}
