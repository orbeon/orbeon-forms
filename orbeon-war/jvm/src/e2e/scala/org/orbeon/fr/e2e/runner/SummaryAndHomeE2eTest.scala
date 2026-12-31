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
package org.orbeon.fr.e2e.runner

import com.microsoft.playwright.Locator
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.RestSeedSupport.{SeedField, SeedSection}
import org.orbeon.fr.{PlaywrightLocatorSupport, RestSeedSupport, SummaryPage, TestCredentials}
import org.orbeon.fr.e2e.E2eFunSpec

import scala.concurrent.duration.*


class SummaryAndHomeE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Runner Summary page operations and Forms Admin (`/fr/admin`)") {

    it("supports paging (>10 rows), `en`/`fr` language switching, free-text & structured search, duplicate, and bulk delete on Summary") {
      RestSeedSupport.publishFormDefinition(
        serverUrl  = resolvedOrbeonServerUrl,
        app        = "e2e-summary",
        form       = "catalog",
        titleEn    = "Product Catalog",
        titleFrOpt = Some("Catalogue Produits"),
        sections   = CatalogSections
      )

      (1 to 12).foreach { i =>
        val padded   = f"$i%02d"
        val category = if (i <= 10) "Hardware" else "Software"
        val status   = RestSeedSupport.seedFormData(
          serverUrl  = resolvedOrbeonServerUrl,
          app        = "e2e-summary",
          form       = "catalog",
          documentId = s"catalog-doc-$padded",
          sections   = CatalogSections,
          values     = Map(
            "product-code" -> s"PRD-$padded",
            "category"     -> category
          )
        )
        assert(status == 201 || status == 204)
      }

      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "summary-catalog") { page =>
        val (res, xfWin) = navigateToXFormsPage(page, "/fr/e2e-summary/catalog/summary")
        assert(res.status() == 200)
        val summary = new SummaryPage(xfWin)

        // 1. Paging: 12 records total -> page 1 displays 10 rows ("1 to 10 of 12"), Next displays 2 rows ("11 to 12 of 12")
        eventually(200.millis, 10.seconds) {
          assert(summary.totalCountText == "12")
          assert(summary.rows.count() == 10)
          assert(summary.pagingNumbersText.contains("1 to 10 of 12"))
        }

        page.locator(".xbl-fr-pager .fr-navigate-next button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(summary.rows.count() == 2)
          assert(summary.pagingNumbersText.contains("11 to 12 of 12"))
        }

        page.locator(".xbl-fr-pager .fr-navigate-prev button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(summary.rows.count() == 10)
        }

        // 2. Bilingual `en` <-> `fr` navbar language switch updates form title & summary column headings
        switchNavbarLanguage(page, summary, "Français")
        eventually(200.millis, 10.seconds) {
          val tableHeaderText = page.locator(".fr-search-results thead").first().innerText()
          assert(tableHeaderText.contains("Code Produit"))
          assert(tableHeaderText.contains("Catégorie"))
        }

        switchNavbarLanguage(page, summary, "English")
        eventually(200.millis, 10.seconds) {
          val tableHeaderText = page.locator(".fr-search-results thead").first().innerText()
          assert(tableHeaderText.contains("Product Code"))
          assert(tableHeaderText.contains("Category"))
        }

        // 3. Free-text search narrows to `PRD-11`, clearing restores all 12 rows
        summary.searchFreeText("PRD-11")
        eventually(200.millis, 10.seconds) {
          assert(summary.totalCountText == "1")
          assert(summary.rows.count() == 1)
          assert(summary.rows.first().innerText().contains("PRD-11"))
        }

        summary.searchFreeText("")
        eventually(200.millis, 10.seconds) {
          assert(summary.totalCountText == "12")
        }

        // 4. Structured search on `Category = Software` matches `PRD-11` and `PRD-12` (2 rows)
        page.locator(".fr-search-show-button button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        val structuredOptions = PlaywrightLocatorSupport.waitForVisible(page.locator("fieldset.fr-search-options"))

        val categorySearchInput = structuredOptions
          .locator(".fr-search-item")
          .filter(new Locator.FilterOptions().setHasText("Category"))
          .first()
          .locator("input:visible")
          .first()
        categorySearchInput.fill("Software")
        categorySearchInput.blur()
        summary.ajaxServer.waitForAllEventsProcessed()

        page.locator(".fr-search-button button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(summary.totalCountText == "2")
          assert(summary.rows.count() == 2)
        }

        // 5. Duplicate `PRD-11`: selects 1 row, clicks `Duplicate`, and verifies matching `Software` records
        //    increment from 2 to 3 while the structured search filter remains active.
        summary.selectRowContaining("PRD-11")

        page.locator(".fr-buttons .fr-duplicate-button button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 15.seconds) {
          assert(summary.totalCountText == "3")
          assert(summary.rows.count() == 3)
        }

        // 6. Bulk delete all 3 `Software` records (`PRD-11`, its duplicate, and `PRD-12`) -> leaves 10 `Hardware` records
        (0 until 3).foreach { idx =>
          val checkbox = summary.rows.nth(idx).locator("input[type='checkbox']").first()
          if (! checkbox.isChecked) {
            checkbox.click()
            summary.ajaxServer.waitForAllEventsProcessed()
          }
        }

        page.locator(".fr-buttons .fr-delete-button button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        val confirmDialog = PlaywrightLocatorSupport.waitForVisible(page.locator("dialog[id*='delete-confirmation-dialog'][open]"))
        confirmDialog.locator("button:has-text('Yes')").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()

        eventually(200.millis, 10.seconds) {
          assert(summary.totalCountText == "0")
        }

        // Close structured search options (which clears queries) and click Search to confirm 10 `Hardware` records remain
        page.locator(".fr-search-show-button button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        page.locator(".fr-search-button button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(summary.totalCountText == "10")
          assert(summary.rows.count() == 10)
        }
      }
    }

    it("gates `/fr/admin` by `oxf.fr.forms-admin.roles` (#2905), toggles Make Unavailable / Make Available, and runs database reindexing") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-admin",
        form      = "toggle-availability",
        titleEn   = "E2E Admin Toggle Availability",
        sections  = CatalogSections
      )

      // 1. Non-admin user gets 403 on `/fr/admin`, while `/fr/forms` remains accessible (200) without admin operations
      withBrowserPage(credentialsOpt = Some(TestCredentials.User), label = "admin-unauthorized-user") { userPage =>
        val adminRes = userPage.navigate(resolvedOrbeonServerUrl + "/fr/admin")
        assert(adminRes.status() == 403, s"Expected 403 on `/fr/admin` for non-admin user, got ${adminRes.status()}")

        val (formsRes, _) = navigateToXFormsPage(userPage, "/fr/forms")
        assert(formsRes.status() == 200)
        assert(! userPage.locator("#operations-button").isVisible)
      }

      // 2. Admin user (`orbeon-admin`) accesses `/fr/admin`, unpublishes `e2e-admin/toggle-availability` -> 404,
      //    re-publishes it -> 200, and triggers database reindexing.
      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "admin-operations") { adminPage =>
        val (res, xfAdmin) = navigateToXFormsPage(
          adminPage,
          "/fr/admin?fr-search-app=exact:e2e-admin&fr-search-form=exact:toggle-availability"
        )
        assert(res.status() == 200)

        val targetRow = adminPage.locator("table.fr-forms-table tbody tr")
          .filter(new Locator.FilterOptions().setHasText("toggle-availability"))
          .first()
        PlaywrightLocatorSupport.waitForVisible(targetRow)

        // Select form checkbox and trigger `Make Unavailable` (`#fr-unpublish-local-button`)
        targetRow.locator("td.fr-home-select input[type='checkbox']").first().click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()

        adminPage.locator("#operations-button").click()
        adminPage.locator("[id$='fr-unpublish-local-button'] button").first().click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()

        val unpublishConfirm = PlaywrightLocatorSupport.waitForVisible(
          adminPage.locator("dialog[id*='publish-confirmation-dialog'][open]")
        )
        unpublishConfirm.locator("button:has-text('Yes')").first().click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()
        PlaywrightLocatorSupport.waitForHidden(unpublishConfirm)

        // Verify `/new` and `/summary` now return HTTP 404 when unavailable
        withBrowserPage(credentialsOpt = Some(TestCredentials.User), label = "verify-unavailable-404") { checkPage =>
          val new404 = checkPage.navigate(resolvedOrbeonServerUrl + "/fr/e2e-admin/toggle-availability/new")
          assert(new404.status() == 404, s"Expected 404 on `/new` after Make Unavailable, got ${new404.status()}")

          val sum404 = checkPage.navigate(resolvedOrbeonServerUrl + "/fr/e2e-admin/toggle-availability/summary")
          assert(sum404.status() == 404, s"Expected 404 on `/summary` after Make Unavailable, got ${sum404.status()}")
        }

        // Re-select form and trigger `Make Available` (`#fr-publish-local-button`)
        targetRow.locator("td.fr-home-select input[type='checkbox']").first().click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()

        adminPage.locator("#operations-button").click()
        adminPage.locator("[id$='fr-publish-local-button'] button").first().click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()

        val publishConfirm = PlaywrightLocatorSupport.waitForVisible(
          adminPage.locator("dialog[id*='publish-confirmation-dialog'][open]")
        )
        publishConfirm.locator("button:has-text('Yes')").first().click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()
        PlaywrightLocatorSupport.waitForHidden(publishConfirm)

        // Verify `/new` returns HTTP 200 again
        withBrowserPage(credentialsOpt = Some(TestCredentials.User), label = "verify-available-200") { checkPage =>
          val (new200, _) = navigateToXFormsPage(checkPage, "/fr/e2e-admin/toggle-availability/new")
          assert(new200.status() == 200)
        }

        // Trigger database reindexing from `.fr-admin-actions-end` and wait for completion.
        // Match `"Reindex database(s)"` rather than `"Reindex"` so Playwright does not substring-match `"Stop reindexing"`.
        val reindexBtn = adminPage.locator(".fr-admin-actions-end button")
          .filter(new Locator.FilterOptions().setHasText("Reindex database(s)"))
          .first()
        PlaywrightLocatorSupport.waitForVisible(reindexBtn)
        reindexBtn.click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()

        val reindexConfirm = PlaywrightLocatorSupport.waitForVisible(
          adminPage.locator("dialog[id*='reindex-confirmation-dialog'][open]")
        )
        reindexConfirm.locator("button:has-text('Yes')").first().click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()
        PlaywrightLocatorSupport.waitForHidden(reindexConfirm)

        val reindexStatus = adminPage.locator(".fr-reindex-status")
        eventually(500.millis, 90.seconds) {
          assert(reindexBtn.isVisible, "Expected Reindex button to return to ready (`done`) state after completion")
          assert(
            reindexStatus.isVisible && reindexStatus.innerText().contains("The reindexing operation is finished"),
            "Expected `.fr-reindex-status` to report reindexing completion"
          )
        }
        PlaywrightLocatorSupport.assertNoXFormsErrorDialog(adminPage)
      }
    }
  }

  private object Private {

    val CatalogSections: List[SeedSection] = List(
      SeedSection(
        name       = "catalog-section",
        labelEn    = "Product Details",
        labelFrOpt = Some("Détails du Produit"),
        fields     = List(
          SeedField(
            name       = "product-code",
            labelEn    = "Product Code",
            labelFrOpt = Some("Code Produit"),
            required   = true,
            inSummary  = true
          ),
          SeedField(
            name       = "category",
            labelEn    = "Category",
            labelFrOpt = Some("Catégorie"),
            required   = true,
            inSummary  = true
          )
        )
      )
    )

    def switchNavbarLanguage(page: com.microsoft.playwright.Page, summary: SummaryPage, languageLabel: String): Unit = {
      val langContainer = page.locator(".fr-language-choice").first()
      langContainer.locator(".dropdown-toggle").first().click()
      langContainer.locator(".dropdown-menu .dropdown-item button")
        .filter(new Locator.FilterOptions().setHasText(languageLabel))
        .first()
        .click()
      summary.ajaxServer.waitForAllEventsProcessed()
    }
  }
}
