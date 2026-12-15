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
import com.microsoft.playwright.options.ColorScheme
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.RestSeedSupport.{SeedConstraint, SeedField, SeedSection}
import org.orbeon.fr.{FormRunnerPage, FormRunnerWindow, PlaywrightLocatorSupport, RestSeedSupport}
import org.orbeon.fr.e2e.E2eFunSpec

import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*


class LifecycleAndProcessButtonsE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Runner lifecycle, Error Summary, and process buttons") {

    it("smoke-loads built-in demo and feature forms in light and dark color schemes with zero page errors") {
      val formsToSmokeTest = List(
        ("orbeon-demos",    "bookshelf",             Some("fr-color-scheme=light"), Some(ColorScheme.LIGHT)),
        ("orbeon-demos",    "bookshelf",             Some("fr-color-scheme=dark"),  Some(ColorScheme.DARK)),
        ("orbeon-demos",    "dmv-14",                None,                          None),
        ("orbeon-demos",    "w9",                    None,                          None),
        ("orbeon-features", "validation-and-alerts", None,                          None)
      )

      var lightBgOpt: Option[String] = None
      var darkBgOpt : Option[String] = None

      formsToSmokeTest.foreach { case (app, form, queryOpt, schemeOpt) =>
        withBrowserPage(colorSchemeOpt = schemeOpt, label = s"smoke-$app-$form") { page =>
          val pageErrors = ListBuffer.empty[String]
          page.onPageError(err => pageErrors += err)

          val path             = s"/fr/$app/$form/new" + queryOpt.map("?" + _).getOrElse("")
          val (res, xfWindow)  = navigateToXFormsPage(page, path)
          assert(res.status() == 200, s"Expected HTTP 200 loading `$path`, got ${res.status()}")

          eventually(200.millis, 10.seconds) {
            assert(page.evaluate("() => Boolean(ORBEON.fr && ORBEON.fr.API && ORBEON.fr.API.getForm())").asInstanceOf[Boolean])
          }
          xfWindow.ajaxServer.waitForAllEventsProcessed()

          PlaywrightLocatorSupport.assertNoXFormsErrorDialog(page)
          assert(pageErrors.isEmpty, s"Unexpected JS page errors on `$path`: ${pageErrors.mkString("; ")}")

          val computedBg = page.evaluate("() => getComputedStyle(document.querySelector('.orbeon') || document.body).backgroundColor").asInstanceOf[String]
          if (queryOpt.contains("fr-color-scheme=light"))
            lightBgOpt = Some(computedBg)
          else if (queryOpt.contains("fr-color-scheme=dark"))
            darkBgOpt = Some(computedBg)
        }
      }

      assert(lightBgOpt.isDefined && darkBgOpt.isDefined)
      assert(lightBgOpt != darkBgOpt, s"Expected distinct light vs dark theme background colors, got $lightBgOpt")
    }

    it("displays error, warning, and info severities in Error Summary, focuses target controls, and handles the warning review dialog") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-process",
        form      = "error-summary",
        titleEn   = "E2E Error Summary & Warning Dialog",
        sections  = ErrorSummarySections
      )

      withFormReady(app = "e2e-process", form = "error-summary") { window =>
        val frPage = new FormRunnerPage(window)
        val page   = frPage.page

        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // 1. Trigger Save while required `request-title` and `budget-amount` are blank -> opens modal validation dialog & 2 blocking errors
        frPage.clickProcessButtonByClass("fr-save-final-button")
        val errorDialog1 = PlaywrightLocatorSupport.waitForVisible(page.locator("dialog#fr-validation-dialog[open]"))
        assert(! errorDialog1.locator("button:has-text('Continue')").isVisible)
        errorDialog1.locator("[id$='fr-validation-dialog-cancel'] button, button:has-text('Double Check')").first().click()
        frPage.ajaxServer.waitForAllEventsProcessed()
        PlaywrightLocatorSupport.waitForHidden(errorDialog1)

        eventually(200.millis, 10.seconds) {
          assert(frPage.errorSummaryItemsByLevel("error").count() == 2)
        }

        // Clicking the second Error Summary link scrolls to and focuses `budget-amount`
        frPage.errorSummaryItemsByLevel("error")
          .filter(new Locator.FilterOptions().setHasText("Budget Amount"))
          .first()
          .locator("button, a")
          .first()
          .click()
        frPage.ajaxServer.waitForAllEventsProcessed()

        eventually(200.millis, 5.seconds) {
          val activeControlMatches = page.evaluate(
            "() => Boolean(document.activeElement && document.activeElement.closest(\"[id$='budget-amount-control']\"))"
          ).asInstanceOf[Boolean]
          assert(activeControlMatches, "Expected clicking Error Summary entry to focus `budget-amount-control`")
        }

        // 2. Fill valid title + out-of-policy amount (150 > 100) -> custom error constraint
        frPage.fillInput("request-title", "Core Upgrade")
        frPage.fillInput("budget-amount", "150")
        eventually(200.millis, 5.seconds) {
          assert(frPage.errorSummaryItemsByLevel("error").count() == 1)
          assert(frPage.errorSummaryItemsByLevel("error").first().innerText().contains("Amount must not exceed 100"))
        }

        // 3. Lower amount to 25 (>= 10 and < 50) -> advisory `info` level only
        frPage.fillInput("budget-amount", "25")
        eventually(200.millis, 5.seconds) {
          assert(frPage.errorSummaryItemsByLevel("error").count() == 0)
          assert(frPage.errorSummaryItemsByLevel("warning").count() == 0)
          assert(frPage.errorSummaryItemsByLevel("info").count() == 1)
          assert(frPage.errorSummaryItemsByLevel("info").first().innerText().contains("Standard manager notification"))
        }

        // 4. Set amount to 75 (>= 50 and <= 100) -> non-blocking `warning` level
        frPage.fillInput("budget-amount", "75")
        eventually(200.millis, 5.seconds) {
          assert(frPage.errorSummaryItemsByLevel("error").count() == 0)
          assert(frPage.errorSummaryItemsByLevel("warning").count() == 1)
          assert(frPage.errorSummaryItemsByLevel("warning").first().innerText().contains("Finance VP review recommended"))
        }

        // 5. Clicking Save with an active warning opens `fr-validation-dialog`
        frPage.clickProcessButtonByClass("fr-save-final-button")
        val validationDialog = PlaywrightLocatorSupport.waitForVisible(page.locator("dialog.fr-validation-dialog[open]"))

        // Clicking "Double Check" cancels the save and keeps the document in `/new`
        validationDialog.locator("[id$='fr-validation-dialog-cancel'] button, button:has-text('Double Check')").first().click()
        frPage.ajaxServer.waitForAllEventsProcessed()
        PlaywrightLocatorSupport.waitForHidden(validationDialog)
        assert(PlaywrightLocatorSupport.liveUrl(page).contains("/fr/e2e-process/error-summary/new"))

        // Clicking Save again and choosing "Continue" proceeds with saving and transitions `new` -> `edit/<docId>`
        frPage.clickProcessButtonByClass("fr-save-final-button")
        val validationDialog2 = PlaywrightLocatorSupport.waitForVisible(page.locator("dialog.fr-validation-dialog[open]"))
        validationDialog2.locator("button:has-text('Continue')").first().click()
        frPage.ajaxServer.waitForAllEventsProcessed()

        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-process/error-summary/edit/")
        PlaywrightLocatorSupport.assertNoXFormsErrorDialog(page)
      }
    }

    it("supports save-draft with invalid data, blocks save-final until valid, round-trips edit <-> review without beforeunload (#3718), and sends XML & PDF URL") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-process",
        form      = "echo-xml",
        titleEn   = "E2E Process Echo XML",
        sections  = EchoSections
      )
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-process",
        form      = "echo-pdf-url",
        titleEn   = "E2E Process Echo PDF URL",
        sections  = EchoSections
      )

      // Do NOT call `suppressBeforeUnload`: verify `#3718` produces zero native browser dialogs during edit <-> review!
      withBrowserPage(label = "process-roundtrip-echo-xml") { page =>
        val unexpectedDialogs = ListBuffer.empty[String]
        page.onDialog { dialog =>
          unexpectedDialogs += s"${dialog. `type`()}: ${dialog.message()}"
          dialog.accept()
        }

        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-process/echo-xml/new")
        assert(res.status() == 200)
        val window = FormRunnerWindow(page)
        val frPage = new FormRunnerPage(window)

        // 1. Leave required `project-name` empty, fill optional `notes`, and click `Save Progress` (`save-draft`)
        frPage.fillInput("notes", "Draft with missing required field")
        frPage.clickProcessButtonByClass("fr-save-draft-button")

        // `save-draft` bypasses `validate-all` and transitions `/new` -> `/edit/<docId>`
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-process/echo-xml/edit/")

        // 2. Clicking `Save` (`save-final`) while `project-name` is still empty is blocked by `validate-all`
        frPage.clickProcessButtonByClass("fr-save-final-button")
        val blockedDialog = PlaywrightLocatorSupport.waitForVisible(page.locator("dialog#fr-validation-dialog[open]"))
        blockedDialog.locator("[id$='fr-validation-dialog-cancel'] button, button:has-text('Double Check')").first().click()
        frPage.ajaxServer.waitForAllEventsProcessed()
        PlaywrightLocatorSupport.waitForHidden(blockedDialog)
        eventually(200.millis, 5.seconds) {
          assert(frPage.errorSummaryItemsByLevel("error").count() == 1)
        }

        // 3. Populate required `project-name`, save final, and transition `edit` -> `review` (`view`) -> `edit`
        //    Note: `review` (`tryChangeMode(mode = "view")`) uses an XForms `replace="all"` server-side forward POST,
        //    so `#fr-view` switches from `.fr-mode-edit` to `.fr-mode-view`.
        frPage.fillInput("project-name", "Apollo 2026")
        frPage.clickProcessButtonByClass("fr-save-final-button")
        eventually(200.millis, 5.seconds) {
          assert(frPage.errorSummaryItemsByLevel("error").count() == 0)
        }

        page.locator(".fr-buttons .fr-review-button button").first().click()
        PlaywrightLocatorSupport.waitForVisible(page.locator("#fr-view.fr-mode-view"))
        page.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined' && typeof ORBEON.xforms.Globals !== 'undefined'")
        FormRunnerWindow(page).xformsWindow.ajaxServer.waitForAllEventsProcessed()
        assert(page.locator("[id$='project-name-control']").first().innerText().contains("Apollo 2026"))
        assert(unexpectedDialogs.isEmpty, s"Expected zero `beforeunload` dialogs on edit -> review (#3718), got: $unexpectedDialogs")

        // Click `Edit` from `view` mode to return to `edit` mode
        page.locator(".fr-buttons .fr-edit-button button").first().click()
        PlaywrightLocatorSupport.waitForVisible(page.locator("#fr-view.fr-mode-edit"))
        page.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined' && typeof ORBEON.xforms.Globals !== 'undefined'")
        FormRunnerWindow(page).xformsWindow.ajaxServer.waitForAllEventsProcessed()
        assert(unexpectedDialogs.isEmpty, s"Expected zero `beforeunload` dialogs on review -> edit (#3718), got: $unexpectedDialogs")

        // 4. Click `Send` (`replace="all"` to `/fr/service/custom/orbeon/echo` with `content = xml`)
        page.locator(".fr-buttons .fr-send-button button").first().click()
        eventually(200.millis, 15.seconds) {
          val serialized = serializeCurrentDocument(page)
          assert(serialized.contains("<project-name>Apollo 2026</project-name>"), s"Expected echoed `<project-name>`, got: $serialized")
          assert(serialized.contains("<notes>Draft with missing required field</notes>"), s"Expected echoed `<notes>`, got: $serialized")
        }
      }

      // 5. Verify `Send` with `content = pdf-url` echoes a generated PDF URL
      withBrowserPage(label = "process-echo-pdf-url") { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-process/echo-pdf-url/new")
        assert(res.status() == 200)
        val frPage = new FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        frPage.fillInput("project-name", "PDF Echo Check")
        page.locator(".fr-buttons .fr-send-button button").first().click()

        eventually(200.millis, 20.seconds) {
          val serialized = serializeCurrentDocument(page)
          assert(serialized.contains("/xforms-server/dynamic/"), s"Expected echoed `<url>` with `/xforms-server/dynamic/`, got: $serialized")
        }
      }
    }
  }

  private object Private {

    val ErrorSummarySections: List[SeedSection] = List(
      SeedSection(
        name    = "main-section",
        labelEn = "Request Details",
        fields  = List(
          SeedField(
            name     = "request-title",
            labelEn  = "Request Title",
            required = true
          ),
          SeedField(
            name        = "budget-amount",
            labelEn     = "Budget Amount",
            required    = true,
            xsdTypeOpt  = Some("xs:integer"),
            constraints = List(
              SeedConstraint(
                id      = "max-100",
                level   = "error",
                xpath   = "not(. castable as xs:integer) or xs:integer(.) le 100",
                alertEn = "Amount must not exceed 100"
              ),
              SeedConstraint(
                id      = "warn-50",
                level   = "warning",
                xpath   = "not(. castable as xs:integer) or xs:integer(.) lt 50",
                alertEn = "Finance VP review recommended for amounts of 50 or more"
              ),
              SeedConstraint(
                id      = "info-10",
                level   = "info",
                xpath   = "not(. castable as xs:integer) or xs:integer(.) ge 50 or xs:integer(.) lt 10",
                alertEn = "Standard manager notification applies between 10 and 49"
              )
            )
          )
        )
      )
    )

    val EchoSections: List[SeedSection] = List(
      SeedSection(
        name    = "project-section",
        labelEn = "Project Info",
        fields  = List(
          SeedField(name = "project-name", labelEn = "Project Name", required = true),
          SeedField(name = "notes",        labelEn = "Notes",        required = false)
        )
      )
    )

    def serializeCurrentDocument(page: Page): String =
      Option(page.evaluate("() => new XMLSerializer().serializeToString(document)"))
        .map(_.toString)
        .getOrElse(page.content())
  }
}
