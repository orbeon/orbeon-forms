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
package org.orbeon.xforms

import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike

import scala.collection.mutable
import scala.scalajs.js


class CaseAnimationTest extends AnyFunSpecLike with CleanDocumentBody {

  private case class MockAnimation(
    target   : html.Element,
    fromFrame: js.Dynamic,
    toFrame  : js.Dynamic,
    finish   : () => Unit,
    var cancelled: Boolean = false
  )

  private val startedAnimations = mutable.ArrayBuffer.empty[MockAnimation]
  private var elementHeights    = Map.empty[html.Element, Double]
  private var origAnimate       : js.Any = js.undefined
  private var origGetBCR        : js.Any = js.undefined

  private val OpenHtml =
    """<span class="xforms-case-selected"><div id="content-1" class="fr-section-content xxforms-animate xforms-group"><span id="child-ctrl">Hello</span></div></span>"""

  private val ClosedHtml =
    """<span class="xforms-case-selected"></span>"""

  private val NonAnimatedCaseA =
    """<span class="xforms-case-selected"><div id="page-a">Page A</div></span>"""

  private val NonAnimatedCaseB =
    """<span class="xforms-case-selected"><div id="page-b">Page B</div></span>"""

  override protected def beforeEach(): Unit = {
    super.beforeEach()
    startedAnimations.clear()
    elementHeights = Map.empty

    val elemProto = js.Dynamic.global.Element.prototype
    origAnimate = elemProto.animate
    origGetBCR  = elemProto.getBoundingClientRect

    elemProto.animate = ({ (thisEl: html.Element, keyframes: js.Array[js.Dynamic], _: js.Any) =>
      var resolveFn: js.Any => Unit = _ => ()
      val finishedPromise = new js.Promise[js.Any]((resolve, _) => {
        resolveFn = (v: js.Any) => { resolve(v); () }
      })

      val mock = MockAnimation(
        target    = thisEl,
        fromFrame = keyframes(0),
        toFrame   = keyframes(1),
        finish    = () => resolveFn(())
      )
      startedAnimations += mock

      js.Dynamic.literal(
        finished = finishedPromise,
        cancel   = (() => {
          mock.cancelled = true
          resolveFn(())
        }): js.Function0[Unit]
      )
    }: js.ThisFunction2[html.Element, js.Array[js.Dynamic], js.Any, js.Object])

    elemProto.getBoundingClientRect = ({ (thisEl: html.Element) =>
      val h = elementHeights.getOrElse(thisEl, 120.0)
      js.Dynamic.literal(
        width  = 400.0,
        height = h,
        top    = 0.0,
        left   = 0.0,
        right  = 400.0,
        bottom = h
      )
    }: js.ThisFunction0[html.Element, js.Object])
  }

  override protected def afterEach(): Unit = {
    try {
      XFormsUI.flushActiveCaseAnimationsIn(dom.document.body)
      val elemProto = js.Dynamic.global.Element.prototype
      if (js.isUndefined(origAnimate))
        js.special.delete(elemProto, "animate")
      else
        elemProto.animate = origAnimate
      elemProto.getBoundingClientRect = origGetBCR
    } finally {
      super.afterEach()
    }
  }

  private def createSwitch(id: String, innerHTML: String, extraClasses: String = ""): html.Element = {
    val div = dom.document.createElement("div").asInstanceOf[html.Element]
    div.id = id
    div.className = s"xforms-control xforms-switch $extraClasses".trim
    div.innerHTML = innerHTML
    dom.document.body.appendChild(div)
    div
  }

  private def inBatch[A](f: => A): A = {
    XFormsUI.beginControlDetails()
    try f
    finally XFormsUI.endControlDetails()
  }

