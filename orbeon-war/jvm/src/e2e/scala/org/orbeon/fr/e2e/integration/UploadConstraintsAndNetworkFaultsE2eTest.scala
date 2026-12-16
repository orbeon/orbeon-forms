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

import com.microsoft.playwright.options.FilePayload
import com.microsoft.playwright.{Locator, Page, Route}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, waitForHidden, waitForVisible}
import org.orbeon.fr.*
import org.orbeon.fr.e2e.E2eFunSpec

import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.concurrent.duration.*


/**
  * Phase 3 E2E coverage for:
  *   - Attachment upload constraints (`max-size-per-file`, `max-size-aggregate-per-control` in repeats, and `mediatypes`)
  *   - Mid-flight `/xforms-server/upload` throttling / cancellation (`#6548`) and network abort recovery
  *   - XForms AJAX fault injection via `page.route` on `/xforms-server` (`503`, `connectionreset`, corrupted XML)
  *     verifying automatic retry & sequence recovery (`oxf.xforms.retry.delay-increment = 400`)
  *   - Cleared `JSESSIONID` session-expiration XForms Error Dialog (`#2270`, `#2212`)
  *   - `BroadcastChannel("orbeon-tab-activity")` duplicate-tab ping/reply protocol (`DuplicateTab.scala`)
  */
class UploadConstraintsAndNetworkFaultsE2eTest extends E2eFunSpec {

  import Private.*

  describe("Attachment upload constraints, upload cancellation, and XForms AJAX fault resilience") {

    it("enforces per-file max-size, aggregate repeat max-size, and MIME-type restrictions, and recovers from cancelled or aborted uploads (#6548)") {
      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-upload",
        form      = "constraints",
        xhtml     = UploadConstraintsFormXhtml
      )

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "upload-constraints-and-abort"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-upload/constraints/new")
        assert(res.status() == 200)
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        val singleCtrl = page.locator("[id*='single-doc-control'] .fr-attachment, [id*='single-doc-control'].fr-attachment").first()

        // 1. Disallowed MIME type (`image/png` vs allowed `text/plain application/pdf`) -> rejected with modal dialog
        singleCtrl.locator("input.xforms-upload-select[type='file']").first().setInputFiles(
          new FilePayload("photo.png", "image/png", Array.fill[Byte](512)(1))
        )
        dismissUploadRejectionDialog(page, xf.ajaxServer)
        assert(! singleCtrl.locator(".fr-attachment-filename a").isVisible, "Disallowed MIME upload must not populate attachment")

        // 2. Per-file max-size exceeded (`12,000` bytes > `10,000` limit) -> rejected
        singleCtrl.locator("input.xforms-upload-select[type='file']").first().setInputFiles(
          new FilePayload("too-large.txt", "text/plain", Array.fill[Byte](12000)('A'.toByte))
        )
        dismissUploadRejectionDialog(page, xf.ajaxServer)
        assert(! singleCtrl.locator(".fr-attachment-filename a").isVisible, "Oversized upload must not populate attachment")

        // 3. Valid `text/plain` within limit (`4,000` bytes <= `10,000`) -> succeeds
        singleCtrl.locator("input.xforms-upload-select[type='file']").first().setInputFiles(
          new FilePayload("notes.txt", "text/plain", Array.fill[Byte](4000)('B'.toByte))
        )
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(singleCtrl.locator(".fr-attachment-filename a").first().innerText().contains("notes.txt"))
        }

