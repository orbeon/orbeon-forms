/**
  * Copyright (C) 2026 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.fr.e2e.integration

import com.microsoft.playwright.Route
import org.orbeon.fr.*
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, waitForHidden, waitForVisible}
import org.orbeon.fr.e2e.E2eFunSpec

import java.net.URI
import scala.jdk.CollectionConverters.*


/**
  * E2E browser coverage for the four public client-side XForms custom DOM events (#7634, #7666):
  *   - `orbeon:form-loaded`
  *   - `orbeon:event-queued`
  *   - `orbeon:updates-applied`
  *   - `orbeon:error`
  */
class CustomDomEventsE2eTest extends E2eFunSpec {

  import Private.*

  describe("Client-side custom DOM lifecycle and error events (#7634, #7666)") {

    it("fires `orbeon:form-loaded`, `orbeon:event-queued`, `orbeon:updates-applied`, and `orbeon:error` with expected targets, bubbling, DOM timing, and payload on a standalone Form Runner page") {
      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-events",
        form      = "lifecycle",
        xhtml     = CustomEventsFormXhtml
      )

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1280, 800)),
        label          = "custom-dom-events-standalone"
      ) { page =>
        page.addInitScript(EventRecorderInitScript)

        val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-events/lifecycle/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        val formId = page.locator("form.xforms-form").first().getAttribute("id")
        assert(formId != null && formId.nonEmpty)

        // 1. Verify `orbeon:form-loaded` fired on initial load
        val initialEvents = readRecordedEvents(page)
        val loadedEvents  = initialEvents.filter(_.eventType == "orbeon:form-loaded")
        assert(loadedEvents.size == 1, s"Expected exactly 1 `orbeon:form-loaded` event on load, got: $initialEvents")
        val loadedEvt = loadedEvents.head
        assert(loadedEvt.bubbles)
        assert(loadedEvt.targetTag == "form")
        assert(loadedEvt.targetId == formId)
        assert(! loadedEvt.wasFormInitiallyHidden, "Form must already be unhidden when `orbeon:form-loaded` fires")
        assert(loadedEvt.windowReceived, "Expected `orbeon:form-loaded` to bubble to `window`")

        // Attach form-level listeners as well, matching documented `form.addEventListener(...)` usage,
        // and verify backward-compatible `ORBEON.xforms.Events.orbeonLoadedEvent` & `errorEvent`
        page.evaluate(AttachFormAndLegacyListenersScript)
        page.waitForFunction("() => window.__legacyLoadedFired === true")

        // 2. Edit `first-name` -> triggers `orbeon:event-queued` on control, then `orbeon:updates-applied` on form
        clearRecordedEvents(page)

        val firstNameInput = frPage.inputByName("first-name")
        firstNameInput.fill("Ada")
        firstNameInput.blur()
        xf.ajaxServer.waitForAllEventsProcessed()

        val interactionEvents = readRecordedEvents(page)
        val queuedIdx         = interactionEvents.indexWhere(_.eventType == "orbeon:event-queued")
        val updatesIdx        = interactionEvents.indexWhere(_.eventType == "orbeon:updates-applied")

        assert(queuedIdx >= 0, s"Expected `orbeon:event-queued` after editing `first-name`, got: $interactionEvents")
        assert(updatesIdx > queuedIdx, s"Expected `orbeon:updates-applied` after `orbeon:event-queued`, got: $interactionEvents")

        val queuedEvt = interactionEvents(queuedIdx)
        assert(queuedEvt.bubbles)
        assert(queuedEvt.targetTag != "form")
        assert(queuedEvt.targetId.contains("first-name-control"), s"Expected `orbeon:event-queued` target id to reference `first-name-control`, got `${queuedEvt.targetId}`")
        assert(queuedEvt.formReceived)
        assert(queuedEvt.windowReceived)

        val updatesEvt = interactionEvents(updatesIdx)
        assert(updatesEvt.bubbles)
        assert(updatesEvt.targetTag == "form")
        assert(updatesEvt.targetId == formId)
        assert(updatesEvt.formReceived)
        assert(updatesEvt.windowReceived)
        assert(
          updatesEvt.greetingText.contains("Hello, Ada!"),
          s"Expected calculated DOM update (`Hello, Ada!`) to already be applied when `orbeon:updates-applied` fired, got `${updatesEvt.greetingText}`"
        )
        assertNoXFormsErrorDialog(page)

        // 3. Inject an `<error>` XML response on `/xforms-server` -> triggers `orbeon:error` with `{ title, details }`
        clearRecordedEvents(page)

        val ajaxPattern = "**/xforms-server*"
        val fatalErrorHandler: java.util.function.Consumer[Route] = { (route: Route) =>
          if (route.request().method().equalsIgnoreCase("POST") && ! route.request().url().contains("/upload")) {
            route.fulfill(
              new Route.FulfillOptions()
                .setStatus(500)
                .setContentType("application/xml; charset=utf-8")
                .setBody("<error><title>Custom Error Title</title><body>Custom fatal error details</body></error>")
            )
          } else {
            route.fallback()
          }
        }

        page.route(ajaxPattern, fatalErrorHandler)
        try {
          firstNameInput.fill("Grace")
          firstNameInput.blur()

          val errorDialog = waitForVisible(page.locator("dialog.xforms-error-panel[open]"))
          val errorEvents = readRecordedEvents(page).filter(_.eventType == "orbeon:error")
          assert(errorEvents.size == 1, s"Expected 1 `orbeon:error` event, got: $errorEvents")

          val errEvt = errorEvents.head
          assert(errEvt.bubbles)
          assert(errEvt.targetTag == "form")
          assert(errEvt.targetId == formId)
          assert(errEvt.detailTitle == "Custom Error Title")
          assert(errEvt.detailDetails == "Custom fatal error details")
          assert(errEvt.formReceived)
          assert(errEvt.windowReceived)

          val legacyError = page.evaluate("() => window.__legacyErrorPayload").asInstanceOf[java.util.Map[String, Any]]
          assert(legacyError != null)
          assert(String.valueOf(legacyError.get("title")) == "Custom Error Title")
          assert(String.valueOf(legacyError.get("details")) == "Custom fatal error details")

          errorDialog.locator("button.xforms-error-panel-close, a.xforms-error-panel-close").last().click()
          waitForHidden(errorDialog)
        } finally {
          page.unroute(ajaxPattern, fatalErrorHandler)
        }
      }
    }

    it("bubbles `orbeon:form-loaded`, `orbeon:event-queued`, and `orbeon:updates-applied` through the embedding container with `ORBEON.fr.API.embedForm`") {
      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-events",
        form      = "lifecycle",
        xhtml     = CustomEventsFormXhtml
      )

      val contextPath =
        Option(URI.create(resolvedOrbeonServerUrl).getPath)
          .map(_.stripSuffix("/"))
          .filter(_.nonEmpty)
          .getOrElse("/orbeon")

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1280, 800)),
        label          = "custom-dom-events-embedded"
      ) { hostPage =>
        val hostPattern = "**/e2e-custom-events-embed*"
        val hostHandler: java.util.function.Consumer[Route] = { (route: Route) =>
          val html =
            s"""<!DOCTYPE html>
               |<html>
               |<head>
               |  <meta charset="utf-8"/>
               |  <title>E2E Embedded Custom Events Host</title>
               |  <script src="$contextPath/xforms-server/baseline.js?updates=fr"></script>
               |</head>
               |<body>
               |  <div id="embedded-form-container"></div>
               |  <script>
               |    window.__containerEvents = [];
               |    window.__embedDone       = false;
               |    window.__embedErr        = null;
               |    window.addEventListener('DOMContentLoaded', function() {
               |      const container = document.getElementById('embedded-form-container');
               |      ['orbeon:form-loaded', 'orbeon:event-queued', 'orbeon:updates-applied', 'orbeon:error'].forEach(function(type) {
               |        container.addEventListener(type, function(e) {
               |          window.__containerEvents.push({
               |            type: e.type,
               |            targetTag: (e.target && e.target.tagName) ? e.target.tagName.toLowerCase() : '',
               |            targetId: (e.target && e.target.id) ? e.target.id : '',
               |            insideContainer: container.contains(e.target)
               |          });
               |        });
               |      });
               |      ORBEON.fr.API.embedForm(
               |        container,
               |        '$contextPath',
               |        'e2e-events',
               |        'lifecycle',
               |        'new'
               |      ).then(function() {
               |        window.__embedDone = true;
               |      }).catch(function(err) {
               |        window.__embedErr = String(err);
               |      });
               |    });
               |  </script>
               |</body>
               |</html>""".stripMargin

          route.fulfill(
            new Route.FulfillOptions()
              .setStatus(200)
              .setContentType("text/html; charset=utf-8")
              .setBody(html)
          )
        }

        hostPage.route(hostPattern, hostHandler)
        try {
          hostPage.navigate(resolvedOrbeonServerUrl + "/e2e-custom-events-embed.html")
          hostPage.waitForFunction("() => window.__embedDone === true || window.__embedErr !== null")
          assert(hostPage.evaluate("() => window.__embedErr") == null)

          val xfEmbedded = XFormsWindow(hostPage)
          xfEmbedded.ajaxServer.waitForAllEventsProcessed()
          PlaywrightLocatorSupport.suppressBeforeUnload(hostPage)

          val embeddedFormId = hostPage.locator("#embedded-form-container form.xforms-form").first().getAttribute("id")
          assert(embeddedFormId != null && embeddedFormId.nonEmpty)

          val firstNameInput = waitForVisible(hostPage.locator("#embedded-form-container [id*='first-name-control'] input:visible").first())
          firstNameInput.fill("Linus")
          firstNameInput.blur()
          xfEmbedded.ajaxServer.waitForAllEventsProcessed()

          val rawContainerEvents =
            hostPage
              .evaluate("() => window.__containerEvents")
              .asInstanceOf[java.util.List[java.util.Map[String, Any]]]
              .asScala
              .toList

          val types = rawContainerEvents.map(m => String.valueOf(m.get("type")))
          assert(types.headOption.contains("orbeon:form-loaded"), s"Expected `orbeon:form-loaded` first on embedding container, got: $types")
          assert(types.contains("orbeon:event-queued"), s"Expected `orbeon:event-queued` on embedding container, got: $types")
          assert(types.contains("orbeon:updates-applied"), s"Expected `orbeon:updates-applied` on embedding container, got: $types")
          assert(
            rawContainerEvents.forall(m => java.lang.Boolean.TRUE == m.get("insideContainer")),
            s"Expected all custom event targets to reside inside `#embedded-form-container`, got: $rawContainerEvents"
          )

          val loadedMap = rawContainerEvents.head
          assert(String.valueOf(loadedMap.get("targetTag")) == "form")
          assert(String.valueOf(loadedMap.get("targetId")) == embeddedFormId)

          assert(hostPage.locator("#embedded-form-container [id*='greeting-control']").first().innerText().contains("Hello, Linus!"))
          assertNoXFormsErrorDialog(hostPage)
        } finally {
          hostPage.unroute(hostPattern, hostHandler)
        }
      }
    }
  }

  private object Private {

    case class RecordedEvent(
      eventType             : String,
      bubbles               : Boolean,
      targetTag             : String,
      targetId              : String,
      wasFormInitiallyHidden: Boolean,
      greetingText          : String,
      detailTitle           : String,
      detailDetails         : String,
      formReceived          : Boolean,
      windowReceived        : Boolean
    )

    val EventRecorderInitScript: String =
      """(() => {
        |  window.__orbeonEvents = [];
        |  const names = ['orbeon:form-loaded', 'orbeon:event-queued', 'orbeon:updates-applied', 'orbeon:error'];
        |  names.forEach((name) => {
        |    document.addEventListener(name, (e) => {
        |      const t = e.target;
        |      const greetingEl = document.querySelector("[id*='greeting-control'] .xforms-output-output, [id*='greeting-control']");
        |      const rec = {
        |        type: e.type,
        |        bubbles: Boolean(e.bubbles),
        |        targetTag: (t && t.tagName) ? t.tagName.toLowerCase() : '#document',
        |        targetId: (t && t.id) ? String(t.id) : '',
        |        wasFormInitiallyHidden: Boolean(t && t.classList && t.classList.contains('xforms-initially-hidden')),
        |        greetingText: greetingEl ? (greetingEl.textContent || '').trim() : '',
        |        detailTitle: (e.detail && e.detail.title != null) ? String(e.detail.title) : '',
        |        detailDetails: (e.detail && e.detail.details != null) ? String(e.detail.details) : '',
        |        formReceived: Boolean(e.__orbeonFormSeen),
        |        windowReceived: false
        |      };
        |      e.__orbeonRecord = rec;
        |      window.__orbeonEvents.push(rec);
        |    });
        |    window.addEventListener(name, (e) => {
        |      if (e.__orbeonRecord) {
        |        e.__orbeonRecord.windowReceived = true;
        |      }
        |    });
        |  });
        |})();""".stripMargin

    val AttachFormAndLegacyListenersScript: String =
      """(() => {
        |  const form = document.querySelector('form.xforms-form');
        |  if (form) {
        |    ['orbeon:event-queued', 'orbeon:updates-applied', 'orbeon:error'].forEach((name) => {
        |      form.addEventListener(name, (e) => {
        |        e.__orbeonFormSeen = true;
        |      });
        |    });
        |  }
        |  window.__legacyLoadedFired  = false;
        |  window.__legacyErrorPayload = null;
        |  if (window.ORBEON && ORBEON.xforms && ORBEON.xforms.Events) {
        |    ORBEON.xforms.Events.orbeonLoadedEvent.subscribe(() => {
        |      window.__legacyLoadedFired = true;
        |    });
        |    ORBEON.xforms.Events.errorEvent.subscribe((_type, args) => {
        |      const p = args && args[0];
        |      if (p) {
        |        window.__legacyErrorPayload = { title: String(p.title || ''), details: String(p.details || '') };
        |      }
        |    });
        |  }
        |})();""".stripMargin

    def clearRecordedEvents(page: com.microsoft.playwright.Page): Unit =
      page.evaluate("() => { window.__orbeonEvents = []; }")

    def readRecordedEvents(page: com.microsoft.playwright.Page): List[RecordedEvent] =
      page
        .evaluate("() => window.__orbeonEvents || []")
        .asInstanceOf[java.util.List[java.util.Map[String, Any]]]
        .asScala
        .toList
        .map { m =>
          RecordedEvent(
            eventType              = String.valueOf(m.get("type")),
            bubbles                = java.lang.Boolean.TRUE == m.get("bubbles"),
            targetTag              = String.valueOf(m.get("targetTag")),
            targetId               = String.valueOf(m.get("targetId")),
            wasFormInitiallyHidden = java.lang.Boolean.TRUE == m.get("wasFormInitiallyHidden"),
            greetingText           = String.valueOf(m.get("greetingText")),
            detailTitle            = String.valueOf(m.get("detailTitle")),
            detailDetails          = String.valueOf(m.get("detailDetails")),
            formReceived           = java.lang.Boolean.TRUE == m.get("formReceived"),
            windowReceived         = java.lang.Boolean.TRUE == m.get("windowReceived")
          )
        }

    val CustomEventsFormXhtml: String =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<xh:html
        |    xmlns:xh="http://www.w3.org/1999/xhtml"
        |    xmlns:xf="http://www.w3.org/2002/xforms"
        |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
        |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        |  <xh:head>
        |    <xh:title>Custom DOM Events Lifecycle</xh:title>
        |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
        |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
        |        <form>
        |          <main-section>
        |            <main-grid>
        |              <first-name/>
        |              <greeting/>
        |            </main-grid>
        |          </main-section>
        |        </form>
        |      </xf:instance>
        |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
        |        <xf:bind id="main-section-bind" name="main-section" ref="main-section">
        |          <xf:bind id="main-grid-bind" name="main-grid" ref="main-grid">
        |            <xf:bind id="first-name-bind" name="first-name" ref="first-name"/>
        |            <xf:bind id="greeting-bind" name="greeting" ref="greeting" calculate="if (normalize-space($first-name) != '') then concat('Hello, ', $first-name, '!') else ''"/>
        |          </xf:bind>
        |        </xf:bind>
        |      </xf:bind>
        |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
        |        <metadata>
        |          <application-name>e2e-events</application-name>
        |          <form-name>lifecycle</form-name>
        |          <title xml:lang="en">Custom DOM Events Lifecycle</title>
        |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
        |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"main-section"}],"newGridElem":{"value":"main-grid"},"afterElem":null,"content":[{"value":"first-name"},{"value":"greeting"}],"topLevel":true}]}</migration>
        |        </metadata>
        |      </xf:instance>
        |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
        |        <attachments/>
        |      </xf:instance>
        |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
        |        <resources>
        |          <resource xml:lang="en">
        |            <main-section><label>Lifecycle Section</label></main-section>
        |            <first-name><label>First Name</label><hint/></first-name>
        |            <greeting><label>Greeting</label><hint/></greeting>
        |          </resource>
        |        </resources>
        |      </xf:instance>
        |    </xf:model>
        |  </xh:head>
        |  <xh:body>
        |    <fr:view>
        |      <fr:body>
        |        <fr:section id="main-section-section" bind="main-section-bind">
        |          <xf:label ref="$form-resources/main-section/label"/>
        |          <fr:grid id="main-grid-grid" bind="main-grid-bind">
        |            <fr:c x="1" y="1" w="6">
        |              <xf:input id="first-name-control" bind="first-name-bind">
        |                <xf:label ref="$form-resources/first-name/label"/>
        |                <xf:hint ref="$form-resources/first-name/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="7" y="1" w="6">
        |              <xf:output id="greeting-control" bind="greeting-bind">
        |                <xf:label ref="$form-resources/greeting/label"/>
        |                <xf:hint ref="$form-resources/greeting/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:output>
        |            </fr:c>
        |          </fr:grid>
        |        </fr:section>
        |      </fr:body>
        |    </fr:view>
        |  </xh:body>
        |</xh:html>""".stripMargin
  }
}
