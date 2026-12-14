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
package org.orbeon.xbl

import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.rpc.ConfigurationProperties
import org.orbeon.xforms.{AjaxClient, Form, Page, XFormsXbl}
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.Assertion
import org.scalatest.funspec.AsyncFunSpecLike

import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.Dynamic.global as g


class TabbableTest extends AsyncFunSpecLike {

  implicit override def executionContext: ExecutionContext =
    org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.global

  private val TestConfig = ConfigurationProperties(
    sessionHeartbeatEnabled            = false,
    maxInactiveIntervalMillis          = 3600000L,
    sessionExpirationTriggerPercentage = 80,
    sessionExpirationMarginMillis      = 10000L,
    sessionId                          = "test-session",
    revisitHandling                    = "restore",
    delayBeforeIncrementalRequest      = 500,
    delayBeforeAjaxTimeout             = 30000L,
    internalShortDelay                 = 100,
    delayBeforeDisplayLoading          = 500,
    delayBeforeUploadProgressRefresh   = 2000,
    helpHandler                        = false,
    helpTooltip                        = false,
    showErrorDialog                    = false,
    loginPageDetectionRegexp           = None,
    retryDelayIncrement                = 5000,
    retryMaxDelay                      = 30000,
    useAria                            = true,
    resourcesVersioned                 = false,
    resourcesVersionNumber             = None,
    dateFormatInput                    = "[M]/[D]/[Y]",
    timeFormatInput                    = "[h]:[m]:[s] [P]"
  )

  private def flushMacrotasksF(turns: Int = 3): Future[Unit] = {
    def nextTurn(): Future[Unit] = {
      val promise = Promise[Unit]()
      dom.window.setTimeout(() => promise.success(()), 0)
      promise.future
    }
    if (turns <= 1) nextTurn()
    else nextTurn().flatMap(_ => flushMacrotasksF(turns - 1))
  }

  private def markPaneMounted(pane: html.Element): Unit = {
    val mountedMarker = dom.document.createElementT("span")
    mountedMarker.className = "fr-tabbable-mounted-marker xforms-hidden"
    pane.appendChild(mountedMarker)
  }

  private def withLazyTabbableFixture(thunk: (html.Element, html.Element, js.Dynamic) => Future[Assertion]): Future[Assertion] = {
    ensureBrowserGlobals()
    AjaxClient.configureDelays(TestConfig)
    AjaxClient.pause()
    AjaxClient.drainEventsForTest()

    val host = dom.document.createDivElement
    host.innerHTML =
      """
        |<form id="xforms-form" class="xforms-form">
        |  <div id="test-tabs" class="xbl-component xbl-javascript-lifecycle xbl-fr-tabbable">
        |    <div>
        |      <ul class="nav nav-tabs">
        |        <li id="tab-1-li" class="active xforms-dnd-item"><a data-toggle="tabbable">Tab 1</a></li>
        |        <li id="tab-2-li" class="xforms-dnd-item"><a data-toggle="tabbable">Tab 2</a></li>
        |        <li id="tab-3-li" class="xforms-dnd-item"><a data-toggle="tabbable">Tab 3</a></li>
        |      </ul>
        |      <div class="tab-content">
        |        <div id="tab-1-pane" class="tab-pane active">
        |          <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="1"></span>
        |          <span class="fr-tabbable-mounted-marker xforms-hidden"></span>
        |        </div>
        |        <div id="tab-2-pane" class="tab-pane">
        |          <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="2"></span>
        |        </div>
        |        <div id="tab-3-pane" class="tab-pane">
        |          <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="3"></span>
        |        </div>
        |      </div>
        |    </div>
        |  </div>
        |</form>
        |""".stripMargin
    dom.document.body.appendChild(host)

    val formElem = host.querySelectorT("#xforms-form").asInstanceOf[html.Form]
    val form = new Form(
      uuid                           = "test-uuid",
      elem                           = formElem,
      ns                             = "",
      contextAndNamespaceOpt         = None,
      orbeonClientOpt                = None,
      xformsServerPath               = "/xforms-server",
      xformsServerSubmitActionPath   = None,
      xformsServerSubmitResourcePath = None,
      xformsServerUploadPath         = "/xforms-server/upload",
      repeatTreeChildToParent        = js.Dictionary.empty,
      repeatTreeParentToAllChildren  = js.Dictionary.empty,
      repeatIndexes                  = js.Dictionary.empty,
      xblInstances                   = js.Array(),
      configuration                  = TestConfig
    )
    Page.registerForm("xforms-form", form)

    val tabsElem     = host.querySelectorT("#test-tabs")
    val companionOpt = XFormsXbl.findInstanceForControl(tabsElem)
    val companion    = companionOpt.get.asInstanceOf[js.Dynamic]

    def cleanup(): Unit = {
      companionOpt.foreach(_.destroy())
      AjaxClient.drainEventsForTest()
      AjaxClient.unpause()
      Page.unregisterForm(form)
      dom.document.body.removeChild(host)
    }

    val resultF =
      try thunk(host, tabsElem, companion)
      catch {
        case t: Throwable =>
          cleanup()
          throw t
      }

    resultF.andThen { case _ => cleanup() }
  }