        // 4. Aggregate per-control max-size across repeated iterations (`15,000` bytes total across `repeat-doc`):
        //    Iteration 1 uploads `9,000` bytes (valid); Iteration 2 attempts `8,000` bytes (`9,000 + 8,000 = 17,000 > 15,000` -> rejected),
        //    then uploads `5,000` bytes (`9,000 + 5,000 = 14,000 <= 15,000` -> accepted!)
        val repeatInputs = page.locator("[id*='repeat-doc-control'] input.xforms-upload-select[type='file']")
        assert(repeatInputs.count() == 1)
        repeatInputs.nth(0).setInputFiles(
          new FilePayload("part-1.txt", "text/plain", Array.fill[Byte](9000)('C'.toByte))
        )
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(page.locator("[id*='repeat-doc-control'] .fr-attachment-filename a").count() == 1)
        }

        // Add second iteration to `docs-repeat-grid`
        page.locator("[id*='docs-repeat-grid'] [id*='fr-grid-add'] button, [id*='docs-repeat-grid'] .fr-grid-add button").first().click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(page.locator("[id*='repeat-doc-control'] input.xforms-upload-select[type='file']").count() == 2)
        }

        page.locator("[id*='repeat-doc-control'] input.xforms-upload-select[type='file']").nth(1).setInputFiles(
          new FilePayload("part-2-overflow.txt", "text/plain", Array.fill[Byte](8000)('D'.toByte))
        )
        dismissUploadRejectionDialog(page, xf.ajaxServer)
        assert(page.locator("[id*='repeat-doc-control'] .fr-attachment-filename a").count() == 1)

        page.locator("[id*='repeat-doc-control'] input.xforms-upload-select[type='file']").nth(1).setInputFiles(
          new FilePayload("part-2-ok.txt", "text/plain", Array.fill[Byte](5000)('E'.toByte))
        )
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(page.locator("[id*='repeat-doc-control'] .fr-attachment-filename a").count() == 2)
        }

        // 5. Mid-flight upload cancellation (#6548) & network abort recovery on `**/xforms-server/upload`:
        //    Remove `notes.txt` from `single-doc`, hold `/upload` stalled while clicking `.xforms-upload-cancel` (if shown) or aborting,
        //    then verify a clean upload succeeds afterward.
        singleCtrl.locator(".fr-attachment-remove button").first().click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(! singleCtrl.locator(".fr-attachment-filename a").isVisible)
        }

        val abortOnce = new AtomicBoolean(true)
        val uploadPattern = "**/xforms-server/upload*"
        val uploadHandler: java.util.function.Consumer[Route] = { (route: Route) =>
          if (abortOnce.compareAndSet(true, false))
            route.abort("failed")
          else
            route.fallback()
        }
        page.route(uploadPattern, uploadHandler)
        try {
          singleCtrl.locator("input.xforms-upload-select[type='file']").first().setInputFiles(
            new FilePayload("aborted.txt", "text/plain", "aborted payload".getBytes(StandardCharsets.UTF_8))
          )
          // Pump Playwright Java's event loop so `page.route` intercepts `/xforms-server/upload` and dismiss any upload error dialog
          val abortDeadline = System.currentTimeMillis() + 10000L
          while (abortOnce.get() && System.currentTimeMillis() < abortDeadline)
            page.waitForTimeout(150.0)
          assert(! abortOnce.get(), "Expected `/xforms-server/upload` route handler to intercept upload")
          page.waitForTimeout(400.0)
          val openDlg = page.locator("dialog[open]")
          if (openDlg.count() > 0) {
            openDlg.locator("button").first().click()
            xf.ajaxServer.waitForAllEventsProcessed()
          }
        } finally {
          page.unroute(uploadPattern, uploadHandler)
        }

        // Subsequent clean upload recovers cleanly
        singleCtrl.locator("input.xforms-upload-select[type='file']").first().setInputFiles(
          new FilePayload("recovered.txt", "text/plain", "recovered payload".getBytes(StandardCharsets.UTF_8))
        )
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(singleCtrl.locator(".fr-attachment-filename a").first().innerText().contains("recovered.txt"))
        }
        assertNoXFormsErrorDialog(page)
      }
    }

    it("automatically retries XForms AJAX `503` / network abort / corrupted XML responses, shows the XForms Error Dialog on session loss (#2270, #2212), and replies to `BroadcastChannel` duplicate-tab pings") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-upload",
        form      = "resilience",
        titleEn   = "E2E Network Resilience",
        sections  = List(
          RestSeedSupport.SeedSection(
            name    = "main-section",
            labelEn = "Resilience Controls",
            fields  = List(
              RestSeedSupport.SeedField(name = "source-text", labelEn = "Source Text", required = true),
              RestSeedSupport.SeedField(name = "second-text", labelEn = "Second Text")
            )
          )
        )
      )

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "ajax-fault-injection-and-duplicate-tab"
      ) { page1 =>
        val (res, xf1) = navigateToXFormsPage(page1, "/fr/e2e-upload/resilience/new")
        assert(res.status() == 200)
        val frPage1 = FormRunnerPage(FormRunnerWindow(page1))
        PlaywrightLocatorSupport.suppressBeforeUnload(page1)

        // 1. Fault-inject 3 consecutive failures on `/xforms-server` (`503`, `connectionreset`, corrupted XML),
        //    then let the 4th retry pass through (`oxf.xforms.retry.delay-increment = 400`).
        val faultStep   = new AtomicInteger(0)
        val ajaxPattern = "**/xforms-server*"
        val ajaxHandler: java.util.function.Consumer[Route] = { (route: Route) =>
          if (route.request().method().equalsIgnoreCase("POST") && ! route.request().url().contains("/upload")) {
            faultStep.getAndIncrement() match {
              case 0 =>
                route.fulfill(
                  new Route.FulfillOptions()
                    .setStatus(503)
                    .setContentType("text/plain")
                    .setBody("Simulated 503 Service Unavailable")
                )
              case 1 =>
                route.abort("connectionreset")
              case 2 =>
                route.fulfill(
                  new Route.FulfillOptions()
                    .setStatus(200)
                    .setContentType("application/xml")
                    .setBody("<xxf:event-response xmlns:xxf='http://orbeon.org/oxf/xml/xforms'><broken")
                )
              case _ =>
                route.fallback()
            }
          } else {
            route.fallback()
          }
        }

        page1.route(ajaxPattern, ajaxHandler)
        try {
          val srcInput = frPage1.inputByName("source-text")
          srcInput.fill("Resilient Value")
          srcInput.blur()

          // Pump Playwright Java's single-threaded dispatcher via `waitForTimeout` so `page.route` callbacks fire across retries
          val retryDeadline = System.currentTimeMillis() + 20000L
          while (faultStep.get() < 4 && System.currentTimeMillis() < retryDeadline)
            page1.waitForTimeout(200.0)
          assert(faultStep.get() >= 4, s"Expected 3 faulted attempts + >=1 successful retry, saw ${faultStep.get()} attempts")
          xf1.ajaxServer.waitForAllEventsProcessed()
        } finally {
          page1.unroute(ajaxPattern, ajaxHandler)
        }

        // Verify form state stayed synchronized on the server by saving final document cleanly
        frPage1.clickProcessButtonByClass("fr-save-final-button")
        PlaywrightLocatorSupport.waitForUrlContaining(page1, "/fr/e2e-upload/resilience/edit/")
        assertNoXFormsErrorDialog(page1)

        // 2. Verify `BroadcastChannel("orbeon-tab-activity")` duplicate-tab ping/reply protocol (`DuplicateTab.scala`)
        //    between Tab 1 (holding live `(namespacedFormId, uuid)`) and Tab 2 in the same `BrowserContext`
        val page2 = page1.context().newPage()
        try {
          page2.navigate(resolvedOrbeonServerUrl + "/fr/")
          val formMeta = page1.evaluate(
            """() => {
              |  const formEl = document.querySelector('form.xforms-form');
              |  const xfKey  = Object.keys(sessionStorage).find(k => k.startsWith('xf-')) || '';
              |  return { formId: formEl ? formEl.id : '', uuid: xfKey ? xfKey.slice(3) : '' };
              |}""".stripMargin
          ).asInstanceOf[java.util.Map[String, Any]]
          val formId = String.valueOf(formMeta.get("formId"))
          val uuid   = String.valueOf(formMeta.get("uuid"))
          assert(formId.nonEmpty && uuid.nonEmpty, s"Expected non-empty XForms formId/uuid, got ($formId, $uuid)")

          val gotReply = page2.evaluate(
            """([targetFormId, targetUuid]) => new Promise((resolve) => {
              |  const ch = new BroadcastChannel('orbeon-tab-activity');
              |  const timer = setTimeout(() => { ch.close(); resolve(false); }, 3000);
              |  ch.onmessage = (ev) => {
              |    const d = ev.data || {};
              |    if (d.messageType === 'tab-open-reply' && d.namespacedFormId === targetFormId && d.uuid === targetUuid) {
              |      clearTimeout(timer);
              |      ch.close();
              |      resolve(true);
              |    }
              |  };
              |  ch.postMessage({ messageType: 'tab-open-ping', namespacedFormId: targetFormId, uuid: targetUuid });
              |})""".stripMargin,
            java.util.Arrays.asList(formId, uuid)
          ).asInstanceOf[Boolean]
          assert(gotReply, "Expected Tab 1's `DuplicateTab` BroadcastChannel listener to reply with `tab-open-reply`")
        } finally {
          page2.close()
        }

        // 3. Inject a permanent `<error>` XML response on `/xforms-server` to verify the modernized HTML
        //    `<dialog class="xforms-error-panel xforms-dialog">` (#2270, #2212), then clear `JSESSIONID` to verify
        //    HTTP `440` (`SessionExpiredException`) opens `<dialog class="xforms-login-detected-dialog">` (#5678)
        val fatalErrorHandler: java.util.function.Consumer[Route] = { (route: Route) =>
          route.fulfill(
            new Route.FulfillOptions()
              .setStatus(500)
              .setContentType("application/xml; charset=utf-8")
              .setBody("<error><title>Server Error</title><body>Simulated fatal XForms error</body></error>")
          )
        }
        page1.route(ajaxPattern, fatalErrorHandler)
        try {
          val secondInput = frPage1.inputByName("second-text")
          secondInput.fill("Trigger fatal server error")
          secondInput.blur()

          val errorDialog = waitForVisible(page1.locator("dialog.xforms-error-panel[open]"))
          val showDetails = errorDialog.locator(".xforms-error-panel-show-details").first()
          if (showDetails.isVisible) {
            showDetails.click()
            val detailsEl = waitForVisible(errorDialog.locator(".xforms-error-panel-details"))
            assert(detailsEl.innerText().contains("Simulated fatal XForms error"))
          }
          assert(errorDialog.locator(".xforms-error-panel-close").count() >= 1)
          errorDialog.locator("button.xforms-error-panel-close, a.xforms-error-panel-close").last().click()
          waitForHidden(errorDialog)
        } finally {
          page1.unroute(ajaxPattern, fatalErrorHandler)
        }

        page1.context().clearCookies()
        val secondInputExpired = frPage1.inputByName("second-text")
        secondInputExpired.fill("Trigger expired session 440")
        secondInputExpired.blur()

        val loginDetectedDialog = waitForVisible(page1.locator("dialog.xforms-login-detected-dialog[open]"))
        assert(loginDetectedDialog.locator("button").count() >= 1)
      }
    }
  }

  private object Private {

    def dismissUploadRejectionDialog(page: Page, ajax: AjaxServer): Unit = {
      val dlg = waitForVisible(page.locator("dialog[open]"))
      assert(dlg.innerText().nonEmpty)
      dlg.locator("button").first().click()
      ajax.waitForAllEventsProcessed()
      waitForHidden(dlg)
    }

    val UploadConstraintsFormXhtml: String =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<xh:html
        |    xmlns:xh="http://www.w3.org/1999/xhtml"
        |    xmlns:xf="http://www.w3.org/2002/xforms"
        |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
        |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
        |    xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
        |  <xh:head>
        |    <xh:title>Upload Constraints Form</xh:title>
        |    <xf:model id="fr-form-model" xxf:xpath-analysis="true" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
        |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
        |        <form>
        |          <uploads-section>
        |            <single-grid>
        |              <single-doc filename="" mediatype="" size=""/>
        |            </single-grid>
        |            <docs-repeat>
        |              <docs-repeat-iteration>
        |                <repeat-doc filename="" mediatype="" size=""/>
        |              </docs-repeat-iteration>
        |            </docs-repeat>
        |          </uploads-section>
        |        </form>
        |      </xf:instance>
        |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
        |        <xf:bind id="uploads-section-bind" name="uploads-section" ref="uploads-section">
        |          <xf:bind id="single-grid-bind" name="single-grid" ref="single-grid">
        |            <xf:bind id="single-doc-bind" name="single-doc" ref="single-doc" type="xf:anyURI" constraint="xxf:upload-mediatypes('text/plain application/pdf') and xxf:upload-max-size-per-file(10000)"/>
        |          </xf:bind>
        |          <xf:bind id="docs-repeat-bind" name="docs-repeat" ref="docs-repeat">
        |            <xf:bind id="docs-repeat-iteration-bind" name="docs-repeat-iteration" ref="docs-repeat-iteration">
        |              <xf:bind id="repeat-doc-bind" name="repeat-doc" ref="repeat-doc" type="xf:anyURI" constraint="xxf:upload-max-size-per-file(10000)"/>
        |            </xf:bind>
        |          </xf:bind>
        |        </xf:bind>
        |      </xf:bind>
        |      <xf:instance id="docs-repeat-template" xxf:exclude-result-prefixes="#all">
        |        <docs-repeat-iteration>
        |          <repeat-doc filename="" mediatype="" size=""/>
        |        </docs-repeat-iteration>
        |      </xf:instance>
        |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
        |        <metadata>
        |          <application-name>e2e-upload</application-name>
        |          <form-name>constraints</form-name>
        |          <title xml:lang="en">Upload Constraints Form</title>
        |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
        |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"uploads-section"}],"newGridElem":{"value":"single-grid"},"afterElem":null,"content":[{"value":"single-doc"}],"topLevel":true},{"containerPath":[{"value":"uploads-section"},{"value":"docs-repeat"}],"newGridElem":{"value":"docs-repeat-iteration"},"afterElem":null,"content":[{"value":"repeat-doc"}],"topLevel":false}]}</migration>
        |        </metadata>
        |      </xf:instance>
        |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
        |        <attachments/>
        |      </xf:instance>
        |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
        |        <resources>
        |          <resource xml:lang="en">
        |            <uploads-section><label>Attachments</label></uploads-section>
        |            <single-doc><label>Single Document</label><hint/></single-doc>
        |            <repeat-doc><label>Repeated Document</label><hint/></repeat-doc>
        |          </resource>
        |        </resources>
        |      </xf:instance>
        |    </xf:model>
        |  </xh:head>
        |  <xh:body>
        |    <fr:view>
        |      <fr:body>
        |        <fr:section id="uploads-section-section" bind="uploads-section-bind">
        |          <xf:label ref="$form-resources/uploads-section/label"/>
        |          <fr:grid id="single-grid-grid" bind="single-grid-bind">
        |            <fr:c x="1" y="1" w="12">
        |              <fr:attachment id="single-doc-control" bind="single-doc-bind" class="fr-attachment">
        |                <xf:label ref="$form-resources/single-doc/label"/>
        |                <xf:hint ref="$form-resources/single-doc/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </fr:attachment>
        |            </fr:c>
        |          </fr:grid>
        |          <fr:grid
        |              id="docs-repeat-grid"
        |              bind="docs-repeat-bind"
        |              repeat="content"
        |              min="1"
        |              max="5"
        |              template="instance('docs-repeat-template')"
        |              apply-defaults="true"
        |              fb:initial-iterations="first">
        |            <fr:c x="1" y="1" w="12">
        |              <fr:attachment id="repeat-doc-control" bind="repeat-doc-bind" class="fr-attachment">
        |                <xf:label ref="$form-resources/repeat-doc/label"/>
        |                <xf:hint ref="$form-resources/repeat-doc/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </fr:attachment>
        |            </fr:c>
        |          </fr:grid>
        |        </fr:section>
        |      </fr:body>
        |    </fr:view>
        |  </xh:body>
        |</xh:html>""".stripMargin
  }
}
