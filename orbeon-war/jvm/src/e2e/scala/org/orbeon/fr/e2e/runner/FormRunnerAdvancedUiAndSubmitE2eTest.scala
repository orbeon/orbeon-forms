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
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, liveUrl, suppressBeforeUnload, waitForHidden, waitForUrlContaining, waitForVisible}
import org.orbeon.fr.RestSeedSupport.{SeedField, SeedSection}
import org.orbeon.fr.{FormRunnerPage, FormRunnerWindow, HttpCaptureServer, RestSeedSupport, SummaryPage, TestCredentials}
import org.orbeon.fr.e2e.{E2eEnvironment, E2eFunSpec}

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


class FormRunnerAdvancedUiAndSubmitE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Runner submit dialog, send(replace='none'), on-premise captcha, no-permissions autosave, user menu, and keyboard/popover UI") {

    it("posts XML via `send(..., replace = 'none')` preserving dirty state, and handles `submit` post-submit `Keep`, `Clear`, and `Go` (`uri-xpath`) buttons") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-submit",
        form      = "submit-flow",
        titleEn   = "E2E Submit & Background Send",
        sections  = SubmitFlowSections
      )

      HttpCaptureServer.withServer(port = E2eEnvironment.E2eHttpCapturePort) { captureServer =>
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "submit-and-send-replace-none"
        ) { page =>
          val (res, _) = navigateToXFormsPage(page, "/fr/e2e-submit/submit-flow/new")
          assert(res.status() == 200)
          val frPage = FormRunnerPage(FormRunnerWindow(page))
          suppressBeforeUnload(page)

          // 1. Fresh `/new` starts with `fr-data-status-new`
          assert(page.locator(".fr-data-icon.fr-data-status-new").count() == 1)

          // 2. Typing marks the form dirty (`fr-data-status-unsafe`)
          frPage.fillInput("applicant-name", "Ada Lovelace")
          eventually(200.millis, 5.seconds) {
            assert(page.locator(".fr-data-icon.fr-data-status-unsafe").count() == 1)
          }

          // 3. `send(..., replace = "none")` (without `save`) posts XML to `HttpCaptureServer` while keeping `/new` URL and dirty state intact
          frPage.clickProcessButtonByClass("fr-send-button")
          val captured = captureServer.awaitRequests(minCount = 1, timeout = 15.seconds).head
          assert(captured.method == "POST")
          assert(captured.path == "/capture-xml")
          assert(captured.contentTypeLower.contains("xml"), s"Expected XML Content-Type, got `${captured.contentTypeLower}`")
          assert(captured.bodyUtf8.contains("<applicant-name>Ada Lovelace</applicant-name>"), s"Unexpected XML body: ${captured.bodyUtf8}")
          assert(liveUrl(page).contains("/fr/e2e-submit/submit-flow/new"), s"Expected browser to stay on `/new`, got `${liveUrl(page)}`")
          assert(page.locator(".fr-data-icon.fr-data-status-unsafe").count() == 1, "Expected dirty status to remain intact after `send(replace = 'none')` without `save`")

          // 4. Click `Submit` -> saves record 1, marks clean (`fr-data-status-safe`), opens `#fr-submission-result-dialog`, and `Keep values and close` retains field values
          frPage.clickProcessButtonByClass("fr-submit-button")
          waitForUrlContaining(page, "/fr/e2e-submit/submit-flow/edit/")
          val submitDialog1 = waitForVisible(page.locator("dialog#fr-submission-result-dialog[open]"))
          assert(submitDialog1.innerText().contains("Form Submitted"))
          assert(submitDialog1.innerText().contains("Your information has been submitted, thank you."))
          assert(page.locator(".fr-data-icon.fr-data-status-safe").count() == 1)

          submitDialog1.locator("button:has-text('Keep values and close')").first().click()
          frPage.ajaxServer.waitForAllEventsProcessed()
          waitForHidden(submitDialog1)
          assert(frPage.inputByName("applicant-name").inputValue() == "Ada Lovelace")

          // 5. Modify `applicant-name` (creating record 2 because `fr-new-document` minted a fresh document id), click `Submit`, and choose `Clear and close`
          frPage.fillInput("applicant-name", "Grace Hopper")
          frPage.clickProcessButtonByClass("fr-submit-button")
          val submitDialog2 = waitForVisible(page.locator("dialog#fr-submission-result-dialog[open]"))

          submitDialog2.locator("button:has-text('Clear and close')").first().click()
          frPage.ajaxServer.waitForAllEventsProcessed()
          waitForHidden(submitDialog2)
          eventually(200.millis, 5.seconds) {
            assert(frPage.inputByName("applicant-name").inputValue() == "")
            assert(frPage.inputByName("redirect-uri").inputValue() == "/fr/e2e-submit/submit-flow/summary")
          }

          // 6. Populate record 3, click `Submit`, and click `OK` (`go` button evaluating `oxf.fr.detail.submit.go.uri-xpath = "string(//redirect-uri)"`)
          frPage.fillInput("applicant-name", "Margaret Hamilton")
          frPage.clickProcessButtonByClass("fr-submit-button")
          val submitDialog3 = waitForVisible(page.locator("dialog#fr-submission-result-dialog[open]"))
          submitDialog3.locator("button:has-text('OK')").first().click()

          waitForUrlContaining(page, "/fr/e2e-submit/submit-flow/summary")
          page.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined'")
          val xfSummary = FormRunnerWindow(page).xformsWindow
          xfSummary.ajaxServer.waitForAllEventsProcessed()
          val summary = new SummaryPage(xfSummary)

          eventually(200.millis, 10.seconds) {
            val text = summary.resultsText
            assert(text.contains("Ada Lovelace"),      s"Expected 1st submitted record in Summary, got: $text")
            assert(text.contains("Grace Hopper"),      s"Expected 2nd submitted record in Summary, got: $text")
            assert(text.contains("Margaret Hamilton"), s"Expected 3rd submitted record in Summary, got: $text")
          }
          assertNoXFormsErrorDialog(page)
        }
      }
    }

    it("renders localized `fr:on-premise-captcha` PNG challenges on `/new`, blocks invalid/empty answers in Error Summary, and hides captcha on `/edit` and `/view`") {
      RestSeedSupport.publishFormDefinition(
        serverUrl  = resolvedOrbeonServerUrl,
        app        = "e2e-captcha",
        form       = "challenge-form",
        titleEn    = "E2E On-Premise Captcha",
        titleFrOpt = Some("Captcha sur site E2E"),
        sections   = CaptchaSections
      )

      // 1. `/new?fr-language=en`: verifies decoded PNG challenge, English prompt, and validation blocking on empty & wrong answers
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "on-premise-captcha-en"
      ) { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-captcha/challenge-form/new?fr-language=en")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        suppressBeforeUnload(page)

        val captchaRoot = waitForVisible(page.locator(".fr-captcha .xbl-fr-on-premise-captcha").first())
        assert(captchaRoot.innerText().contains("Type the word above:"))
        eventually(200.millis, 10.seconds) {
          assert(isDecodedImage(page, ".fr-captcha .xbl-fr-on-premise-captcha img"), "Expected `fr:on-premise-captcha` PNG image to load with `naturalWidth > 0`")
        }

        // Attempt Save with empty captcha answer -> blocked by validation dialog & Error Summary
        frPage.fillInput("visitor-name", "Alice")
        frPage.clickProcessButtonByClass("fr-save-final-button")
        val valDlg1 = waitForVisible(page.locator("dialog#fr-validation-dialog[open]"))
        valDlg1.locator("[id$='fr-validation-dialog-cancel'] button, button:has-text('Double Check')").first().click()
        frPage.ajaxServer.waitForAllEventsProcessed()
        waitForHidden(valDlg1)

        eventually(200.millis, 5.seconds) {
          val errorsText = frPage.errorSummaryItemsByLevel("error").allInnerTexts().asScala.mkString("\n")
          assert(errorsText.contains("Please check your answer to the CAPTCHA challenge"), s"Expected CAPTCHA alert in Error Summary, got: $errorsText")
        }
        assert(liveUrl(page).contains("/fr/e2e-captcha/challenge-form/new"))

        // Attempt Save with a wrong captcha answer -> still blocked on `/new`
        val captchaInput = captchaRoot.locator("input[type='text'], input:not([type])").first()
        captchaInput.fill("definitely-wrong-answer-000")
        captchaInput.blur()
        frPage.ajaxServer.waitForAllEventsProcessed()

        frPage.clickProcessButtonByClass("fr-save-final-button")
        val valDlg2 = waitForVisible(page.locator("dialog#fr-validation-dialog[open]"))
        valDlg2.locator("[id$='fr-validation-dialog-cancel'] button, button:has-text('Double Check')").first().click()
        frPage.ajaxServer.waitForAllEventsProcessed()
        waitForHidden(valDlg2)

        assert(liveUrl(page).contains("/fr/e2e-captcha/challenge-form/new"))
        assert(frPage.errorSummaryItemsByLevel("error").allInnerTexts().asScala.mkString("\n").contains("Please check your answer to the CAPTCHA challenge"))
        assertNoXFormsErrorDialog(page)
      }

      // 2. `/new?fr-language=fr`: verifies French localization & decoded PNG challenge
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "on-premise-captcha-fr"
      ) { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-captcha/challenge-form/new?fr-language=fr")
        assert(res.status() == 200)
        val captchaRoot = waitForVisible(page.locator(".fr-captcha .xbl-fr-on-premise-captcha").first())
        assert(captchaRoot.innerText().contains("Veuillez entrer le mot ci-dessus:"))
        eventually(200.millis, 10.seconds) {
          assert(isDecodedImage(page, ".fr-captcha .xbl-fr-on-premise-captcha img"))
        }
        assertNoXFormsErrorDialog(page)
      }

      // 3. Seeded document on `/edit/<docId>` and `/view/<docId>` omits captcha per `oxf.fr.detail.captcha.visible = "fr:mode() = 'new'"`
      val seededDocId = "captcha-seeded-doc-1"
      val seedStatus  = RestSeedSupport.seedFormData(
        serverUrl  = resolvedOrbeonServerUrl,
        app        = "e2e-captcha",
        form       = "challenge-form",
        documentId = seededDocId,
        sections   = CaptchaSections,
        values     = Map("visitor-name" -> "Seeded Bob")
      )
      assert(seedStatus == 201 || seedStatus == 204)

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "on-premise-captcha-edit-and-view"
      ) { page =>
        val (editRes, _) = navigateToXFormsPage(page, s"/fr/e2e-captcha/challenge-form/edit/$seededDocId")
        assert(editRes.status() == 200)
        val frEdit = FormRunnerPage(FormRunnerWindow(page))
        suppressBeforeUnload(page)

        assert(! page.locator(".xbl-fr-on-premise-captcha").isVisible, "Expected `fr:on-premise-captcha` to be hidden in `edit` mode")
        frEdit.fillInput("visitor-name", "Updated Bob")
        frEdit.clickProcessButtonByClass("fr-save-final-button")
        eventually(200.millis, 10.seconds) {
          assert(page.locator("body").innerText().contains("Document saved successfully!"))
        }

        val (viewRes, _) = navigateToXFormsPage(page, s"/fr/e2e-captcha/challenge-form/view/$seededDocId")
        assert(viewRes.status() == 200)
        assert(! page.locator(".xbl-fr-on-premise-captcha").isVisible, "Expected `fr:on-premise-captcha` to be hidden in `view` mode")
        assert(page.locator("[id$='visitor-name-control']").first().innerText().contains("Updated Bob"))
        assertNoXFormsErrorDialog(page)
      }
    }

    it("renders the navbar User Menu (`Login` vs `Logged in as` / `Logout`) and supports autosave when form permissions are disabled (#1858)") {
      RestSeedSupport.publishFormDefinition(
        serverUrl         = resolvedOrbeonServerUrl,
        app               = "e2e-autosave-noperm",
        form              = "open-drafts",
        titleEn           = "E2E Autosave Without Permissions",
        sections          = NoPermAutosaveSections,
        permissionsXmlOpt = None
      )

      // 1. Anonymous user sees `Login` (`/fr/auth?source=...`) in `.fr-user-nav` and no `Logout` / `Logged in as`
      withBrowserPage(
        credentialsOpt = None,
        viewportOpt    = Some((1440, 900)),
        label          = "user-menu-anonymous"
      ) { anonPage =>
        val (res, _) = navigateToXFormsPage(anonPage, "/fr/e2e-autosave-noperm/open-drafts/new")
        assert(res.status() == 200)

        val userMenuBtn = waitForVisible(anonPage.locator(".fr-user-nav #menu-button").first())
        userMenuBtn.click()
        val anonMenu = waitForVisible(anonPage.locator(".fr-user-nav .dropdown-menu").first())

        val loginLink = waitForVisible(anonMenu.locator("li:not(.xforms-hidden) a[href*='/fr/auth']").first())
        assert(loginLink.innerText().trim == "Login")
        assert(anonMenu.locator("li:not(.xforms-hidden) .fr-logout-link").count() == 0)
        assertNoXFormsErrorDialog(anonPage)
      }

      // 2. Authenticated user `a1` sees `Logged in as a1` + `Logout` (`/fr/logout?source=...`), and autosaves drafts with `<permissions>` absent (#1858)
      val userA1 = TestCredentials(username = "a1", groupOpt = Some("group-a"))

      withBrowserPage(
        credentialsOpt = Some(userA1),
        viewportOpt    = Some((1440, 900)),
        label          = "user-menu-and-noperm-autosave-a1"
      ) { page =>
        val (res1, _) = navigateToXFormsPage(page, "/fr/e2e-autosave-noperm/open-drafts/new")
        assert(res1.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        suppressBeforeUnload(page)

        val userMenuBtn = waitForVisible(page.locator(".fr-user-nav #menu-button").first())
        userMenuBtn.click()
        val authMenu = waitForVisible(page.locator(".fr-user-nav .dropdown-menu").first())
        assert(authMenu.innerText().contains("Logged in as a1"), s"Expected `Logged in as a1` in user menu, got: ${authMenu.innerText()}")
        val logoutLink = waitForVisible(authMenu.locator("li:not(.xforms-hidden) a.fr-logout-link[href*='/fr/logout']").first())
        assert(logoutLink.innerText().trim == "Logout")
        assert(authMenu.locator("li:not(.xforms-hidden) a[href*='/fr/auth']").count() == 0)

        // Close user menu before editing form fields
        page.keyboard().press("Escape")

        frPage.fillInput("entry-title", "No-Perm Autosaved Draft")
        eventually(200.millis, 10.seconds) {
          assert(page.locator(".fr-data-icon.fr-data-status-autosaved").count() == 1)
        }

        // Summary lists the autosaved draft badge even without `<permissions>`
        val (sumRes, xfSum) = navigateToXFormsPage(page, "/fr/e2e-autosave-noperm/open-drafts/summary")
        assert(sumRes.status() == 200)
        val summary = new SummaryPage(xfSum)
        eventually(200.millis, 10.seconds) {
          val text = summary.resultsText
          assert(text.contains("No-Perm Autosaved Draft"), s"Expected draft on Summary, got: $text")
          assert(text.contains("Autosaved"),               s"Expected `Autosaved` badge on Summary, got: $text")
        }

        // Re-visiting `/new` prompts to resume or start from scratch
        val (_, xfNew2) = navigateToXFormsPage(page, "/fr/e2e-autosave-noperm/open-drafts/new")
        suppressBeforeUnload(page)
        val frReloaded = FormRunnerPage(FormRunnerWindow(page))
        val banner     = waitForVisible(frReloaded.foundDocumentTopBanner)
        assert(banner.innerText().contains("An autosaved document for this form is available"))

        frReloaded.clickFoundDocumentAction("Open autosaved document")
        xfNew2.ajaxServer.waitForAllEventsProcessed()
        val frResumed = FormRunnerPage(FormRunnerWindow(page))
        eventually(200.millis, 10.seconds) {
          assert(frResumed.inputByName("entry-title").inputValue() == "No-Perm Autosaved Draft")
        }

        // Final save promotes the draft so subsequent `/new` visits start clean without a draft banner
        frResumed.clickProcessButtonByClass("fr-save-final-button")
        waitForUrlContaining(page, "/fr/e2e-autosave-noperm/open-drafts/edit/")

        navigateToXFormsPage(page, "/fr/e2e-autosave-noperm/open-drafts/new")
        assert(! page.locator(".xbl-fr-found-document .fr-callout.fr-top-alert").isVisible)
        assertNoXFormsErrorDialog(page)
      }
    }

    it("toggles collapsible sections via click & keyboard, positions help popovers & radio/checkbox hint tooltips within viewport (#1637, #1649), and drives repeat menus via keyboard") {
      val viewportW = 1440
      val viewportH = 900

      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-process",
        form      = "interactive-ui",
        xhtml     = InteractiveUiFormXhtml
      )

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((viewportW, viewportH)),
        label          = "collapsible-popovers-keyboard-repeat"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-process/interactive-ui/new")
        assert(res.status() == 200)
        val ajax = xf.ajaxServer
        suppressBeforeUnload(page)

        // 1. Collapsible section: click and keyboard (`Enter` / `Space`) collapse and re-expand child controls cleanly
        val sectionToggleBtn = waitForVisible(page.locator("[id*='collapsible-section'] .fr-section-title .fr-section-label button:not(.xforms-help)").first())
        val projectInput     = waitForVisible(page.locator("[id*='project-code-control'] input").first())

        sectionToggleBtn.click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(projectInput)

        sectionToggleBtn.click()
        ajax.waitForAllEventsProcessed()
        waitForVisible(projectInput)

        sectionToggleBtn.focus()
        page.keyboard().press("Enter")
        ajax.waitForAllEventsProcessed()
        waitForHidden(projectInput)

        sectionToggleBtn.focus()
        page.keyboard().press(" ")
        ajax.waitForAllEventsProcessed()
        waitForVisible(projectInput)

        // 2a. Help popover on standard input (`project-code-control`), dismissed via `Escape`
        page.locator("[id*='project-code-control'] button.xforms-help").first().click()
        val inputHelpPopover = waitForVisible(page.locator(".xforms-help-popover").first())
        assert(inputHelpPopover.innerText().contains("Enter the 6-character accounting project code."))
        assertWithinViewport(inputHelpPopover, viewportW, viewportH, "standard input help popover")

        page.keyboard().press("Escape")
        waitForHidden(inputHelpPopover)

        // 2b. Help popover on radio group (`tier-control`), dismissed via `.close` (`×`) button
        page.locator("[id*='tier-control'] button.xforms-help").first().click()
        val radioHelpPopover = waitForVisible(page.locator(".xforms-help-popover").first())
        assert(radioHelpPopover.innerText().contains("Choose the support tier matching your deployment SLA."))
        assertWithinViewport(radioHelpPopover, viewportW, viewportH, "radio control help popover")

        radioHelpPopover.locator("button.close").first().click()
        waitForHidden(radioHelpPopover)

        // 2c. Radio & Checkbox item hint tooltips (`.xforms-items .xforms-hint-region`, #1637, #1649)
        val radioHintRegion = waitForVisible(page.locator("[id*='tier-control'] .xforms-items .xforms-hint-region").first())
        radioHintRegion.hover()
        val radioTooltip = waitForVisible(page.locator(".tooltip .tooltip-inner").filter(new Locator.FilterOptions().setHasText("Includes 24/7 SLA")).first())
        assertWithinViewport(radioTooltip, viewportW, viewportH, "radio item hint tooltip")
        assert(radioTooltip.boundingBox().width >= 60.0)

        val checkboxHintRegion = waitForVisible(page.locator("[id*='addons-control'] .xforms-items .xforms-hint-region").first())
        checkboxHintRegion.hover()
        val checkboxTooltip = waitForVisible(page.locator(".tooltip .tooltip-inner").filter(new Locator.FilterOptions().setHasText("Daily encrypted off-site snapshots")).first())
        assertWithinViewport(checkboxTooltip, viewportW, viewportH, "checkbox item hint tooltip")
        assert(checkboxTooltip.boundingBox().width >= 60.0)

        // Move pointer away so item hint tooltip hides cleanly
        projectInput.hover()

        // 2d. Help popover on repeated-grid control (`tasks-grid` header `.fr-grid-th button.xforms-help` for 1-row repeated grids)
        page.locator("[id*='tasks-grid'] button.xforms-help:visible").first().click()
        val repeatHelpPopover = waitForVisible(page.locator(".xforms-help-popover").first())
        assert(repeatHelpPopover.innerText().contains("Short deliverable summary for this row."))
        assertWithinViewport(repeatHelpPopover, viewportW, viewportH, "repeated-grid control help popover")
        page.keyboard().press("Escape")
        waitForHidden(repeatHelpPopover)

        // 3. Pure keyboard navigation on repeated-grid iteration menus (`DropdownMenuKeys` & `GridSectionMenus`)
        def taskValues(): List[String] =
          page.locator("[id*='tasks-grid'] [id*='task-name-control'] input:visible")
            .all().asScala.toList.map(_.inputValue())

        val row1Input = waitForVisible(page.locator("[id*='tasks-grid'] [id*='task-name-control'] input:visible").first())
        row1Input.fill("Alpha")
        row1Input.blur()
        ajax.waitForAllEventsProcessed()

        // Reach Row 1's `.fr-grid-dropdown-button` via `Shift+Tab` from Row 1's input
        tabBackToRowDropdownButton(page, row1Input)

        // Open menu with `Enter`, verify `Escape` returns focus to `.fr-grid-dropdown-button` and `Tab` advances into the row (`tasks-grid`),
        // then re-focus Row 1's `.fr-grid-dropdown-button` and run `ArrowDown` -> `Insert Below` -> `Enter`
        page.keyboard().press("Enter")
        val openMenu1 = waitForVisible(page.locator(".fr-grid-dropdown-menu .dropdown-menu.show").first())
        page.keyboard().press("ArrowDown")
        page.keyboard().press("Escape")
        waitForHidden(openMenu1)
        assert(isRowDropdownButtonFocused(page), "Expected `Escape` from open repeat menu to return focus to `.fr-grid-dropdown-button`")

        page.keyboard().press("Enter")
        waitForVisible(page.locator(".fr-grid-dropdown-menu .dropdown-menu.show").first())
        page.keyboard().press("ArrowDown")
        page.keyboard().press("Tab")
        assert(
          page.evaluate("() => Boolean(document.activeElement && document.activeElement.closest(\"[id*='tasks-grid']\"))").asInstanceOf[Boolean],
          "Expected `Tab` from open repeat menu to advance focus into the row inside `tasks-grid` rather than the end of `<form>`"
        )

        tabBackToRowDropdownButton(page, row1Input)
        activateRepeatMenuItemViaKeyboard(page, ajax, targetItemClass = "fr-insert-below")
        eventually(200.millis, 5.seconds) {
          assert(taskValues().size == 2, s"Expected 2 rows after keyboard `Insert Below`, got ${taskValues()}")
        }

        val row2Input = page.locator("[id*='tasks-grid'] [id*='task-name-control'] input:visible").nth(1)
        row2Input.fill("Beta")
        row2Input.blur()
        ajax.waitForAllEventsProcessed()
        assert(taskValues() == List("Alpha", "Beta"))

        // Reach Row 2's `.fr-grid-dropdown-button` via `Shift+Tab` and execute `Move Up` via `ArrowDown` + `Enter`
        tabBackToRowDropdownButton(page, row2Input)
        activateRepeatMenuItemViaKeyboard(page, ajax, targetItemClass = "fr-move-up")
        eventually(200.millis, 5.seconds) {
          assert(taskValues() == List("Beta", "Alpha"), s"Expected `Move Up` to swap rows to `List(Beta, Alpha)`, got ${taskValues()}")
        }

        // Reach Row 2's `.fr-grid-dropdown-button` via `Shift+Tab` and execute `Remove` via `ArrowDown` + `Enter`
        val secondRowInputNow = page.locator("[id*='tasks-grid'] [id*='task-name-control'] input:visible").nth(1)
        tabBackToRowDropdownButton(page, secondRowInputNow)
        activateRepeatMenuItemViaKeyboard(page, ajax, targetItemClass = "fr-remove")
        eventually(200.millis, 5.seconds) {
          assert(taskValues() == List("Beta"), s"Expected `Remove` to leave `List(Beta)`, got ${taskValues()}")
        }

        assertNoXFormsErrorDialog(page)
      }
    }
  }

  private object Private {

    val SubmitFlowSections: List[SeedSection] = List(
      SeedSection(
        name    = "submit-section",
        labelEn = "Submission Details",
        fields  = List(
          SeedField(name = "applicant-name", labelEn = "Applicant Name", required = true,  inSummary = true),
          SeedField(name = "redirect-uri",   labelEn = "Redirect URI",   required = false, defaultValue = "/fr/e2e-submit/submit-flow/summary")
        )
      )
    )

    val CaptchaSections: List[SeedSection] = List(
      SeedSection(
        name       = "visitor-section",
        labelEn    = "Visitor Check-In",
        labelFrOpt = Some("Enregistrement visiteur"),
        fields     = List(
          SeedField(
            name       = "visitor-name",
            labelEn    = "Visitor Name",
            labelFrOpt = Some("Nom du visiteur"),
            required   = true,
            inSummary  = true
          )
        )
      )
    )

    val NoPermAutosaveSections: List[SeedSection] = List(
      SeedSection(
        name    = "entry-section",
        labelEn = "Open Draft Entry",
        fields  = List(
          SeedField(name = "entry-title", labelEn = "Entry Title", required = true, inSummary = true)
        )
      )
    )

    def isDecodedImage(page: Page, imgSelector: String): Boolean =
      page.evaluate(
        """(sel) => {
          |  const img = document.querySelector(sel);
          |  return Boolean(img && img.complete && img.naturalWidth > 0 && img.naturalHeight > 0);
          |}""".stripMargin,
        imgSelector
      ).asInstanceOf[Boolean]

    def assertWithinViewport(locator: Locator, viewportW: Int, viewportH: Int, description: String): Unit = {
      val box = locator.boundingBox()
      assert(box ne null, s"Expected non-null boundingBox for $description")
      assert(box.width > 0 && box.height > 0, s"Expected positive dimensions for $description, got ${box.width}x${box.height}")
      assert(
        box.x >= 0.0 && box.y >= 0.0 && (box.x + box.width) <= viewportW.toDouble && (box.y + box.height) <= viewportH.toDouble,
        s"Expected $description (${box.x}, ${box.y}, ${box.width}x${box.height}) to lie within ${viewportW}x$viewportH viewport"
      )
    }

    def isRowDropdownButtonFocused(page: Page): Boolean =
      page.evaluate(
        "() => Boolean(document.activeElement && document.activeElement.classList.contains('fr-grid-dropdown-button'))"
      ).asInstanceOf[Boolean]

    def tabBackToRowDropdownButton(page: Page, rowInput: Locator): Unit = {
      rowInput.focus()
      var attempts = 0
      while (attempts < 4 && ! isRowDropdownButtonFocused(page)) {
        page.keyboard().press("Shift+Tab")
        attempts += 1
      }
      assert(isRowDropdownButtonFocused(page), "Expected `Shift+Tab` from row input to focus `.fr-grid-dropdown-button`")
    }

    def activateRepeatMenuItemViaKeyboard(
      page           : Page,
      ajax           : org.orbeon.fr.AjaxServer,
      targetItemClass: String
    ): Unit = {
      if (! page.locator(".fr-grid-dropdown-menu .dropdown-menu.show").isVisible) {
        page.keyboard().press("Enter")
        waitForVisible(page.locator(".fr-grid-dropdown-menu .dropdown-menu.show").first())
      }

      var steps   = 0
      var matched = false
      while (steps < 8 && ! matched) {
        page.keyboard().press("ArrowDown")
        matched = page.evaluate(
          "(cls) => Boolean(document.activeElement && document.activeElement.closest('.' + cls))",
          targetItemClass
        ).asInstanceOf[Boolean]
        steps += 1
      }
      assert(matched, s"Expected keyboard `ArrowDown` navigation to focus `.$targetItemClass`")
      page.keyboard().press("Enter")
      ajax.waitForAllEventsProcessed()
    }

    val InteractiveUiFormXhtml: String =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<xh:html
        |    xmlns:xh="http://www.w3.org/1999/xhtml"
        |    xmlns:xf="http://www.w3.org/2002/xforms"
        |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
        |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        |  <xh:head>
        |    <xh:title>Interactive UI, Popovers &amp; Keyboard Repeats</xh:title>
        |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
        |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
        |        <form>
        |          <collapsible-section>
        |            <details-grid>
        |              <project-code/>
        |              <tier>pro</tier>
        |              <addons/>
        |            </details-grid>
        |          </collapsible-section>
        |          <tasks-section>
        |            <tasks-grid>
        |              <tasks-grid-iteration>
        |                <task-name/>
        |              </tasks-grid-iteration>
        |            </tasks-grid>
        |          </tasks-section>
        |        </form>
        |      </xf:instance>
        |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
        |        <xf:bind id="collapsible-section-bind" name="collapsible-section" ref="collapsible-section">
        |          <xf:bind id="details-grid-bind" name="details-grid" ref="details-grid">
        |            <xf:bind id="project-code-bind" name="project-code" ref="project-code"/>
        |            <xf:bind id="tier-bind" name="tier" ref="tier"/>
        |            <xf:bind id="addons-bind" name="addons" ref="addons"/>
        |          </xf:bind>
        |        </xf:bind>
        |        <xf:bind id="tasks-section-bind" name="tasks-section" ref="tasks-section">
        |          <xf:bind id="tasks-grid-bind" name="tasks-grid" ref="tasks-grid">
        |            <xf:bind id="tasks-grid-iteration-bind" name="tasks-grid-iteration" ref="tasks-grid-iteration">
        |              <xf:bind id="task-name-bind" name="task-name" ref="task-name"/>
        |            </xf:bind>
        |          </xf:bind>
        |        </xf:bind>
        |      </xf:bind>
        |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
        |        <metadata>
        |          <application-name>e2e-process</application-name>
        |          <form-name>interactive-ui</form-name>
        |          <title xml:lang="en">Interactive UI, Popovers &amp; Keyboard Repeats</title>
        |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
        |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"collapsible-section"}],"newGridElem":{"value":"details-grid"},"afterElem":null,"content":[{"value":"project-code"},{"value":"tier"},{"value":"addons"}],"topLevel":true}]}</migration>
        |        </metadata>
        |      </xf:instance>
        |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
        |        <attachments/>
        |      </xf:instance>
        |      <xf:instance id="tasks-grid-template">
        |        <tasks-grid-iteration xmlns="">
        |          <task-name/>
        |        </tasks-grid-iteration>
        |      </xf:instance>
        |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
        |        <resources>
        |          <resource xml:lang="en">
        |            <collapsible-section><label>Project Configuration</label></collapsible-section>
        |            <project-code>
        |              <label>Project Code</label>
        |              <hint>Format: ABC-123</hint>
        |              <help>Enter the 6-character accounting project code.</help>
        |            </project-code>
        |            <tier>
        |              <label>Support Tier</label>
        |              <hint/>
        |              <help>Choose the support tier matching your deployment SLA.</help>
        |              <item>
        |                <label>Enterprise Pro</label>
        |                <value>pro</value>
        |                <hint>Includes 24/7 SLA and dedicated support engineer.</hint>
        |              </item>
        |              <item>
        |                <label>Standard</label>
        |                <value>standard</value>
        |                <hint>Business-hours support with 1-day response.</hint>
        |              </item>
        |            </tier>
        |            <addons>
        |              <label>Optional Add-Ons</label>
        |              <hint/>
        |              <item>
        |                <label>Cloud Backup</label>
        |                <value>backup</value>
        |                <hint>Daily encrypted off-site snapshots retained for 30 days.</hint>
        |              </item>
        |              <item>
        |                <label>Audit Trail</label>
        |                <value>audit</value>
        |                <hint>Immutable compliance event stream export.</hint>
        |              </item>
        |            </addons>
        |            <tasks-section><label>Deliverable Tasks</label></tasks-section>
        |            <task-name>
        |              <label>Task Name</label>
        |              <hint/>
        |              <help>Short deliverable summary for this row.</help>
        |            </task-name>
        |          </resource>
        |        </resources>
        |      </xf:instance>
        |    </xf:model>
        |  </xh:head>
        |  <xh:body>
        |    <fr:view>
        |      <fr:body>
        |        <fr:section id="collapsible-section-section" bind="collapsible-section-bind">
        |          <xf:label ref="$form-resources/collapsible-section/label"/>
        |          <fr:grid id="details-grid-grid" bind="details-grid-bind">
        |            <fr:c x="1" y="1" w="12">
        |              <xf:input id="project-code-control" bind="project-code-bind">
        |                <xf:label ref="$form-resources/project-code/label"/>
        |                <xf:hint ref="$form-resources/project-code/hint"/>
        |                <xf:help ref="$form-resources/project-code/help"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="1" y="2" w="6">
        |              <xf:select1 id="tier-control" appearance="full" bind="tier-bind">
        |                <xf:label ref="$form-resources/tier/label"/>
        |                <xf:hint ref="$form-resources/tier/hint"/>
        |                <xf:help ref="$form-resources/tier/help"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |                <xf:itemset ref="$form-resources/tier/item">
        |                  <xf:label ref="label"/>
        |                  <xf:value ref="value"/>
        |                  <xf:hint ref="hint"/>
        |                </xf:itemset>
        |              </xf:select1>
        |            </fr:c>
        |            <fr:c x="7" y="2" w="6">
        |              <xf:select id="addons-control" appearance="full" bind="addons-bind">
        |                <xf:label ref="$form-resources/addons/label"/>
        |                <xf:hint ref="$form-resources/addons/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |                <xf:itemset ref="$form-resources/addons/item">
        |                  <xf:label ref="label"/>
        |                  <xf:value ref="value"/>
        |                  <xf:hint ref="hint"/>
        |                </xf:itemset>
        |              </xf:select>
        |            </fr:c>
        |          </fr:grid>
        |        </fr:section>
        |        <fr:section id="tasks-section-section" bind="tasks-section-bind">
        |          <xf:label ref="$form-resources/tasks-section/label"/>
        |          <fr:grid
        |              id="tasks-grid-grid"
        |              bind="tasks-grid-bind"
        |              repeat="content"
        |              min="1"
        |              template="instance('tasks-grid-template')"
        |              apply-defaults="true"
        |              fb:initial-iterations="first"
        |              xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
        |            <fr:c x="1" y="1" w="12">
        |              <xf:input id="task-name-control" bind="task-name-bind">
        |                <xf:label ref="$form-resources/task-name/label"/>
        |                <xf:hint ref="$form-resources/task-name/hint"/>
        |                <xf:help ref="$form-resources/task-name/help"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |          </fr:grid>
        |        </fr:section>
        |      </fr:body>
        |    </fr:view>
        |  </xh:body>
        |</xh:html>""".stripMargin
  }
}
