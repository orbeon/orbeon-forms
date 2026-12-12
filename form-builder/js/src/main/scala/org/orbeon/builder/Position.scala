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

import org.orbeon.datatypes.Orientation
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.{AjaxClient, XFormsUI, XFormsUiEvents}
import org.scalajs.dom
import org.scalajs.dom.{ResizeObserver, html}

import scala.scalajs.js


object Position {

  // Keeps track of pointer position
  var pointerPos: Offset = Offset(0, 0)

  dom.document.addEventListener("mousemove", (event: dom.MouseEvent) => {
    pointerPos =
      Offset(
        left = event.pageX,
        top  = event.pageY
      )
  })

  // How much we need to add to offset to account for the form having been scrolled
  def scrollTop : Double  = dom.document.querySelector(".fb-main").scrollTop
  def scrollLeft: Double  = dom.document.querySelector(".fb-main").scrollLeft

  // Gets an element offset, normalizing for scrolling, so the offset can be stored in a cache
  def adjustedOffset(el: html.Element): Offset = {
    val rawOffset = el.getOffset
    Offset(
      left = rawOffset.left + scrollLeft,
      top  = rawOffset.top  + scrollTop
    )
  }

  // Calls listener when what is under the pointer has potentially changed
  def onUnderPointerChange(fn: () => Unit): Unit = {
    dom.document.addEventListener("mousemove", (_: dom.Event) => {
      if (! XFormsUI.hasActiveCaseAnimations)
        fn()
    })
    onOffsetMayHaveChanged(fn)
  }

  private var offsetMayHaveChangedListeners: List[() => Unit] = Nil
  private var offsetListenersInitialized   : Boolean          = false

  def notifyOffsetMayHaveChanged(): Unit =
    if (! XFormsUI.hasActiveCaseAnimations)
      offsetMayHaveChangedListeners.foreach(_())

  // Call listener when anything on the page that could change element positions happened
  // 2026-05-13: 4 callers.
  def onOffsetMayHaveChanged(fn: () => Unit): Unit = {
    offsetMayHaveChangedListeners :+= fn
    if (! offsetListenersInitialized) {
      offsetListenersInitialized = true

      XFormsUiEvents.orbeonLoadedEvent.subscribe(() => notifyOffsetMayHaveChanged()) // TODO: not great for nth embedding of Form Builder
      AjaxClient.ajaxResponseProcessed.add(_ => notifyOffsetMayHaveChanged())
      XFormsUiEvents.componentChangedLayoutCB.add(_ => notifyOffsetMayHaveChanged())

      if (! js.isUndefined(dom.window.asInstanceOf[js.Dynamic].ResizeObserver)) {
        val ElementWhichChangeDynamically = List(
          ".fb > *",                         // The `<xxf:dynamic id="fb">` content changes during full updates
          "img", "video", "audio", "canvas", // Changes when the media is loaded
          ".fb-main",               // Especially with embedding, when Form Builder is moved or resized
          ".xbl-fr-tinymce"         // TinyMCE is rendered asynchronously
        )
        val resizeObserver = new ResizeObserver((_, _) => notifyOffsetMayHaveChanged())
        DomSupport.onElementFoundOrAdded(
          container = dom.document.body,
          selector  = ElementWhichChangeDynamically.mkString(", "),
          listener  = (elem: html.Element) => resizeObserver.observe(elem)
        )
      }
    }
  }

  private val ActiveCellEditorSelectors = List(".fb-control-editor-left", ".fb-control-editor-right")

  def isPosInsideBlock(block: Block, top: Double, left: Double): Boolean = {
    // Rounding when comparing as the offset of an element isn't always exactly the same as the offset it was set to
    val horizontalPosInside =
      Math.round(block.left) <= Math.round(left) &&
      Math.round(left)       <= Math.round(block.left + block.width)
    val verticalPosInside =
      Math.round(block.top)  <= Math.round(top)  &&
      Math.round(top)        <= Math.round(block.top  + block.height)
    horizontalPosInside && verticalPosInside
  }

  // Finds the container, if any, based on a vertical and horizontal position
  def findInCache(
    containerCache : BlockCache,
    top            : Double,
    left           : Double
  ): Option[Block] =
    containerCache.elems.find(isPosInsideBlock(_, top, left))

  private[builder] def activeCellEditorUnderPointerOpt(top: Double, left: Double): Option[html.Element] =
    if ((dom.document.body ne null) && dom.document.body.hasClass("gu-unselectable"))
      None
    else
      ActiveCellEditorSelectors.iterator
        .flatMap(dom.document.querySelectorOpt)
        .find { editor =>
          editor.isConnected                              &&
          editor.isVisible                                &&
          editor.childrenT.headOption.exists(_.isVisible) &&
          // Use `Block(editor)` so the 4px spacing bridge between the cell border and the outside pill is included
          isPosInsideBlock(Block(editor), top, left)
        }

