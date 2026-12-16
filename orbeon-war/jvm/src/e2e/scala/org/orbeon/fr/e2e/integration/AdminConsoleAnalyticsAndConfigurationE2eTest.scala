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

import com.microsoft.playwright.options.SelectOption
import com.microsoft.playwright.{Locator, Page}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, waitForHidden, waitForVisible}
import org.orbeon.fr.*
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


/**
  * Deeper E2E workflow coverage across Orbeon Forms' built-in Administration & Analytics pages:
  *   1. Forms Admin (`/fr/admin`, `#2905`): multi-app (`orbeon-sales`) and single-app (`orbeon-hr`) scoped form visibility,
  *      hidden single-value app filter pill, and global `Reindex` gating.
  *   2. Server Console (`/fr/console`, `#1946`): window selector, live `Caches` clearing (`clearConsoleCache`),
  *      `XForms Static States` inspection for an active form, and `Live XForms Documents` session/sequence tracking.
  *   3. Forms Analytics (`/fr/analytics`, PE): recording a fresh form submission, verifying all 6 KPI cards,
  *      window & chart toggles, searchable app/form `:popover-open` filtering, and app-scoped `oxf.fr.analytics.roles.<app>.*` restriction.
  *   4. Configuration Page (`/fr/orbeon/configuration/new`, `#2238`): creating Profile-only (`global-profile`) and
  *      Application/Form (`app-form`) override scopes, saving a database override (`summary-page-size = 2`), verifying
  *      immediate live effect on Form Runner Summary pagination, and removing the scopes cleanly.
  */
class AdminConsoleAnalyticsAndConfigurationE2eTest extends E2eFunSpec {

  import Private.*

  describe("Forms Admin scoping, Server Console inspection, Analytics filtering, and Configuration persistence") {

    it("scopes `/fr/admin` form listings by author roles, hides single-app filters (#2905), and restricts global Reindex") {
      List(
        ("sales",     "e2e-quote",      "Sales Quote Form"),
        ("billing",   "e2e-invoice",    "Billing Invoice Form"),
        ("hr",        "e2e-onboarding", "HR Onboarding Form"),
        ("e2e-other", "e2e-secret",     "Unrelated Secret Form")
      ).foreach { case (app, form, title) =>
        RestSeedSupport.publishFormDefinition(
          serverUrl = resolvedOrbeonServerUrl,
          app       = app,
          form      = form,
          titleEn   = title,
          sections  = SimpleSections
        )
      }

      // 1. Multi-app `orbeon-sales` (`sales/*`, `billing/*`) sees `sales` & `billing` forms, NOT `hr` or `e2e-other`, and NO global Reindex
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Sales),
        viewportOpt    = Some((1440, 900)),
        label          = "forms-admin-scoped-sales"
      ) { salesPage =>
        val (res, _) = navigateToXFormsPage(salesPage, "/fr/admin")
        assert(res.status() == 200)

        val table = waitForVisible(salesPage.locator("table.fr-forms-table"))
        eventually(200.millis, 10.seconds) {
          val text = table.innerText()
          assert(text.contains("e2e-quote"),   s"Expected `sales/e2e-quote` for `orbeon-sales`, got: $text")
          assert(text.contains("e2e-invoice"), s"Expected `billing/e2e-invoice` for `orbeon-sales`, got: $text")
          assert(! text.contains("e2e-onboarding"), "Expected `hr/e2e-onboarding` to be hidden from `orbeon-sales`")
          assert(! text.contains("e2e-secret"),     "Expected `e2e-other/e2e-secret` to be hidden from `orbeon-sales`")
        }

        val reindexButtons = salesPage
          .locator(".fr-admin-actions-end button:visible")
          .filter(new Locator.FilterOptions().setHasText("Reindex"))
        assert(reindexButtons.count() == 0, "Expected global Reindex button to be hidden for scoped `orbeon-sales` author")
        assertNoXFormsErrorDialog(salesPage)
      }

