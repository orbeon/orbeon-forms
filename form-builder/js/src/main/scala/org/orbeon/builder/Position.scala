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

import scala.collection.mutable
import scala.scalajs.js


object Position {

  // Eagerly captured layout/style snapshot so callers can batch all DOM reads before any style writes
  case class OffsetMeasurement(
    elem          : html.Element,
    curLeft       : Double,
    curTop        : Double,
    width         : Double,
    height        : Double,
    contentWidth  : Double,
    contentHeight : Double,
    cssLeft       : Double,
    cssTop        : Double,
    isStatic      : Boolean,
    isBorderBox   : Boolean,
    paddingH      : Double,
    paddingV      : Double,
    borderH       : Double,
    borderV       : Double
  ) {
    def applyOffset(target: Offset): Unit = {
      if (isStatic)
        elem.style.position = "relative"
      elem.style.top  = s"${(target.top  - curTop)  + cssTop}px"
      elem.style.left = s"${(target.left - curLeft) + cssLeft}px"
    }

    def applyContentWidth(targetWidth: Double): Unit = {
      val w = if (isBorderBox) targetWidth + paddingH + borderH else targetWidth
      elem.style.width = s"${w}px"
    }

    def applyContentHeight(targetHeight: Double): Unit = {
      val h = if (isBorderBox) targetHeight + paddingV + borderV else targetHeight
      elem.style.height = s"${h}px"
    }
  }

  def measureOffset(
    elem              : html.Element,
    pageXOffset       : Double = dom.window.pageXOffset,
    pageYOffset       : Double = dom.window.pageYOffset,
    includeBoxMetrics : Boolean = false
  ): OffsetMeasurement = {
    val curStyle    = dom.window.getComputedStyle(elem)
    val curPosition = curStyle.position
    val rect        = elem.getBoundingClientRect()

    def findPosition(cssPos: String): Double =
      if ((curPosition == "absolute" || curPosition == "fixed") && cssPos == "auto")
        0d
      else
        DomSupport.parseDoubleIgnoreTail(cssPos).getOrElse(0d)

    val isBorderBox = includeBoxMetrics && curStyle.boxSizing == "border-box"
    val paddingH =
      if (isBorderBox)
        DomSupport.parseDoubleIgnoreTail(curStyle.paddingLeft).getOrElse(0d) +
        DomSupport.parseDoubleIgnoreTail(curStyle.paddingRight).getOrElse(0d)
      else 0d
    val paddingV =
      if (isBorderBox)
        DomSupport.parseDoubleIgnoreTail(curStyle.paddingTop).getOrElse(0d) +
        DomSupport.parseDoubleIgnoreTail(curStyle.paddingBottom).getOrElse(0d)
      else 0d
    val borderH =
      if (isBorderBox)
        DomSupport.parseDoubleIgnoreTail(curStyle.borderLeftWidth).getOrElse(0d) +
        DomSupport.parseDoubleIgnoreTail(curStyle.borderRightWidth).getOrElse(0d)
      else 0d
    val borderV =
      if (isBorderBox)
        DomSupport.parseDoubleIgnoreTail(curStyle.borderTopWidth).getOrElse(0d) +
        DomSupport.parseDoubleIgnoreTail(curStyle.borderBottomWidth).getOrElse(0d)
      else 0d

    OffsetMeasurement(
      elem          = elem,
      curLeft       = rect.left + pageXOffset,
      curTop        = rect.top  + pageYOffset,
      width         = rect.width,
      height        = rect.height,
      contentWidth  = if (includeBoxMetrics) DomSupport.parseDoubleIgnoreTail(curStyle.width).getOrElse(0d)  else rect.width,
      contentHeight = DomSupport.parseDoubleIgnoreTail(curStyle.height).getOrElse(0d),
      cssLeft       = findPosition(curStyle.left),
      cssTop        = findPosition(curStyle.top),
      isStatic      = curPosition == "static",
      isBorderBox   = isBorderBox,
      paddingH      = paddingH,
      paddingV      = paddingV,
      borderH       = borderH,
      borderV       = borderV
    )
  }

