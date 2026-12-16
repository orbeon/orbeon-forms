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

import com.microsoft.playwright.{Locator, Route}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, hasClass, waitForVisible}
import org.orbeon.fr.*
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import java.net.URI
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


/**
  * Phase 3 E2E coverage for:
  *   - Built-in Admin UIs & orthogonal role authorization (`#2905`):
  *     `/fr/console` (`#1946`), `/fr/orbeon/configuration/new` (`#2238`), and PE `/fr/analytics`
  *   - Modern 2026 controls:
  *     `fr:markdown` (`#8123`), `fr:code-input` with mask (`#8094`), `fr:wpaint` Image Annotation (`#8145`),
  *     `RepeatDropIndicatorDnD` smooth pointer row reordering on `orbeon-features/repeats-in-practice`,
  *     `fr:quantity` live unit conversion & `fr:qr-code` on `orbeon-features/specialized-inputs`,
  *     and `fr:revision-history` diff drawer
  *   - Responsive `390x844` mobile touch viewport & Client-Side JavaScript Embedding (`ORBEON.fr.API.embedForm`, `#4275`)
  */
class AdminPagesModernControlsAndEmbeddingE2eTest extends E2eFunSpec {

  import Private.*

  describe("Built-in Admin UIs, modern 2026 controls, responsive mobile viewport, and JS embedding") {

    it("enforces orthogonal per-page role authorization (#2905) and exercises `/fr/console` (#1946), `/fr/orbeon/configuration` (#2238), and `/fr/analytics`") {
      // 1. Plain `orbeon-user` is denied (403) on Console, Configuration, and Analytics
      withBrowserPage(credentialsOpt = Some(TestCredentials.User), label = "admin-uis-denied-user") { userPage =>
        assert(userPage.navigate(resolvedOrbeonServerUrl + "/fr/console").status() == 403)
        assert(userPage.navigate(resolvedOrbeonServerUrl + "/fr/orbeon/configuration/new").status() == 403)
        if (Version.isPE)
          assert(userPage.navigate(resolvedOrbeonServerUrl + "/fr/analytics").status() == 403)
      }

      // 2. Dedicated `orbeon-console` SRE role accesses `/fr/console` (200) while remaining blocked (403) on Configuration & Forms Admin
      val consoleCreds = TestCredentials(username = "sre-operator", roles = List("orbeon-console"))
      withBrowserPage(
        credentialsOpt = Some(consoleCreds),
        viewportOpt    = Some((1440, 900)),
        label          = "admin-console-sre"
      ) { consolePage =>
        assert(consolePage.navigate(resolvedOrbeonServerUrl + "/fr/orbeon/configuration/new").status() == 403)
        assert(consolePage.navigate(resolvedOrbeonServerUrl + "/fr/admin").status() == 403)

        val (res, xf) = navigateToXFormsPage(consolePage, "/fr/console")
        assert(res.status() == 200)

        // Verify KPI cards (JVM Heap, Caches Heap, Disk Store, Active Sessions) & Chart.js toggle
        eventually(200.millis, 10.seconds) {
          assert(consolePage.locator(".fr-console-kpi-card").count() == 4)
        }
        val chartsBtn = waitForVisible(consolePage.locator("#fr-console-charts-toggle button"))
        assert(chartsBtn.getAttribute("aria-pressed") == "true")
        chartsBtn.click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(chartsBtn.getAttribute("aria-pressed") == "false")
        }
        chartsBtn.click()
        xf.ajaxServer.waitForAllEventsProcessed()
        assert(chartsBtn.getAttribute("aria-pressed") == "true")

        // Switch Console tabs (`#fr-console-tabs`) and exercise sortable table header
        val tabLinks = consolePage.locator("[id$='fr-console-tabs'] .nav-tabs a:visible")
        assert(tabLinks.count() >= 2, s"Expected >= 2 tabs on `/fr/console`, got ${tabLinks.count()}")
        tabLinks.nth(1).click()
        xf.ajaxServer.waitForAllEventsProcessed()
        tabLinks.nth(0).click()
        xf.ajaxServer.waitForAllEventsProcessed()

        val sortBtn = consolePage.locator(".xbl-fr-sortable-th button:visible, th button:visible").first()
        if (sortBtn.isVisible) {
          sortBtn.click()
          xf.ajaxServer.waitForAllEventsProcessed()
        }
        assertNoXFormsErrorDialog(consolePage)
      }

      // 3. `/fr/analytics` on PE with dedicated `orbeon-analytics` role (blocked on `/fr/console` & `/fr/admin`)
      if (Version.isPE) {
        val analyticsCreds = TestCredentials(username = "bi-analyst", roles = List("orbeon-analytics"))
        withBrowserPage(
          credentialsOpt = Some(analyticsCreds),
          viewportOpt    = Some((1440, 900)),
          label          = "admin-analytics-pe"
        ) { analyticsPage =>
          assert(analyticsPage.navigate(resolvedOrbeonServerUrl + "/fr/console").status() == 403)
          assert(analyticsPage.navigate(resolvedOrbeonServerUrl + "/fr/admin").status() == 403)

          val (res, _) = navigateToXFormsPage(analyticsPage, "/fr/analytics")
          assert(res.status() == 200)
          waitForVisible(analyticsPage.locator("[class*='fr-analytics']").first())
          assertNoXFormsErrorDialog(analyticsPage)
        }
      }

      // 4. `/fr/orbeon/configuration/new` (#2238) as `orbeon-admin`: quick filter, segmented choice, and `:popover-open` picker
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "admin-configuration-ui"
      ) { configPage =>
        val (res, xf) = navigateToXFormsPage(configPage, "/fr/orbeon/configuration/new")
        assert(res.status() == 200)
        PlaywrightLocatorSupport.suppressBeforeUnload(configPage)

        waitForVisible(configPage.locator(".fr-config-global-wrapper"))

        val filterInput = waitForVisible(configPage.locator("[id*='filter-settings-control'] input"))
        filterInput.fill("timezone")
        filterInput.press("Tab")
        xf.ajaxServer.waitForAllEventsProcessed()

        // Enable override checkbox (`#default-timezone-override-control`) and interact with `:popover-open` searchable dropdown (`#default-timezone-value-control`)
        val tzOverrideCheckbox = waitForVisible(configPage.locator("[id*='default-timezone-override-control'] input[type='checkbox']:visible").first())
        if (! tzOverrideCheckbox.isChecked) {
          tzOverrideCheckbox.click()
          xf.ajaxServer.waitForAllEventsProcessed()
        }
        val tzTrigger = waitForVisible(configPage.locator("[id*='default-timezone-value-control'] .fr-select1-picker-trigger:visible").first())
        val tzPopover = SelectPickerSupport.openSinglePopover(configPage, tzTrigger)
        val tzSearch  = SelectPickerSupport.searchInput(tzPopover)
        tzSearch.fill("Tokyo")
        eventually(200.millis, 5.seconds) {
          assert(SelectPickerSupport.popoverItemLabels(tzPopover).exists(_.contains("Tokyo")))
        }
        SelectPickerSupport.popoverItemWithText(tzPopover, "Tokyo").click()
        xf.ajaxServer.waitForAllEventsProcessed()

        // Filter to `color-scheme`, enable override checkbox, and click a segmented control option (`#color-scheme-value-control`)
        filterInput.fill("color-scheme")
        filterInput.press("Tab")
        xf.ajaxServer.waitForAllEventsProcessed()

        val csOverrideCheckbox = configPage.locator("[id*='color-scheme-override-control'] input[type='checkbox']:visible")
        if (csOverrideCheckbox.count() > 0 && ! csOverrideCheckbox.first().isChecked) {
          csOverrideCheckbox.first().click()
          xf.ajaxServer.waitForAllEventsProcessed()
        }
        val segmentedButtons = configPage.locator("[id*='color-scheme-value-control'] button:visible, [id*='color-scheme-value-control'] label:visible")
        if (segmentedButtons.count() >= 2) {
          segmentedButtons.nth(1).click()
          xf.ajaxServer.waitForAllEventsProcessed()
        }
        assertNoXFormsErrorDialog(configPage)
      }
    }

    it("exercises `fr:markdown` (#8123), `fr:code-input` (#8094), `fr:wpaint` Image Annotation (#8145), `RepeatDropIndicatorDnD`, `fr:quantity` / `fr:qr-code`, and `fr:revision-history`") {
      // 1. `orbeon-features/specialized-inputs`: `fr:quantity` unit conversion (`60 kg` -> `lb`), `fr:date-range`, and live `fr:qr-code`
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "modern-specialized-inputs"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/orbeon-features/specialized-inputs/new")
        assert(res.status() == 200)
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        val lotMassInput = waitForVisible(page.locator("[id*='lot-mass-control'] input[type='text']:visible").first())
        assert(lotMassInput.inputValue().contains("60"))

        // Switch unit selector on `lot-mass` from `kg` to `lb` and verify live numeric conversion (~132.28)
        val unitSelect = page.locator("[id*='lot-mass-control'] select:visible")
        if (unitSelect.count() > 0) {
          unitSelect.first().selectOption("lb")
          xf.ajaxServer.waitForAllEventsProcessed()
          eventually(200.millis, 5.seconds) {
            assert(lotMassInput.inputValue().startsWith("132"), s"Expected `60 kg` converted to `~132 lb`, got `${lotMassInput.inputValue()}`")
          }
        }

        // Verify `fr:date-range` (`processing-window`) and live `fr:qr-code` (`lot-qr-code`) are rendered
        waitForVisible(page.locator("[id*='processing-window-control']").first())
        waitForVisible(page.locator("[id*='lot-qr-code-control'] svg, [id*='lot-qr-code-control'] img, [id*='lot-qr-code-control'] canvas").first())
        assertNoXFormsErrorDialog(page)
      }

      // 2. `orbeon-features/image-annotation` (#8145): smooth pointer stroke on `fr:wpaint` canvas + live readonly toggle
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "modern-image-annotation"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/orbeon-features/image-annotation/new")
        assert(res.status() == 200)
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        val wpaintRoot   = waitForVisible(page.locator(".fr-wpaint-root").first())
        assert(hasClass(wpaintRoot, "fr-wpaint-has-image"))
        val wpaintCanvas = waitForVisible(page.locator(".fr-wpaint-editor canvas").first())
        PlaywrightLocatorSupport.drawSmoothStrokeOnCanvas(page, wpaintCanvas)
        xf.ajaxServer.waitForAllEventsProcessed()

        // Toggle `Make the annotation form control readonly` checkbox
        page.locator("[id*='readonly-control'] input[type='checkbox']").first().click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(hasClass(wpaintRoot, "fr-wpaint-readonly"))
          assert(page.locator(".fr-wpaint-annotation:visible").count() == 1)
        }
        assertNoXFormsErrorDialog(page)
      }

      // 3. `orbeon-features/repeats-in-practice`: smooth multi-step `RepeatDropIndicatorDnD` row reorder on `press-deliverables-grid`
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "modern-repeat-dnd"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/orbeon-features/repeats-in-practice/new")
        assert(res.status() == 200)
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        val deliverablesGrid = waitForVisible(page.locator("[id*='press-deliverables-grid']").first())
        def deliverableTitles(): List[String] =
          deliverablesGrid
            .locator("[id*='deliverable-title-control'] input[type='text']:visible")
            .all()
            .asScala
            .toList
            .map(_.inputValue().trimAllToEmpty)

        val beforeOrder = deliverableTitles()
        assert(beforeOrder.size == 2 && beforeOrder.head.contains("Architecture Deep-Dive"))

        val row0LeftCol = deliverablesGrid.locator(".fr-grid-repeat-iteration").nth(0).locator(".fr-repeat-column-left").first()
        row0LeftCol.scrollIntoViewIfNeeded()
        val row0ColBox  = row0LeftCol.boundingBox()
        val row1Box     = deliverablesGrid.locator(".fr-grid-repeat-iteration").nth(1).boundingBox()
        assert((row0ColBox ne null) && (row1Box ne null))

        // Start pointer drag in the lower half of `.fr-repeat-column-left`, clear of the top `.fr-grid-dropdown-menu` caret button
        val startX = row0ColBox.x + row0ColBox.width / 2.0
        val startY = row0ColBox.y + row0ColBox.height - 10.0
        val endX   = row1Box.x + 20.0
        val endY   = row1Box.y + row1Box.height - 4.0

        var sawDropIndicator = false
        var orderDuringDrag  = List.empty[String]
        page.mouse().move(startX, startY)
        page.mouse().down()
        try {
          page.mouse().move(endX, endY, new com.microsoft.playwright.Mouse.MoveOptions().setSteps(16))
          sawDropIndicator = page.locator(".fr-dnd-drop-indicator-line").isVisible
          orderDuringDrag  = deliverableTitles()
        } finally {
          page.mouse().up()
        }
        xf.ajaxServer.waitForAllEventsProcessed()

        assert(sawDropIndicator, "Expected `.fr-dnd-drop-indicator-line` during repeated-grid pointer drag")
        assert(orderDuringDrag == beforeOrder, s"Expected no live DOM shift mid-drag, got $orderDuringDrag")
        eventually(200.millis, 5.seconds) {
          assert(deliverableTitles() == beforeOrder.reverse, s"Expected swapped repeat rows after drop, got ${deliverableTitles()}")
        }
        assertNoXFormsErrorDialog(page)
      }

      // 4. `fr:markdown` (#8123), `fr:code-input` with mask `AA-9999` (#8094), and `fr:revision-history` diff drawer
      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-history",
        form      = "modern-controls",
        xhtml     = ModernControlsAndHistoryFormXhtml
      )

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "modern-markdown-codeinput-history"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-history/modern-controls/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Populate `fr:markdown` (#8123) and toggle Write <-> Preview tabs
        val mdTextarea = waitForVisible(page.locator("[id*='release-notes-control'] textarea:visible").first())
        mdTextarea.fill("## Release Highlights\n\n**Zero-downtime** upgrade:\n\n- Fast XPath\n- Clean themes")
        mdTextarea.blur()
        xf.ajaxServer.waitForAllEventsProcessed()

        page.locator("[id*='release-notes-control'] [id$='preview-tab'] button").first().click()
        xf.ajaxServer.waitForAllEventsProcessed()
        val mdRendered = waitForVisible(page.locator("[id*='release-notes-control'] .fr-markdown-rendered"))
        assert(mdRendered.locator("h2").innerText().contains("Release Highlights"))
        assert(mdRendered.locator("strong").innerText().contains("Zero-downtime"))
        assert(mdRendered.locator("li").count() == 2)

        page.locator("[id*='release-notes-control'] [id$='write-tab'] button").first().click()
        xf.ajaxServer.waitForAllEventsProcessed()

        // Populate `fr:code-input` (`mask="AA-9999"`, #8094) by typing into the first segmented slot input
        val codeInputs = page.locator("[id*='lot-pin-control'] .fr-code-input-boxes input")
        assert(codeInputs.count() == 6, s"Expected 6 slot inputs for mask `AA-9999`, got ${codeInputs.count()}")
        codeInputs.first().click()
        page.keyboard().`type`("AB1234")
        page.keyboard().press("Tab")
        xf.ajaxServer.waitForAllEventsProcessed()

        // Save initial revision (v1), then update `release-notes` and save v2
        frPage.clickProcessButtonByClass("fr-save-final-button")
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-history/modern-controls/edit/")

        val mdTextareaEdit = waitForVisible(page.locator("[id*='release-notes-control'] textarea:visible").first())
        mdTextareaEdit.fill("## Release Highlights v2\n\nUpdated release notes")
        mdTextareaEdit.blur()
        xf.ajaxServer.waitForAllEventsProcessed()
        frPage.clickProcessButtonByClass("fr-save-final-button")
        xf.ajaxServer.waitForAllEventsProcessed()

        if (Version.isPE) {
          // Dismiss any transient top-right save toast so it does not overlap the Revision History drawer
          val toastClose = page.locator(".fr-messages .toast button:visible, .fr-messages button.btn-close:visible")
          if (toastClose.count() > 0)
            scala.util.Try(toastClose.first().click())

          val historyNavBtn = waitForVisible(page.locator(".fr-revision-history a:visible, .fr-revision-history button:visible").first())
          historyNavBtn.click()
          xf.ajaxServer.waitForAllEventsProcessed()

          val historyPane = waitForVisible(page.locator(".xbl-fr-revision-history .fr-pane:not(.xforms-disabled)"))
          // Click the bottom-footer `Expand All` button (`name="expand-all"`) to expand all revisions and load diffs
          historyPane.locator(".fr-pane-footer button:visible").last().click()
          xf.ajaxServer.waitForAllEventsProcessed()
          eventually(200.millis, 10.seconds) {
            assert(historyPane.innerText().contains("Release Notes"))
          }
        }
        assertNoXFormsErrorDialog(page)
      }
    }

    it("renders responsive mobile `390x844` touch viewports and embeds Form Runner & Form Builder via `ORBEON.fr.API.embedForm` (#4275)") {
      // 1. Mobile `390x844` touch viewport on `orbeon-demos/bookshelf` and `orbeon-features/controls`
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((390, 844)),
        hasTouch       = true,
        label          = "mobile-390x844-responsive"
      ) { mobilePage =>
        val (res1, xf1) = navigateToXFormsPage(mobilePage, "/fr/orbeon-demos/bookshelf/new")
        assert(res1.status() == 200)
        val frMobile = FormRunnerPage(FormRunnerWindow(mobilePage))
        PlaywrightLocatorSupport.suppressBeforeUnload(mobilePage)

        // On a narrow 390px mobile viewport, Wizard forms show the responsive TOC first if separate/responsive TOC is active
        val mobileTocFirstSection = mobilePage.locator(".fr-wizard-toc a:visible, .fr-wizard-toc button:visible").first()
        if (mobileTocFirstSection.isVisible && ! mobilePage.locator("[id*='title-control'] input:visible").first().isVisible) {
          mobileTocFirstSection.click()
          xf1.ajaxServer.waitForAllEventsProcessed()
        }

        val mobileTitleInput  = waitForVisible(mobilePage.locator("[id*='title-control'] input:visible").first())
        val mobileAuthorInput = waitForVisible(mobilePage.locator("[id*='author-control'] input:visible").first())
        fillField(mobileTitleInput,  "Mobile UX Guide", xf1.ajaxServer)
        fillField(mobileAuthorInput, "Luke Wroblewski", xf1.ajaxServer)
        assertNoXFormsErrorDialog(mobilePage)

        val (res2, xf2) = navigateToXFormsPage(mobilePage, "/fr/orbeon-features/controls/new")
        assert(res2.status() == 200)
        val numberInput = mobilePage.locator(".xbl-fr-number input:visible, .xbl-fr-currency input:visible").first()
        if (numberInput.count() > 0 && numberInput.isVisible) {
          val inputMode = Option(numberInput.getAttribute("inputmode")).getOrElse("")
          assert(inputMode == "decimal" || inputMode == "numeric" || inputMode.nonEmpty)
        }
        val wizNext = mobilePage.locator(".fr-wizard-next-button button:visible").first()
        if (wizNext.isVisible) {
          wizNext.click()
          xf2.ajaxServer.waitForAllEventsProcessed()
        }
        assertNoXFormsErrorDialog(mobilePage)
      }

      // 2. Client-side JavaScript Embedding (`ORBEON.fr.API.embedForm`) for both Form Runner (`bookshelf`) and Form Builder (`orbeon/builder`, #4275)
      val contextPath = Option(URI.create(resolvedOrbeonServerUrl).getPath).map(_.stripSuffix("/")).filter(_.nonEmpty).getOrElse("/orbeon")

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "js-embedding-fr-and-fb"
      ) { hostPage =>
        val hostPattern = "**/e2e-embed-host*"
        val hostHandler: java.util.function.Consumer[Route] = { (route: Route) =>
          val uri     = URI.create(route.request().url())
          val params  = Option(uri.getQuery).getOrElse("")
          val isFb    = params.contains("target=fb")
          val updates = if (isFb) "fb" else "fr"
          val app     = if (isFb) "orbeon" else "orbeon-demos"
          val form    = if (isFb) "builder" else "bookshelf"
          val html    =
            s"""<!DOCTYPE html>
               |<html>
               |<head>
               |  <meta charset="utf-8"/>
               |  <title>E2E JS Embedding Host</title>
               |  <script src="$contextPath/xforms-server/baseline.js?updates=$updates"></script>
               |</head>
               |<body>
               |  <h1 id="host-heading">Host Application Wrapper</h1>
               |  <div id="embedded-form-container"></div>
               |  <script>
               |    window.__embedDone = false;
               |    window.__embedErr  = null;
               |    window.addEventListener('DOMContentLoaded', function() {
               |      ORBEON.fr.API.embedForm(
               |        document.getElementById('embedded-form-container'),
               |        '$contextPath',
               |        '$app',
               |        '$form',
               |        'new'
               |      ).then(function() {
               |        window.__embedDone = true;
               |      }).catch(function(e) {
               |        window.__embedErr = String(e);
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
          // 2a. Embed `orbeon-demos/bookshelf` inside host page and interact with embedded XForms controls
          hostPage.navigate(resolvedOrbeonServerUrl + "/e2e-embed-host.html?target=fr")
          hostPage.waitForFunction("() => window.__embedDone === true || window.__embedErr !== null")
          val frEmbedErr = hostPage.evaluate("() => window.__embedErr")
          assert(frEmbedErr == null, s"Expected `embedForm` for `bookshelf` to succeed, got error: $frEmbedErr")

          val xfEmbeddedFr = XFormsWindow(hostPage)
          xfEmbeddedFr.ajaxServer.waitForAllEventsProcessed()
          PlaywrightLocatorSupport.suppressBeforeUnload(hostPage)

          assert(hostPage.locator("#host-heading").innerText() == "Host Application Wrapper")
          val embeddedTitle = waitForVisible(hostPage.locator("#embedded-form-container [id*='title-control'] input:visible").first())
          fillField(embeddedTitle, "Embedded Clean Code", xfEmbeddedFr.ajaxServer)
          assert(embeddedTitle.inputValue() == "Embedded Clean Code")
          assertNoXFormsErrorDialog(hostPage)

          // 2b. Embed `orbeon/builder` (`new` mode, #4275) inside host page and verify toolbox + canvas initialization
          hostPage.navigate(resolvedOrbeonServerUrl + "/e2e-embed-host.html?target=fb")
          hostPage.waitForFunction("() => window.__embedDone === true || window.__embedErr !== null")
          val fbEmbedErr = hostPage.evaluate("() => window.__embedErr")
          assert(fbEmbedErr == null, s"Expected `embedForm` for `orbeon/builder` to succeed, got error: $fbEmbedErr")

          val xfEmbeddedFb = XFormsWindow(hostPage)
          xfEmbeddedFb.ajaxServer.waitForAllEventsProcessed()
          waitForVisible(hostPage.locator("#embedded-form-container .fb-toolbox, dialog.fb-dialog-form-settings[open]").first())
          assertNoXFormsErrorDialog(hostPage)
        } finally {
          hostPage.unroute(hostPattern, hostHandler)
        }
      }
    }
  }

  private object Private {

    def fillField(input: Locator, value: String, ajax: AjaxServer): Unit = {
      input.fill(value)
      input.blur()
      ajax.waitForAllEventsProcessed()
    }

    val ModernControlsAndHistoryFormXhtml: String =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<xh:html
        |    xmlns:xh="http://www.w3.org/1999/xhtml"
        |    xmlns:xf="http://www.w3.org/2002/xforms"
        |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
        |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        |  <xh:head>
        |    <xh:title>Modern Controls &amp; Revision History</xh:title>
        |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
        |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
        |        <form>
        |          <notes-section>
        |            <notes-grid>
        |              <release-notes/>
        |              <lot-pin/>
        |            </notes-grid>
        |          </notes-section>
        |        </form>
        |      </xf:instance>
        |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
        |        <xf:bind id="notes-section-bind" name="notes-section" ref="notes-section">
        |          <xf:bind id="notes-grid-bind" name="notes-grid" ref="notes-grid">
        |            <xf:bind id="release-notes-bind" name="release-notes" ref="release-notes" required="true()"/>
        |            <xf:bind id="lot-pin-bind" name="lot-pin" ref="lot-pin" type="fr:code-input" required="true()"/>
        |          </xf:bind>
        |        </xf:bind>
        |      </xf:bind>
        |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
        |        <metadata>
        |          <application-name>e2e-history</application-name>
        |          <form-name>modern-controls</form-name>
        |          <title xml:lang="en">Modern Controls &amp; Revision History</title>
        |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
        |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"notes-section"}],"newGridElem":{"value":"notes-grid"},"afterElem":null,"content":[{"value":"release-notes"},{"value":"lot-pin"}],"topLevel":true}]}</migration>
        |        </metadata>
        |      </xf:instance>
        |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
        |        <attachments/>
        |      </xf:instance>
        |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
        |        <resources>
        |          <resource xml:lang="en">
        |            <notes-section><label>Release Notes &amp; Verification Code</label></notes-section>
        |            <release-notes><label>Release Notes</label><hint/></release-notes>
        |            <lot-pin><label>Verification Code</label><hint/></lot-pin>
        |          </resource>
        |        </resources>
        |      </xf:instance>
        |    </xf:model>
        |  </xh:head>
        |  <xh:body>
        |    <fr:view>
        |      <fr:body>
        |        <fr:section id="notes-section-section" bind="notes-section-bind">
        |          <xf:label ref="$form-resources/notes-section/label"/>
        |          <fr:grid id="notes-grid-grid" bind="notes-grid-bind">
        |            <fr:c x="1" y="1" w="8">
        |              <xf:textarea id="release-notes-control" bind="release-notes-bind" mediatype="text/markdown">
        |                <xf:label ref="$form-resources/release-notes/label"/>
        |                <xf:hint ref="$form-resources/release-notes/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:textarea>
        |            </fr:c>
        |            <fr:c x="9" y="1" w="4">
        |              <fr:code-input id="lot-pin-control" bind="lot-pin-bind" mask="AA-9999">
        |                <xf:label ref="$form-resources/lot-pin/label"/>
        |                <xf:hint ref="$form-resources/lot-pin/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </fr:code-input>
        |            </fr:c>
        |          </fr:grid>
        |        </fr:section>
        |      </fr:body>
        |    </fr:view>
        |  </xh:body>
        |</xh:html>""".stripMargin
  }
}
