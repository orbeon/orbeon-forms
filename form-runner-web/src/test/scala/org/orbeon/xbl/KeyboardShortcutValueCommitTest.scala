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

import io.circe.generic.auto.*
import io.circe.parser.decode
import io.circe.syntax.*
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.*
import org.orbeon.xforms.rpc.ConfigurationProperties
import org.scalajs.dom
import org.scalajs.dom.{MouseEvent, UIEvent, html}
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpecLike

import scala.scalajs.js


class KeyboardShortcutValueCommitTest extends AnyFunSpecLike with BeforeAndAfterEach {

  if (js.isUndefined(js.Dynamic.global.window.bowser))
    js.Dynamic.global.window.bowser = js.Dynamic.literal(
      parse = ((_: String) => js.Dynamic.literal(
        browser  = js.Dynamic.literal(),
        os       = js.Dynamic.literal(name = "macOS"),
        platform = js.Dynamic.literal(`type` = "desktop")
      )): js.Function1[String, js.Any]
    )

  // Ensure XBL companions are registered
  Number
  FrOpenSelect

  override protected def afterEach(): Unit =
    try super.afterEach()
    finally {
      dom.document.body.innerHTML = ""
      dom.document.body.className = ""
    }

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
      """<span id="save-final-trigger" class="xforms-control xforms-trigger"><button id="save-final-button" type="button">Save</button></span>"""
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

    val saveButton = formElem.querySelectorT("#save-final-button").asInstanceOf[html.Button]

    try {
      thunk(formElem, saveButton)
    } finally {
      events.clearAllListeners()
      AjaxClient.drainEventsForTest()
      form.xblInstances.foreach(_.destroy())
      Page.unregisterForm(form)
    }
  }

  describe("Keyboard shortcut value flushing for Form Runner XBL controls") {

    it("commits focused `fr:number` edits before `save-final` while keeping focus, caret position, and avoiding duplicate blur events") {
      withTestForm(
        """<span id="summary-page-size-value-control" class="xbl-component xbl-fr-number xbl-javascript-lifecycle">
          |  <input id="summary-page-size-input" class="xbl-fr-number-visible-input" type="text" value="10">
          |</span>""".stripMargin
      ) { (formElem, saveButton) =>
        val numberElem = formElem.querySelectorT("#summary-page-size-value-control")
        val _          = XFormsXbl.findInstanceForControl(numberElem).get
        val initState  = NumberExternalValue(displayValue = "10", editValue = "10", decimalSeparator = '.')
        XFormsControls.setCurrentValue(numberElem, initState.asJson.noSpaces, force = false)

        val input = formElem.querySelectorT("#summary-page-size-input").asInstanceOf[html.Input]
        input.focus()
        input.value = "250"
        input.setSelectionRange(2, 2)

        KeyboardShortcuts.flushActiveElementAndClick(saveButton)

        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(e => (e.eventName, e.targetIdOpt)) == List(
          (EventNames.XXFormsValue, Some("summary-page-size-value-control")),
          (EventNames.DOMActivate,  Some("save-final-trigger"))
        ))

        val sentJson  = queued.head.properties("value").toString
        val sentState = decode[NumberExternalValue](sentJson).toOption
        assert(sentState.exists(_.editValue == "250"))

        // Focus and mid-input caret position must be preserved
        assert(dom.document.activeElement == input)
        assert(input.selectionStart == 2)
        assert(input.selectionEnd   == 2)

        // Subsequent blur without further changes must not queue a duplicate `XXFormsValue`
        input.blur()
        assert(AjaxClient.drainEventsForTest().isEmpty)
      }
    }

    it("commits pending typed text in `fr:tags-input` before `save-final` while keeping focus") {
      withTestForm(
        """<span id="custom-css-uri-value-control" class="xbl-component xbl-fr-tags-input xbl-javascript-lifecycle">
          |  <div class="fr-open-select-tags-wrapper" data-fr-open-tokens="" data-fr-readonly="false" data-fr-view="false" data-fr-collapsible="false">
          |    <div class="fr-open-select-tags-container">
          |      <span class="fr-open-select-pills"></span>
          |      <input id="tags-input" type="text" class="fr-open-select-tags-input">
          |    </div>
          |    <span id="open-tokens-input" class="fr-open-select-hidden-input xforms-control xforms-input xforms-hidden">
          |      <input type="text" value="">
          |    </span>
          |  </div>
          |</span>""".stripMargin
      ) { (formElem, saveButton) =>
        val tagsElem = formElem.querySelectorT("#custom-css-uri-value-control")
        val _        = XFormsXbl.findInstanceForControl(tagsElem).get
        val input    = formElem.querySelectorT("#tags-input").asInstanceOf[html.Input]

        input.focus()
        input.value = "/custom/theme.css"

        KeyboardShortcuts.flushActiveElementAndClick(saveButton)

        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(e => (e.eventName, e.targetIdOpt)) == List(
          (EventNames.XXFormsValue, Some("open-tokens-input")),
          (EventNames.DOMActivate,  Some("save-final-trigger"))
        ))
        assert(queued.head.properties.get("value").contains("/custom/theme.css"))
        assert(input.value == "")
        assert(tagsElem.querySelectorAllT(".fr-open-select-pill").size == 1)
        assert(dom.document.activeElement == input)
      }
    }

    it("commits an inline-edited pill in `fr:tags-input` before `save-final`") {
      withTestForm(
        """<span id="custom-css-uri-value-control" class="xbl-component xbl-fr-tags-input xbl-javascript-lifecycle">
          |  <div class="fr-open-select-tags-wrapper" data-fr-open-tokens="alpha" data-fr-readonly="false" data-fr-view="false" data-fr-collapsible="false">
          |    <div class="fr-open-select-tags-container">
          |      <span class="fr-open-select-pills"></span>
          |      <input id="tags-input" type="text" class="fr-open-select-tags-input">
          |    </div>
          |    <span id="open-tokens-input" class="fr-open-select-hidden-input xforms-control xforms-input xforms-hidden">
          |      <input type="text" value="alpha">
          |    </span>
          |  </div>
          |</span>""".stripMargin
      ) { (formElem, saveButton) =>
        val tagsElem = formElem.querySelectorT("#custom-css-uri-value-control")
        val _        = XFormsXbl.findInstanceForControl(tagsElem).get
        val pill     = tagsElem.querySelectorT(".fr-open-select-pill")

        pill.dispatchEvent(new dom.MouseEvent("dblclick", new dom.MouseEventInit { bubbles = true }))

        val editInput = tagsElem.querySelectorT(".fr-open-select-pill-edit-input").asInstanceOf[html.Input]
        assert(dom.document.activeElement == editInput)
        editInput.value = "beta"

        KeyboardShortcuts.flushActiveElementAndClick(saveButton)

        val queued = AjaxClient.drainEventsForTest()
        assert(queued.map(e => (e.eventName, e.targetIdOpt)) == List(
          (EventNames.XXFormsValue, Some("open-tokens-input")),
          (EventNames.DOMActivate,  Some("save-final-trigger"))
        ))
        assert(queued.head.properties.get("value").contains("beta"))
      }
    }
  }
}
