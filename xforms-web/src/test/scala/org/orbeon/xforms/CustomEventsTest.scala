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
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.rpc.{ConfigurationProperties, Initializations}
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.Assertion
import org.scalatest.funspec.AsyncFunSpecLike

import scala.annotation.nowarn
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.scalajs.js


object CustomEventsTest {

  if (js.isUndefined(js.Dynamic.global.window.bowser))
    js.Dynamic.global.window.bowser = js.Dynamic.literal(
      parse = ((_: String) => js.Dynamic.literal(
        browser  = js.Dynamic.literal(),
        os       = js.Dynamic.literal(name = "macOS"),
        platform = js.Dynamic.literal(`type` = "desktop")
      )): js.Function1[String, js.Any]
    )

  // Complete the one-time promise in `InitSupport` once across this JS test VM
  lazy val ensureFormsMarkupReady: Unit =
    InitSupport.pageContainsFormsMarkup()

  val TestConfig: ConfigurationProperties = ConfigurationProperties(
    sessionHeartbeatEnabled            = false,
    maxInactiveIntervalMillis          = 0L, // `0` avoids starting a recurring `setInterval` in `InitSupport`
    sessionExpirationTriggerPercentage = 80,
    sessionExpirationMarginMillis      = 0L,
    sessionId                          = "test-custom-events-session",
    revisitHandling                    = "restore",
    delayBeforeIncrementalRequest      = 500,
    delayBeforeAjaxTimeout             = 30000L,
    internalShortDelay                 = 10,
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

  def withMockBroadcastChannel[T](body: => Future[T])(implicit ec: ExecutionContext): Future[T] = {
    val winDyn = dom.window.asInstanceOf[js.Dynamic]
    val saved  = winDyn.selectDynamic("BroadcastChannel")
    val mockCtor: js.ThisFunction1[js.Dynamic, String, Unit] = { (thiz: js.Dynamic, name: String) =>
      thiz.name        = name
      thiz.onmessage   = null
      thiz.postMessage = ((_: js.Any) => ()): js.Function1[js.Any, Unit]
      thiz.close       = (() => ()): js.Function0[Unit]
    }
    winDyn.updateDynamic("BroadcastChannel")(mockCtor)
    body.andThen { case _ =>
      if (js.isUndefined(saved))
        js.special.delete(winDyn, "BroadcastChannel")
      else
        winDyn.updateDynamic("BroadcastChannel")(saved)
    }
  }

  def createAndRegisterForm(ns: String, uuid: String, innerHtml: String = ""): (html.Form, Form) = {
    val formId   = ns + Constants.FormClass
    val formElem = dom.document.createFormElement
    formElem.id        = formId
    formElem.className = Constants.FormClass
    formElem.innerHTML = innerHtml
    dom.document.body.appendChild(formElem)

    val form = new Form(
      uuid                           = uuid,
      elem                           = formElem,
      ns                             = ns,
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
    Page.registerForm(formId, form)
    (formElem, form)
  }

  def cleanupRegisteredForm(formElem: html.Form, form: Form): Unit = {
    Page.unregisterForm(form)
    if (formElem.parentNode != null)
      formElem.parentNode.removeChild(formElem)
  }
}

@nowarn("cat=deprecation")
class CustomEventsTest extends AsyncFunSpecLike {

  import CustomEventsTest.*

  implicit override def executionContext: ExecutionContext =
    scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

  describe("DomSupport.dispatchCustomEvent") {

    it("must dispatch event with bubbles = true") {
      val parent = dom.document.createElement("div").asInstanceOf[html.Div]
      val child  = dom.document.createElement("span").asInstanceOf[html.Span]
      parent.appendChild(child)
      dom.document.body.appendChild(parent)

      var parentReceived = false
      var docReceived    = false

      val parentListener: js.Function1[dom.Event, Unit] = (e: dom.Event) => {
        parentReceived = true
        assert(e.bubbles)
        assert(e.target === child)
      }
      val docListener: js.Function1[dom.Event, Unit] = (e: dom.Event) => {
        docReceived = true
        assert(e.bubbles)
        assert(e.target === child)
      }

      parent.addEventListener("test:bubble", parentListener)
      dom.document.addEventListener("test:bubble", docListener)

      try {
        DomSupport.dispatchCustomEvent(child, "test:bubble")
        assert(parentReceived)
        assert(docReceived)
        Future.successful(succeed)
      } finally {
        parent.removeEventListener("test:bubble", parentListener)
        dom.document.removeEventListener("test:bubble", docListener)
        dom.document.body.removeChild(parent)
      }
    }

    it("must carry detail payload when provided") {
      val elem = dom.document.createElement("div").asInstanceOf[html.Div]
      dom.document.body.appendChild(elem)

      var receivedDetail: js.Dynamic = null

      val listener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        receivedDetail = e.detail.asInstanceOf[js.Dynamic]
      }

      elem.addEventListener("test:detail", listener)

      try {
        DomSupport.dispatchCustomEvent(
          target    = elem,
          name      = "test:detail",
          detailOpt = js.Dynamic.literal(foo = "bar", count = 42)
        )
        assert(receivedDetail != null)
        assert(receivedDetail.foo.toString === "bar")
        assert(receivedDetail.count.asInstanceOf[Int] === 42)
        Future.successful(succeed)
      } finally {
        elem.removeEventListener("test:detail", listener)
        dom.document.body.removeChild(elem)
      }
    }

    it("must have undefined or null detail when detailOpt is omitted") {
      val elem = dom.document.createElement("div").asInstanceOf[html.Div]
      dom.document.body.appendChild(elem)

      var receivedEvent: dom.CustomEvent = null

      val listener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        receivedEvent = e
      }

      elem.addEventListener("test:nodetail", listener)

      try {
        DomSupport.dispatchCustomEvent(elem, "test:nodetail")
        assert(receivedEvent != null)
        assert(receivedEvent.detail == null || js.isUndefined(receivedEvent.detail))
        Future.successful(succeed)
      } finally {
        elem.removeEventListener("test:nodetail", listener)
        dom.document.body.removeChild(elem)
      }
    }
  }