  describe("Full-update switch case animation") {

    it("animates expand from closed to open and runs init immediately") {
      val switchEl = createSwitch("sec-switch", ClosedHtml)
      var destroyed = false
      var initialized = false

      inBatch {
        val handled = XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = switchEl,
          innerHTML     = OpenHtml,
          onDestroy     = () => destroyed = true,
          onInitAndPost = () => initialized = true
        )
        assert(handled)
        assert(destroyed)
        assert(initialized)
        assert(dom.document.getElementByIdOpt("child-ctrl").isDefined)
      }

      assert(XFormsUI.hasActiveCaseAnimations)
      assert(startedAnimations.size == 1)
      val anim = startedAnimations.head
      assert(anim.target.id == "content-1")
      assert(anim.fromFrame.height.asInstanceOf[String] == "0px")
      assert(anim.toFrame.height.asInstanceOf[String] == "120px")
    }

    it("animates collapse from open to closed and defers destroy until animation completes") {
      val switchEl = createSwitch("sec-switch", OpenHtml)
      var destroyCalledWhileInDom: Option[Boolean] = None
      var initCalled = false

      inBatch {
        val handled = XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = switchEl,
          innerHTML     = ClosedHtml,
          onDestroy     = () => destroyCalledWhileInDom = Some(dom.document.getElementByIdOpt("child-ctrl").isDefined),
          onInitAndPost = () => initCalled = true
        )
        assert(handled)
      }

      // During collapse animation, old content stays in DOM with collapsing class + inert, and destroy hasn't run yet
      assert(XFormsUI.hasActiveCaseAnimations)
      assert(destroyCalledWhileInDom.isEmpty)
      assert(! initCalled)
      val contentEl = dom.document.getElementByIdT("content-1")
      assert(contentEl.hasClass(XFormsUI.CaseCollapsingClass))
      assert(contentEl.hasAttribute("inert"))
      assert(startedAnimations.size == 1)
      assert(startedAnimations.head.fromFrame.height.asInstanceOf[String] == "120px")
      assert(startedAnimations.head.toFrame.height.asInstanceOf[String] == "0px")