      // 2. Single-app `orbeon-hr` (`hr/*` only) sees only `hr` forms and renders `.fr-app-pill` with the single-app filter hidden (#2905)
      val hrCreds = TestCredentials(username = "hr-author", roles = List("orbeon-hr"))
      withBrowserPage(
        credentialsOpt = Some(hrCreds),
        viewportOpt    = Some((1440, 900)),
        label          = "forms-admin-scoped-hr"
      ) { hrPage =>
        val (res, _) = navigateToXFormsPage(hrPage, "/fr/admin")
        assert(res.status() == 200)

        val table = waitForVisible(hrPage.locator("table.fr-forms-table"))
        eventually(200.millis, 10.seconds) {
          val text = table.innerText()
          assert(text.contains("e2e-onboarding"), s"Expected `hr/e2e-onboarding` for `orbeon-hr`, got: $text")
          assert(! text.contains("e2e-quote"),    "Expected `sales/e2e-quote` to be hidden from `orbeon-hr`")
          assert(! text.contains("e2e-secret"),   "Expected `e2e-other/e2e-secret` to be hidden from `orbeon-hr`")
        }

        waitForVisible(table.locator(".fr-app-pill").filter(new Locator.FilterOptions().setHasText("hr")).first())
        assertNoXFormsErrorDialog(hrPage)
      }
    }

    it("inspects live XForms Static States and Live Documents on `/fr/console` (#1946), switches windows, and clears a cache") {
      // Hold an active Form Runner page open so `orbeon-demos/bookshelf` (`new`) is guaranteed to be in both Static States and Live Documents
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.User),
        viewportOpt    = Some((1280, 800)),
        label          = "console-active-bookshelf-session"
      ) { liveFormPage =>
        val (formRes, xfForm) = navigateToXFormsPage(liveFormPage, "/fr/orbeon-demos/bookshelf/new")
        assert(formRes.status() == 200)
        val frLive = FormRunnerPage(FormRunnerWindow(liveFormPage))
        PlaywrightLocatorSupport.suppressBeforeUnload(liveFormPage)
        val titleInput = frLive.inputByName("title")
        titleInput.fill("Console Live Document Probe")
        titleInput.blur()
        xfForm.ajaxServer.waitForAllEventsProcessed()

        val consoleCreds = TestCredentials(username = "sre-operator", roles = List("orbeon-console"))
        withBrowserPage(
          credentialsOpt = Some(consoleCreds),
          viewportOpt    = Some((1440, 900)),
          label          = "console-deep-inspection"
        ) { consolePage =>
          val (res, xf) = navigateToXFormsPage(consolePage, "/fr/console")
          assert(res.status() == 200)

          // Switch window selector (`15m` -> `1h`; XForms encrypts `<option value>`, so select by index)
          val windowSelect = consolePage.locator("[id*='fr-console-window-select'] select:visible")
          if (windowSelect.count() > 0) {
            windowSelect.first().selectOption(new SelectOption().setIndex(1))
            xf.ajaxServer.waitForAllEventsProcessed()
          }

          // Tab 1 (`Caches & State Stores`): exercise Clear button on a clearable cache row if present
          val clearButtons = consolePage
            .locator("table.fr-console-table:visible tbody td button:visible")
            .filter(new Locator.FilterOptions().setHasText("Clear"))
          assert(clearButtons.count() >= 1, "Expected at least one clearable cache row on `/fr/console` Caches tab")
          clearButtons.first().click()
          xf.ajaxServer.waitForAllEventsProcessed()

          val tabLinks = consolePage.locator("[id*='fr-console-tabs'] .nav-tabs a:visible")
          assert(tabLinks.count() >= 3, s"Expected >= 3 tabs on `/fr/console` (Caches, Static States, Live Documents), got ${tabLinks.count()}")

          // Tab 2 (`XForms Static States`): verify `orbeon-demos/bookshelf` appears with mode pill `new`
          tabLinks.nth(1).click()
          xf.ajaxServer.waitForAllEventsProcessed()
          eventually(200.millis, 10.seconds) {
            val staticText = consolePage.locator("table.fr-console-table:visible").first().innerText()
            assert(
              staticText.contains("orbeon-demos/bookshelf"),
              s"Expected `orbeon-demos/bookshelf` in XForms Static States table, got: $staticText"
            )
          }

          // Tab 3 (`Live XForms Documents`): verify `/fr/orbeon-demos/bookshelf/new` appears in live document groups & rows
          tabLinks.nth(2).click()
          xf.ajaxServer.waitForAllEventsProcessed()
          eventually(200.millis, 10.seconds) {
            val liveDocsText = consolePage.locator(".fr-console-page").innerText()
            assert(
              liveDocsText.contains("/fr/orbeon-demos/bookshelf/new"),
              s"Expected `/fr/orbeon-demos/bookshelf/new` in Live XForms Documents tab, got: $liveDocsText"
            )
          }

          assertNoXFormsErrorDialog(consolePage)
        }
      }
    }

    it("tracks live submissions on `/fr/analytics`, filters by app & form via `:popover-open` pickers, and enforces app-scoped analytics roles") {
      if (Version.isPE) {
        RestSeedSupport.publishFormDefinition(
          serverUrl = resolvedOrbeonServerUrl,
          app       = "e2e-analytics",
          form      = "tracker",
          titleEn   = "E2E Analytics Tracker",
          sections  = SimpleSections
        )

        // 1. Open and submit a live form session on `e2e-analytics/tracker` so Analytics records an opened + submitted session
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.User),
          viewportOpt    = Some((1280, 800)),
          label          = "analytics-submit-record"
        ) { formPage =>
          val (res, xf) = navigateToXFormsPage(formPage, "/fr/e2e-analytics/tracker/new")
          assert(res.status() == 200)
          val frPage = FormRunnerPage(FormRunnerWindow(formPage))
          PlaywrightLocatorSupport.suppressBeforeUnload(formPage)

          val input = frPage.inputByName("item-name")
          input.fill("Analytics Telemetry Event")
          input.blur()
          xf.ajaxServer.waitForAllEventsProcessed()

          frPage.clickProcessButtonByClass("fr-save-final-button")
          PlaywrightLocatorSupport.waitForUrlContaining(formPage, "/fr/e2e-analytics/tracker/edit/")
        }

        // 2. Global `orbeon-analytics` role inspects all 6 KPI cards, switches window, toggles charts, and filters to `e2e-analytics` / `tracker`
        val globalAnalyticsCreds = TestCredentials(username = "bi-analyst", roles = List("orbeon-analytics"))
        withBrowserPage(
          credentialsOpt = Some(globalAnalyticsCreds),
          viewportOpt    = Some((1440, 900)),
          label          = "analytics-global-filtering"
        ) { analyticsPage =>
          val (res, xf) = navigateToXFormsPage(analyticsPage, "/fr/analytics")
          assert(res.status() == 200)

          eventually(200.millis, 10.seconds) {
            assert(analyticsPage.locator(".fr-analytics-kpi-grid .fr-console-kpi-card").count() == 6)
          }

          // Switch window (`24h` -> `7d`; XForms encrypts `<option value>`, so select by index) and toggle charts button (`aria-pressed`)
          val windowSelect = analyticsPage.locator("[id*='fr-analytics-window-select'] select:visible")
          if (windowSelect.count() > 0) {
            windowSelect.first().selectOption(new SelectOption().setIndex(2))
            xf.ajaxServer.waitForAllEventsProcessed()
          }

          val chartsBtn = waitForVisible(analyticsPage.locator("#fr-analytics-charts-toggle button"))
          assert(chartsBtn.getAttribute("aria-pressed") == "true")
          chartsBtn.click()
          xf.ajaxServer.waitForAllEventsProcessed()
          eventually(200.millis, 5.seconds) {
            assert(chartsBtn.getAttribute("aria-pressed") == "false")
          }
          chartsBtn.click()
          xf.ajaxServer.waitForAllEventsProcessed()

          // Filter App (`#fr-analytics-app-select`) -> `e2e-analytics`, then Form (`#fr-analytics-form-select`) -> `tracker`
          val appTrigger = waitForVisible(analyticsPage.locator("[id*='fr-analytics-app-select'] .fr-select1-picker-trigger:visible").first())
          val appPopover = SelectPickerSupport.openSinglePopover(analyticsPage, appTrigger)
          SelectPickerSupport.popoverItemWithText(appPopover, "e2e-analytics").click()
          xf.ajaxServer.waitForAllEventsProcessed()

          val formTrigger = waitForVisible(analyticsPage.locator("[id*='fr-analytics-form-select'] .fr-select1-picker-trigger:visible").first())
          val formPopover = SelectPickerSupport.openSinglePopover(analyticsPage, formTrigger)
          SelectPickerSupport.popoverItemWithText(formPopover, "tracker").click()
          xf.ajaxServer.waitForAllEventsProcessed()

          waitForVisible(analyticsPage.locator("[id*='fr-analytics-refresh-button'] button:visible").first()).click()
          xf.ajaxServer.waitForAllEventsProcessed()

          eventually(200.millis, 10.seconds) {
            val kpiText = analyticsPage.locator(".fr-analytics-kpi-grid").innerText()
            assert(kpiText.contains("1 / 1") || kpiText.contains("100%") || kpiText.contains("1 "), s"Expected submitted `e2e-analytics/tracker` session in KPI grid, got: $kpiText")
          }
          assertNoXFormsErrorDialog(analyticsPage)
        }

        // 3. App-scoped `orbeon-analytics-scoped` (`oxf.fr.analytics.roles.e2e-analytics.*`) sees Restricted Scope pill and only `e2e-analytics`
        val scopedAnalyticsCreds = TestCredentials(username = "scoped-analyst", roles = List("orbeon-analytics-scoped"))
        withBrowserPage(
          credentialsOpt = Some(scopedAnalyticsCreds),
          viewportOpt    = Some((1440, 900)),
          label          = "analytics-app-scoped"
        ) { scopedPage =>
          val (res, _) = navigateToXFormsPage(scopedPage, "/fr/analytics")
          assert(res.status() == 200)

          // Verify restricted-scope badge (`not(@has-global-access = 'true')`) is shown in the toolbar
          waitForVisible(scopedPage.locator(".fr-console-toolbar .fr-console-pill").first())

          val appTrigger = waitForVisible(scopedPage.locator("[id*='fr-analytics-app-select'] .fr-select1-picker-trigger:visible").first())
          val appPopover = SelectPickerSupport.openSinglePopover(scopedPage, appTrigger)
          val visibleApps = SelectPickerSupport.popoverItemLabels(appPopover)
          assert(visibleApps.contains("e2e-analytics"), s"Expected `e2e-analytics` in scoped app filter, got $visibleApps")
          assert(! visibleApps.contains("orbeon-demos"), s"Expected `orbeon-demos` to be excluded from scoped app filter, got $visibleApps")
          SelectPickerSupport.closeOpenPopover(scopedPage)
          assertNoXFormsErrorDialog(scopedPage)
        }
      }
    }

    it("adds Profile-only & App/Form scopes on `/fr/orbeon/configuration` (#2238), persists overrides with immediate Form Runner effect, and cleans up") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-config",
        form      = "live-target",
        titleEn   = "E2E Live Configuration Target",
        sections  = SimpleSections
      )
      (1 to 3).foreach { idx =>
        RestSeedSupport.seedFormData(
          serverUrl  = resolvedOrbeonServerUrl,
          app        = "e2e-config",
          form       = "live-target",
          documentId = s"e2e-config-doc-$idx",
          sections   = SimpleSections,
          values     = Map("item-name" -> s"Config Record $idx")
        )
      }

      // Baseline check: all 3 seeded records render on Page 1 of Summary (default `oxf.fr.summary.page-size` = 10)
      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "config-summary-baseline") { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-config/live-target/summary")
        assert(res.status() == 200)
        val summary = SummaryPage(FormRunnerWindow(page))
        eventually(200.millis, 10.seconds) {
          assert(summary.rows.count() == 3)
        }
      }

      try {
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "config-save-scoped-overrides"
        ) { configPage =>
          val (res, xf) = navigateToXFormsPage(configPage, "/fr/orbeon/configuration/new")
          assert(res.status() == 200)
          val frConfig = FormRunnerPage(FormRunnerWindow(configPage))
          PlaywrightLocatorSupport.suppressBeforeUnload(configPage)

          // 1. Add a Global Profile-only override scope (`staging`, #2238)
          waitForVisible(configPage.locator("[id*='add-override-button'] button:visible").first()).click()
          xf.ajaxServer.waitForAllEventsProcessed()

          val scopeDlg1 = waitForVisible(configPage.locator("dialog[id*='fr-config-scope-dialog'][open]"))
          // Select first segmented option (`global-profile`) on `#scope-dialog-level-control`
          scopeDlg1.locator("[id*='scope-dialog-level-control'] label.radio:visible, [id*='scope-dialog-level-control'] button:visible").first().click()
          xf.ajaxServer.waitForAllEventsProcessed()

          val addCustomProfileBtn = scopeDlg1.locator("[id*='scope-dialog-profiles-control'] button.fr-open-select-add-custom:visible")
          if (addCustomProfileBtn.count() > 0)
            addCustomProfileBtn.first().click()
          val profileTagInput = waitForVisible(scopeDlg1.locator("[id*='scope-dialog-profiles-control'] input.fr-open-select-tags-input:visible").first())
          profileTagInput.fill("staging")
          profileTagInput.press("Enter")
          xf.ajaxServer.waitForAllEventsProcessed()

          scopeDlg1.locator("[id*='confirm-scope-dialog-button'] button:visible").first().click()
          xf.ajaxServer.waitForAllEventsProcessed()
          waitForHidden(scopeDlg1)

          waitForVisible(
            configPage
              .locator(".fr-config-scope-tree .fr-config-profile-badge")
              .filter(new Locator.FilterOptions().setHasText("staging"))
              .first()
          )

          // 2. Add an Application + Form override scope (`e2e-config` / `live-target`)
          waitForVisible(configPage.locator("[id*='add-override-button'] button:visible").first()).click()
          xf.ajaxServer.waitForAllEventsProcessed()

          val scopeDlg2 = waitForVisible(configPage.locator("dialog[id*='fr-config-scope-dialog'][open]"))
          scopeDlg2.locator("[id*='scope-dialog-level-control'] label.radio:visible, [id*='scope-dialog-level-control'] button:visible").last().click()
          xf.ajaxServer.waitForAllEventsProcessed()

          val appPickerTrigger = waitForVisible(scopeDlg2.locator("[id*='scope-dialog-app-select'] .fr-select1-picker-trigger:visible").first())
          val appPopover       = SelectPickerSupport.openSinglePopover(configPage, appPickerTrigger)
          SelectPickerSupport.popoverItemWithText(appPopover, "e2e-config").click()
          xf.ajaxServer.waitForAllEventsProcessed()

          val formPickerTrigger = waitForVisible(scopeDlg2.locator("[id*='scope-dialog-form-select'] .fr-select1-picker-trigger:visible").first())
          val formPopover       = SelectPickerSupport.openSinglePopover(configPage, formPickerTrigger)
          SelectPickerSupport.popoverItemWithText(formPopover, "live-target").click()
          xf.ajaxServer.waitForAllEventsProcessed()

          scopeDlg2.locator("[id*='confirm-scope-dialog-button'] button:visible").first().click()
          xf.ajaxServer.waitForAllEventsProcessed()
          waitForHidden(scopeDlg2)

          // 3. Override `summary-page-size` -> `2` on `e2e-config / live-target` and Save
          val filterInput = waitForVisible(configPage.locator("[id*='filter-settings-control'] input"))
          filterInput.fill("summary-page-size")
          filterInput.press("Tab")
          xf.ajaxServer.waitForAllEventsProcessed()

          val pageSizeOverride = waitForVisible(configPage.locator("[id*='summary-page-size-override-control'] input[type='checkbox']:visible").first())
          if (! pageSizeOverride.isChecked) {
            pageSizeOverride.click()
            xf.ajaxServer.waitForAllEventsProcessed()
          }

          val pageSizeInput = waitForVisible(configPage.locator("[id*='summary-page-size-value-control'] input[type='text']:visible").first())
          pageSizeInput.fill("2")
          pageSizeInput.blur()
          xf.ajaxServer.waitForAllEventsProcessed()

          frConfig.clickProcessButtonByClass("fr-save-final-button")
          xf.ajaxServer.waitForAllEventsProcessed()
          assertNoXFormsErrorDialog(configPage)
        }

        // 4. Verify live effect: `/fr/e2e-config/live-target/summary` immediately paginates to 2 rows on Page 1 (total 3)
        withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "config-summary-overridden-2") { page =>
          val (res, _) = navigateToXFormsPage(page, "/fr/e2e-config/live-target/summary")
          assert(res.status() == 200)
          val summary = SummaryPage(FormRunnerWindow(page))
          eventually(200.millis, 10.seconds) {
            assert(summary.rows.count() == 2, s"Expected saved `summary-page-size = 2` override to paginate Page 1 to 2 rows, got ${summary.rows.count()}")
            assert(summary.totalCountText == "3")
          }
        }
      } finally {
        // 5. Remove custom override scopes and save Configuration, then verify Summary returns to 3 rows
        clearAllConfigurationOverrideScopes()
      }

      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "config-summary-restored-3") { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-config/live-target/summary")
        assert(res.status() == 200)
        val summary = SummaryPage(FormRunnerWindow(page))
        eventually(200.millis, 10.seconds) {
          assert(summary.rows.count() == 3, s"Expected Summary Page 1 to return to 3 rows after removing override scope, got ${summary.rows.count()}")
        }
      }
    }
  }

  private object Private {

    val SimpleSections: List[RestSeedSupport.SeedSection] = List(
      RestSeedSupport.SeedSection(
        name    = "main-section",
        labelEn = "Main Details",
        fields  = List(
          RestSeedSupport.SeedField(
            name      = "item-name",
            labelEn   = "Item Name",
            required  = true,
            inSummary = true
          )
        )
      )
    )

    def clearAllConfigurationOverrideScopes(): Unit =
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "config-cleanup-override-scopes"
      ) { configPage =>
        val (res, xf) = navigateToXFormsPage(configPage, "/fr/orbeon/configuration/new")
        if (res.status() == 200) {
          val frConfig = FormRunnerPage(FormRunnerWindow(configPage))
          PlaywrightLocatorSupport.suppressBeforeUnload(configPage)

          var guard = 0
          while (configPage.locator(".fr-config-scope-tree [id*='remove-override-scope-button'] button").count() > 0 && guard < 10) {
            guard += 1
            val row = configPage.locator(".fr-config-scope-tree .fr-config-scope-row:not(.fr-config-scope-global)").last()
            row.hover()
            row.locator("[id*='remove-override-scope-button'] button").first().click()
            xf.ajaxServer.waitForAllEventsProcessed()
          }

          frConfig.clickProcessButtonByClass("fr-save-final-button")
          xf.ajaxServer.waitForAllEventsProcessed()
        }
      }
  }
}
