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
import org.orbeon.datatypes.Orientation
import org.orbeon.oxf.fr.{Cell, ControlOps, GridModel}
import org.orbeon.oxf.util.CollectionUtils.*
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.XFormsUI
import org.scalajs.dom
import org.scalajs.dom.html

import scala.collection.mutable


case class Block(
  el     : html.Element,
  left   : Double,
  top    : Double,
  width  : Double,
  height : Double
)

object Block {
  def apply(elem: html.Element): Block =
    fromElement(
      elem        = elem,
      scrollLeft  = Position.scrollLeft,
      scrollTop   = Position.scrollTop,
      pageXOffset = dom.window.pageXOffset,
      pageYOffset = dom.window.pageYOffset
    )

  def fromElement(
    elem        : html.Element,
    scrollLeft  : Double,
    scrollTop   : Double,
    pageXOffset : Double,
    pageYOffset : Double
  ): Block = {
    val rect = elem.getBoundingClientRect()
    Block(
      el     = elem,
      left   = rect.left + pageXOffset + scrollLeft,
      top    = rect.top  + pageYOffset + scrollTop,
      width  = rect.width,
      height = rect.height
    )
  }
}

class BlockCache {
  private var _elems: List[Block] = Nil
  def elems: List[Block] = _elems
}

object BlockCache {

  final val SectionSelector      = ".xbl-fr-section"
  final val GridSelector         = ".xbl-fr-grid"
  final val GridBodySelector     = ".fr-grid-body"
  final val GridRightGutterWidth = 74.0

  val sectionGridCache = new BlockCache
  val gridBodyCache    = new BlockCache
  val cellCache        = new BlockCache

  private val fbMainCache = new BlockCache
  private var afterCacheUpdatedListeners: List[() => Unit] = Nil

  // Per-layout caches invalidated on every `onOffsetMayHaveChanged`
  private val gridModelCache             = new mutable.HashMap[html.Element, GridModel[html.Element]]
  private val rowBandsCache              = new mutable.HashMap[html.Element, IndexedSeq[Cell.RowBand]]
  private val tracksAndGapCache          = new mutable.HashMap[(html.Element, Orientation), (List[Double], Double)]
  private val separateLabelNamesCache    = new mutable.HashMap[html.Element, Set[String]]

  def gridModel(gridBodyEl: html.Element): GridModel[html.Element] =
    gridModelCache.getOrElseUpdate(
      gridBodyEl,
      Cell.analyze12ColumnGridAndFillHoles(gridBodyEl, simplify = false, transpose = false)
    )

  def rowBands(gridBodyEl: html.Element): IndexedSeq[Cell.RowBand] =
    rowBandsCache.getOrElseUpdate(
      gridBodyEl,
      Cell.rowBands(gridModel(gridBodyEl).cells)
    )

  def tracksAndGap(gridBodyEl: html.Element, orientation: Orientation): (List[Double], Double) =
    tracksAndGapCache.getOrElseUpdate(
      (gridBodyEl, orientation), {
        val style = dom.window.getComputedStyle(gridBodyEl)
        val tracks = Position.tracksWidthFromStyle(style, orientation)
        val gapProperty = orientation match {
          case Orientation.Horizontal => "row-gap"
          case Orientation.Vertical   => "column-gap"
        }
        val gap = DomSupport.parseDoubleIgnoreTail(style.getPropertyValue(gapProperty)).getOrElse(0d)
        (tracks, gap)
      }
    )

  def separateLabelControlNames(gridEl: html.Element): Set[String] =
    separateLabelNamesCache.getOrElseUpdate(
      gridEl,
      gridEl
        .querySelectorAllT(".fr-grid-td > .xforms-label")
        .iterator
        .filter { elem =>
          elem.hasClass("xforms-label")     &&
          ! elem.hasClass("xforms-control") &&
          ! elem.hasClass("xbl-component")  &&
          elem.hasAttribute("id")
        }
        .flatMap(elem => ControlOps.controlNameFromSeparateLabelIdOpt(elem.id))
        .toSet
    )

  def onAfterCacheUpdated(fn: () => Unit): Unit =
    afterCacheUpdatedListeners :+= fn

  def onExitFbMain(fn: () => Unit): Unit =
    Position.currentContainerChanged(
      containerCache = BlockCache.fbMainCache,
      wasCurrent     = (_: Block) => fn(),
      becomesCurrent = (_: Block) => ()
    )

  def isElemInSectionTemplate(elem: html.Element): Boolean =
    elem
      .ancestorOrSelfElem(".fr-section-component", includeSelf = false)
      .nextOption()
      .nonEmpty

  def isElemInCollapsingCase(elem: html.Element): Boolean =
    elem
      .closestOpt(s".${XFormsUI.CaseCollapsingClass}")
      .isDefined

  locally {

    // Keep caches current
    Position.onOffsetMayHaveChanged(() => {

      gridModelCache.clear()
      rowBandsCache.clear()
      tracksAndGapCache.clear()
      separateLabelNamesCache.clear()

      SectionFocus.syncDom()

      val scrollLeft  = Position.scrollLeft
      val scrollTop   = Position.scrollTop
      val pageXOffset = dom.window.pageXOffset
      val pageYOffset = dom.window.pageYOffset

      def blockOf(elem: html.Element): Block =
        Block.fromElement(elem, scrollLeft, scrollTop, pageXOffset, pageYOffset)

      locally {

        val sectionsIt =
          for {
            section <- collectElems(SectionSelector)
            if section.isVisible && ! isElemInSectionTemplate(section) && ! isElemInCollapsingCase(section)
            outermostSection =
              section.ancestorOrSelfElem(SectionSelector, includeSelf = false)
                .lastOption()
                .getOrElse(section)
            // Handle both collapsible and non-collapsible title
            // https://github.com/orbeon/orbeon-forms/issues/3530
            titleAnchor <- section.querySelectorOpt(".fr-section-title .fr-section-label")
          } yield
            Block(
              el     = section,
              left   = outermostSection.getBoundingClientRect().left + pageXOffset + scrollLeft,
              top    = section.getBoundingClientRect().top           + pageYOffset + scrollTop,
              width  = outermostSection.contentWidthOrZero,
              height = titleAnchor.contentHeightOrZero
            )

        val gridsIt =
          for {
            grid <- collectElems(GridSelector).iterator
            if grid.isVisible && ! isElemInSectionTemplate(grid) && ! isElemInCollapsingCase(grid)
          } yield {
            val block = blockOf(grid)
            block.copy(width = block.width + GridRightGutterWidth)
          }

        sectionGridCache._elems = (gridsIt ++ sectionsIt).toList
      }

      locally {

        val gridBodiesIt =
          for {
            gridBody <- collectElems(s".fr-grid.fr-editable $GridBodySelector")
            if gridBody.isVisible && ! isElemInCollapsingCase(gridBody)
          } yield blockOf(gridBody)

        gridBodyCache._elems = gridBodiesIt.toList
      }

      locally {

        val cellsIt =
          for {
            cell <- collectElems(".fr-grid.fr-editable .fr-grid-td")
            if cell.isVisible && ! isElemInCollapsingCase(cell)
          } yield blockOf(cell)

        cellCache._elems = cellsIt.toList
      }

      fbMainCache._elems = blockOf(collectElems(".fb-main-inner").head) :: Nil
      afterCacheUpdatedListeners.foreach(_())
    })

    def collectElems(selector: String): collection.Seq[html.Element] =
      dom.window.document.querySelectorAllT(selector)
  }
}