      // Flushing (same code path as animation completion) destroys while connected, then replaces with closed case
      XFormsUI.flushActiveCaseAnimationsIn(switchEl)
      assert(! XFormsUI.hasActiveCaseAnimations)
      assert(destroyCalledWhileInDom.contains(true))
      assert(initCalled)
      assert(dom.document.getElementByIdOpt("child-ctrl").isEmpty)
      assert(switchEl.childrenT.size == 1)
      assert(switchEl.childrenT.head.hasClass(XFormsUI.CaseSelectedClass))
      assert(switchEl.childrenT.head.childrenT.isEmpty)
    }

    it("reverses smoothly from mid-collapse to expand") {
      val switchEl = createSwitch("sec-switch", OpenHtml)
      var collapseDestroyed = false
      var expandInitialized = false

      inBatch {
        XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = switchEl,
          innerHTML     = ClosedHtml,
          onDestroy     = () => collapseDestroyed = true,
          onInitAndPost = () => ()
        )
      }
      assert(startedAnimations.size == 1)
      val collapsingEl = dom.document.getElementByIdT("content-1")
      elementHeights = Map(collapsingEl -> 55.0)

      inBatch {
        XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = switchEl,
          innerHTML     = OpenHtml,
          onDestroy     = () => (),
          onInitAndPost = () => expandInitialized = true
        )
      }

      assert(collapseDestroyed)
      assert(expandInitialized)
      assert(startedAnimations.head.cancelled)
      assert(startedAnimations.size == 2)
      assert(startedAnimations(1).fromFrame.height.asInstanceOf[String] == "55px")
      assert(startedAnimations(1).toFrame.height.asInstanceOf[String] == "120px")
    }

    it("reverses smoothly from mid-expand to collapse") {
      val switchEl = createSwitch("sec-switch", ClosedHtml)

      inBatch {
        XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = switchEl,
          innerHTML     = OpenHtml,
          onDestroy     = () => (),
          onInitAndPost = () => ()
        )
      }
      assert(startedAnimations.size == 1)
      val expandingEl = dom.document.getElementByIdT("content-1")
      elementHeights = Map(expandingEl -> 70.0)

      inBatch {
        XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = switchEl,
          innerHTML     = ClosedHtml,
          onDestroy     = () => (),
          onInitAndPost = () => ()
        )
      }

      assert(startedAnimations.head.cancelled)
      assert(startedAnimations.size == 2)
      assert(startedAnimations(1).fromFrame.height.asInstanceOf[String] == "70px")
      assert(startedAnimations(1).toFrame.height.asInstanceOf[String] == "0px")
    }

    it("flushes descendant collapsing switch when an ancestor is flushed") {
      val outer = dom.document.createElement("div").asInstanceOf[html.Element]
      outer.id = "outer-container"
      dom.document.body.appendChild(outer)

      val innerSwitch = dom.document.createElement("div").asInstanceOf[html.Element]
      innerSwitch.id = "inner-switch"
      innerSwitch.className = "xforms-control xforms-switch"
      innerSwitch.innerHTML = OpenHtml
      outer.appendChild(innerSwitch)

      var destroySawChildInDom = false

      inBatch {
        XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = innerSwitch,
          innerHTML     = ClosedHtml,
          onDestroy     = () => destroySawChildInDom = dom.document.getElementByIdOpt("child-ctrl").isDefined,
          onInitAndPost = () => ()
        )
      }
      assert(XFormsUI.hasActiveCaseAnimations)
      assert(! destroySawChildInDom)

      XFormsUI.flushActiveCaseAnimationsIn(outer)
      assert(! XFormsUI.hasActiveCaseAnimations)
      assert(destroySawChildInDom)
      assert(dom.document.getElementByIdOpt("child-ctrl").isEmpty)
    }

    it("does not animate non-relevant to relevant transition") {
      val switchEl = createSwitch("sec-switch", "")
      var initCalled = false

      inBatch {
        XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = switchEl,
          innerHTML     = OpenHtml,
          onDestroy     = () => (),
          onInitAndPost = () => initCalled = true
        )
      }

      assert(initCalled)
      assert(startedAnimations.isEmpty)
      assert(! XFormsUI.hasActiveCaseAnimations)
      assert(dom.document.getElementByIdOpt("child-ctrl").isDefined)
    }

    it("does not animate relevant to non-relevant transition") {
      val switchEl = createSwitch("sec-switch", OpenHtml)
      var destroyed = false

      inBatch {
        XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = switchEl,
          innerHTML     = "",
          onDestroy     = () => destroyed = true,
          onInitAndPost = () => ()
        )
      }

      assert(destroyed)
      assert(startedAnimations.isEmpty)
      assert(! XFormsUI.hasActiveCaseAnimations)
      assert(switchEl.innerHTML == "")
    }

    it("does not animate when switch is disabled") {
      val switchEl = createSwitch("sec-switch", OpenHtml, extraClasses = "xforms-disabled")

      inBatch {
        val handled = XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = switchEl,
          innerHTML     = ClosedHtml,
          onDestroy     = () => (),
          onInitAndPost = () => ()
        )
        assert(! handled)
      }

      assert(startedAnimations.isEmpty)
    }

    it("does not animate same-case full updates or non-animated switches") {
      val animatedSwitch = createSwitch("anim-switch", OpenHtml)
      inBatch {
        XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = animatedSwitch,
          innerHTML     = OpenHtml,
          onDestroy     = () => (),
          onInitAndPost = () => ()
        )
      }
      assert(startedAnimations.isEmpty)

      val plainSwitch = createSwitch("plain-switch", NonAnimatedCaseA)
      inBatch {
        XFormsUI.handleFullUpdateSwitchInnerHtml(
          switchEl      = plainSwitch,
          innerHTML     = NonAnimatedCaseB,
          onDestroy     = () => (),
          onInitAndPost = () => ()
        )
      }
      assert(startedAnimations.isEmpty)
      assert(dom.document.getElementByIdOpt("page-b").isDefined)
    }
  }
}