  // Per-frame snapshot shared across all `mousemove` listeners so DOM reads & hit-testing happen once before any writes
  private final class PointerFrameContext(
    val scrollLeft    : Double,
    val scrollTop     : Double,
    val pageXOffset   : Double,
    val pageYOffset   : Double,
    val top           : Double,
    val left          : Double,
    val dialogVisible : Boolean,
    val isDragging    : Boolean
  ) {
    private var activeCellEditorComputed      = false
    private var activeCellEditorVal           : Option[html.Element] = None
    private var standaloneRowGridBodyComputed = false
    private var standaloneRowGridBodyVal      : Option[html.Element] = None
    private var activeSectionGridComputed     = false
    private var activeSectionGridVal          : Option[Block]        = None
    private val containerResults              = new mutable.HashMap[BlockCache, Option[Block]]
    private val pendingMeasures               = new mutable.ListBuffer[() => () => Unit]

    def enqueueMeasureWrite(measure: () => () => Unit): Unit =
      pendingMeasures += measure

    def flushMeasureWrites(): Unit =
      if (pendingMeasures.nonEmpty) {
        val writes = pendingMeasures.map(_()).toList
        pendingMeasures.clear()
        writes.foreach(_())
      }

    def activeCellEditorOpt: Option[html.Element] = {
      if (! activeCellEditorComputed) {
        activeCellEditorComputed = true
        activeCellEditorVal = findActiveCellEditorUnderPointer(top, left, scrollLeft, scrollTop, pageXOffset, pageYOffset)
      }
      activeCellEditorVal
    }

    def standaloneRowGridBodyOpt: Option[html.Element] = {
      if (! standaloneRowGridBodyComputed) {
        standaloneRowGridBodyComputed = true
        standaloneRowGridBodyVal = RowEditor.activeStandaloneRowEditorGridBodyOpt(top, left)
      }
      standaloneRowGridBodyVal
    }

    def activeSectionGridBlockOpt: Option[Block] = {
      if (! activeSectionGridComputed) {
        activeSectionGridComputed = true
        activeSectionGridVal = SectionGridEditor.activeSectionGridEditorBlockOpt(top, left)
      }
      activeSectionGridVal
    }

    def containerUnderPointer(containerCache: BlockCache): Option[Block] =
      containerResults.getOrElseUpdate(
        containerCache,
        if (dialogVisible || isDragging)
          None
        else
          findUnderPointerWithContext(containerCache, this)
      )
  }

  private var activeFrameContextOpt       : Option[PointerFrameContext] = None
  private var underPointerChangeListeners : List[() => Unit]            = Nil
  private var afterUnderPointerListeners  : List[() => Unit]            = Nil
  private var pointerMoveRafPending       : Boolean                     = false
  private var fbMainElOpt                 : Option[html.Element]        = None
  private var cachedLeftEditorOpt         : Option[html.Element]        = None
  private var cachedRightEditorOpt        : Option[html.Element]        = None

  // Keeps track of pointer position
  var pointerPos: Offset = Offset(0, 0)

  dom.document.addEventListener("mousemove", (event: dom.MouseEvent) => {
    pointerPos =
      Offset(
        left = event.pageX,
        top  = event.pageY
      )
    if (! pointerMoveRafPending) {
      pointerMoveRafPending = true
      dom.window.requestAnimationFrame { _ =>
        pointerMoveRafPending = false
        if (! XFormsUI.hasActiveCaseAnimations)
          dispatchUnderPointerChange()
      }
    }
  })

  def isInPointerFrame: Boolean = activeFrameContextOpt.isDefined

  // Batches all measure passes in the current pointer frame before applying any style writes,
  // collapsing layout across SectionGridEditor, ControlEditor, RowEditor, and GridWallDnD into one pass.
  def batchMeasureWrite(measure: () => () => Unit): Unit =
    activeFrameContextOpt match {
      case Some(ctx) => ctx.enqueueMeasureWrite(measure)
      case None      => measure()()
    }

  private[builder] def notifyUnderPointerChange(): Unit =
    dispatchUnderPointerChange()

