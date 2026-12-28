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
package org.orbeon.builder

import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html

import scala.scalajs.js


object ControlSettingsToolbar {

  import Private.*

  def init(): Unit =
    DomSupport.onElementFoundOrAdded(dom.document.body, ToolbarSelector, initToolbar)

  private object Private {

    val ToolbarSelector     = ".fb-control-settings-toolbar"
    val ScrollSelector      = ".fb-toolbar-scroll"
    val ScrollLeftSelector  = ".fb-toolbar-scroll-left"
    val ScrollRightSelector = ".fb-toolbar-scroll-right"
    val OverflowLeftClass   = "fb-toolbar-overflow-left"
    val OverflowRightClass  = "fb-toolbar-overflow-right"
    val InitializedAttr     = "data-fb-toolbar-scroll-initialized"

    def initToolbar(toolbarElem: html.Element): Unit = {
      if (toolbarElem.hasAttribute(InitializedAttr))
        return
      toolbarElem.setAttribute(InitializedAttr, "true")

      toolbarElem.querySelectorOpt(ScrollSelector).foreach { scrollElem =>
        var rafScheduled = false

        def updateOverflowState(): Unit = {
          val maxScrollLeft  = scrollElem.scrollWidth - scrollElem.clientWidth
          val canScrollLeft  = scrollElem.scrollLeft > 1
          val canScrollRight = maxScrollLeft - scrollElem.scrollLeft > 1
          toolbarElem.toggleClass(OverflowLeftClass,  canScrollLeft)
          toolbarElem.toggleClass(OverflowRightClass, canScrollRight)
        }

        def scheduleUpdate(): Unit =
          if (! rafScheduled) {
            rafScheduled = true
            dom.window.requestAnimationFrame { _ =>
              rafScheduled = false
              updateOverflowState()
            }
          }

        def scrollByDirection(direction: Int): Unit = {
          val step = math.max(120.0, scrollElem.clientWidth * 0.5) * direction
          val dyn  = scrollElem.asInstanceOf[js.Dynamic]
          if (! js.isUndefined(dyn.scrollBy))
            dyn.scrollBy(js.Dynamic.literal(left = step, behavior = "smooth"))
          else
            scrollElem.scrollLeft += step
        }

        scrollElem.addEventListener("scroll", (_: dom.Event) => updateOverflowState())

        scrollElem.addEventListener("wheel", (event: dom.Event) => {
          val wheelEvent = event.asInstanceOf[dom.WheelEvent]
          if (
            scrollElem.scrollWidth > scrollElem.clientWidth + 1 &&
            wheelEvent.deltaY != 0 &&
            wheelEvent.deltaX == 0
          ) {
            wheelEvent.preventDefault()
            scrollElem.scrollLeft += wheelEvent.deltaY
          }
        })

        scrollElem.addEventListener("focusin", (event: dom.Event) =>
          event.target match {
            case elem: html.Element
              if scrollElem.scrollWidth > scrollElem.clientWidth + 1 &&
                 ! js.isUndefined(elem.asInstanceOf[js.Dynamic].scrollIntoView) =>
              elem.asInstanceOf[js.Dynamic].scrollIntoView(
                js.Dynamic.literal(inline = "nearest", block = "nearest")
              )
            case _ =>
          }
        )

        toolbarElem.querySelectorOpt(ScrollLeftSelector).foreach { btn =>
          btn.addEventListener("click", (_: dom.Event) => scrollByDirection(-1))
        }
        toolbarElem.querySelectorOpt(ScrollRightSelector).foreach { btn =>
          btn.addEventListener("click", (_: dom.Event) => scrollByDirection(1))
        }

        if (! js.isUndefined(dom.window.asInstanceOf[js.Dynamic].ResizeObserver)) {
          val resizeObserver = new dom.ResizeObserver((_, _) => scheduleUpdate())
          resizeObserver.observe(scrollElem)
        }

        val mutationObserver = new dom.MutationObserver((_, _) => scheduleUpdate())
        mutationObserver.observe(
          scrollElem,
          new dom.MutationObserverInit {
            childList       = true
            subtree         = true
            attributes      = true
            attributeFilter = js.Array("class", "style")
          }
        )

        scheduleUpdate()
      }
    }
  }
}