  private[builder] def activeCellEditorCellBlockOpt(top: Double, left: Double): Option[Block] =
    activeCellEditorUnderPointerOpt(top, left)
      .flatMap(_.closestOpt(".fr-grid.fr-editable .fr-grid-td"))
      .flatMap(cellEl => BlockCache.cellCache.elems.find(_.el eq cellEl))

  private[builder] def findUnderPointer(
    containerCache : BlockCache,
    top            : Double,
    left           : Double
  ): Option[Block] =
    activeCellEditorUnderPointerOpt(top, left)
      .flatMap { editor =>
        if (containerCache eq BlockCache.cellCache)
          editor
            .closestOpt(".fr-grid.fr-editable .fr-grid-td")
            .flatMap(cellEl => containerCache.elems.find(_.el eq cellEl))
        else
          containerCache.elems.find(_.el.contains(editor))
      }
      .orElse {
        if (containerCache eq BlockCache.cellCache)
          None
        else
          RowEditor
            .activeStandaloneRowEditorGridBodyOpt(top, left)
            .flatMap(gridBodyEl => containerCache.elems.find(_.el.contains(gridBodyEl)))
      }
      .orElse {
        if (containerCache eq BlockCache.sectionGridCache)
          SectionGridEditor
            .activeSectionGridEditorBlockOpt(top, left)
            .flatMap(active => containerCache.elems.find(_.el eq active.el))
        else
          None
      }
      .orElse(findInCache(containerCache, top, left))

  // Container is either a section or grid; calls listeners passing old/new container
  def currentContainerChanged(
    containerCache : BlockCache,
    wasCurrent     : Block => Unit,
    becomesCurrent : Block => Unit
  ): Unit = {

    val notifyChange = notifyOnChange(wasCurrent, becomesCurrent)
    onUnderPointerChange(() => {
      val top  = pointerPos.top  + Position.scrollTop
      val left = pointerPos.left + Position.scrollLeft
      val dialogVisible = dom.document.querySelectorAll("dialog[open]").length > 0
      val newContainer =
        if (dialogVisible || ContainerDnD.isDragging || RowEditor.isDragging)
          // Ignore container under the pointer if a dialog is visible or a container/row is being dragged
          None
        else
          findUnderPointer(containerCache, top, left)
      notifyChange(newContainer)
    })
  }

  // Returns a function, which is expected to be called every time the value changes passing the new value, and which
  // will when appropriate notify the listeners `was` and `becomes` of the old and new value
  // TODO: replace `Any` by `Unit` once callers are all in Scala
  private def notifyOnChange(
    was     : Block => Unit,
    becomes : Block => Unit
  ): Option[Block] => Unit = {

    var currentBlockOpt: Option[Block] = None

    (newBlockOpt: Option[Block]) => {
      newBlockOpt match {
        case Some(newBlock) =>
          val doNotify =
            currentBlockOpt match {
              case None => true
              case Some(currentBlock) =>
                // Typically after an Ajax request, maybe a column/row was added/removed, so we might consequently
                // need to update the icon position
                newBlock.el != currentBlock.el ||
                // The elements could be the same, but their position could have changed, in which case want to
                // reposition relative icons, so we don't consider the value to be the "same"
                newBlock.left != currentBlock.left ||
                newBlock.top != currentBlock.top
            }
          if (doNotify) {
            currentBlockOpt.foreach(was)
            currentBlockOpt = newBlockOpt
            becomes(newBlock)
          }
        case None =>
          currentBlockOpt.foreach(was)
          currentBlockOpt = None
      }
    }
  }

  // Get the height of each row track
  def tracksWidth(
    gridBody    : html.Element,
    orientation : Orientation
  ): List[Double] = {
    val cssProperty = orientation match {
      case Orientation.Horizontal => "grid-template-rows"
      case Orientation.Vertical   => "grid-template-columns"
    }
    val cssValue = dom.window.getComputedStyle(gridBody).getPropertyValue(cssProperty)

    // In the value of the CSS property returned by the browser, replace `repeat(X Ypx)` by `X` times `Ypx`
    // Unlike other browsers, Edge 17 returns values that contains `repeat()`
    val repeatRegex      = "repeat\\(([0-9]+), ([0-9.]+px)\\)".r
    val cssValueExpanded = repeatRegex.replaceAllIn(cssValue,  m => {
      val count = m.group(1).toInt
      val value = m.group(2)
      (1 to count).map(_ => value).mkString(" ")
    })

    cssValueExpanded
      .splitTo[List]()
      .map(w => w.replace("px", ""))
      .flatMap(v => v.toDoubleOption) // https://github.com/orbeon/orbeon-forms/issues/3700
  }
}
