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
package org.orbeon.fr.e2e.builder

import com.microsoft.playwright.{Locator, Page}
import com.microsoft.playwright.options.{SelectOption, WaitForSelectorState}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, switchTabbableTab, waitForHidden, waitForVisible}
import org.orbeon.fr.{AjaxServer, FormBuilderPage, FormRunnerPage, FormRunnerWindow, PlaywrightLocatorSupport, SelectPickerSupport}
import org.orbeon.fr.e2e.{E2eEnvironment, E2eFunSpec}
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import scala.concurrent.duration.*


class FormBuilderCopyPasteAndI18nE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Builder clipboard (intra-form & cross-tab) and multi-language localization") {

    it("cuts, copies, and pastes controls and sections within a form and across two browser tabs with deduplicated resource & constraint IDs (#1785, #1820)") {
      withBrowserPage(
        credentialsOpt = Some(E2eEnvironment.freshFormBuilderAdminCredentials()),
        viewportOpt    = Some((1440, 900)),
        label          = "fb-clipboard-cross-tab"
      ) { page1 =>
        val fb1   = startNewFormBuilderInTab(page1, app = "e2e-fb-clipboard", form = "source-form", title = "Clipboard Source Form")
        val ajax1 = fb1.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page1)

        // Default blank grid starts with 2 cells (6 + 6): insert `source-code` in cell 0 with label, hint, and custom formula constraint
        fb1.selectGridCell(0)
        fb1.insertControlByTitle("Text Field")

        val cs1 = fb1.openControlSettings(0)
        fillAndBlur(cs1.locator("[id*='control-name-input'] input").first(), "source-code", ajax1)
        switchTabbableTab(cs1, ajax1, "Label")
        val lhhInputs = cs1.locator(".fb-label-hint-help-tab input[type='text']:not([readonly]):visible")
        fillAndBlur(lhhInputs.nth(0), "Source Code", ajax1)
        fillAndBlur(lhhInputs.nth(1), "Alphanumeric identifier", ajax1)

        switchTabbableTab(cs1, ajax1, "Validations and Alerts")
        val customRow = cs1.locator("[id*='validations-grid'] tbody tr").last()
        fillAndBlur(waitForVisible(customRow.locator("textarea:visible").first()), ". != 'FORBIDDEN'", ajax1)
        val levelSelect = customRow.locator("[id*='fb-validation-level-control'] select").first()
        levelSelect.focus()
        levelSelect.selectOption(new SelectOption().setLabel("Warning"))
        levelSelect.blur()
        ajax1.waitForAllEventsProcessed()
        fb1.applyControlSettings(cs1)

        waitForVisible(page1.locator("[id$='source-code-control']"))

        // 1. Intra-form Copy -> Paste into cell 1: creates a renamed duplicate (`control-1`, since original `control-1`
        //    was renamed to `source-code`) with its own bind, `$form-resources` entry, and deduplicated constraint ID (#1785, #1820)
        fb1.selectGridCell(0)
        fb1.clickCopy()
        fb1.selectGridCell(1)
        fb1.clickPaste()

        waitForVisible(page1.locator("[id$='control-1-control']"))
        assert(page1.locator("[id$='control-1-control'] .xforms-label").first().innerText().contains("Source Code"))

        val srcDlg1 = fb1.openEditSourceDialog()
        val xml1    = fb1.readEditSourceXml(srcDlg1)
        assert(xml1.contains("""id="source-code-bind""""), "Expected original `source-code-bind`")
        assert(xml1.contains("""id="control-1-bind""""), "Expected pasted control to receive renamed `control-1-bind`")
        // Verify two distinct constraint IDs exist for `. != 'FORBIDDEN'` (no duplicate XML `id` collision)
        val constraintIdRegex = """<xf:constraint\s+[^>]*id="([^"]+)"""".r
        val constraintIds     = constraintIdRegex.findAllMatchIn(xml1).map(_.group(1)).toList
        assert(constraintIds.size == 2 && constraintIds.distinct.size == 2, s"Expected 2 distinct constraint IDs (#1820), got: $constraintIds")
        fb1.closeEditSourceCancel(srcDlg1)

        val check1 = fb1.openCheckFormDialog()
        assert(waitForVisible(check1.locator(".fb-validation-success")).innerText().contains("No issues were found"))
        fb1.closeCheckFormDialog(check1)

        // 2. Intra-form Cut -> Paste into a newly inserted grid
        // NOTE: `insertNewGrid()` mutates `fr-form-model` so `$dialog-opened` recalculates after `#fb-check-form-dialog`
        // (`model="fb-check-form-model"`) closes, and leaves cell 0 deselected so its floating toolbar does not overhang cell 1.
        fb1.insertNewGrid()
        val lastCellIdx = fb1.canvasCells.count() - 1
        page1.locator("[id$='control-1-control']").first().click()
        ajax1.waitForAllEventsProcessed()
        fb1.clickCut()
        assert(! page1.locator("[id$='control-1-control']").isVisible)

        fb1.selectGridCell(lastCellIdx)
        fb1.clickPaste()
        waitForVisible(page1.locator("[id$='control-1-control']"))

        // 3. Cross-tab Copy -> Paste across two open Form Builder tabs in the same BrowserContext (`JSESSIONID`)
        fb1.selectGridCell(0)
        fb1.clickCopy()

        val page2 = page1.context().newPage()
        try {
          val fb2 = startNewFormBuilderInTab(page2, app = "e2e-fb-clipboard", form = "target-form", title = "Clipboard Target Form")
          PlaywrightLocatorSupport.suppressBeforeUnload(page2)

          fb2.selectGridCell(0)
          fb2.clickPaste()

          waitForVisible(page2.locator("[id$='source-code-control']"))
          assert(page2.locator("[id$='source-code-control'] .xforms-label").first().innerText().contains("Source Code"))
          assert(page2.locator("[id$='source-code-control'] .xforms-hint").first().innerText().contains("Alphanumeric identifier"))

          val srcDlg2 = fb2.openEditSourceDialog()
          val xml2    = fb2.readEditSourceXml(srcDlg2)
          assert(xml2.contains(". != 'FORBIDDEN'"), "Expected custom constraint expression to carry across tabs")
          fb2.closeEditSourceCancel(srcDlg2)

          // Also copy an entire section (`section-1`) from Tab 1 and paste into Tab 2,
          // resolving the `source-code` control name collision via `<fb:dialog-ids>` (`-copy` suffix)
          page1.locator(".fb-section-label-editor-click-interceptor[data-orbeon-container-id='fb≡section-1-section']").first().hover()
          waitForVisible(page1.locator(".fb-section-grid-editor .fb-container-focus"))
          val sectionCopyBtn = waitForVisible(page1.locator(".fb-section-grid-editor .fb-container-copy"))
          sectionCopyBtn.click()
          ajax1.waitForAllEventsProcessed()

          fb2.selectGridCell(0)
          fb2.clickPaste()
          val idsDialog = waitForVisible(page2.locator("dialog.fb-ids-dialog[open]"))
          assert(idsDialog.locator("tbody tr.warning").count() >= 1, "Expected `<fb:dialog-ids>` to flag colliding control/section names")
          val suffixInput = idsDialog.locator("[id*='suffix-input'] input").first()
          suffixInput.fill("-copy")
          suffixInput.press("Tab")
          fb2.ajaxServer.waitForAllEventsProcessed()
          assert(idsDialog.locator("tbody tr.warning").count() == 0, "Expected `-copy` suffix to resolve all name collisions")
          idsDialog.locator("[id$='save-trigger'] button").first().click()
          fb2.ajaxServer.waitForAllEventsProcessed()
          waitForHidden(idsDialog)

          eventually(200.millis, 10.seconds) {
            assert(page2.locator(".fb-body .xbl-fr-section").count() == 2)
          }
          waitForVisible(page2.locator("[id$='source-code-copy-control']"))

          val check2 = fb2.openCheckFormDialog()
          assert(waitForVisible(check2.locator(".fb-validation-success")).innerText().contains("No issues were found"))
          fb2.closeCheckFormDialog(check2)
          assertNoXFormsErrorDialog(page2)
        } finally {
          page2.close()
        }
        assertNoXFormsErrorDialog(page1)
      }
    }

    it("adds, switches, and removes form languages in Form Builder and falls back cleanly for a non-standard single-language form (#1223)") {
      if (! Version.isPE) {
        withNewFormBuilderForm(
          appNameOpt  = Some("e2e-fb-i18n"),
          formNameOpt = Some("ce-lang-gating"),
          titleOpt    = Some("CE Language Gating")
        ) { window =>
          val fb = FormBuilderPage(window)
          PlaywrightLocatorSupport.suppressBeforeUnload(fb.page)
          assert(! fb.page.locator("#fb-add-language").isVisible, "Expected multi-language triggers to be hidden on CE")
        }
      } else {
        withNewFormBuilderForm(
          appNameOpt  = Some("e2e-fb-i18n"),
          formNameOpt = Some("afrikaans-only"),
          titleOpt    = Some("English Greeting Form")
        ) { window =>
          val fb   = FormBuilderPage(window)
          val page = fb.page
          val ajax = fb.ajaxServer
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          // Initially only 1 language (`en`) exists -> `#fb-language-remove` is not visible
          assert(page.locator("#fb-add-language button").isVisible)
          assert(! page.locator("#fb-language-remove button").isVisible)

          fb.selectGridCell(0)
          fb.insertControlByTitle("Text Field")
          val csEn = fb.openControlSettings(0)
          fillAndBlur(csEn.locator("[id*='control-name-input'] input").first(), "greeting", ajax)
          switchTabbableTab(csEn, ajax, "Label")
          fillAndBlur(csEn.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), "Hello", ajax)
          fb.applyControlSettings(csEn)

          // 1. Add French (`fr`) and localize label to "Bonjour"
          addFormLanguage(page, ajax, "Français")
          assert(page.locator("#fb-language-remove button").isVisible)

          val csFr = fb.openControlSettings(0)
          switchTabbableTab(csFr, ajax, "Label")
          fillAndBlur(csFr.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), "Bonjour", ajax)
          fb.applyControlSettings(csFr)

          eventually(200.millis, 5.seconds) {
            assert(page.locator("[id$='greeting-control'] .xforms-label").first().innerText().trimAllToEmpty == "Bonjour")
          }

          // Switch back to English and verify canvas switches back to "Hello"
          switchCanvasFormLanguage(page, ajax, "English")
          eventually(200.millis, 5.seconds) {
            assert(page.locator("[id$='greeting-control'] .xforms-label").first().innerText().trimAllToEmpty == "Hello")
          }

          // 2. Add Afrikaans (`af`), localize title ("Afrikaanse Vorm") & label ("Goeiedag"), then remove English & French
          //    so ONLY Afrikaans (`af`) remains (#1223)
          addFormLanguage(page, ajax, "Afrikaans")

          val formSettingsAf = fb.openFormSettingsDialog()
          fillAndBlur(formSettingsAf.locator("[id*='fb-title-input'] input").first(), "Afrikaanse Vorm", ajax)
          formSettingsAf.locator("[id*='fb-continue-button'] button, .fr-dialog-buttons button:has-text('Apply')").first().click()
          ajax.waitForAllEventsProcessed()
          waitForHidden(formSettingsAf)

          val csAf = fb.openControlSettings(0)
          switchTabbableTab(csAf, ajax, "Label")
          fillAndBlur(csAf.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), "Goeiedag", ajax)
          fb.applyControlSettings(csAf)

          // Remove French, then remove English
          switchCanvasFormLanguage(page, ajax, "Français")
          removeCurrentCanvasLanguage(page, ajax)

          switchCanvasFormLanguage(page, ajax, "English")
          removeCurrentCanvasLanguage(page, ajax)

          // Only Afrikaans remains -> remove button disappears and label displays "Goeiedag"
          eventually(200.millis, 5.seconds) {
            assert(! page.locator("#fb-language-remove button").isVisible)
            assert(page.locator("[id$='greeting-control'] .xforms-label").first().innerText().trimAllToEmpty == "Goeiedag")
          }

          // Save and publish `e2e-fb-i18n/afrikaans-only`
          fb.saveFormDefinition()
          val pubDialog = fb.openPublishDialog()
          pubDialog.locator("#fb-publish-publish button").first().click()
          ajax.waitForAllEventsProcessed()
          waitForVisible(pubDialog.locator("#fb-publish-close button")).click()
          ajax.waitForAllEventsProcessed()
          waitForHidden(pubDialog)
        }

        // 3. Open `/fr/e2e-fb-i18n/afrikaans-only/new` in Form Runner (where UI locale defaults to `en`, not `af`!):
        //    verify `#1223` falls back cleanly to Afrikaans resources with zero XForms errors!
        withBrowserPage(label = "fr-afrikaans-only-fallback") { frBrowserPage =>
          val (res, _) = navigateToXFormsPage(frBrowserPage, "/fr/e2e-fb-i18n/afrikaans-only/new")
          assert(res.status() == 200)
          val frPage = new FormRunnerPage(FormRunnerWindow(frBrowserPage))
          assert(frBrowserPage.locator(".fr-navbar-title").first().innerText().contains("Afrikaanse Vorm"))
          assert(frPage.controlByName("greeting").locator(".xforms-label").first().innerText().contains("Goeiedag"))
          assertNoXFormsErrorDialog(frBrowserPage)
        }
      }
    }
  }

  private object Private {

    def fillAndBlur(input: Locator, value: String, ajaxServer: AjaxServer): Unit = {
      input.fill(value)
      input.blur()
      ajaxServer.waitForAllEventsProcessed()
    }

    def startNewFormBuilderInTab(
      page : Page,
      app  : String,
      form : String,
      title: String
    ): FormBuilderPage = {
      val (res, _) = navigateToXFormsPage(page, "/fr/orbeon/builder/new")
      assert(res.status() == 200)
      val window        = FormRunnerWindow(page)
      val fb            = FormBuilderPage(window)
      val ajaxServer    = window.xformsWindow.ajaxServer
      val newFormDialog = waitForVisible(page.locator("dialog.fb-dialog-form-settings[open]"))

      val detailsBtn = newFormDialog.locator("[id*='fb-form-details-button'] button").first()
      if (detailsBtn.isVisible) {
        detailsBtn.click()
        ajaxServer.waitForAllEventsProcessed()
      }

      val appInput = newFormDialog.locator("[id*='fb-app-name-input'] input").first()
      if (appInput.isVisible) {
        fillAndBlur(appInput, app, ajaxServer)
      }
      val formInput = newFormDialog.locator("[id*='fb-form-name-input'] input").first()
      if (formInput.isVisible) {
        fillAndBlur(formInput, form, ajaxServer)
      }
      val titleInput = newFormDialog.locator("[id*='fb-title-input'] input").first()
      if (titleInput.isVisible) {
        fillAndBlur(titleInput, title, ajaxServer)
      }
      newFormDialog.locator("[id*='fb-continue-button'] button").first().click()
      ajaxServer.waitForAllEventsProcessed()

      newFormDialog.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN))
      fb.dismissFoundDocumentDialogIfOpen()
      waitForVisible(page.locator(".fr-grid-td").first())
      fb
    }

    def addFormLanguage(page: Page, ajaxServer: AjaxServer, languageSearchText: String): Unit = {
      page.locator("#fb-add-language button").first().click()
      ajaxServer.waitForAllEventsProcessed()
      val addLangDialog = waitForVisible(page.locator("dialog#fb-add-language-dialog[open]"))

      val trigger = SelectPickerSupport.singleTrigger(page, "fb-add-language-select1")
      val popover = SelectPickerSupport.openSinglePopover(page, trigger)
      SelectPickerSupport.searchInput(popover).fill(languageSearchText)
      SelectPickerSupport.popoverItemWithText(popover, languageSearchText).click()
      ajaxServer.waitForAllEventsProcessed()

      addLangDialog.locator("#fb-language-add button").first().click()
      ajaxServer.waitForAllEventsProcessed()
      waitForHidden(addLangDialog)
    }

    def switchCanvasFormLanguage(page: Page, ajaxServer: AjaxServer, languageLabel: String): Unit = {
      val selector = page.locator("[id*='fb-resources-language-select']").first()
      val toggle   = selector.locator(".dropdown-toggle").first()
      if (! toggle.innerText().trimAllToEmpty.contains(languageLabel)) {
        toggle.click()
        selector.locator(".dropdown-menu .dropdown-item:not(.disabled) button")
          .filter(new Locator.FilterOptions().setHasText(languageLabel))
          .first()
          .click()
        ajaxServer.waitForAllEventsProcessed()
      }
    }

    def removeCurrentCanvasLanguage(page: Page, ajaxServer: AjaxServer): Unit = {
      page.locator("#fb-language-remove button").first().click()
      ajaxServer.waitForAllEventsProcessed()
      val confirmDialog = waitForVisible(page.locator("dialog#fb-confirmation-dialog[open]"))
      confirmDialog.locator(".fr-dialog-buttons button:not([id*='cancel'])").first().click()
      ajaxServer.waitForAllEventsProcessed()
      waitForHidden(confirmDialog)
    }
  }
}
