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

import io.circe.generic.auto.*
import io.circe.syntax.*
import org.orbeon.date.{AmPmFormat, DateFormat, DateFormatComponent, IsoDate, IsoTime, TimeFormat}
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xbl.{DateExternalValue, TimeExternalValue}
import org.orbeon.xforms.facade.XBLCompanion
import org.orbeon.xforms.rpc.ConfigurationProperties
import org.scalajs.dom
import org.scalajs.dom.{MouseEvent, UIEvent, html}
import org.scalatest.funspec.AnyFunSpecLike

import scala.scalajs.js


object KeyboardShortcutsTest {

  if (js.isUndefined(js.Dynamic.global.window.bowser))
    js.Dynamic.global.window.bowser = js.Dynamic.literal(
      parse = ((_: String) => js.Dynamic.literal(
        browser  = js.Dynamic.literal(),
        os       = js.Dynamic.literal(name = "macOS"),
        platform = js.Dynamic.literal(`type` = "desktop")
      )): js.Function1[String, js.Any]
    )

  private var committedCount = 0

  private class TestCommitCompanion(containerElem: html.Element) extends XBLCompanion {
    override def xformsCommitCurrentValue(): Unit = {
      committedCount += 1
      val input = containerElem.querySelectorT("input").asInstanceOf[html.Input]
      AjaxClient.fireEvent(
        AjaxEvent(
          eventName  = EventNames.XXFormsValue,
          targetId   = containerElem.id,
          properties = Map("value" -> input.value)
        )
      )
    }
  }

  XFormsXbl.declareCompanion("test|commit-input", js.constructorOf[TestCommitCompanion])

  // Ensure `fr|date` and `fr|time` companions are registered
  org.orbeon.xbl.Date
  org.orbeon.xbl.Time
}

class KeyboardShortcutsTest extends AnyFunSpecLike with CleanDocumentBody {

  import KeyboardShortcutsTest.*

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

  private def withTestForm(bodyHtml: String)(thunk: (html.Form, html.Button) => Unit): Unit = {
    AjaxClient.configureDelays(TestConfig)
    AjaxClient.pause()
    AjaxClient.drainEventsForTest()

    val formElem = dom.document.createFormElement
    formElem.id        = "xforms-form"
    formElem.className = Constants.FormClass
    formElem.innerHTML =
      bodyHtml +
      """<span id="save-trigger" class="xforms-control xforms-trigger"><button id="save-button" type="button">Save</button></span>"""
    dom.document.body.appendChild(formElem)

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

    val events = new EventListenerSupport {}
    events.addJsListener(formElem, DomEventNames.Change, (e: UIEvent)    => XFormsUiEventHandlers.change(e))
    events.addJsListener(formElem, DomEventNames.Click,  (e: MouseEvent) => XFormsUiEventHandlers.click(e))

    val saveButton = formElem.querySelectorT("#save-button").asInstanceOf[html.Button]

    try {
      thunk(formElem, saveButton)
    } finally {
      events.clearAllListeners()
      AjaxClient.drainEventsForTest()
      form.xblInstances.foreach(_.destroy())
      Page.unregisterForm(form)
    }
  }

  describe("KeyboardShortcuts.flushActiveElementAndClick") {

    it("flushes a plain focused `xf:input` before activating the shortcut button while preserving focus") {
      withTestForm(
        """<span id="my-input" class="xforms-control xforms-input"><input id="my-input-field" type="text" value="initial"></span>"""
      ) { (formElem, saveButton) =>
        val input = formElem.querySelectorT("#my-input-field").asInstanceOf[html.Input]
        input.focus()
        input.value = "updated"

        KeyboardShortcuts.flushActiveElementAndClick(saveButton)

        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(e => (e.eventName, e.targetIdOpt)) == List(
          (EventNames.XXFormsValue, Some("my-input")),
          (EventNames.DOMActivate,  Some("save-trigger"))
        ))
        assert(queued.head.properties.get("value").contains("updated"))
        assert(dom.document.activeElement == input)
      }
    }