  private def dispatchUnderPointerChange(): Unit = {
    val sLeft = scrollLeft
    val sTop  = scrollTop
    val ctx = new PointerFrameContext(
      scrollLeft    = sLeft,
      scrollTop     = sTop,
      pageXOffset   = dom.window.pageXOffset,
      pageYOffset   = dom.window.pageYOffset,
      top           = pointerPos.top  + sTop,
      left          = pointerPos.left + sLeft,
      dialogVisible = dom.document.querySelectorAll("dialog[open]").length > 0,
      isDragging    = ContainerDnD.isDragging || RowEditor.isDragging || ControlDnD.isDragging
    )
    activeFrameContextOpt = Some(ctx)
    try {
      underPointerChangeListeners.foreach(_())
      ctx.flushMeasureWrites()
      afterUnderPointerListeners.foreach(_())
      ctx.flushMeasureWrites()
    } finally {
      activeFrameContextOpt = None
    }
  }

  private def fbMainEl: html.Element =
    fbMainElOpt match {
      case Some(el) if el.isConnected => el
      case _ =>
        val el = dom.document.querySelectorT(".fb-main")
        fbMainElOpt = Option(el)
        el
    }

  // How much we need to add to offset to account for the form having been scrolled
  def scrollTop : Double  = activeFrameContextOpt.map(_.scrollTop) .getOrElse(fbMainEl.scrollTop)
  def scrollLeft: Double  = activeFrameContextOpt.map(_.scrollLeft).getOrElse(fbMainEl.scrollLeft)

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
    underPointerChangeListeners :+= fn
    onOffsetMayHaveChanged(fn)
  }

  // Calls listener after all `onUnderPointerChange` / `currentContainerChanged` listeners have run
  def onAfterUnderPointerChange(fn: () => Unit): Unit = {
    afterUnderPointerListeners :+= fn
    ensureOffsetListenersInitialized()
  }

  private var offsetMayHaveChangedListeners: List[() => Unit] = Nil
  private var offsetListenersInitialized   : Boolean          = false

  def notifyOffsetMayHaveChanged(): Unit =
    if (! XFormsUI.hasActiveCaseAnimations) {
      offsetMayHaveChangedListeners.foreach(_())
      afterUnderPointerListeners.foreach(_())
    }

  private def ensureOffsetListenersInitialized(): Unit =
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

  // Call listener when anything on the page that could change element positions happened
  // 2026-05-13: 4 callers.
  def onOffsetMayHaveChanged(fn: () => Unit): Unit = {
    offsetMayHaveChangedListeners :+= fn
    ensureOffsetListenersInitialized()
  }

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

  private def activeCellEditorElems(): Iterator[html.Element] =
    Iterator(
      connectedElemOrQuery(cachedLeftEditorOpt,  ".fb-control-editor-left",  cachedLeftEditorOpt  = _),
      connectedElemOrQuery(cachedRightEditorOpt, ".fb-control-editor-right", cachedRightEditorOpt = _)
    ).flatten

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

  private def findActiveCellEditorUnderPointer(
    top         : Double,
    left        : Double,
    scrollLeft  : Double,
    scrollTop   : Double,
    pageXOffset : Double,
    pageYOffset : Double
  ): Option[html.Element] =
    if ((dom.document.body ne null) && dom.document.body.hasClass("gu-unselectable"))
      None
    else
      activeCellEditorElems()
        .find { editor =>
          editor.isConnected                              &&
          editor.style.display != "none"                  &&
          editor.isVisible                                &&
          editor.childrenT.headOption.exists(_.isVisible) &&
          // Use `Block(editor)` so the 4px spacing bridge between the cell border and the outside pill is included
          isPosInsideBlock(Block.fromElement(editor, scrollLeft, scrollTop, pageXOffset, pageYOffset), top, left)
        }

  private[builder] def activeCellEditorUnderPointerOpt(top: Double, left: Double): Option[html.Element] =
    activeFrameContextOpt match {
      case Some(ctx) if ctx.top == top && ctx.left == left =>
        ctx.activeCellEditorOpt
      case _ =>
        findActiveCellEditorUnderPointer(
          top         = top,
          left        = left,
          scrollLeft  = scrollLeft,
          scrollTop   = scrollTop,
          pageXOffset = dom.window.pageXOffset,
          pageYOffset = dom.window.pageYOffset
        )
    }

  private[builder] def activeCellEditorCellBlockOpt(top: Double, left: Double): Option[Block] =
    activeCellEditorUnderPointerOpt(top, left)
      .flatMap(_.closestOpt(".fr-grid.fr-editable .fr-grid-td"))
      .flatMap(cellEl => BlockCache.cellCache.elems.find(_.el eq cellEl))

  private def findUnderPointerWithContext(
    containerCache : BlockCache,
    ctx            : PointerFrameContext
  ): Option[Block] =
    ctx.activeCellEditorOpt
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
          ctx.standaloneRowGridBodyOpt
            .flatMap(gridBodyEl => containerCache.elems.find(_.el.contains(gridBodyEl)))
      }
      .orElse {
        if (containerCache eq BlockCache.sectionGridCache)
          ctx.activeSectionGridBlockOpt
            .flatMap(active => containerCache.elems.find(_.el eq active.el))
        else
          None
      }
      .orElse(findInCache(containerCache, ctx.top, ctx.left))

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
  ): Unit =
    currentContainerTransition(
      containerCache = containerCache,
      onTransition   = { (oldBlockOpt, newBlockOpt) =>
        oldBlockOpt.foreach(wasCurrent)
        newBlockOpt.foreach(becomesCurrent)
      }
    )

  def currentContainerTransition(
    containerCache : BlockCache,
    onTransition   : (Option[Block], Option[Block]) => Unit
  ): Unit = {

    val notifyChange = notifyOnTransition(onTransition)
    onUnderPointerChange(() => {
      val newContainer =
        activeFrameContextOpt match {
          case Some(ctx) =>
            ctx.containerUnderPointer(containerCache)
          case None =>
            val top  = pointerPos.top  + Position.scrollTop
            val left = pointerPos.left + Position.scrollLeft
            val dialogVisible = dom.document.querySelectorAll("dialog[open]").length > 0
            if (dialogVisible || ContainerDnD.isDragging || RowEditor.isDragging || ControlDnD.isDragging)
              // Ignore container under the pointer if a dialog is visible or a container/row is being dragged
              None
            else
              findUnderPointer(containerCache, top, left)
        }
      notifyChange(newContainer)
    })
  }

  // Returns a function, which is expected to be called every time the value changes passing the new value, and which
  // will when appropriate notify the listener with the old and new value
  private def notifyOnTransition(
    onTransition : (Option[Block], Option[Block]) => Unit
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
            val prev = currentBlockOpt
            currentBlockOpt = newBlockOpt
            onTransition(prev, newBlockOpt)
          }
        case None =>
          if (currentBlockOpt.isDefined) {
            val prev = currentBlockOpt
            currentBlockOpt = None
            onTransition(prev, None)
          }
      }
    }
  }

  private val RepeatRegex = "repeat\\(([0-9]+), ([0-9.]+px)\\)".r

  // Get the height of each row track from an already-computed style
  def tracksWidthFromStyle(
    style       : dom.CSSStyleDeclaration,
    orientation : Orientation
  ): List[Double] = {
    val cssProperty = orientation match {
      case Orientation.Horizontal => "grid-template-rows"
      case Orientation.Vertical   => "grid-template-columns"
    }
    val cssValue = style.getPropertyValue(cssProperty)

    // In the value of the CSS property returned by the browser, replace `repeat(X Ypx)` by `X` times `Ypx`
    // Unlike other browsers, Edge 17 returns values that contains `repeat()`
    val cssValueExpanded =
      if (cssValue.contains("repeat("))
        RepeatRegex.replaceAllIn(cssValue, m => {
          val count = m.group(1).toInt
          val value = m.group(2)
          (1 to count).map(_ => value).mkString(" ")
        })
      else
        cssValue

    cssValueExpanded
      .splitTo[List]()
      .map(w => w.replace("px", ""))
      .flatMap(v => v.toDoubleOption) // https://github.com/orbeon/orbeon-forms/issues/3700
  }

  // Get the height of each row track
  def tracksWidth(
    gridBody    : html.Element,
    orientation : Orientation
  ): List[Double] =
    tracksWidthFromStyle(dom.window.getComputedStyle(gridBody), orientation)
}
