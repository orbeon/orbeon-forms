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
import enumeratum.*
import org.orbeon.builder.rpc.FormBuilderRpcClient
import org.orbeon.datatypes.Direction
import org.scalajs.dom
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*
import org.orbeon.fr.FormRunnerUtils
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.XFormsUI
import org.scalajs.dom.html


object SectionGridEditor {

  private var cachedSectionGridEditorOpt : Option[html.Element] = None
  private var cachedGridMoveHandleOpt    : Option[html.Element] = None
  private var cachedFrBodyOpt            : Option[html.Element] = None

  private def connectedElemOrQuery(
    current : Option[html.Element],
    selector: String,
    update  : Option[html.Element] => Unit
  ): Option[html.Element] =
    current match {
      case some @ Some(el) if el.isConnected => some
      case _ =>
        val found = dom.document.querySelectorOpt(selector)
        update(found)
        found
    }

  def sectionGridEditorContainer       : html.Element         = sectionGridEditorContainerOpt.get
  def sectionGridEditorContainerOpt    : Option[html.Element] = connectedElemOrQuery(cachedSectionGridEditorOpt, ".fb-section-grid-editor", cachedSectionGridEditorOpt = _)
  def gridMoveHandleContainer          : html.Element         = gridMoveHandleContainerOpt.get
  def gridMoveHandleContainerOpt       : Option[html.Element] = connectedElemOrQuery(cachedGridMoveHandleOpt, ".fb-grid-move-handle", cachedGridMoveHandleOpt = _)
  private def frBodyOpt                : Option[html.Element] = connectedElemOrQuery(cachedFrBodyOpt, ".fr-body", cachedFrBodyOpt = _)

  var currentSectionGridOpt            : Option[Block]        = None
  private var gridMoveHandleLeft       : Double               = 0.0
  private var sectionGridEditorRight   : Double               = Double.MaxValue

  def activeSectionGridEditorBlockOpt(top: Double, left: Double): Option[Block] =
    currentSectionGridOpt.filter { block =>
      block.el.isConnected &&
      sectionGridEditorContainerOpt
        .exists(editor => editor.style.display != "none" && editor.isVisible && Position.isPosInsideBlock(Block(editor), top, left))
    }

  def prepareSectionGridEditorPosition(
    allowUnshiftInLeftGutter   : Boolean,
    leftEditorBlockOverride    : Option[Option[Block]] = None,
    standaloneRowBlockOverride : Option[Option[Block]] = None
  ): Option[() => Unit] =
    for {
      sectionGridBody <- currentSectionGridOpt
      if sectionGridBody.el.isConnected
      editor          <- sectionGridEditorContainerOpt
      if editor.style.display != "none" && editor.isVisible
      frBody          <- frBodyOpt
    } yield {
      val scrollLeft    = Position.scrollLeft
      val scrollTop     = Position.scrollTop
      val pageXOffset   = dom.window.pageXOffset
      val pageYOffset   = dom.window.pageYOffset
      val frBodyLeft    = frBody.getBoundingClientRect().left + pageXOffset + scrollLeft
      val defaultRight  = frBodyLeft
      val editorMeasure = Position.measureOffset(editor, pageXOffset, pageYOffset)
      val editorTop     = sectionGridBody.top
      val editorBottom  = editorTop + editorMeasure.height

      val targetRight =
        if (sectionGridBody.el.matches(BlockCache.GridSelector)) {
          val leftBlockOpt =
            leftEditorBlockOverride match {
              case Some(overrideOpt) => overrideOpt.filter(b => sectionGridBody.el.contains(b.el))
              case None              => ControlEditor.leftEditorBlockInGridOpt(sectionGridBody.el)
            }
          val rowBlockOpt =
            standaloneRowBlockOverride match {
              case Some(overrideOpt) => overrideOpt.filter(b => RowEditor.isStandaloneRowEditorForGrid(sectionGridBody.el))
              case None              => RowEditor.standaloneRowEditorBlockForGridOpt(sectionGridBody.el)
            }
          val candidates = List(leftBlockOpt, rowBlockOpt).flatten

          val overlappingMinLeftOpt =
            candidates
              .filter(b => b.top < editorBottom && b.top + b.height > editorTop)
              .map(_.left)
              .minOption

          overlappingMinLeftOpt match {
            case Some(minLeft) if minLeft < defaultRight =>
              minLeft
            case _ =>
              val pointerLeft         = Position.pointerPos.left + scrollLeft
              val keepShiftedInGutter = ! allowUnshiftInLeftGutter && pointerLeft <= defaultRight && sectionGridEditorRight < defaultRight
              if (keepShiftedInGutter) sectionGridEditorRight else defaultRight
          }
        } else {
          defaultRight
        }

      sectionGridEditorRight = targetRight
      val targetOffset =
        DomSupport.Offset(
          left = targetRight - editorMeasure.width - scrollLeft,
          top  = editorTop                         - scrollTop
        )
      () => editorMeasure.applyOffset(targetOffset)
    }

