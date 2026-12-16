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

import com.microsoft.playwright.{Locator, Page}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, hasClass, waitForVisible}
import org.orbeon.fr.*
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.oxf.util.StringUtils.*

import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


/**
  * End-to-end coverage for the Form Runner Landing page (`/fr/`) and Landing Cards:
  *   - Workspace vs. lazy-loaded `Demos` tab switching (`#fr-landing-tablist`, `#2777`)
  *   - Role-gated `New Form` button (`#fr-landing-new-form-button`) and Form Builder `card-form-data` visibility
  *   - Live card filtering (`#fr-landing-filter-input`), empty-state reset (`.fr-landing-no-results`), and toolbar Refresh
  *   - Card thumbnails, row pills, and navigation from card rows to Form Runner
  *   - Live customization of Landing cards (`fr:card-quick-links` + `fr:card-form-data` presets) via `/fr/orbeon/configuration`
  */
class LandingPageAndCardsE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Runner Landing page (`/fr/`) and Landing Cards") {

    it("renders Workspace and lazy-loaded Demos tabs (#2777), gates Form Builder UI by role, filters cards live, and navigates from card rows") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-landing",
        form      = "project-tracker",
        titleEn   = "E2E Landing Project Tracker",
        sections  = TrackerSections
      )
      RestSeedSupport.seedFormData(
        serverUrl  = resolvedOrbeonServerUrl,
        app        = "e2e-landing",
        form       = "project-tracker",
        documentId = "e2e-landing-doc-1",
        sections   = TrackerSections,
        values     = Map("project-name" -> "Apollo Redesign")
      )

      // 1. Unprivileged `orbeon-user` sees Workspace & Demos tabs, does NOT see `New Form` (`#fr-landing-new-form-button` is hidden)
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.User),
        viewportOpt    = Some((1440, 900)),
        label          = "landing-unprivileged-user"
      ) { userPage =>
        val pageErrors = ListBuffer.empty[String]
        userPage.onPageError(err => pageErrors += err)

        val (res, xf) = navigateToXFormsPage(userPage, "/fr/")
        assert(res.status() == 200)

        waitForVisible(userPage.locator("#fr-landing-container"))
        val newFormBtn = userPage.locator("#fr-landing-new-form-button")
        assert(hasClass(newFormBtn, "xforms-hidden") || ! newFormBtn.isVisible, "Expected `New Form` button to be hidden for non-Form-Builder user")

        // Workspace tab is active initially and lists the seeded workspace form (`E2E Landing Project Tracker`)
        val workspaceTab = waitForVisible(userPage.locator("#fr-landing-tab-workspace"))
        val demosTab     = waitForVisible(userPage.locator("#fr-landing-tab-demos"))
        assert(workspaceTab.getAttribute("aria-selected") == "true")
        assert(demosTab.getAttribute("aria-selected") == "false")

        val workspacePanel = waitForVisible(userPage.locator("#fr-landing-panel-workspace"))
        eventually(200.millis, 10.seconds) {
          assert(workspacePanel.innerText().contains("E2E Landing Project Tracker"))
        }

        // Switch to lazy-loaded `Demos` tab (#2777) and verify `Demo Forms` + `Demo Features` cards load with SVG thumbnails
        demosTab.click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(demosTab.getAttribute("aria-selected") == "true")
          val demosPanel = userPage.locator("#fr-landing-panel-demos")
          assert(demosPanel.isVisible)
          val demosText = demosPanel.innerText()
          assert(demosText.contains("Bookshelf") || demosText.contains("Auto Insurance"), s"Expected `orbeon-demos` rows in Demos tab, got: $demosText")
          assert(demosPanel.locator("img[src*='showcase.svg'], img[src*='checkboxes.svg']").count() >= 1)
        }

        // Exercise live search filter (`#fr-landing-filter-input`) and empty-state reset (`.fr-landing-no-results`)
        val filterInput = waitForVisible(userPage.locator("#fr-landing-filter-input"))
        filterInput.fill("zzz-nonexistent-landing-card-999")
        xf.ajaxServer.waitForAllEventsProcessed()
        val noResults = waitForVisible(userPage.locator(".fr-landing-no-results"))
        assert(noResults.isVisible)

        // Click the empty-state reset button (`.fr-landing-filter-reset`) and verify cards reappear
        noResults.locator(".fr-landing-filter-reset").click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(filterInput.inputValue().isEmpty)
          assert(! noResults.isVisible || hasClass(noResults, "xforms-hidden"))
        }

        assert(pageErrors.isEmpty, s"Unexpected JS errors on `/fr/`: ${pageErrors.mkString("; ")}")
        assertNoXFormsErrorDialog(userPage)
      }

      // 2. Form Builder Admin (`orbeon-admin`) sees `New Form` button, triggers toolbar Refresh announcement, and navigates from a card row
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "landing-admin-navigation"
      ) { adminPage =>
        val (res, xf) = navigateToXFormsPage(adminPage, "/fr/")
        assert(res.status() == 200)

        val newFormBtn = waitForVisible(adminPage.locator("#fr-landing-new-form-button"))
        assert(! hasClass(newFormBtn, "xforms-hidden"))
        assert(Option(newFormBtn.getAttribute("href")).getOrElse("").endsWith("/fr/orbeon/builder/new"))

        // Click toolbar Refresh (`#fr-landing-refresh-button`) and verify screen-reader live region announces update timestamp
        val refreshBtn = waitForVisible(adminPage.locator("[id*='fr-landing-refresh-button'] button"))
        refreshBtn.click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          val statusText = adminPage.locator("#fr-landing-container p.fr-sr-status[role='status']").first().innerText().trimAllToEmpty
          assert(statusText.nonEmpty, "Expected non-empty refresh announcement in `p.fr-sr-status`")
        }

        // Click the `E2E Landing Project Tracker` primary row link in the Workspace `Published Forms` card
        val trackerLink = waitForVisible(
          adminPage
            .locator("#fr-landing-panel-workspace a.fr-card-row-primary")
            .filter(new Locator.FilterOptions().setHasText("E2E Landing Project Tracker"))
            .first()
        )
        trackerLink.click()
        PlaywrightLocatorSupport.waitForUrlContaining(adminPage, "/fr/e2e-landing/project-tracker/")
        assertNoXFormsErrorDialog(adminPage)
      }
    }

    it("customizes Landing cards (`Quick Links`, `Form Builder Forms`, and `Bookshelf` `card-form-data`) via `/fr/orbeon/configuration` and restores defaults") {
      try {
        // 1. Open `/fr/orbeon/configuration/new` as `orbeon-admin` and add `Quick Links` + `Form Builder Forms` + `Bookshelf` presets
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "landing-cards-editor-save"
        ) { configPage =>
          val (res, xf) = navigateToXFormsPage(configPage, "/fr/orbeon/configuration/new")
          assert(res.status() == 200)
          val frConfig = FormRunnerPage(FormRunnerWindow(configPage))
          PlaywrightLocatorSupport.suppressBeforeUnload(configPage)

          val filterInput = waitForVisible(configPage.locator("[id*='filter-settings-control'] input"))
          filterInput.fill("landing-cards")
          filterInput.press("Tab")
          xf.ajaxServer.waitForAllEventsProcessed()

          val lcOverride = waitForVisible(configPage.locator("[id*='landing-cards-override-control'] input[type='checkbox']:visible").first())
          if (! lcOverride.isChecked) {
            lcOverride.click()
            xf.ajaxServer.waitForAllEventsProcessed()
          }

          val lce = waitForVisible(configPage.locator("[id*='landing-cards-value-control']").first())

          // Add a `Quick Links` card via `#fr-lce-add-quick-links`
          lce.locator("[id*='fr-lce-add-quick-links'] button:visible").first().click()
          xf.ajaxServer.waitForAllEventsProcessed()

          // Add `Form Builder Forms` and `Bookshelf` `card-form-data` presets from the `Add Preset` dropdown
          addLandingCardPreset(lce, xf.ajaxServer, "Form Builder")
          addLandingCardPreset(lce, xf.ajaxServer, "Bookshelf")

          frConfig.clickProcessButtonByClass("fr-save-final-button")
          xf.ajaxServer.waitForAllEventsProcessed()
          assertNoXFormsErrorDialog(configPage)
        }

        // 2. Reload `/fr/` as `orbeon-admin`: verify Quick Links (`.fr-landing-quick-links-list`), Form Builder Forms (`card-form-data`),
        //    and Bookshelf (`card-form-data` on Demos tab) all render live
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "landing-custom-cards-admin"
        ) { adminLanding =>
          val (res, xf) = navigateToXFormsPage(adminLanding, "/fr/")
          assert(res.status() == 200)

          val workspacePanel = waitForVisible(adminLanding.locator("#fr-landing-panel-workspace"))
          waitForVisible(workspacePanel.locator(".fr-landing-quick-links-list").first())
          eventually(200.millis, 10.seconds) {
            val wsText = workspacePanel.innerText()
            assert(wsText.contains("Form Builder"), s"Expected `Form Builder Forms` card on Workspace tab for Admin, got: $wsText")
          }

          // Switch to `Demos` tab and verify the `Bookshelf` `card-form-data` card lists Bookshelf book titles
          adminLanding.locator("#fr-landing-tab-demos").click()
          xf.ajaxServer.waitForAllEventsProcessed()
          val demosPanel = waitForVisible(adminLanding.locator("#fr-landing-panel-demos"))
          eventually(200.millis, 10.seconds) {
            assert(
              demosPanel.locator(".xbl-fr-card-form-data").count() >= 1,
              "Expected `Bookshelf` `fr:card-form-data` card on Demos tab"
            )
          }
          assertNoXFormsErrorDialog(adminLanding)
        }

        // 3. Reload `/fr/` as unprivileged `orbeon-user`: verify the `orbeon/builder` `Form Builder Forms` `card-form-data` card is hidden
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.User),
          viewportOpt    = Some((1440, 900)),
          label          = "landing-custom-cards-user"
        ) { userLanding =>
          val (res, _) = navigateToXFormsPage(userLanding, "/fr/")
          assert(res.status() == 200)

          val workspacePanel = waitForVisible(userLanding.locator("#fr-landing-panel-workspace"))
          val visibleFbDataCards = workspacePanel
            .locator(".xbl-fr-card-form-data:visible")
            .all()
            .asScala
            .count(el => ! hasClass(el, "xforms-disabled") && ! hasClass(el, "xforms-hidden"))
          assert(visibleFbDataCards == 0, s"Expected `orbeon/builder` `card-form-data` to be hidden for non-author user, saw $visibleFbDataCards")
          assertNoXFormsErrorDialog(userLanding)
        }
      } finally {
        // Restore default `oxf.fr.landing.cards` by unchecking `#landing-cards-override-control` and saving `/fr/orbeon/configuration`
        resetLandingCardsOverride()
      }
    }
  }

  private object Private {

    val TrackerSections: List[RestSeedSupport.SeedSection] = List(
      RestSeedSupport.SeedSection(
        name    = "tracker-section",
        labelEn = "Project Details",
        fields  = List(
          RestSeedSupport.SeedField(
            name      = "project-name",
            labelEn   = "Project Name",
            required  = true,
            inSummary = true
          )
        )
      )
    )

    def addLandingCardPreset(lce: Locator, ajax: AjaxServer, presetText: String): Unit = {
      val presetToggle = waitForVisible(lce.locator(".dropdown > button.dropdown-toggle:visible").first())
      presetToggle.click()
      val itemBtn = waitForVisible(
        lce
          .locator(".dropdown-menu .dropdown-item button:visible, .dropdown-menu li button:visible")
          .filter(new Locator.FilterOptions().setHasText(presetText))
          .first()
      )
      itemBtn.click()
      ajax.waitForAllEventsProcessed()
    }

    def resetLandingCardsOverride(): Unit =
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "landing-cards-editor-reset"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/orbeon/configuration/new")
        if (res.status() == 200) {
          val frConfig = FormRunnerPage(FormRunnerWindow(page))
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          val filterInput = waitForVisible(page.locator("[id*='filter-settings-control'] input"))
          filterInput.fill("landing-cards")
          filterInput.press("Tab")
          xf.ajaxServer.waitForAllEventsProcessed()

          val lcOverride = page.locator("[id*='landing-cards-override-control'] input[type='checkbox']:visible")
          if (lcOverride.count() > 0 && lcOverride.first().isChecked) {
            lcOverride.first().click()
            xf.ajaxServer.waitForAllEventsProcessed()
            frConfig.clickProcessButtonByClass("fr-save-final-button")
            xf.ajaxServer.waitForAllEventsProcessed()
          }
        }
      }
  }
}