  private def ensureBrowserGlobals(): Unit = {
    Tabbable
    if (js.isUndefined(g.window.bowser))
      g.window.bowser = js.Dynamic.literal(
        parse = ((_: String) => js.Dynamic.literal(
          browser  = js.Dynamic.literal(),
          os       = js.Dynamic.literal(name = "macOS"),
          platform = js.Dynamic.literal(`type` = "desktop")
        )): js.Function1[String, js.Any]
      )
    if (js.isUndefined(g.window.Mousetrap))
      g.window.Mousetrap = js.Dynamic.literal(prototype = js.Dynamic.literal())
    if (js.isUndefined(g.ORBEON))
      g.ORBEON = new js.Object
    if (js.isUndefined(g.ORBEON.bootstrap))
      g.ORBEON.bootstrap = js.Dynamic.literal(
        Tooltip = js.Dynamic.literal(
          getInstance         = (() => null): js.Function0[js.Any],
          getOrCreateInstance = (() => js.Dynamic.literal(dispose = (() => ()): js.Function0[Unit])): js.Function0[js.Any]
        )
      )
  }

  describe("Tabbable lazy tab detection and selectTabById") {

    it("detects unmounted vs mounted lazy tab panes using static 1-based data-fr-tab-position") {
      val host = dom.document.createDivElement
      host.innerHTML =
        """
          |<div id="non-lazy-pane" class="tab-pane"></div>
          |<div id="mounted-pane" class="tab-pane active">
          |  <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="1" data-fr-tab-id="system-tab"></span>
          |  <span class="fr-tabbable-mounted-marker xforms-hidden"></span>
          |</div>
          |<div id="unmounted-pane" class="tab-pane">
          |  <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="16" data-fr-tab-id="pdf-tab"></span>
          |</div>
          |""".stripMargin
      dom.document.body.appendChild(host)
      try {
        val nonLazyPane   = host.querySelectorT("#non-lazy-pane")
        val mountedPane   = host.querySelectorT("#mounted-pane")
        val unmountedPane = host.querySelectorT("#unmounted-pane")

        assert(Tabbable.unmountedTabPositionOpt(nonLazyPane).isEmpty)
        assert(Tabbable.unmountedTabPositionOpt(mountedPane).isEmpty)
        assert(Tabbable.unmountedTabPositionOpt(unmountedPane).contains("16"))

        val mountedMarker = dom.document.createElementT("span")
        mountedMarker.className = "fr-tabbable-mounted-marker xforms-hidden"
        unmountedPane.appendChild(mountedMarker)

        assert(Tabbable.unmountedTabPositionOpt(unmountedPane).isEmpty)
      } finally {
        dom.document.body.removeChild(host)
      }
    }

    it("detects unmounted vs mounted repeated lazy tab panes using compound <tabPos>-<repeatPos> tokens") {
      val host = dom.document.createDivElement
      host.innerHTML =
        """
          |<div id="repeat-pane-1" class="tab-pane active">
          |  <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="1-1"></span>
          |  <span class="fr-tabbable-mounted-marker xforms-hidden"></span>
          |</div>
          |<div id="repeat-pane-2" class="tab-pane">
          |  <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="1-2"></span>
          |</div>
          |""".stripMargin
      dom.document.body.appendChild(host)
      try {
        val repeatPane1 = host.querySelectorT("#repeat-pane-1")
        val repeatPane2 = host.querySelectorT("#repeat-pane-2")

        assert(Tabbable.unmountedTabPositionOpt(repeatPane1).isEmpty)
        assert(Tabbable.unmountedTabPositionOpt(repeatPane2).contains("1-2"))
      } finally {
        dom.document.body.removeChild(host)
      }
    }

    it("selects visible tabs by tab-id even when earlier tabs are hidden") {
      ensureBrowserGlobals()

      val host = dom.document.createDivElement
      host.innerHTML =
        """
          |<form id="xforms-form" class="xforms-form">
          |  <div id="test-tabs" class="xbl-component xbl-javascript-lifecycle xbl-fr-tabbable">
          |    <div class="tabs-left">
          |      <ul class="nav nav-tabs">
          |        <li id="system-li" class="xforms-hidden xforms-dnd-item"><a data-toggle="tabbable">System</a></li>
          |        <li id="appearance-li" class="active xforms-dnd-item"><a data-toggle="tabbable">Appearance</a></li>
          |        <li id="buttons-li" class="xforms-dnd-item"><a data-toggle="tabbable">Detail Buttons</a></li>
          |      </ul>
          |      <div class="tab-content">
          |        <div id="test-tabs≡system-tab" class="tab-pane xforms-disabled">
          |          <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="1" data-fr-tab-id="system-tab"></span>
          |          <span class="fr-tabbable-mounted-marker xforms-hidden"></span>
          |        </div>
          |        <div id="test-tabs≡appearance-tab" class="tab-pane active">
          |          <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="2" data-fr-tab-id="appearance-tab"></span>
          |          <span class="fr-tabbable-mounted-marker xforms-hidden"></span>
          |        </div>
          |        <div id="test-tabs≡detail-buttons-tab" class="tab-pane">
          |          <span class="fr-tabbable-tab-marker xforms-hidden" data-fr-tab-position="8" data-fr-tab-id="detail-buttons-tab"></span>
          |          <span class="fr-tabbable-mounted-marker xforms-hidden"></span>
          |        </div>
          |      </div>
          |    </div>
          |  </div>
          |</form>
          |""".stripMargin
      dom.document.body.appendChild(host)

      val formElem     = host.querySelectorT("#xforms-form").asInstanceOf[html.Form]
      val dummyForm    = js.Dynamic.literal(uuid = "test-uuid", elem = formElem, xblInstances = js.Array()).asInstanceOf[Form]
      Page.registerForm("xforms-form", dummyForm)

      val tabsElem     = host.querySelectorT("#test-tabs")
      val appearanceLi = host.querySelectorT("#appearance-li")
      val buttonsLi    = host.querySelectorT("#buttons-li")
      val buttonsPane  = host.querySelectorT("[id$='detail-buttons-tab']")

      val companionOpt = XFormsXbl.findInstanceForControl(tabsElem)
      try {
        val companion = companionOpt.get
        companion.asInstanceOf[js.Dynamic].selectTabById("detail-buttons-tab")

        assert(! appearanceLi.hasClass("active"))
        assert(buttonsLi.hasClass("active"))
        assert(buttonsPane.hasClass("active"))
      } finally {
        companionOpt.foreach(_.destroy())
        Page.unregisterForm(dummyForm)
        dom.document.body.removeChild(host)
      }
    }

    it("keeps the previous mounted pane visible while an unmounted lazy tab mounts and swaps once processed") {
      withLazyTabbableFixture { (host, tabsElem, companion) =>
        val tab1Li     = host.querySelectorT("#tab-1-li")
        val tab2Li     = host.querySelectorT("#tab-2-li")
        val tab1Pane   = host.querySelectorT("#tab-1-pane")
        val tab2Pane   = host.querySelectorT("#tab-2-pane")
        val tabContent = host.querySelectorT(".tab-content")

        var selectedTabPositions = List.empty[Int]
        tabsElem.addEventListener(
          Tabbable.TabSelectedEvent,
          (e: dom.Event) => selectedTabPositions = selectedTabPositions :+ e.asInstanceOf[dom.CustomEvent].detail.asInstanceOf[Int]
        )

        companion.selectTab(1)

        // Header switches immediately, while the previous mounted pane remains visible during mount
        assert(! tab1Li.hasClass("active"))
        assert(tab2Li.hasClass("active"))
        assert(tab1Pane.hasClass("active"))
        assert(! tab2Pane.hasClass("active"))
        assert(tabContent.hasClass("fr-tabbable-loading"))
        assert(tabContent.hasAttribute("inert"))
        assert(tabContent.getAttribute("aria-busy") == "true")
        assert(selectedTabPositions.isEmpty)

        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(e => (e.eventName, e.properties.get("tab-position"))) == List((Tabbable.MountTabEvent, Some("2"))))

        // Simulate server mounting tab 2 and completing response processing
        markPaneMounted(tab2Pane)
        AjaxClient.ajaxResponseProcessed.fire(new AjaxClient.AjaxResponseDetails(dom.document, "xforms-form"))

        flushMacrotasksF().map { _ =>
          assert(! tab1Pane.hasClass("active"))
          assert(tab2Pane.hasClass("active"))
          assert(! tabContent.hasClass("fr-tabbable-loading"))
          assert(! tabContent.hasAttribute("inert"))
          assert(! tabContent.hasAttribute("aria-busy"))
          assert(selectedTabPositions == List(1))
        }
      }
    }

