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

import com.microsoft.playwright.options.SelectOption
import com.microsoft.playwright.{Locator, Page}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, switchTabbableTab, waitForHidden, waitForVisible}
import org.orbeon.fr.*
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


/**
  * Phase 5 (A.2) — Form Builder Database Services end-to-end against the built-in `sqlite` datasource:
  *   - Validates XML query syntax (`<sql:param .../>`) inside `#fb-database-service-dialog`
  *   - Authors a parameterized SQLite Database Service querying `orbeon_form_definition`
  *   - Binds an Action triggered on both Form Load (`form-load-after-controls`) and `app-filter` value change,
  *     passing `app-filter` as SQL parameter `1`, setting `matching-count`, and populating a Dropdown's dynamic choices
  *   - Verifies service rename propagation and delete-in-use confirmation warning
  *   - Publishes and verifies live SQLite queries in Form Runner across `orbeon-demos`, `orbeon-features`, and non-existent apps
  */
class FormBuilderDatabaseServiceE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Builder Database Services & SQL Action parameter bindings") {

    it("authors a parameterized `sqlite` Database Service, binds form-load & value-change SQL Actions, handles rename/delete-in-use, and runs live in Form Runner") {
      assume(Version.isPE, "Form Builder Database Services and Actions are PE features")

      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-db"),
        formNameOpt = Some("sqlite-lookup"),
        titleOpt    = Some("SQLite Database Service Lookup")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // 1. Author controls:
        //    - Cell 0: `app-filter` (Text Field, initial value `'orbeon-demos'`)
        //    - Cell 1: `matching-count` (Text Field)
        //    - New grid cell 2: `form-choice` (Dropdown)
        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        val csFilter = fb.openControlSettings(0)
        fillAndBlur(csFilter.locator("[id*='control-name-input'] input").first(), "app-filter", ajax)
        switchTabbableTab(csFilter, ajax, "Label")
        fillAndBlur(csFilter.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), "Application Filter", ajax)
        switchTabbableTab(csFilter, ajax, "Formulas")
        fillAndBlur(csFilter.locator("[id*='fb-default-control'] textarea:visible").first(), "'orbeon-demos'", ajax)
        fb.applyControlSettings(csFilter)

        fb.selectGridCell(1)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 1, name = "matching-count", label = "Matching Form Count")

        fb.insertNewGrid()
        fb.selectGridCell(2)
        fb.insertControlByTitle("Dropdown")
        fb.dismissItemsetsDialogIfOpen()
        renameControlAndLabel(fb, cellIdx = 2, name = "form-choice", label = "Published Form Choice")

        // 2. Open `#fb-database-service-dialog`:
        //    - Verify malformed `<sql:param` XML is caught by `#fb-database-service-error-summary`
        //    - Save valid parameterized SQL query against `sqlite` (`orbeon_form_definition`)
        val dbDialog = fb.openDatabaseServicesDialog()
        fillAndBlur(dbDialog.locator("[id*='fb-database-service-name-input'] input").first(), "forms-by-app", ajax)
        // `e2e-fb-db.*` allows only `sqlite`, so the datasource field is pre-populated and read-only
        assert(
          dbDialog.locator("[id*='fb-database-service-datasource-output']").first().innerText().trimAllToEmpty.contains("sqlite"),
          "Expected single allowed datasource `sqlite` to be shown read-only"
        )
        fillAndBlur(
          dbDialog.locator("[id*='fb-database-service-query-textarea'] textarea").first(),
          "SELECT DISTINCT form FROM orbeon_form_definition WHERE app = <sql:param broken",
          ajax
        )
        dbDialog.locator("[id*='fb-database-service-save'] button").first().click()
        ajax.waitForAllEventsProcessed()
        assert(dbDialog.isVisible, "Expected Database Service dialog to block Apply on malformed `<sql:param>` XML")
        eventually(200.millis, 5.seconds) {
          assert(
            dbDialog.locator("#fb-database-service-error-summary").first().innerText().trimAllToEmpty.nonEmpty,
            "Expected validation error in `#fb-database-service-error-summary` for malformed SQL XML"
          )
        }

        val validParameterizedSql =
          "SELECT DISTINCT form FROM orbeon_form_definition WHERE app = <sql:param type=\"xs:string\" select=\"\"/> AND deleted = 'N' ORDER BY form"
        fillAndBlur(
          dbDialog.locator("[id*='fb-database-service-query-textarea'] textarea").first(),
          validParameterizedSql,
          ajax
        )
        dbDialog.locator("[id*='fb-database-service-save'] button").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(dbDialog)

        val dbBadge = page.locator(".fb-tool:has([id$='open-database-services-trigger']) .fb-tool-badge").first()
        assert(dbBadge.innerText().trimAllToEmpty == "1", s"Expected Database Services badge `1`, got `${dbBadge.innerText()}`")

        // 3. Create Action `run-sql-lookup` triggered on:
        //    - Trigger 1: `app-filter` value change
        //    - Trigger 2: Form load (`form-load-after-controls`)
        //    Steps:
        //    - Step 1: Call Service `forms-by-app`, SQL parameter `1` <- `app-filter`
        //    - Step 2: Set Control Value `matching-count` <- `string(count(/response/row))`
        //    - Step 3: Set Control Choices `form-choice` <- items `/response/row`, label `form`, value `form`
        val actDialog = fb.openActionsDialog()
        fillAndBlur(actDialog.locator("[id*='fb-action-name-input'] input").first(), "run-sql-lookup", ajax)

        val triggerControlCaret = actDialog.locator(".fb-action-trigger-controls .fr-select1-picker-caret").first()
        triggerControlCaret.click()
        val triggerPopover = waitForVisible(SelectPickerSupport.openPopoverLocator(page))
        SelectPickerSupport.popoverItemWithText(triggerPopover, "app-filter").click()
        ajax.waitForAllEventsProcessed()
        SelectPickerSupport.closeOpenPopover(page)

        // Add second trigger (`form` -> defaults to `form-load-after-controls`)
        actDialog.locator(".fb-action-trigger-add button").first().click()
        ajax.waitForAllEventsProcessed()
        val secondKindSelect = actDialog.locator(".fb-action-trigger-kind select").nth(1)
        secondKindSelect.focus()
        secondKindSelect.selectOption(new SelectOption().setIndex(1))
        secondKindSelect.blur()
        ajax.waitForAllEventsProcessed()

        // Step 1: Call Service `forms-by-app` + SQL parameter `#1` from `app-filter`
        selectActionStepType(page, ajax, actDialog, stepIndex = 0, stepLabel = "Call Service")
        val servicePickerTrigger = actDialog.locator(".fb-action-step-inline-cols-service .fr-select1-picker-trigger").first()
        val servicePopover       = SelectPickerSupport.openSinglePopover(page, servicePickerTrigger)
        SelectPickerSupport.popoverItemWithText(servicePopover, "forms-by-app").click()
        ajax.waitForAllEventsProcessed()

        actDialog.locator(".fb-action-add-subrow-btn button:visible").first().click()
        ajax.waitForAllEventsProcessed()

        val sqlParamRow = waitForVisible(actDialog.locator(".fb-service-call-parameter-row").first())
        fillAndBlur(sqlParamRow.locator(".fb-service-call-parameter-column input[type='text']:visible").first(), "1", ajax)
        val paramSourceTrigger = sqlParamRow.locator(".fr-select1-picker-trigger:visible").last()
        val paramSourcePop     = SelectPickerSupport.openSinglePopover(page, paramSourceTrigger)
        SelectPickerSupport.popoverItemWithText(paramSourcePop, "app-filter").click()
        ajax.waitForAllEventsProcessed()

        // Step 2: Set Control Value `matching-count` <- `string(count(/response/row))`
        actDialog.locator(".fb-action-btn-add button").first().click()
        ajax.waitForAllEventsProcessed()
        selectActionStepType(page, ajax, actDialog, stepIndex = 1, stepLabel = "Set Control Value")

        val step2Row      = actDialog.locator(".fb-action-step-iteration").nth(1)
        val setValTrigger = waitForVisible(step2Row.locator("[id*='fb-choose-any-control'] .fr-select1-picker-trigger:visible").first())
        val setValPop     = SelectPickerSupport.openSinglePopover(page, setValTrigger)
        SelectPickerSupport.popoverItemWithText(setValPop, "matching-count").click()
        ajax.waitForAllEventsProcessed()
        fillAndBlur(
          waitForVisible(step2Row.locator(".xbl-fr-xpath-completion input:visible").first()),
          "string(count(/response/row))",
          ajax
        )

        // Step 3: Set Control Choices `form-choice` <- `/response/row`, `form`, `form`
        actDialog.locator(".fb-action-btn-add button").nth(1).click()
        ajax.waitForAllEventsProcessed()
        selectActionStepType(page, ajax, actDialog, stepIndex = 2, stepLabel = "Set Control Choices")

        val step3Row        = actDialog.locator(".fb-action-step-iteration").nth(2)
        val setItemsTrigger = waitForVisible(step3Row.locator("[id*='fb-choose-selection-control'] .fr-select1-picker-trigger:visible").first())
        val setItemsPop     = SelectPickerSupport.openSinglePopover(page, setItemsTrigger)
        SelectPickerSupport.popoverItemWithText(setItemsPop, "form-choice").click()
        ajax.waitForAllEventsProcessed()

        fillAndBlur(waitForVisible(step3Row.locator("[id*='fb-action-step-items'] input:visible").first()), "/response/row", ajax)
        fillAndBlur(waitForVisible(step3Row.locator("[id*='fb-action-step-label'] input:visible").first()), "form", ajax)
        fillAndBlur(waitForVisible(step3Row.locator("[id*='fb-action-step-value'] input:visible").first()), "form", ajax)

        actDialog.locator("#fb-action-save button").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(actDialog)

        val actionsBadge = page.locator(".fb-tool:has([id$='open-actions-trigger']) .fb-tool-badge").first()
        assert(actionsBadge.innerText().trimAllToEmpty == "1")

        // 4. Rename Database Service `forms-by-app` -> `forms-by-app-sql` and verify delete-in-use confirmation warning
        val dbDialogRename = fb.openDatabaseServicesDialog()
        fillAndBlur(dbDialogRename.locator("[id*='fb-database-service-name-input'] input").first(), "forms-by-app-sql", ajax)
        dbDialogRename.locator("[id*='fb-database-service-save'] button").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(dbDialogRename)

        val dbDialogDelete = fb.openDatabaseServicesDialog()
        dbDialogDelete.locator("[id*='fb-database-service-delete'] button").first().click()
        ajax.waitForAllEventsProcessed()
        dbDialogDelete.locator("[id*='fb-database-service-save'] button").first().click()
        ajax.waitForAllEventsProcessed()

        val deleteInUseConfirm = waitForVisible(
          page.locator("dialog[id*='fr-action-continuation-dialog'][open], dialog[id*='dialog-confirmation'][open]").first()
        )
        assert(deleteInUseConfirm.innerText().contains("forms-by-app-sql"))
        deleteInUseConfirm.locator("button:has-text('No')").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(deleteInUseConfirm)

        dbDialogDelete.locator(".fr-dialog-buttons a:has-text('Cancel'), .fr-dialog-buttons button:has-text('Cancel')").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(dbDialogDelete)

        // Check Form reports zero issues, then save & publish
        val checkDlg = fb.openCheckFormDialog()
        assert(waitForVisible(checkDlg.locator(".fb-validation-success")).innerText().contains("No issues were found"))
        fb.closeCheckFormDialog(checkDlg)

        fb.saveFormDefinition()
        publishCurrentForm(fb)
        assertNoXFormsErrorDialog(page)
      }

      // 5. Run `/fr/e2e-fb-db/sqlite-lookup/new` in Form Runner:
      //    - On initial load, `app-filter` defaults to `orbeon-demos` and populates `matching-count` + `form-choice` (`bookshelf`, `dmv-14`)
      //    - Changing `app-filter` to `orbeon-features` updates `matching-count` + `form-choice` (`markdown`)
      //    - Changing `app-filter` to `no-such-app-xyz` yields `0` rows
      //    - Switching back to `orbeon-demos`, selecting `bookshelf`, and saving persists cleanly
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "fr-database-service-runtime"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-fb-db/sqlite-lookup/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        assert(frPage.inputByName("app-filter").inputValue() == "orbeon-demos")
        eventually(200.millis, 10.seconds) {
          val demosCount = frPage.inputByName("matching-count").inputValue().trimAllToEmpty.toIntOption.getOrElse(0)
          assert(demosCount >= 10, s"Expected >= 10 published `orbeon-demos` forms from SQLite, got $demosCount")
          val choices = dropdownChoices(page, frPage, "form-choice")
          assert(choices.exists(_.contains("bookshelf")), s"Expected `bookshelf` in SQLite choices, got $choices")
          assert(choices.exists(_.contains("dmv-14")),    s"Expected `dmv-14` in SQLite choices, got $choices")
        }

        // Switch `app-filter` -> `orbeon-features`
        frPage.fillInput("app-filter", "orbeon-features")
        eventually(200.millis, 10.seconds) {
          val featuresCount = frPage.inputByName("matching-count").inputValue().trimAllToEmpty.toIntOption.getOrElse(0)
          assert(featuresCount >= 5, s"Expected >= 5 published `orbeon-features` forms from SQLite, got $featuresCount")
          val choices = dropdownChoices(page, frPage, "form-choice")
          assert(choices.exists(_.contains("specialized-inputs")), s"Expected `specialized-inputs` in `orbeon-features` choices, got $choices")
          assert(choices.exists(_.contains("image-annotation")),   s"Expected `image-annotation` in `orbeon-features` choices, got $choices")
          assert(! choices.exists(_.contains("bookshelf")),        s"Expected `bookshelf` to be absent from `orbeon-features` choices, got $choices")
        }

        // Switch `app-filter` -> `no-such-app-xyz` -> 0 rows
        frPage.fillInput("app-filter", "no-such-app-xyz")
        eventually(200.millis, 10.seconds) {
          assert(frPage.inputByName("matching-count").inputValue().trimAllToEmpty == "0")
        }

        // Switch back to `orbeon-demos`, select `bookshelf`, and save
        frPage.fillInput("app-filter", "orbeon-demos")
        eventually(200.millis, 10.seconds) {
          assert(dropdownChoices(page, frPage, "form-choice").exists(_.contains("bookshelf")))
        }
        selectDropdownOption(page, xf.ajaxServer, frPage, "form-choice", "bookshelf")

        frPage.clickProcessButtonByClass("fr-save-final-button")
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-fb-db/sqlite-lookup/edit/")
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

    def selectActionStepType(
      page     : Page,
      ajax     : AjaxServer,
      actDialog: Locator,
      stepIndex: Int,
      stepLabel: String
    ): Unit = {
      val stepTrigger = actDialog.locator(".fb-action-step-type-select .fr-select1-picker-trigger").nth(stepIndex)
      val popover     = SelectPickerSupport.openSinglePopover(page, stepTrigger)
      SelectPickerSupport.popoverItemWithText(popover, stepLabel).click()
      ajax.waitForAllEventsProcessed()
    }

    def publishCurrentForm(fb: FormBuilderPage): Unit = {
      val pubDialog = fb.openPublishDialog()
      pubDialog.locator("#fb-publish-publish button").first().click()
      fb.ajaxServer.waitForAllEventsProcessed()
      val closeBtn = waitForVisible(pubDialog.locator("#fb-publish-close button"))
      closeBtn.click()
      fb.ajaxServer.waitForAllEventsProcessed()
      waitForHidden(pubDialog)
    }

    /**
      * Read choice labels from `fr:dropdown-select1` whether rendered as a native `<select>` or custom `.fr-select1-picker-trigger` popover.
      */
    def dropdownChoices(page: Page, frPage: FormRunnerPage, controlName: String): List[String] = {
      val ctrl       = frPage.controlByName(controlName)
      val nativeOpts = ctrl.locator("select option")
      if (nativeOpts.count() > 0) {
        nativeOpts.allInnerTexts().asScala.toList.map(_.trimAllToEmpty).filter(_.nonEmpty)
      } else {
        val trigger = ctrl.locator(".fr-select1-picker-trigger").first()
        val popover = SelectPickerSupport.openSinglePopover(page, trigger)
        val labels  = SelectPickerSupport.popoverItemLabels(popover).filter(_.nonEmpty)
        SelectPickerSupport.closeOpenPopover(page)
        labels
      }
    }

    def selectDropdownOption(
      page       : Page,
      ajax       : AjaxServer,
      frPage     : FormRunnerPage,
      controlName: String,
      optionText : String
    ): Unit = {
      val ctrl         = frPage.controlByName(controlName)
      val nativeSelect = ctrl.locator("select")
      if (nativeSelect.count() > 0 && nativeSelect.first().isVisible) {
        val sel = nativeSelect.first()
        sel.focus()
        sel.selectOption(new SelectOption().setLabel(optionText))
        sel.blur()
        ajax.waitForAllEventsProcessed()
      } else {
        val trigger = ctrl.locator(".fr-select1-picker-trigger").first()
        val popover = SelectPickerSupport.openSinglePopover(page, trigger)
        SelectPickerSupport.popoverItemWithText(popover, optionText).click()
        ajax.waitForAllEventsProcessed()
      }
    }
  }
}
