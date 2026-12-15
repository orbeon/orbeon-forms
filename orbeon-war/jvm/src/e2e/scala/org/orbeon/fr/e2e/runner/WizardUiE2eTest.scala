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
import org.orbeon.fr.{FormRunnerPage, PlaywrightLocatorSupport, RestSeedSupport, WizardPage}
import org.orbeon.fr.e2e.E2eFunSpec

import scala.concurrent.duration.*


class WizardUiE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Runner Wizard navigation, validation modes, and separate TOC") {

    it("navigates subsections, toggles conditional wizard steps, and marks invalid TOC sections on `orbeon-features/wizard-and-navigation`") {
      withFormReady(app = "orbeon-features", form = "wizard-and-navigation") { window =>
        val page   = window.xformsWindow.page
        val frPage = new FormRunnerPage(window)
        val wizard = new WizardPage(window)

        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Initial active step is Step 1, and conditional Step 3 ("Overhead Rigging") is visible in the TOC
        assert(wizard.activeSectionTitleText.contains("1. Exhibitor Profile"))
        assert(tocContainsText(page, "3. Overhead Rigging"))

        // Toggling `needs-rigging` off hides Step 3 from the Wizard TOC immediately; toggling back on restores it
        val riggingCheckbox = frPage.controlByName("needs-rigging").locator("input[type='checkbox']").first()
        riggingCheckbox.click()
        frPage.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(! tocContainsText(page, "3. Overhead Rigging"))
        }

        riggingCheckbox.click()
        frPage.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(tocContainsText(page, "3. Overhead Rigging"))
        }

        // Clicking Next advances from Step 1 into Subsection 2.1, and Next again into Subsection 2.2
        wizard.clickNext()
        eventually(200.millis, 5.seconds) {
          assert(page.locator(".fr-wizard-body").innerText().contains("2.1 Floor Layout"))
        }

        // Introduce an invalid value (`demo-pods = 99 > 12`) in Subsection 2.1 before jumping via TOC in `free` mode
        frPage.fillInput("demo-pods", "99")

        wizard.clickNext()
        eventually(200.millis, 5.seconds) {
          assert(page.locator(".fr-wizard-body").innerText().contains("2.2 Power, Fiber"))
        }

        wizard.selectTocSection("4. Live Personalized Summary")
        eventually(200.millis, 5.seconds) {
          assert(wizard.activeSectionTitleText.contains("4. Live Personalized Summary"))
        }

        // Step 2 in the TOC reflects the invalid status from Subsection 2.1
        val step2TocLi = page.locator(".fr-wizard-toc > .fr-wizard-toc-inner ul.nav > li")
          .filter(new Locator.FilterOptions().setHasText("2. Booth Design"))
          .first()
        eventually(200.millis, 5.seconds) {
          assert(
            PlaywrightLocatorSupport.hasClass(step2TocLi, "invalid") ||
              step2TocLi.innerText().toLowerCase.contains("error"),
            s"Expected Step 2 TOC entry to carry `invalid` class or error badge, got class=${step2TocLi.getAttribute("class")}"
          )
        }

        PlaywrightLocatorSupport.assertNoXFormsErrorDialog(page)
      }
    }

    it("enforces `strict` vs `lax` forward and backward navigation rules across wizard steps") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-wizard",
        form      = "strict",
        titleEn   = "E2E Strict Wizard",
        sections  = ThreeStepWizardSections,
        wizard    = true
      )
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-wizard",
        form      = "lax",
        titleEn   = "E2E Lax Wizard",
        sections  = ThreeStepWizardSections,
        wizard    = true
      )

      // 1. Strict mode: blocks forward navigation to subsequent steps AND revokes access to previously visited
      //    steps (`fr-wizard-unvisit-following` / `strictIsAccessible`) as soon as an earlier step becomes invalid.
      withFormReady(app = "e2e-wizard", form = "strict") { window =>
        val frPage = new FormRunnerPage(window)
        val wizard = new WizardPage(window)
        PlaywrightLocatorSupport.suppressBeforeUnload(frPage.page)

        assert(wizard.activeSectionTitleText.contains("Step One"))

        // Blank required `field-1` disables `Next` and TOC buttons for `Step Two` & `Step Three`
        eventually(200.millis, 5.seconds) {
          assert(wizard.nextButton.isDisabled)
          assert(wizard.tocButtonForSection("Step Two").isDisabled)
          assert(wizard.tocButtonForSection("Step Three").isDisabled)
        }

        // Fill `field-1` -> visit `Step Two` -> fill `field-2` -> visit `Step Three`
        frPage.fillInput("field-1", "Step 1 OK")
        eventually(200.millis, 5.seconds) {
          assert(! wizard.nextButton.isDisabled)
        }
        wizard.clickNext()
        eventually(200.millis, 5.seconds) {
          assert(wizard.activeSectionTitleText.contains("Step Two"))
        }

        frPage.fillInput("field-2", "Step 2 OK")
        eventually(200.millis, 5.seconds) {
          assert(! wizard.nextButton.isDisabled)
        }
        wizard.clickNext()
        eventually(200.millis, 5.seconds) {
          assert(wizard.activeSectionTitleText.contains("Step Three"))
        }

        // Navigate back to `Step One` and break required `field-1`: in `strict` mode, previously visited
        // `Step Two` and `Step Three` immediately become inaccessible again!
        wizard.selectTocSection("Step One")
        eventually(200.millis, 5.seconds) {
          assert(wizard.activeSectionTitleText.contains("Step One"))
        }
        frPage.fillInput("field-1", "")
        eventually(200.millis, 5.seconds) {
          assert(wizard.nextButton.isDisabled)
          assert(wizard.tocButtonForSection("Step Two").isDisabled)
          assert(wizard.tocButtonForSection("Step Three").isDisabled)
        }

        // Restoring `field-1` unlocks forward navigation again
        frPage.fillInput("field-1", "Step 1 Restored")
        eventually(200.millis, 5.seconds) {
          assert(! wizard.nextButton.isDisabled)
          assert(! wizard.tocButtonForSection("Step Two").isDisabled)
        }
        wizard.clickNext()
        eventually(200.millis, 5.seconds) {
          assert(wizard.activeSectionTitleText.contains("Step Two"))
        }
      }

      // 2. Lax mode: blocks forward progression to unvisited steps beyond an invalid step, while allowing backward
      //    navigation AND keeping already-visited steps accessible (`isVisited || strictIsAccessible`) even if an
      //    earlier visited step becomes invalid!
      withFormReady(app = "e2e-wizard", form = "lax") { window =>
        val frPage = new FormRunnerPage(window)
        val wizard = new WizardPage(window)
        PlaywrightLocatorSupport.suppressBeforeUnload(frPage.page)

        frPage.fillInput("field-1", "Step 1 OK")
        wizard.clickNext()
        eventually(200.millis, 5.seconds) {
          assert(wizard.activeSectionTitleText.contains("Step Two"))
        }

        // Leave `Step Two` invalid (`field-2` blank): unvisited `Step Three` is disabled, while `Prev` to `Step One` works
        frPage.fillInput("field-2", "")
        eventually(200.millis, 5.seconds) {
          assert(wizard.nextButton.isDisabled)
          assert(wizard.tocButtonForSection("Step Three").isDisabled)
          assert(! wizard.prevButton.isDisabled)
        }

        wizard.clickPrev()
        eventually(200.millis, 5.seconds) {
          assert(wizard.activeSectionTitleText.contains("Step One"))
        }

        // Break `field-1` on `Step One`: unlike `strict` mode, `lax` mode keeps already-visited `Step Two` accessible
        // while keeping unvisited `Step Three` disabled!
        frPage.fillInput("field-1", "")
        eventually(200.millis, 5.seconds) {
          assert(! wizard.nextButton.isDisabled)
          assert(! wizard.tocButtonForSection("Step Two").isDisabled)
          assert(wizard.tocButtonForSection("Step Three").isDisabled)
        }
        wizard.clickNext()
        eventually(200.millis, 5.seconds) {
          assert(wizard.activeSectionTitleText.contains("Step Two"))
        }
      }
    }

    it("defers validation until navigation in `explicit` validation mode and supports Separate TOC layout") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-wizard",
        form      = "explicit",
        titleEn   = "E2E Explicit Validation Wizard",
        sections  = ExplicitWizardSections,
        wizard    = true
      )
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-wizard",
        form      = "separate-toc",
        titleEn   = "E2E Separate TOC Wizard",
        sections  = ThreeStepWizardSections,
        wizard    = true
      )

      // 1. Explicit validation mode: blurring an invalid integer does NOT show error until wizard navigation triggers `xxf:update-validity`
      withFormReady(app = "e2e-wizard", form = "explicit") { window =>
        val frPage = new FormRunnerPage(window)
        val wizard = new WizardPage(window)
        PlaywrightLocatorSupport.suppressBeforeUnload(frPage.page)

        frPage.fillInput("quantity", "not-an-int")
        assert(frPage.errorSummaryItemsByLevel("error").count() == 0)
        assert(! PlaywrightLocatorSupport.hasClass(frPage.controlByName("quantity"), "xforms-invalid"))
        assert(! frPage.page.locator(".fr-wizard-toc").first().innerText().contains("Errors"))

        // Clicking Next triggers `xxf:update-validity`, surfacing the error in the TOC (`Errors`) and Error Summary
        wizard.clickNext()
        eventually(200.millis, 5.seconds) {
          assert(frPage.page.locator(".fr-wizard-toc").first().innerText().contains("Errors"))
        }

        // Return to Order Step, fix `quantity = "42"`, and advance -> `Errors` badge clears
        wizard.selectTocSection("Order Step")
        frPage.fillInput("quantity", "42")
        wizard.clickNext()
        eventually(200.millis, 5.seconds) {
          assert(! frPage.page.locator(".fr-wizard-toc").first().innerText().contains("Errors"))
          assert(wizard.activeSectionTitleText.contains("Confirmation Step"))
        }
      }

      // 2. Separate TOC mode: starts on TOC overview with body hidden, opens body on click, and returns via `Content`
      withFormReady(app = "e2e-wizard", form = "separate-toc") { window =>
        val page   = window.xformsWindow.page
        val wizard = new WizardPage(window)
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        val tocRoot  = page.locator(".fr-wizard-toc").first()
        val bodyRoot = page.locator(".fr-wizard-body").first()

        assert(PlaywrightLocatorSupport.hasClass(tocRoot, "fr-wizard-separate-toc"))
        assert(! PlaywrightLocatorSupport.hasClass(tocRoot, "xforms-hidden"))
        assert(PlaywrightLocatorSupport.hasClass(bodyRoot, "xforms-hidden"))

        // Clicking "Step One" opens the wizard body and hides the separate TOC
        wizard.selectTocSection("Step One")
        eventually(200.millis, 5.seconds) {
          assert(! PlaywrightLocatorSupport.hasClass(bodyRoot, "xforms-hidden"))
          assert(PlaywrightLocatorSupport.hasClass(tocRoot, "xforms-hidden"))
        }

        // Clicking the `Content` (`wizard-toc`) process button returns to the separate TOC overview
        page.locator(".fr-buttons .fr-wizard-toc-button button").first().click()
        wizard.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(! PlaywrightLocatorSupport.hasClass(tocRoot, "xforms-hidden"))
          assert(PlaywrightLocatorSupport.hasClass(bodyRoot, "xforms-hidden"))
        }
      }
    }
  }

  private object Private {

    def tocContainsText(page: com.microsoft.playwright.Page, text: String): Boolean =
      page.locator(".fr-wizard-toc").first().innerText().contains(text)

    val ThreeStepWizardSections: List[SeedSection] = List(
      SeedSection(
        name    = "step-1",
        labelEn = "Step One",
        fields  = List(SeedField(name = "field-1", labelEn = "Field One", required = true, defaultValue = ""))
      ),
      SeedSection(
        name    = "step-2",
        labelEn = "Step Two",
        fields  = List(SeedField(name = "field-2", labelEn = "Field Two", required = true, defaultValue = "Prefilled 2"))
      ),
      SeedSection(
        name    = "step-3",
        labelEn = "Step Three",
        fields  = List(SeedField(name = "field-3", labelEn = "Field Three", required = true, defaultValue = "Prefilled 3"))
      )
    )

    val ExplicitWizardSections: List[SeedSection] = List(
      SeedSection(
        name    = "order-step",
        labelEn = "Order Step",
        fields  = List(
          SeedField(
            name       = "quantity",
            labelEn    = "Quantity",
            required   = true,
            xsdTypeOpt = Some("xs:integer")
          )
        )
      ),
      SeedSection(
        name    = "confirm-step",
        labelEn = "Confirmation Step",
        fields  = List(
          SeedField(name = "remarks", labelEn = "Remarks", defaultValue = "Ready")
        )
      )
    )
  }
}