  def updateSectionGridEditorPosition(allowUnshiftInLeftGutter: Boolean): Unit =
    prepareSectionGridEditorPosition(allowUnshiftInLeftGutter).foreach(_())

  def prepareGridMoveHandlePosition(
    allowUnshiftInRightGutter : Boolean,
    rightEditorBlockOverride  : Option[Option[Block]] = None
  ): Option[() => Unit] =
    for {
      sectionGridBody <- currentSectionGridOpt
      if sectionGridBody.el.isConnected
      if sectionGridBody.el.matches(BlockCache.GridSelector)
      container       <- sectionGridBody.el.childrenT(".fr-grid").headOption
      handle          <- gridMoveHandleContainerOpt
      if handle.style.display != "none" && handle.isVisible
    } yield {
      val scrollLeft      = Position.scrollLeft
      val scrollTop       = Position.scrollTop
      val pageXOffset     = dom.window.pageXOffset
      val pageYOffset     = dom.window.pageYOffset
      val containerRect   = container.getBoundingClientRect()
      val containerLeft   = containerRect.left + pageXOffset + scrollLeft
      val containerTop    = containerRect.top  + pageYOffset + scrollTop
      val gridRight       = containerLeft + containerRect.width
      val handleMeasure   = Position.measureOffset(handle, pageXOffset, pageYOffset)

      val rightEditorEdgeOpt =
        rightEditorBlockOverride match {
          case Some(overrideOpt) =>
            overrideOpt
              .filter(b => container.contains(b.el) && b.top < containerTop + handleMeasure.height)
              .map(b => b.left + b.width)
          case None =>
            ControlEditor.rightEditorRightEdgeAtGridTopOpt(container, handleMeasure.height)
        }

      val targetLeft =
        rightEditorEdgeOpt match {
          case Some(editorRight) =>
            Math.max(gridRight, editorRight)
          case None =>
            val pointerLeft         = Position.pointerPos.left + scrollLeft
            val keepShiftedInGutter = ! allowUnshiftInRightGutter && pointerLeft >= gridRight && gridMoveHandleLeft > gridRight
            if (keepShiftedInGutter) gridMoveHandleLeft else gridRight
        }
      gridMoveHandleLeft = targetLeft
      val targetOffset =
        DomSupport.Offset(
          left = targetLeft   - scrollLeft,
          top  = containerTop - scrollTop
        )
      () => handleMeasure.applyOffset(targetOffset)
    }

  def updateGridMoveHandlePosition(allowUnshiftInRightGutter: Boolean): Unit =
    prepareGridMoveHandlePosition(allowUnshiftInRightGutter).foreach(_())

  def canContainerMove(container: html.Element): Boolean =
    ! FormRunnerUtils.isViewMode(container) &&
      Direction.values.exists(d => container.hasClass("fb-can-move-" + d.entryName.toLowerCase))

  def canSectionOrGridMove(sectionOrGridEl: html.Element): Boolean =
    if (sectionOrGridEl.matches(BlockCache.SectionSelector))
      sectionOrGridEl.childrenT(".fr-section-container").headOption.exists(canContainerMove)
    else if (sectionOrGridEl.matches(BlockCache.GridSelector))
      sectionOrGridEl.childrenT(".fr-grid").headOption.exists(canContainerMove)
    else
      false

  private def setSectionGridHoverHighlight(active: Boolean): Unit =
    currentSectionGridOpt.foreach { block =>
      if (block.el.matches(BlockCache.GridSelector))
        block.el.childrenT(".fr-grid").foreach(_.classList.toggle("fb-grid-dnd-hover", active))
      else if (block.el.matches(BlockCache.SectionSelector))
        block.el.childrenT(".fr-section-container").foreach(_.classList.toggle("fb-section-dnd-hover", active))
    }

