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
package org.orbeon.fr.e2e.builder

import com.microsoft.playwright.options.{SelectOption, WaitForSelectorState}
import com.microsoft.playwright.{Dialog, Locator, Page}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, switchTabbableTab, waitForHidden, waitForVisible}
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.fr.{AjaxServer, FormBuilderPage, FormRunnerWindow, PlaywrightLocatorSupport, RestSeedSupport, SummaryPage, TestCredentials}
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import java.util.function.Consumer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


class FormBuilderPullPublishedE2eTest extends E2eFunSpec {

  import Private.*

  describe("Pull published form back into Form Builder (#750)") {

    it("pulls a published form using section templates from all 4 entry points (Forms Admin, FB Summary, New Form dialog, and FB Detail) and detects section template updates") {

      val app = "e2e-pull"

      // ---------------------------------------------------------------------------
      // Setup: publish section template library `e2e-pull/library` (v1) with
      // `contact-card` (`Contact Card`) containing `contact-email` (`Contact Email`)
      // ---------------------------------------------------------------------------
      var libBuilderDocId = ""
      withNewFormBuilderForm(
        appNameOpt  = Some(app),
        formNameOpt = Some("library"),
        titleOpt    = Some("E2E Pull Section Library")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(0)
        val secDlg = fb.openEnclosingSectionSettings()
        fillAndBlur(secDlg.locator("[id*='control-name-input'] input").first(), "contact-card", ajax)
        switchTabbableTab(secDlg, ajax, "Label")
        fillAndBlur(secDlg.locator(".tab-pane.active input[type='text']:visible").first(), "Contact Card", ajax)
        fb.applyContainerSettings(secDlg)

        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 0, name = "contact-email", label = "Contact Email")

        fb.saveFormDefinition()
        libBuilderDocId = extractIdAfter(PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/orbeon/builder/edit/"), "/edit/")
        publishCurrentForm(fb, versionLabelSubstringOpt = None, commentOpt = Some("Initial pull library v1"))
      }

      // ---------------------------------------------------------------------------
      // Setup: publish consuming form `e2e-pull/intake` using `Contact Card`
      // section template (v1, and v2 on PE with an extra `Reviewer Note` field)
      // ---------------------------------------------------------------------------
      var sourceIntakeDocId = ""
      withNewFormBuilderForm(
        appNameOpt  = Some(app),
        formNameOpt = Some("intake"),
        titleOpt    = Some("E2E Pull Intake Form")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 0, name = "applicant-name", label = "Applicant Name")

        insertSectionTemplateByLabel(fb, "Contact Card", expectedContent = "Contact Email")

        fb.saveFormDefinition()
        sourceIntakeDocId = extractIdAfter(PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/orbeon/builder/edit/"), "/edit/")
        publishCurrentForm(fb, versionLabelSubstringOpt = None, commentOpt = Some("Intake v1 with Contact Card"))

        if (Version.isPE) {
          // Add a v2-only field and publish as version 2 so multi-version pull can be exercised
          fb.selectGridCell(1)
          fb.insertControlByTitle("Text Field")
          renameControlAndLabel(fb, cellIdx = 1, name = "reviewer-note", label = "Reviewer Note")
          fb.saveFormDefinition()
          publishCurrentForm(fb, versionLabelSubstringOpt = Some("create a new form definition"), commentOpt = Some("Intake v2"))
        }
      }

      // Also publish a second consuming form `e2e-pull/clean-intake` using `Contact Card`,
      // then delete its Form Builder source doc so New Form -> Published Forms exercises clean auto-pull!
      withNewFormBuilderForm(
        appNameOpt  = Some(app),
        formNameOpt = Some("clean-intake"),
        titleOpt    = Some("E2E Clean Pull Form")
      ) { window =>
        val fb = FormBuilderPage(window)
        PlaywrightLocatorSupport.suppressBeforeUnload(fb.page)

        insertSectionTemplateByLabel(fb, "Contact Card", expectedContent = "Contact Email")
        fb.saveFormDefinition()
        val cleanSourceDocId = extractIdAfter(PlaywrightLocatorSupport.waitForUrlContaining(fb.page, "/fr/orbeon/builder/edit/"), "/edit/")
        publishCurrentForm(fb, versionLabelSubstringOpt = None, commentOpt = None)

        val delStatus = RestSeedSupport.deleteFormData(
          serverUrl  = resolvedOrbeonServerUrl,
          app        = "orbeon",
          form       = "builder",
          documentId = cleanSourceDocId
        )
        assert(delStatus == 200 || delStatus == 204, s"Expected 200/204 deleting builder doc $cleanSourceDocId, got $delStatus")
      }

      // Save an unpublished form `e2e-pull/unpublished-draft` so FB Summary can verify
      // `Pull Published…` stays disabled when an unpublished row is selected
      withNewFormBuilderForm(
        appNameOpt  = Some(app),
        formNameOpt = Some("unpublished-draft"),
        titleOpt    = Some("E2E Unpublished Draft")
      ) { window =>
        val fb = FormBuilderPage(window)
        PlaywrightLocatorSupport.suppressBeforeUnload(fb.page)
        fb.saveFormDefinition()
        PlaywrightLocatorSupport.waitForUrlContaining(fb.page, "/fr/orbeon/builder/edit/")
      }

      // ---------------------------------------------------------------------------
      // Entry Point 1: Forms Admin (`/fr/admin`)
      // Pull `e2e-pull/intake` v1 as a new copy (testing older v1 pull on PE)
      // ---------------------------------------------------------------------------
      var pulledFromAdminDocId = ""
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "pull-entry-1-forms-admin"
      ) { page =>
        val (res, xfAdmin) = navigateToXFormsPage(
          page,
          s"/fr/admin?fr-search-app=exact:$app&fr-search-form=exact:intake"
        )
        assert(res.status() == 200)

        // Pick specifically the v1 row
        val v1Row = page.locator("table.fr-forms-table tbody tr")
          .filter(new Locator.FilterOptions().setHasText("intake"))
          .filter(new Locator.FilterOptions().setHasText("v1"))
          .first()
        waitForVisible(v1Row)

        v1Row.locator("td.fr-home-select input[type='checkbox']").first().click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()

        page.locator("#operations-button").click()
        val pullOpBtn = waitForVisible(page.locator("[id$='fr-pull-to-authoring-button'] button").first())
        pullOpBtn.click()
        xfAdmin.ajaxServer.waitForAllEventsProcessed()

        val pullDialog = waitForVisible(page.locator("dialog.fr-dialog-pull-published[open]"))
        eventually(200.millis, 15.seconds) {
          val text = pullDialog.innerText()
          assert(text.contains(app))
          assert(text.contains("intake"))
          assert(text.contains("v1"))
          assert(! pullDialog.locator("[id$='fr-pull-confirm-button'] button").first().isDisabled)
        }
        // Library has not changed -> no false-positive library warning
        assert(! pullDialog.innerText().contains("have changed since this form was published"))
        assert(! pullDialog.innerText().contains("is not published"))

        // Create a new copy in Form Builder (default from Forms Admin)
        pullDialog.locator("[id$='fr-pull-confirm-button'] button").first().click()
        val editUrl = PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/orbeon/builder/edit/", timeout = 30.seconds)
        pulledFromAdminDocId = extractIdAfter(editUrl, "/edit/")
        assert(pulledFromAdminDocId.nonEmpty && pulledFromAdminDocId != sourceIntakeDocId)

        waitForVisible(page.locator(".fb-main-inner"))
        eventually(200.millis, 15.seconds) {
          val bodyText = page.locator(".fb-main-inner").innerText()
          assert(bodyText.contains("Applicant Name"))
          assert(bodyText.contains("Contact Email"))
        }
        if (Version.isPE) {
          // Pulled v1 specifically, so v2-only `Reviewer Note` must not be present
          assert(! page.locator(".fb-main-inner").innerText().contains("Reviewer Note"))
        }
        assertNoXFormsErrorDialog(page)
      }

      // ---------------------------------------------------------------------------
      // Entry Point 2: Form Builder Summary (`/fr/orbeon/builder/summary`)
      //   - Disabled when 0 rows selected, when 1 unpublished row is selected,
      //     or when 2+ rows are selected
      //   - Enabled when 1 published form is selected:
      //     2a) Pull `e2e-pull/intake` (overwrite `pulledFromAdminDocId` with v2 on PE)
      //     2b) Pull built-in demo form `orbeon-demos/emergency-medical-consent`
      //         (global `_/library` section templates & attachments) as a new copy
      // ---------------------------------------------------------------------------
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "pull-entry-2-fb-summary"
      ) { page =>
        val (res, xfWin) = navigateToXFormsPage(page, "/fr/orbeon/builder/summary")
        assert(res.status() == 200)
        val summary = new SummaryPage(xfWin)

        val pullSummaryBtn = waitForVisible(page.locator(".fr-buttons .fr-pull-published-button button").first())

        // 0 rows selected -> button must be disabled
        assert(pullSummaryBtn.isDisabled, "Expected Pull Published button to be disabled with 0 rows selected")

        // Select 1 unpublished form -> button must remain disabled
        summary.searchFreeText("E2E Unpublished Draft")
        eventually(200.millis, 15.seconds) {
          assert(summary.rows.count() == 1)
        }
        val unpubCheckbox = summary.rows.first().locator("input[type='checkbox']").first()
        unpubCheckbox.click()
        summary.ajaxServer.waitForAllEventsProcessed()
        assert(pullSummaryBtn.isDisabled, "Expected Pull Published button to remain disabled for an unpublished form")
        unpubCheckbox.click()
        summary.ajaxServer.waitForAllEventsProcessed()

        // Search `E2E Pull Intake Form` (2 published rows: `pulledFromAdminDocId` and `sourceIntakeDocId`)
        summary.searchFreeText("E2E Pull Intake Form")
        eventually(200.millis, 15.seconds) {
          assert(summary.rows.count() >= 2)
        }

        // Select 2 published rows -> button must be disabled
        val firstCb  = summary.rows.nth(0).locator("input[type='checkbox']").first()
        val secondCb = summary.rows.nth(1).locator("input[type='checkbox']").first()
        firstCb.click()
        summary.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(! pullSummaryBtn.isDisabled, "Expected Pull Published button to be enabled for 1 published form")
        }
        secondCb.click()
        summary.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(pullSummaryBtn.isDisabled, "Expected Pull Published button to be disabled when 2 rows are selected")
        }

        // Uncheck 2nd row -> back to 1 published row (`pulledFromAdminDocId`), button enabled
        secondCb.click()
        summary.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(! pullSummaryBtn.isDisabled)
        }

        // 2a) Open dialog for `pulledFromAdminDocId` (`e2e-pull/intake`) -> no picker list, pre-selected & defaults to overwrite
        pullSummaryBtn.click()
        summary.ajaxServer.waitForAllEventsProcessed()

        val preselectedDialog = waitForVisible(page.locator("dialog.fr-dialog-pull-published[open]"))
        assert(preselectedDialog.locator(".fr-pull-picker-section").count() == 0, "Expected no in-dialog form picker")
        eventually(200.millis, 15.seconds) {
          val text = preselectedDialog.innerText()
          assert(text.contains(app))
          assert(text.contains("intake"))
          assert(text.contains("Overwrite current form in Form Builder"))
          assert(! preselectedDialog.locator("[id$='fr-pull-confirm-button'] button").first().isDisabled)
        }

        if (Version.isPE) {
          val verSelect = waitForVisible(preselectedDialog.locator(".fr-pull-version-select select").first())
          val verLabels = verSelect.locator("option").allInnerTexts().asScala.toList.map(_.trimAllToEmpty)
          assert(verLabels.exists(_.startsWith("v2")) && verLabels.exists(_.startsWith("v1")), s"Expected v2 and v1 options, got $verLabels")
          // Default is latest (v2)
          val selectedLabel = verSelect.evaluate("el => el.options[el.selectedIndex].text").asInstanceOf[String].trimAllToEmpty
          assert(selectedLabel.startsWith("v2"), s"Expected default selected version `v2`, got `$selectedLabel`")
        }

        preselectedDialog.locator("[id$='fr-pull-confirm-button'] button").first().click()
        val afterOverwriteUrl = PlaywrightLocatorSupport.waitForUrlContaining(page, s"/fr/orbeon/builder/edit/$pulledFromAdminDocId", timeout = 30.seconds)
        assert(afterOverwriteUrl.contains(pulledFromAdminDocId))
        waitForVisible(page.locator(".fb-main-inner"))
        eventually(200.millis, 15.seconds) {
          val bodyText = page.locator(".fb-main-inner").innerText()
          assert(bodyText.contains("Applicant Name"))
          assert(bodyText.contains("Contact Email"))
          if (Version.isPE)
            assert(bodyText.contains("Reviewer Note"))
        }
        assertNoXFormsErrorDialog(page)

        // 2b) Pull built-in demo form `orbeon-demos/emergency-medical-consent` (global `_/library` section templates & attachments)
        val (res2, xfWin2) = navigateToXFormsPage(page, "/fr/orbeon/builder/summary")
        assert(res2.status() == 200)
        val summary2 = new SummaryPage(xfWin2)

        summary2.searchFreeText("emergency-medical-consent")
        eventually(200.millis, 15.seconds) {
          assert(summary2.rows.count() >= 1)
        }
        summary2.rows.first().locator("input[type='checkbox']").first().click()
        summary2.ajaxServer.waitForAllEventsProcessed()

        val pullBtn2 = waitForVisible(page.locator(".fr-buttons .fr-pull-published-button button").first())
        eventually(200.millis, 10.seconds) {
          assert(! pullBtn2.isDisabled)
        }
        pullBtn2.click()
        summary2.ajaxServer.waitForAllEventsProcessed()

        val demoDialog = waitForVisible(page.locator("dialog.fr-dialog-pull-published[open]"))
        eventually(200.millis, 15.seconds) {
          val dlgText = demoDialog.innerText()
          assert(dlgText.contains("orbeon-demos"))
          assert(dlgText.contains("emergency-medical-consent"))
          assert(! demoDialog.locator("[id$='fr-pull-confirm-button'] button").first().isDisabled)
        }
        // Global `_/library` matches recorded `@content-hash` -> zero false-positive warning
        assert(! demoDialog.innerText().contains("have changed since this form was published"))

        // Choose "Create a new copy in Form Builder" so the demo form itself is preserved untouched
        demoDialog.locator(".fr-pull-action-radios label").filter(new Locator.FilterOptions().setHasText("Create a new copy")).first().click()
        summary2.ajaxServer.waitForAllEventsProcessed()

        demoDialog.locator("[id$='fr-pull-confirm-button'] button").first().click()
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/orbeon/builder/edit/", timeout = 30.seconds)
        waitForVisible(page.locator(".fb-main-inner"))
        eventually(200.millis, 15.seconds) {
          val bodyText = page.locator(".fb-main-inner").innerText()
          assert(bodyText.contains("Consent for Emergency Medical Treatment"))
          // Global section template `contact-information` resolved in Form Builder
          assert(bodyText.contains("First Name"))
        }
        assertNoXFormsErrorDialog(page)
      }

      // ---------------------------------------------------------------------------
      // Entry Point 3: Form Builder New Form dialog (`/fr/orbeon/builder/new`)
      //   3a) Conflict + Cancel flow: select `e2e-pull/intake` (existing FB docs)
      //       -> Pull confirmation dialog opens -> Cancel reopens New Form dialog
      //       directly on `Published Forms` tab
      //   3b) Clean auto-pull flow: select `e2e-pull/clean-intake` (no FB doc,
      //       no library issues) -> pulls directly into `/fr/orbeon/builder/edit/<id>`
      // ---------------------------------------------------------------------------
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "pull-entry-3-new-form-dialog"
      ) { page =>
        val (res, xfWin) = navigateToXFormsPage(page, "/fr/orbeon/builder/new")
        assert(res.status() == 200)
        val ajax = xfWin.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        val newDialog = waitForVisible(page.locator("dialog.fb-dialog-form-settings[open]"))
        newDialog.locator(".fb-new-source-switch-bar label")
          .filter(new Locator.FilterOptions().setHasText("Published Forms"))
          .first()
          .click()
        ajax.waitForAllEventsProcessed()

        // 3a) Select `e2e-pull/intake` -> opens conflict dialog -> Cancel returns to Published Forms tab
        val publishedSearch = waitForVisible(newDialog.locator(".fb-new-source-panel:visible input[type='text']").first())
        publishedSearch.fill("e2e-pull")
        ajax.waitForAllEventsProcessed()

        val intakeCard = waitForVisible(
          newDialog.locator(".fb-new-source-panel:visible .fb-template-card:visible")
            .filter(new Locator.FilterOptions().setHasText(s"$app/intake"))
            .first()
        )
        intakeCard.click()
        ajax.waitForAllEventsProcessed()

        newDialog.locator(".fr-dialog-buttons button.btn-primary:visible").first().click()
        ajax.waitForAllEventsProcessed()

        val conflictDialog = waitForVisible(page.locator("dialog.fr-dialog-pull-published[open]"))
        eventually(200.millis, 15.seconds) {
          assert(conflictDialog.innerText().contains("Destination in Form Builder"))
        }

        conflictDialog.locator("[id$='fr-pull-cancel-button'] button").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(conflictDialog)

        val reopenedNewDialog = waitForVisible(page.locator("dialog.fb-dialog-form-settings[open]"))
        eventually(200.millis, 10.seconds) {
          assert(reopenedNewDialog.locator(".fr-dialog-buttons button.btn-primary:visible").first().innerText().contains("Pull"))
        }

        // 3b) Select `e2e-pull/clean-intake` (no existing FB doc & healthy library) -> auto-pulls cleanly
        val reopenedSearch = waitForVisible(reopenedNewDialog.locator(".fb-new-source-panel:visible input[type='text']").first())
        reopenedSearch.fill("clean-intake")
        ajax.waitForAllEventsProcessed()

        val cleanCard = waitForVisible(
          reopenedNewDialog.locator(".fb-new-source-panel:visible .fb-template-card:visible")
            .filter(new Locator.FilterOptions().setHasText("clean-intake"))
            .first()
        )
        cleanCard.click()
        ajax.waitForAllEventsProcessed()

        reopenedNewDialog.locator(".fr-dialog-buttons button.btn-primary:visible").first().click()
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/orbeon/builder/edit/", timeout = 30.seconds)
        waitForVisible(page.locator(".fb-main-inner"))
        eventually(200.millis, 15.seconds) {
          val bodyText = page.locator(".fb-main-inner").innerText()
          assert(bodyText.contains("E2E Clean Pull Form"))
          assert(bodyText.contains("Contact Email"))
        }
        assertNoXFormsErrorDialog(page)
      }

      // ---------------------------------------------------------------------------
      // Update `e2e-pull/library` v1 in-place (add `Contact Phone` to `contact-card`)
      // so Entry Point 4 also exercises the `UpdatedSectionTemplate` pre-flight notice
      // and confirms Form Builder loads the updated section template after pull!
      // ---------------------------------------------------------------------------
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "update-section-template-library"
      ) { page =>
        val (res, _) = navigateToXFormsPage(page, s"/fr/orbeon/builder/edit/$libBuilderDocId")
        assert(res.status() == 200)
        val fb = FormBuilderPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(1)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 1, name = "contact-phone", label = "Contact Phone")
        fb.saveFormDefinition()
        publishCurrentForm(fb, versionLabelSubstringOpt = Some("version number 1"), commentOpt = Some("Added Contact Phone to contact-card"))
      }

      // ---------------------------------------------------------------------------
      // Entry Point 4: Form Builder Detail page (`Toolbox -> Advanced -> Form`)
      // Make an unsaved edit (insert new section), open `Pull Published Version…`,
      // verify BOTH the section-template-updated notice AND unsaved-changes warning,
      // then Overwrite and Open -> verify clean reload (no `beforeunload` prompt,
      // no stale draft prompt, unsaved section reverted, updated `Contact Phone`
      // loaded from the updated library!).
      // ---------------------------------------------------------------------------
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "pull-entry-4-detail-revert"
      ) { page =>
        val (res, _) = navigateToXFormsPage(page, s"/fr/orbeon/builder/edit/$pulledFromAdminDocId")
        assert(res.status() == 200)
        val fb = FormBuilderPage(FormRunnerWindow(page))

        // Do NOT suppress `beforeunload` — verify that `fr-pull-published-done` marks data safe!
        @volatile var sawBeforeUnload = false
        page.onDialog(new Consumer[Dialog] {
          def accept(d: Dialog): Unit = {
            sawBeforeUnload = true
            d.accept()
          }
        })

        val initialSectionCount = page.locator(".fb-main-inner .xbl-fr-section").count()

        // Make an unsaved edit by inserting a new section
        fb.insertNewSection()
        eventually(200.millis, 10.seconds) {
          assert(page.locator(".fb-main-inner .xbl-fr-section").count() == initialSectionCount + 1)
        }

        // Open Toolbox -> Advanced -> Pull Published Version…
        fb.switchToolboxTab("Advanced")
        page.locator(".fb-pull-published-button button").first().click()
        fb.ajaxServer.waitForAllEventsProcessed()

        val detailPullDialog = waitForVisible(page.locator("dialog.fr-dialog-pull-published[open]"))
        eventually(200.millis, 15.seconds) {
          val text = detailPullDialog.innerText()
          assert(text.contains(app))
          assert(text.contains("intake"))
          // Section template updated notice for `contact-card` in `e2e-pull/library`
          assert(text.contains("contact-card"), s"Expected `contact-card` updated template notice, got: $text")
          assert(text.contains(s"$app/library"), s"Expected `$app/library` in notice, got: $text")
          // Unsaved-changes overwrite warning
          assert(text.contains("unsaved and unpublished changes"), s"Expected unsaved-changes warning, got: $text")
          assert(! detailPullDialog.locator("[id$='fr-pull-confirm-button'] button").first().isDisabled)
        }

        // Click Overwrite and Open and verify clean reload
        page.waitForResponse(
          (r: com.microsoft.playwright.Response) => r.url().contains(s"/fr/orbeon/builder/edit/$pulledFromAdminDocId") && r.status() == 200,
          new Runnable {
            def run(): Unit =
              detailPullDialog.locator("[id$='fr-pull-confirm-button'] button").first().click()
          }
        )

        waitForVisible(page.locator(".fb-main-inner"))
        assert(! sawBeforeUnload, "Expected no `beforeunload` prompt after overwriting current Form Builder form")
        assert(page.url().contains(s"/fr/orbeon/builder/edit/$pulledFromAdminDocId"))
        assert(page.locator("dialog[id*='fr-found-document-dialog'][open]").count() == 0, "Expected no stale draft restore dialog")

        eventually(200.millis, 15.seconds) {
          // Unsaved section reverted back to original count
          assert(page.locator(".fb-main-inner .xbl-fr-section").count() == initialSectionCount)
          // Updated section template field `Contact Phone` is now loaded by Form Builder
          val bodyText = page.locator(".fb-main-inner").innerText()
          assert(bodyText.contains("Contact Email"))
          assert(bodyText.contains("Contact Phone"))
        }
        assertNoXFormsErrorDialog(page)
      }
    }
  }

  private object Private {

    def fillAndBlur(input: Locator, value: String, ajaxServer: AjaxServer): Unit = {
      input.fill(value)
      input.blur()
      ajaxServer.waitForAllEventsProcessed()
    }

    def renameControlAndLabel(fb: FormBuilderPage, cellIdx: Int, name: String, label: String): Unit = {
      val csDialog = fb.openControlSettings(cellIdx)
      fillAndBlur(csDialog.locator("[id*='control-name-input'] input").first(), name, fb.ajaxServer)
      switchTabbableTab(csDialog, fb.ajaxServer, "Label")
      fillAndBlur(csDialog.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), label, fb.ajaxServer)
      fb.applyControlSettings(csDialog)
    }

    def insertSectionTemplateByLabel(fb: FormBuilderPage, templateLabel: String, expectedContent: String): Unit = {
      fb.switchToolboxTab("Controls")
      val templateBtn = waitForVisible(
        fb.page.locator("#fb-toolbox-tabs .fb-insert-template button")
          .filter(new Locator.FilterOptions().setHasText(templateLabel))
          .first()
      )
      templateBtn.click()
      fb.ajaxServer.waitForAllEventsProcessed()
      eventually(200.millis, 10.seconds) {
        assert(fb.page.locator(".fb-body").innerText().contains(expectedContent))
      }
    }

    def publishCurrentForm(
      fb                      : FormBuilderPage,
      versionLabelSubstringOpt: Option[String],
      commentOpt              : Option[String]
    ): Unit = {
      val pubDialog = fb.openPublishDialog()
      versionLabelSubstringOpt.foreach { labelSubstring =>
        val verSelect = pubDialog.locator("[id*='fb-publish-selected-version'] select").first()
        if (verSelect.isVisible) {
          val matchingLabel =
            verSelect.locator("option").allInnerTexts().asScala
              .map(_.trimAllToEmpty)
              .find(_.toLowerCase.contains(labelSubstring.toLowerCase))
              .getOrElse(throw new NoSuchElementException(s"No publish version option matching `$labelSubstring`"))
          verSelect.focus()
          verSelect.selectOption(new SelectOption().setLabel(matchingLabel))
          verSelect.blur()
          fb.ajaxServer.waitForAllEventsProcessed()
        }
      }
      commentOpt.foreach { comment =>
        val commentArea = pubDialog.locator("[id*='fb-publish-comment'] textarea").first()
        if (commentArea.isVisible) {
          fillAndBlur(commentArea, comment, fb.ajaxServer)
        }
      }
      pubDialog.locator("#fb-publish-publish button").first().click()
      fb.ajaxServer.waitForAllEventsProcessed()
      val closeBtn = waitForVisible(pubDialog.locator("#fb-publish-close button"))
      closeBtn.click()
      fb.ajaxServer.waitForAllEventsProcessed()
      waitForHidden(pubDialog)
    }

    def extractIdAfter(url: String, marker: String): String = {
      val idx = url.indexOf(marker)
      assert(idx >= 0, s"Expected URL `$url` to contain `$marker`")
      url.substring(idx + marker.length).takeWhile(ch => ch != '?' && ch != '#')
    }
  }
}
