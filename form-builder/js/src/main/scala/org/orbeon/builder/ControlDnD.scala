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

import org.orbeon.builder.rpc.FormBuilderRpcClient
import org.orbeon.facades.{Dragula, DragulaOptions}
import org.orbeon.fr.DropIndicatorDnD.*
import org.orbeon.oxf.fr.ControlOps
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.{AjaxClient, AjaxEvent, XFormsUI}
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*

import scala.scalajs.js
import scala.scalajs.js.UndefOr


object ControlDnD {

  private val CopyClass                 = "fb-dnd-copy"
  private val MoveClass                 = "fb-dnd-move"
  private val ControlDndDraggingClass   = "fb-control-dnd-dragging"
  private val ControlDndCopyClass       = "fb-control-dnd-copy"
  private val ControlDndSourceCellClass = "fb-control-dnd-source-cell"
  private val ControlDndMirrorClass     = "fb-control-dnd-mirror"

  private var initialized   : Boolean              = false
  private var dragging      : Boolean              = false
  private var sourceCellOpt : Option[html.Element] = None
  private var ghostElOpt    : Option[html.Element] = None
  private var lastClientX   : Double               = 0.0
  private var lastClientY   : Double               = 0.0

  private val onDragMouseMoveFn: js.Function1[dom.MouseEvent, Unit] = (event: dom.MouseEvent) => {
    lastClientX = event.clientX
    lastClientY = event.clientY
    ghostElOpt.foreach(updatePillGhost(_, lastClientX, lastClientY))
  }

  def isDragging: Boolean = dragging

  private def createControlGhost(el: html.Element, source: html.Element, isToolboxInsert: Boolean): html.Element = {
    val hostEl = overlayHostEl(el)
    if (isToolboxInsert) {
      val labelClone = el.cloneNode(deep = true).asInstanceOf[html.Element]
      labelClone.querySelectorAllT("kbd").foreach(_.remove())
      val labelText = Option(labelClone.textContent).getOrElse("").trimAllToEmpty
      val ghostEl   = createPillGhost(hostEl, "fa-plus", labelText, List("fb-canvas-dnd"))
      el.querySelectorOpt("button i, button img").foreach { srcIcon =>
        val iconClone = srcIcon.cloneNode(deep = true).asInstanceOf[html.Element]
        if (iconClone.tagName.equalsIgnoreCase("i") && ! iconClone.classList.contains("fa-fw"))
          iconClone.classList.add("fa-fw")
        ghostEl.querySelectorOpt("i").foreach(existing => ghostEl.replaceChild(iconClone, existing))
      }
      ghostEl
    } else {
      val isSeparateLabel = ControlEditor.isSeparateLabelElem(el)
      val controlName =
        if (isSeparateLabel)
          ControlOps.controlNameFromSeparateLabelIdOpt(el.id).getOrElse(el.id)
        else
          ControlOps.controlNameFromIdOpt(el.id).getOrElse(el.id)

      val labelText =
        if (isSeparateLabel) {
          val suffix =
            dom.document
              .querySelectorOpt(".fb-control-editor-top .fb-separate-label-suffix")
              .flatMap(XFormsUI.getCurrentValue(_).toOption)
              .filter(_.nonEmpty)
              .getOrElse("label")
          Option(el.textContent)
            .flatMap(_.trimAllToOpt)
            .map(l => s"$l ($controlName · $suffix)")
            .getOrElse(s"$controlName ($suffix)")
        } else {
          val labelOpt =
            el.querySelectorOpt(".xforms-label")
              .flatMap(l => Option(l.textContent))
              .flatMap(_.trimAllToOpt)
              .orElse(
                source
                  .closestOpt(".fr-grid")
                  .flatMap(_.querySelectorOpt(s".fr-grid-td > .xforms-label[id$$='${ControlOps.labelId(controlName)}']"))
                  .flatMap(l => Option(l.textContent))
                  .flatMap(_.trimAllToOpt)
              )
          labelOpt.filter(_ != controlName).map(l => s"$l ($controlName)").getOrElse(controlName)
        }

      val iconClass = if (el.hasClass(CopyClass)) "fa-clone" else "fa-grip-vertical"
      createPillGhost(hostEl, iconClass, labelText, List("fb-canvas-dnd"))
    }
  }