  describe("orbeon:form-loaded event") {

    it("must dispatch on initialized form element and bubble to document and window during InitSupport.initializeFormWithInitData") {
      ensureFormsMarkupReady

      val ns       = "init-test-"
      val formId   = ns + Constants.FormClass
      val uuid     = "uuid-init-form-loaded"
      val formElem = dom.document.createFormElement
      formElem.id        = formId
      formElem.className = s"${Constants.FormClass} ${Constants.InitiallyHiddenClass}"
      dom.document.body.appendChild(formElem)

      val formLoadedP   = Promise[Unit]()
      val legacyLoadedP = Promise[Unit]()

      var formReceivedEvent  : dom.CustomEvent = null
      var docReceivedTarget  : dom.EventTarget = null
      var windowReceived     = false
      var wasHiddenWhenFired = true

      val formListener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        formReceivedEvent  = e
        wasHiddenWhenFired = formElem.classList.contains(Constants.InitiallyHiddenClass)
      }
      val docListener: js.Function1[dom.Event, Unit] = (e: dom.Event) => {
        docReceivedTarget = e.target
      }
      val windowListener: js.Function1[dom.Event, Unit] = (_: dom.Event) => {
        windowReceived = true
        if (! formLoadedP.isCompleted)
          formLoadedP.success(())
      }
      val legacySub: js.Function = () => {
        if (! legacyLoadedP.isCompleted)
          legacyLoadedP.success(())
      }

      formElem.addEventListener("orbeon:form-loaded", formListener)
      dom.document.addEventListener("orbeon:form-loaded", docListener)
      dom.window.addEventListener("orbeon:form-loaded", windowListener)
      XFormsUiEvents.orbeonLoadedEvent.subscribe(legacySub)

      val initializations = Initializations(
        uuid                           = uuid,
        namespacedFormId               = formId,
        repeatTree                     = "",
        repeatIndexes                  = Nil,
        xformsServerPath               = "/xforms-server",
        xformsServerSubmitActionPath   = None,
        xformsServerSubmitResourcePath = None,
        xformsServerUploadPath         = "/xforms-server/upload",
        controls                       = Nil,
        listeners                      = Nil,
        pollEvent                      = None,
        userScripts                    = Nil,
        messagesToRun                  = Nil,
        dialogsToShow                  = Nil,
        focusElementId                 = None,
        errorsToShow                   = None,
        orbeonClient                   = None,
        configuration                  = TestConfig
      )

      withMockBroadcastChannel {
        InitSupport.initializeFormWithInitData(
          initializeFormWithInitData = initializations.asJson.noSpaces,
          contextPathOrUndef         = js.undefined,
          namespaceOrUndef           = js.undefined
        )

        for {
          _ <- formLoadedP.future
          _ <- legacyLoadedP.future
        } yield {
          assert(formReceivedEvent != null)
          assert(formReceivedEvent.`type` === "orbeon:form-loaded")
          assert(formReceivedEvent.bubbles)
          assert(formReceivedEvent.target === formElem)
          assert(formReceivedEvent.detail == null || js.isUndefined(formReceivedEvent.detail))
          assert(! wasHiddenWhenFired)
          assert(Page.findXFormsFormFromNamespacedId(formId).exists(_.elem eq formElem))
          assert(docReceivedTarget === formElem)
          assert(windowReceived)
        }
      }.andThen { case _ =>
        formElem.removeEventListener("orbeon:form-loaded", formListener)
        dom.document.removeEventListener("orbeon:form-loaded", docListener)
        dom.window.removeEventListener("orbeon:form-loaded", windowListener)
        XFormsUiEvents.orbeonLoadedEvent.unsubscribe(legacySub)
        GlobalEventListenerSupport.clearAllListeners()
        Page.findXFormsFormFromNamespacedId(formId).foreach { f =>
          StateHandling.clearClientState(formId)
          Page.unregisterForm(f)
        }
        dom.document.getElementByIdOpt("orbeon-loading-status").foreach(el => el.parentNode.removeChild(el))
        if (formElem.parentNode != null)
          formElem.parentNode.removeChild(formElem)
      }
    }
  }

  describe("orbeon:error event") {

    it("must dispatch on registered form element via AjaxClient.handleFailure when receiving an <error> XML response") {
      val (formElem, form) = createAndRegisterForm(ns = "err-reg-", uuid = "uuid-err-reg")

      var formReceivedEvent: dom.CustomEvent = null
      var docReceivedEvent : dom.CustomEvent = null

      val formListener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        formReceivedEvent = e
      }
      val docListener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        docReceivedEvent = e
      }

      formElem.addEventListener("orbeon:error", formListener)
      dom.document.addEventListener("orbeon:error", docListener)

      try {
        val errorDoc = (new dom.DOMParser).parseFromString(
          "<error><title>Server Error</title><body>Simulated XForms server failure</body></error>",
          dom.MIMEType.`application/xml`
        )
        val handled = AjaxClient.handleFailure(
          response         = Right(errorDoc),
          namespacedFormId = form.namespacedFormId,
          ignoreErrors     = true
        )

        assert(handled)
        assert(formReceivedEvent != null)
        assert(formReceivedEvent.`type` === "orbeon:error")
        assert(formReceivedEvent.bubbles)
        assert(formReceivedEvent.target === formElem)
        val detail = formReceivedEvent.detail.asInstanceOf[js.Dynamic]
        assert(detail.title.toString === "Server Error")
        assert(detail.details.toString === "Simulated XForms server failure")
        assert(docReceivedEvent != null)
        assert(docReceivedEvent.target === formElem)
        Future.successful(succeed)
      } finally {
        formElem.removeEventListener("orbeon:error", formListener)
        dom.document.removeEventListener("orbeon:error", docListener)
        cleanupRegisteredForm(formElem, form)
      }
    }

    it("must dispatch on DOM form element and bubble to document with title and details, while still firing legacy errorEvent") {
      val form   = dom.document.createElement("form").asInstanceOf[html.Form]
      val formId = "xf-test-error-form"
      form.id = formId
      dom.document.body.appendChild(form)

      var formReceivedEvent: dom.CustomEvent = null
      var docReceivedEvent : dom.CustomEvent = null
      var legacyFired                        = false
      var legacyTitle                        = ""
      var legacyDetails                      = ""

      val formListener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        formReceivedEvent = e
      }
      val docListener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        docReceivedEvent = e
      }
      val legacySub: js.Function = (_: String, args: js.Array[js.Any], _: js.Any) => {
        legacyFired = true
        val payload = args(0).asInstanceOf[js.Dynamic]
        legacyTitle   = payload.title.toString
        legacyDetails = payload.details.toString
      }

      form.addEventListener("orbeon:error", formListener)
      dom.document.addEventListener("orbeon:error", docListener)
      XFormsUiEvents.errorEvent.subscribe(legacySub)

      try {
        AjaxClient.showError(
          titleString   = "Error Title 1",
          detailsString = "Detailed error message 1",
          formId        = formId,
          ignoreErrors  = true
        )

        assert(formReceivedEvent != null)
        assert(formReceivedEvent.`type` === "orbeon:error")
        assert(formReceivedEvent.bubbles)
        assert(formReceivedEvent.target === form)
        val formDetail = formReceivedEvent.detail.asInstanceOf[js.Dynamic]
        assert(formDetail.title.toString === "Error Title 1")
        assert(formDetail.details.toString === "Detailed error message 1")

        assert(docReceivedEvent != null)
        assert(docReceivedEvent.target === form)

        // Legacy event must still fire
        assert(legacyFired)
        assert(legacyTitle === "Error Title 1")
        assert(legacyDetails === "Detailed error message 1")
        Future.successful(succeed)
      } finally {
        form.removeEventListener("orbeon:error", formListener)
        dom.document.removeEventListener("orbeon:error", docListener)
        XFormsUiEvents.errorEvent.unsubscribe(legacySub)
        dom.document.body.removeChild(form)
      }
    }

    it("must fallback to document as target when form is not found") {
      var docReceivedEvent: dom.CustomEvent = null

      val docListener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        docReceivedEvent = e
      }

      dom.document.addEventListener("orbeon:error", docListener)

      try {
        AjaxClient.showError(
          titleString   = "Global Error",
          detailsString = "Something failed globally",
          formId        = "non-existent-form",
          ignoreErrors  = true
        )

        assert(docReceivedEvent != null)
        assert(docReceivedEvent.`type` === "orbeon:error")
        assert(docReceivedEvent.target === dom.document)
        val detail = docReceivedEvent.detail.asInstanceOf[js.Dynamic]
        assert(detail.title.toString === "Global Error")
        assert(detail.details.toString === "Something failed globally")
        Future.successful(succeed)
      } finally {
        dom.document.removeEventListener("orbeon:error", docListener)
      }
    }
  }

  describe("orbeon:event-queued event") {

    it("must dispatch on target control element and bubble to form, document, and window when queuing a targeted AjaxEvent") {
      AjaxClient.configureDelays(TestConfig)
      AjaxClient.pause()
      AjaxClient.drainEventsForTest()

      val (formElem, form) = createAndRegisterForm(
        ns        = "evtq-",
        uuid      = "uuid-evtq",
        innerHtml = """<span id="evtq-my-input" class="xforms-control xforms-input"><input type="text"/></span>"""
      )
      val controlElem = dom.document.getElementByIdT("evtq-my-input")

      var controlEvent : dom.CustomEvent = null
      var formReceived = false
      var docReceived  = false
      var winReceived  = false

      val controlListener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        controlEvent = e
      }
      val formListener: js.Function1[dom.Event, Unit] = (e: dom.Event) => {
        formReceived = e.target eq controlElem
      }
      val docListener: js.Function1[dom.Event, Unit] = (e: dom.Event) => {
        docReceived = e.target eq controlElem
      }
      val winListener: js.Function1[dom.Event, Unit] = (e: dom.Event) => {
        winReceived = e.target eq controlElem
      }

      controlElem.addEventListener("orbeon:event-queued", controlListener)
      formElem.addEventListener("orbeon:event-queued", formListener)
      dom.document.addEventListener("orbeon:event-queued", docListener)
      dom.window.addEventListener("orbeon:event-queued", winListener)

      try {
        AjaxClient.fireEvent(
          AjaxEvent(
            eventName  = EventNames.XXFormsValue,
            targetId   = "my-input",
            form       = Some(formElem),
            properties = Map("value" -> "updated")
          )
        )

        assert(controlEvent != null)
        assert(controlEvent.`type` === "orbeon:event-queued")
        assert(controlEvent.bubbles)
        assert(controlEvent.target === controlElem)
        assert(formReceived)
        assert(docReceived)
        assert(winReceived)
        assert(AjaxClient.drainEventsForTest().size === 1)
        Future.successful(succeed)
      } finally {
        controlElem.removeEventListener("orbeon:event-queued", controlListener)
        formElem.removeEventListener("orbeon:event-queued", formListener)
        dom.document.removeEventListener("orbeon:event-queued", docListener)
        dom.window.removeEventListener("orbeon:event-queued", winListener)
        AjaxClient.drainEventsForTest()
        AjaxClient.unpause()
        cleanupRegisteredForm(formElem, form)
      }
    }

    it("must not dispatch when queuing an event that does not target a control") {
      AjaxClient.configureDelays(TestConfig)
      AjaxClient.pause()
      AjaxClient.drainEventsForTest()

      val (formElem, form) = createAndRegisterForm(ns = "evtq-notarget-", uuid = "uuid-evtq-notarget")

      var firedCount = 0
      val docListener: js.Function1[dom.Event, Unit] = (_: dom.Event) => {
        firedCount += 1
      }
      dom.document.addEventListener("orbeon:event-queued", docListener)

      try {
        AjaxClient.fireEvent(
          AjaxEvent.withoutTargetId(
            eventName = EventNames.XXFormsSessionHeartbeat,
            form      = formElem
          )
        )

        assert(firedCount === 0)
        assert(AjaxClient.drainEventsForTest().size === 1)
        Future.successful(succeed)
      } finally {
        dom.document.removeEventListener("orbeon:event-queued", docListener)
        AjaxClient.drainEventsForTest()
        AjaxClient.unpause()
        cleanupRegisteredForm(formElem, form)
      }
    }
  }

  describe("orbeon:updates-applied event") {

    it("must dispatch on form element and bubble to document and window after AjaxClient.handleResponse processes a response") {
      AjaxClient.configureDelays(TestConfig)
      val (formElem, form) = createAndRegisterForm(ns = "upd-", uuid = "uuid-upd")

      val updatesAppliedP = Promise[Assertion]()

      var formReceivedEvent: dom.CustomEvent = null
      var docReceivedTarget: dom.EventTarget = null

      val formListener: js.Function1[dom.CustomEvent, Unit] = (e: dom.CustomEvent) => {
        formReceivedEvent = e
      }
      val docListener: js.Function1[dom.Event, Unit] = (e: dom.Event) => {
        docReceivedTarget = e.target
      }
      val winListener: js.Function1[dom.Event, Unit] = (e: dom.Event) => {
        updatesAppliedP.complete(
          scala.util.Try {
            assert(formReceivedEvent != null)
            assert(formReceivedEvent.`type` === "orbeon:updates-applied")
            assert(formReceivedEvent.bubbles)
            assert(formReceivedEvent.target === formElem)
            assert(formReceivedEvent.detail == null || js.isUndefined(formReceivedEvent.detail))
            assert(docReceivedTarget === formElem)
            assert(e.target === formElem)
          }
        )
      }

      formElem.addEventListener("orbeon:updates-applied", formListener)
      dom.document.addEventListener("orbeon:updates-applied", docListener)
      dom.window.addEventListener("orbeon:updates-applied", winListener)

      val responseDoc = (new dom.DOMParser).parseFromString(
        """<xxf:event-response xmlns:xxf="http://orbeon.org/oxf/xml/xforms"><xxf:action><xxf:control-values/></xxf:action></xxf:event-response>""",
        dom.MIMEType.`application/xml`
      )

      AjaxClient.handleResponse(
        responseXML        = responseDoc,
        currentForm        = form,
        requestSequenceOpt = None,
        ignoreErrors       = true
      )

      updatesAppliedP.future.andThen { case _ =>
        formElem.removeEventListener("orbeon:updates-applied", formListener)
        dom.document.removeEventListener("orbeon:updates-applied", docListener)
        dom.window.removeEventListener("orbeon:updates-applied", winListener)
        cleanupRegisteredForm(formElem, form)
      }
    }
  }
}