    it("commits a `javascript-lifecycle` XBL companion via `xformsCommitCurrentValue` before activating the button") {
      committedCount = 0
      withTestForm(
        """<span id="my-xbl" class="xbl-component xbl-test-commit-input xbl-javascript-lifecycle"><input id="my-xbl-field" type="text" value="10"></span>"""
      ) { (formElem, saveButton) =>
        val xblElem = formElem.querySelectorT("#my-xbl")
        val _       = XFormsXbl.findInstanceForControl(xblElem)
        val input   = formElem.querySelectorT("#my-xbl-field").asInstanceOf[html.Input]

        input.focus()
        input.value = "20"

        KeyboardShortcuts.flushActiveElementAndClick(saveButton)

        assert(committedCount == 1)
        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(e => (e.eventName, e.targetIdOpt)) == List(
          (EventNames.XXFormsValue, Some("my-xbl")),
          (EventNames.DOMActivate,  Some("save-trigger"))
        ))
        assert(queued.head.properties.get("value").contains("20"))
        assert(dom.document.activeElement == input)
      }
    }

    it("commits native-picker `fr:date` edits before activating the shortcut button without moving focus") {
      withTestForm(
        """<span id="my-date" class="xbl-component xbl-fr-date xbl-javascript-lifecycle"><span class="fr-native-picker-always"><input id="my-date-field" type="text"></span></span>"""
      ) { (formElem, saveButton) =>
        val dateElem  = formElem.querySelectorT("#my-date")
        val companion = XFormsXbl.findInstanceForControl(dateElem).get
        val initState = DateExternalValue(
          isoOrUnrecognizedValue = Left(IsoDate(2026, 5, 1)),
          format                 = DateFormat(DateFormatComponent.Month, "/", isPadDayMonthDigits = false),
          excludedDates          = Nil,
          weekStart              = None
        )
        XFormsControls.setCurrentValue(dateElem, initState.asJson.noSpaces, force = false)

        val input = formElem.querySelectorT("#my-date-field").asInstanceOf[html.Input]
        input.focus()
        input.value = "2026-12-07"

        KeyboardShortcuts.flushActiveElementAndClick(saveButton)

        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(e => (e.eventName, e.targetIdOpt)) == List(
          (EventNames.XXFormsValue, Some("my-date")),
          (EventNames.DOMActivate,  Some("save-trigger"))
        ))
        assert(companion.xformsGetValue().contains("2026"))
        assert(dom.document.activeElement == input)
      }
    }

    it("commits non-native `fr:time` edits once (no duplicate value event) and preserves seconds while focused") {
      withTestForm(
        """<span id="my-time" class="xbl-component xbl-fr-time xbl-javascript-lifecycle"><input id="my-time-field" type="text"></span>"""
      ) { (formElem, saveButton) =>
        val timeElem  = formElem.querySelectorT("#my-time")
        val _         = XFormsXbl.findInstanceForControl(timeElem).get
        val initState = TimeExternalValue(
          isoOrUnrecognizedValue = Left(IsoTime(9, 15, None)),
          format                 = TimeFormat(is24Hour = true, isPadHourDigits = true, hasSeconds = false, AmPmFormat.None)
        )
        XFormsControls.setCurrentValue(timeElem, initState.asJson.noSpaces, force = false)

        val input = formElem.querySelectorT("#my-time-field").asInstanceOf[html.Input]
        input.focus()
        input.value = "14:30:45"

        KeyboardShortcuts.flushActiveElementAndClick(saveButton)

        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(e => (e.eventName, e.targetIdOpt)) == List(
          (EventNames.XXFormsValue, Some("my-time")),
          (EventNames.DOMActivate,  Some("save-trigger"))
        ))
        // Seconds remain visible while the input still has focus
        assert(input.value == "14:30:45")
        assert(dom.document.activeElement == input)
      }
    }

    it("activates the button directly without dispatching `XXFormsValue` when the button itself has focus") {
      withTestForm(
        """<span id="my-input" class="xforms-control xforms-input"><input id="my-input-field" type="text" value="initial"></span>"""
      ) { (_, saveButton) =>
        saveButton.focus()

        KeyboardShortcuts.flushActiveElementAndClick(saveButton)

        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(e => (e.eventName, e.targetIdOpt)) == List(
          (EventNames.DOMActivate, Some("save-trigger"))
        ))
      }
    }
  }
}