  def init(): Unit =
    if (! initialized) {
      initialized = true

      var shiftPressed = false

      // Surprisingly, `event.shiftKey` can be `undefined`
      def updateShiftPressed(event: dom.KeyboardEvent): Unit =
        shiftPressed = event.shiftKey.asInstanceOf[js.UndefOr[Boolean]].getOrElse(false)

      dom.document.addEventListener("keyup"  , updateShiftPressed _)
      dom.document.addEventListener("keydown", updateShiftPressed _)
      dom.document.addEventListener("mousedown", (event: dom.MouseEvent) => {
        lastClientX = event.clientX
        lastClientY = event.clientY
      })

      val controlMoverCopier = Dragula(
        js.Array(),
        new DragulaOptions {

          override def isContainer(el: html.Element): UndefOr[Boolean] =
            el.hasClass("fr-grid-td")

          override def moves(el: html.Element, source: html.Element, handle: html.Element, sibling: html.Element): UndefOr[Boolean] =
            handle.hasClass("fb-control-handle")

          // Can only drop into an empty cell (and for a separate label, only within the same grid)
          override def accepts(el: html.Element, target: html.Element, source: html.Element, sibling: html.Element): UndefOr[Boolean] = {
            val isTargetEmpty =
              target
                .querySelectorOpt(":scope > :not(.gu-mirror, .gu-transit, .fb-control-editor-left, .fb-control-editor-right, .fb-control-editor-top, .fb-control-cell-badges)")
                .isEmpty
            val isGridAllowed =
              ! ControlEditor.isSeparateLabelElem(el) ||
                (target.closestOpt(".fr-grid") == source.closestOpt(".fr-grid"))
            isTargetEmpty && isGridAllowed
          }

          override def copy(el: html.Element, source: html.Element): UndefOr[Boolean] = {
            val doCopy = shiftPressed && ! ControlEditor.isSeparateLabelElem(el)
            el.classList.add(if (doCopy) CopyClass else MoveClass)
            doCopy
          }
        }
      )

      // It seems Dragula calls `onDrop` even if the target doesn't accept a drop, but in that case `target` is `null`
      controlMoverCopier.onDrop((el: html.Element, target: html.Element, source: html.Element, sibling: html.Element) =>
        if (target ne null)
          FormBuilderRpcClient.api.controlDnD(el.id, target.id, el.hasClass(CopyClass))
      )

      val controlInserter = Dragula(
        js.Array(),
        new DragulaOptions {

          override def isContainer(el: html.Element): UndefOr[Boolean] =
            (
              (el ne null)                                       &&
              el.parentElementOpt.exists(_.hasClass("fb-tools")) &&
              el.hasClass("fb-tool")
            ) || el.hasClass("fr-grid-td")

          override def moves(el: html.Element, source: html.Element, handle: html.Element, sibling: html.Element): UndefOr[Boolean] =
              (handle ne null)                                   &&
              handle.closestOpt(".btn").nonEmpty                 &&
              handle.closestOpt(".fb-insert-control").nonEmpty

          // Can only drop into an empty cell
          override def accepts(el: html.Element, target: html.Element, source: html.Element, sibling: html.Element): UndefOr[Boolean] =
            target.querySelectorOpt(":scope > :not(.gu-mirror, .gu-transit, .fb-control-editor-left, .fb-control-editor-right, .fb-control-editor-top, .fb-control-cell-badges)").isEmpty

          override def copy(el: html.Element, source: html.Element): UndefOr[Boolean] = {
            el.classList.add(CopyClass)
            true
          }
        }
      )

      List((controlMoverCopier, false), (controlInserter, true)).foreach { case (drake, isToolboxInsert) =>
        drake.onCloned { (clone, _, cloneType) =>
          clone
            .querySelectorAllT(".fb-control-editor-left, .fb-control-editor-right, .fb-control-editor-top")
            .foreach(_.remove())
          if (cloneType == "mirror") {
            clone.classList.add(ControlDndMirrorClass)
            clone.style.display = "none"
          }
        }

        drake.onDrag { (el, source) =>
          dragging = true
          if (! el.hasClass(CopyClass) && source.hasClass("fr-grid-td")) {
            source.classList.add(ControlDndSourceCellClass)
            sourceCellOpt = Some(source)
          }
          val rootEl = orbeonRootEl
          rootEl.classList.add(DraggingRootClass)
          if (el.hasClass(CopyClass))
            rootEl.classList.add(ControlDndCopyClass)
          dom.document.querySelectorOpt(".fb-main").foreach(_.classList.add(ControlDndDraggingClass))
          ControlEditor.mask()
          RowEditor.mask()
          SectionGridEditor.hideEditors()
          SectionLabelEditor.cancelHoverAndHint()
          GridWallDnD.hideWalls()
          QuickInsert.hideCellButton()
          Position.notifyUnderPointerChange()

          val ghostEl = createControlGhost(el, source, isToolboxInsert)
          updatePillGhost(ghostEl, lastClientX, lastClientY)
          ghostElOpt = Some(ghostEl)
          dom.document.addEventListener("mousemove", onDragMouseMoveFn)
        }

        drake.onDragend { el =>
          dragging = false
          dom.document.removeEventListener("mousemove", onDragMouseMoveFn)
          ghostElOpt.foreach(g => Option(g.parentNode).foreach(_.removeChild(g)))
          ghostElOpt = None
          el.classList.remove(CopyClass)
          el.classList.remove(MoveClass)
          sourceCellOpt.foreach(_.classList.remove(ControlDndSourceCellClass))
          sourceCellOpt = None
          val rootEl = orbeonRootEl
          rootEl.classList.remove(DraggingRootClass)
          rootEl.classList.remove(ControlDndCopyClass)
          dom.document.querySelectorOpt(".fb-main").foreach(_.classList.remove(ControlDndDraggingClass))
          RowEditor.unmask()
          ControlEditor.unmask()
          Position.notifyOffsetMayHaveChanged()
        }
      }

      controlInserter.onDrop((el: html.Element, target: html.Element, source: html.Element, sibling: html.Element) => {
        // It seems Dragula calls `onDrop` even if the target doesn't accept a drop, but in that case `target` is `null`
        if (target ne null) {

          // Don't leave toolbox button inside the cell
          target.removeChild(el)

          // Activate target cell
          AjaxClient.fireEvent(
            AjaxEvent(
              eventName = DomEventNames.DOMActivate,
              targetId  = target.id
            )
          )

          // Insert the control into the current cell as if by clicking the toolbox button
          AjaxClient.fireEvent(
            AjaxEvent(
              eventName = DomEventNames.DOMActivate,
              targetId  = el.querySelector(".xforms-trigger").id
            )
          )
        }
      })
    }
}