  def hideEditors(): Unit = {
    setSectionGridHoverHighlight(active = false)
    currentSectionGridOpt
      .filter(_.el.matches(BlockCache.GridSelector))
      .foreach(_.el.childrenT(".fr-grid").foreach(_.classList.remove("fb-hover")))
    sectionGridEditorContainerOpt.foreach(_.hide())
    gridMoveHandleContainerOpt.foreach(_.hide())
    currentSectionGridOpt = None
  }

  private def allIcons: collection.Seq[html.Element] =
    sectionGridEditorContainerOpt.toList.flatMap(_.querySelectorAllT(".fa"))

  private def allIconsWith(selector: String): collection.Seq[html.Element] =
    sectionGridEditorContainerOpt.toList.flatMap(_.querySelectorAllT(selector))

  locally {

    sealed trait ContainerEditor extends EnumEntry with Hyphencase {
      def className = s".fb-$entryName"
    }

    object ContainerEditor extends Enum[ContainerEditor] {
      val values = findValues
      case object ContainerMoveUp      extends ContainerEditor
      case object ContainerMoveDown    extends ContainerEditor
      case object ContainerMoveRight   extends ContainerEditor
      case object ContainerMoveLeft    extends ContainerEditor
      case object ContainerDelete      extends ContainerEditor
      case object ContainerEditDetails extends ContainerEditor
      case object ContainerFocus       extends ContainerEditor
      case object ContainerCopy        extends ContainerEditor
      case object ContainerCut         extends ContainerEditor
      case object ContainerMerge       extends ContainerEditor
      case object GridLabelsLeft       extends ContainerEditor
      case object GridLabelsTop        extends ContainerEditor
    }

    import ContainerEditor.*

    var sectionGridUnderPointer = false

    // Position editor when block becomes current
    Position.currentContainerChanged(
      containerCache = BlockCache.sectionGridCache,
      wasCurrent = (sectionGridBody: Block) => {
        sectionGridUnderPointer = false
        if (sectionGridBody.el.matches(BlockCache.GridSelector))
          sectionGridBody.el.childrenT(".fr-grid").foreach { frGrid =>
            frGrid.classList.remove("fb-hover")
            frGrid.classList.remove("fb-grid-dnd-hover")
          }
        else if (sectionGridBody.el.matches(BlockCache.SectionSelector))
          sectionGridBody.el.childrenT(".fr-section-container").foreach(_.classList.remove("fb-section-dnd-hover"))
        gridMoveHandleContainerOpt.foreach(_.hide())
      },
      becomesCurrent = (sectionGridBody: Block) => {
        sectionGridUnderPointer = true
        currentSectionGridOpt = Some(sectionGridBody)
        val isViewMode        = FormRunnerUtils.isViewMode(sectionGridBody.el)

        // Show the editor and reset its icons before positioning so `outerHeight` reflects the visible icons
        sectionGridEditorRight = Double.MaxValue
        sectionGridEditorContainerOpt.foreach(_.show())
        allIcons.foreach(_.hide())
        gridMoveHandleContainerOpt.foreach(_.hide())

        def showMoveDeleteIcons(container: html.Element): Unit = {

          Direction.values foreach { direction =>
            val relevant = ! isViewMode && container.hasClass("fb-can-move-" + direction.entryName.toLowerCase)
            val trigger  = allIconsWith(".fb-container-move-" + direction.entryName.toLowerCase)
            if (relevant)
              trigger.foreach(_.show())
          }

          if (! isViewMode && container.matches(".fb-can-delete"))
            Set(ContainerDelete, ContainerCut)
              .map(_.className)
              .flatMap(allIconsWith)
              .foreach(_.show())
        }

        // Edit and copy icons
        val detailsTitleAttr =
          if (sectionGridBody.el.matches(BlockCache.GridSelector)) "data-grid-title" else "data-section-title"
        allIconsWith(ContainerEditDetails.className).foreach { icon =>
          Option(icon.getAttribute(detailsTitleAttr)).foreach(icon.title = _)
          icon.show()
        }
        if (! isViewMode)
          allIconsWith(ContainerCopy.className).foreach(_.show())

        // Sections
        if (sectionGridBody.el.matches(BlockCache.SectionSelector)) {
          val container = sectionGridBody.el.childrenT(".fr-section-container").head
          showMoveDeleteIcons(container)
          if (! isViewMode) {
            val isFocused = SectionFocus.isFocused(sectionGridBody.el)
            val labelOutputSelector = if (isFocused) ".fb-unfocus-section-label" else ".fb-focus-section-label"
            val titleOpt =
              sectionGridEditorContainerOpt
                .flatMap(_.childrenT(labelOutputSelector).headOption)
                .flatMap(XFormsUI.getCurrentValue(_).toOption)
            allIconsWith(ContainerFocus.className).foreach { icon =>
              icon.classList.toggle("active", isFocused)
              titleOpt.foreach(icon.title = _)
              icon.show()
            }
          }
          if (! isViewMode && container.queryNestedElems[html.Element](".fr-section-component", includeSelf = false).nonEmpty)
            allIconsWith(ContainerMerge.className).foreach(_.show())
        }

        // Grids
        var showGridMoveHandle = false
        if (sectionGridBody.el.matches(BlockCache.GridSelector)) {
          val container = sectionGridBody.el.childrenT(".fr-grid").head
          showMoveDeleteIcons(container)
          container.classList.add("fb-hover")
          if (! isViewMode && ! container.hasClass("fr-repeat-single-row")) {
            val canLabelsTop  = BlockCache.separateLabelControlNames(container).nonEmpty
            val canLabelsLeft = container.querySelectorAllT(".fr-grid-td").exists(ControlEditor.canCellMoveLabelLeft)
            if (canLabelsLeft)
              allIconsWith(GridLabelsLeft.className).foreach(_.show())
            if (canLabelsTop)
              allIconsWith(GridLabelsTop.className).foreach(_.show())
          }
          if (canContainerMove(container)) {
            gridMoveHandleContainerOpt.foreach { handle =>
              handle.dataset("orbeonContainerId") = sectionGridBody.el.id
              gridMoveHandleLeft = 0.0
              handle.show()
              showGridMoveHandle = true
            }
          }
        }

        // Batch reads before writes for both editors (shared with ControlEditor / GridWallDnD in the same frame)
        Position.batchMeasureWrite { () =>
          val applyGridMoveHandleOpt    = if (showGridMoveHandle) prepareGridMoveHandlePosition(allowUnshiftInRightGutter = true) else None
          val applySectionGridEditorOpt = prepareSectionGridEditorPosition(allowUnshiftInLeftGutter = true)
          () => {
            applyGridMoveHandleOpt.foreach(_())
            applySectionGridEditorOpt.foreach(_())
          }
        }
      }
    )

    List(
      gridMoveHandleContainerOpt,
      sectionGridEditorContainerOpt.flatMap(_.childrenT("div").headOption)
    ).flatten.foreach { el =>
      el.addEventListener("mouseenter", (_: dom.Event) => setSectionGridHoverHighlight(active = true))
      el.addEventListener("mouseleave", (_: dom.Event) => setSectionGridHoverHighlight(active = false))
    }

    Position.onOffsetMayHaveChanged(() =>
      if (! sectionGridUnderPointer)
        hideEditors()
    )

    BlockCache.onExitFbMain(() => hideEditors())

    // Register listener on editor icons
    ContainerEditor.values foreach { editor =>

      allIconsWith(s".fb-${editor.entryName}")
        .foreach(_.addEventListener("click", (_: dom.Event) => {
        currentSectionGridOpt foreach { currentSectionGrid =>
          setSectionGridHoverHighlight(active = false)

          val sectionGridId = currentSectionGrid.el.id
          val client        = FormBuilderRpcClient.api

          editor match {
            case ContainerMoveUp      => client.sectionMove         (sectionGridId, Direction.Up.entryName)
            case ContainerMoveDown    => client.sectionMove         (sectionGridId, Direction.Down.entryName)
            case ContainerMoveRight   => client.sectionMove         (sectionGridId, Direction.Right.entryName)
            case ContainerMoveLeft    => client.sectionMove         (sectionGridId, Direction.Left.entryName)
            case ContainerDelete      => client.containerDelete     (sectionGridId)
            case ContainerEditDetails => client.containerEditDetails(sectionGridId)
            case ContainerFocus       => SectionFocus.toggleFocus   (currentSectionGrid.el)
            case ContainerCopy        => client.containerCopy       (sectionGridId)
            case ContainerCut         => client.containerCut        (sectionGridId)
            case ContainerMerge       => client.containerMerge      (sectionGridId)
            case GridLabelsLeft       => client.gridMoveLabelsLeft  (sectionGridId)
            case GridLabelsTop        => client.gridMoveLabelsTop   (sectionGridId)
          }
        }
      }))
    }
  }
}