    it("activates only the latest requested unmounted tab when clicking across multiple unmounted tabs") {
      withLazyTabbableFixture { (host, _, companion) =>
        val tab2Li     = host.querySelectorT("#tab-2-li")
        val tab3Li     = host.querySelectorT("#tab-3-li")
        val tab1Pane   = host.querySelectorT("#tab-1-pane")
        val tab2Pane   = host.querySelectorT("#tab-2-pane")
        val tab3Pane   = host.querySelectorT("#tab-3-pane")
        val tabContent = host.querySelectorT(".tab-content")

        companion.selectTab(1)
        companion.selectTab(2)

        assert(! tab2Li.hasClass("active"))
        assert(tab3Li.hasClass("active"))
        assert(tab1Pane.hasClass("active"))
        assert(! tab2Pane.hasClass("active"))
        assert(! tab3Pane.hasClass("active"))
        assert(tabContent.hasClass("fr-tabbable-loading"))

        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(_.properties.get("tab-position")) == List(Some("2"), Some("3")))

        markPaneMounted(tab2Pane)
        markPaneMounted(tab3Pane)
        AjaxClient.ajaxResponseProcessed.fire(new AjaxClient.AjaxResponseDetails(dom.document, "xforms-form"))

        flushMacrotasksF().map { _ =>
          assert(! tab1Pane.hasClass("active"))
          assert(! tab2Pane.hasClass("active"))
          assert(tab3Pane.hasClass("active"))
          assert(! tabContent.hasClass("fr-tabbable-loading"))
        }
      }
    }

    it("cancels a pending lazy pane switch when switching back to an already mounted tab") {
      withLazyTabbableFixture { (host, _, companion) =>
        val tab1Li     = host.querySelectorT("#tab-1-li")
        val tab2Li     = host.querySelectorT("#tab-2-li")
        val tab1Pane   = host.querySelectorT("#tab-1-pane")
        val tab2Pane   = host.querySelectorT("#tab-2-pane")
        val tabContent = host.querySelectorT(".tab-content")

        companion.selectTab(1)
        assert(tabContent.hasClass("fr-tabbable-loading"))

        // Switch back to already-mounted tab 1 before tab 2 finishes mounting
        companion.selectTab(0)

        assert(tab1Li.hasClass("active"))
        assert(! tab2Li.hasClass("active"))
        assert(tab1Pane.hasClass("active"))
        assert(! tab2Pane.hasClass("active"))
        assert(! tabContent.hasClass("fr-tabbable-loading"))
        assert(! tabContent.hasAttribute("inert"))

        AjaxClient.drainEventsForTest()
        markPaneMounted(tab2Pane)
        AjaxClient.ajaxResponseProcessed.fire(new AjaxClient.AjaxResponseDetails(dom.document, "xforms-form"))

        flushMacrotasksF().map { _ =>
          assert(tab1Li.hasClass("active"))
          assert(tab1Pane.hasClass("active"))
          assert(! tab2Pane.hasClass("active"))
          assert(! tabContent.hasClass("fr-tabbable-loading"))
        }
      }
    }

    it("re-attaches activation without firing a duplicate mount when re-selecting an in-flight tab") {
      withLazyTabbableFixture { (host, _, companion) =>
        val tab1Pane   = host.querySelectorT("#tab-1-pane")
        val tab2Pane   = host.querySelectorT("#tab-2-pane")
        val tabContent = host.querySelectorT(".tab-content")

        companion.selectTab(1)
        companion.selectTab(0)
        companion.selectTab(1)

        // Still only one mount event queued for tab 2
        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(_.properties.get("tab-position")) == List(Some("2")))
        assert(tab1Pane.hasClass("active"))
        assert(! tab2Pane.hasClass("active"))
        assert(tabContent.hasClass("fr-tabbable-loading"))

        markPaneMounted(tab2Pane)
        AjaxClient.ajaxResponseProcessed.fire(new AjaxClient.AjaxResponseDetails(dom.document, "xforms-form"))

        flushMacrotasksF().map { _ =>
          assert(! tab1Pane.hasClass("active"))
          assert(tab2Pane.hasClass("active"))
          assert(! tabContent.hasClass("fr-tabbable-loading"))
        }
      }
    }
  }
}
