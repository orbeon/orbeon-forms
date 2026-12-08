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
import org.orbeon.xforms.{Form, Page, XFormsXbl}
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike

import scala.scalajs.js
import scala.scalajs.js.Dynamic.global as g


class TabbableTest extends AnyFunSpecLike {

  private def ensureBrowserGlobals(): Unit = {
    Tabbable
    if (js.isUndefined(g.window.bowser))
      g.window.bowser = js.Dynamic.literal(osname = "macOS")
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
  }
}
