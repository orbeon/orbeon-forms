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
import com.microsoft.playwright.options.{FilePayload, SelectOption, WaitForSelectorState}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, switchTabbableTab, uploadMultipartPayload, waitForHidden, waitForVisible}
import org.orbeon.fr.{AjaxServer, FormBuilderPage, FormRunnerPage, FormRunnerWindow, PlaywrightLocatorSupport, SelectPickerSupport, TestCredentials}
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.UUID
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


class FormBuilderPublishVersioningAndTemplatesE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Builder Publish versioning, Simple Data Migration, HTTP Services & Actions, Section Templates, and Permissions") {

    it("publishes v1 (with XML Schema type), creates v2, serves `?form-version=1` vs `2` and `/schema`, and migrates existing v1 data upon overwriting v1 (#1795)") {
      var builderDocId = ""

      // 1. Author v1 of `e2e-fb-publish/versioned-order` (with attached XML Schema type `ord:order-code` on PE) and publish v1
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-publish"),
        formNameOpt = Some("versioned-order"),
        titleOpt    = Some("Versioned Order Form")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        if (Version.isPE) {
          fb.switchToolboxTab("Advanced")
          val schemaDialog = fb.openSchemaDialog()
          val payload      = new FilePayload("order.xsd", "application/xml", OrderSchemaXml.getBytes(StandardCharsets.UTF_8))
          uploadMultipartPayload(schemaDialog.locator("#fb-schema-attachment input[type='file']"), payload, ajax) {
            assert(schemaDialog.locator(".fb-schema-card").isVisible)
          }
          schemaDialog.locator("#fb-edit-schema-trigger button").first().click()
          ajax.waitForAllEventsProcessed()
          waitForHidden(schemaDialog)
        }

        fb.switchToolboxTab("Controls")
        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")

        val csOrder = fb.openControlSettings(0)
        fillAndBlur(csOrder.locator("[id*='control-name-input'] input").first(), "order-code", ajax)
        switchTabbableTab(csOrder, ajax, "Label")
        fillAndBlur(csOrder.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), "Order Code", ajax)

        switchTabbableTab(csOrder, ajax, "Validations and Alerts")
        csOrder.locator(".fb-validations-tab [id*='validations-grid'] tr")
          .filter(new Locator.FilterOptions().setHasText("Required"))
          .first()
          .locator("button:has-text('Yes'), label:has-text('Yes'), input[value='true']")
          .first()
          .click()
        ajax.waitForAllEventsProcessed()

        if (Version.isPE) {
          val schemaSelect = waitForVisible(csOrder.locator("select:has(option:has-text('ord:order-code'))").first())
          schemaSelect.focus()
          schemaSelect.selectOption(new SelectOption().setLabel("ord:order-code"))
          schemaSelect.blur()
          ajax.waitForAllEventsProcessed()
        }

        fb.applyControlSettings(csOrder)

        fb.saveFormDefinition()
        val fbEditUrl = PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/orbeon/builder/edit/")
        builderDocId  = extractIdAfter(fbEditUrl, "/edit/")

        publishCurrentForm(fb, versionLabelSubstringOpt = None, commentOpt = Some("Initial v1 release"))
      }

      // 2. Verify runtime XML Schema enforcement on v1 in Form Runner, save a v1 record (`v1DocId`), and check `/schema` service
      var v1DocId = ""
      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "fr-versioned-order-v1") { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-fb-publish/versioned-order/new")
        assert(res.status() == 200)
        val frPage = new FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        if (Version.isPE) {
          frPage.fillInput("order-code", "invalid-format")
          frPage.clickProcessButtonByClass("fr-save-final-button")
          val blockedDlg = waitForVisible(page.locator("dialog#fr-validation-dialog[open]"))
          blockedDlg.locator("[id$='fr-validation-dialog-cancel'] button, button:has-text('Double Check')").first().click()
          frPage.ajaxServer.waitForAllEventsProcessed()
          waitForHidden(blockedDlg)
          assert(frPage.errorSummaryItemsByLevel("error").count() == 1)
        }

        frPage.fillInput("order-code", "ORD-101")
        frPage.clickProcessButtonByClass("fr-save-final-button")
        val editUrl = PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-fb-publish/versioned-order/edit/")
        v1DocId     = extractIdAfter(editUrl, "/edit/")
      }

      val schemaV1Body = fetchText(resolvedOrbeonServerUrl + "/fr/service/e2e-fb-publish/versioned-order/schema")
      assert(schemaV1Body.contains("order-code"))

      // 3. Re-open Form Builder definition, add `v2-notes`, and publish as **new version (2)**
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "fb-publish-v2"
      ) { page =>
        val (res, _) = navigateToXFormsPage(page, s"/fr/orbeon/builder/edit/$builderDocId")
        assert(res.status() == 200)
        val fb = FormBuilderPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Default 2-cell grid already has cell 1 empty alongside cell 0 (`order-code`)
        fb.selectGridCell(1)
        fb.insertControlByTitle("Text Field")
        val csV2 = fb.openControlSettings(1)
        fillAndBlur(csV2.locator("[id*='control-name-input'] input").first(), "v2-notes", fb.ajaxServer)
        switchTabbableTab(csV2, fb.ajaxServer, "Label")
        fillAndBlur(csV2.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), "Version 2 Notes", fb.ajaxServer)
        fb.applyControlSettings(csV2)

        fb.saveFormDefinition()
        publishCurrentForm(fb, versionLabelSubstringOpt = Some("create a new form definition"), commentOpt = Some("Added v2-notes in v2"))
      }

      // 4. Verify `?form-version=1` serves v1 (no `v2-notes`) while default `/new` and `?form-version=2` serve v2,
      //    and `/schema?form-version=1` vs `?form-version=2` reflect their respective fields
      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "fr-check-v1-vs-v2") { page =>
        val (resV1, _) = navigateToXFormsPage(page, "/fr/e2e-fb-publish/versioned-order/new?form-version=1")
        assert(resV1.status() == 200)
        assert(page.locator("[id$='order-code-control']").isVisible)
        assert(page.locator("[id$='v2-notes-control']").count() == 0)

        val (resV2, _) = navigateToXFormsPage(page, "/fr/e2e-fb-publish/versioned-order/new?form-version=2")
        assert(resV2.status() == 200)
        assert(page.locator("[id$='order-code-control']").isVisible)
        assert(page.locator("[id$='v2-notes-control']").isVisible)
      }

      val schemaExplicitV1 = fetchText(resolvedOrbeonServerUrl + "/fr/service/e2e-fb-publish/versioned-order/schema?form-version=1")
      val schemaExplicitV2 = fetchText(resolvedOrbeonServerUrl + "/fr/service/e2e-fb-publish/versioned-order/schema?form-version=2")
      assert(! schemaExplicitV1.contains("v2-notes"))
      assert(schemaExplicitV2.contains("v2-notes"))

      // 5. Simple Data Migration on overwrite: overwrite version 1 with the expanded definition (containing `v2-notes`)
      //    and verify existing `v1DocId` loads, migrates `v2-notes` into its data, and saves cleanly!
      if (Version.isPE) {
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "fb-overwrite-v1-migration"
        ) { page =>
          val (res, _) = navigateToXFormsPage(page, s"/fr/orbeon/builder/edit/$builderDocId")
          assert(res.status() == 200)
          val fb = FormBuilderPage(FormRunnerWindow(page))
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          publishCurrentForm(fb, versionLabelSubstringOpt = Some("version number 1"), commentOpt = Some("Backport v2-notes to v1 with Simple Data Migration"))
        }

        withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "fr-edit-migrated-v1-doc") { page =>
          val (res, _) = navigateToXFormsPage(page, s"/fr/e2e-fb-publish/versioned-order/edit/$v1DocId")
          assert(res.status() == 200)
          val frPage = new FormRunnerPage(FormRunnerWindow(page))
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          assert(frPage.inputByName("order-code").inputValue() == "ORD-101")
          assert(frPage.inputByName("v2-notes").isVisible)
          frPage.fillInput("v2-notes", "Populated after Simple Data Migration")
          frPage.clickProcessButtonByClass("fr-save-final-button")

          eventually(200.millis, 10.seconds) {
            assert(page.locator("body").innerText().contains("Document saved successfully!"))
          }
          assertNoXFormsErrorDialog(page)
        }
      }
    }

    it("creates and tests an HTTP Service, binds request/response & dynamic itemset in Actions, renames the service, warns on delete-in-use, and runs in Form Runner") {
      assume(Version.isPE)

      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-services"),
        formNameOpt = Some("echo-lookup"),
        titleOpt    = Some("HTTP Service & Action Lookup")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // 1. Insert 3 controls: `query-input` (cell 0), `echoed-output` (cell 1), and `dynamic-choice` (Dropdown in a 2nd grid)
        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 0, name = "query-input", label = "Query Input")

        fb.selectGridCell(1)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 1, name = "echoed-output", label = "Echoed Output")

        fb.insertNewGrid()
        fb.selectGridCell(2)
        fb.insertControlByTitle("Dropdown")
        fb.dismissItemsetsDialogIfOpen()
        renameControlAndLabel(fb, cellIdx = 2, name = "dynamic-choice", label = "Dynamic Choice")

        // 2. Create and test HTTP Service `echo-svc` (`POST /fr/service/custom/orbeon/echo`)
        val svcDialog = fb.openHttpServicesDialog()
        fillAndBlur(svcDialog.locator("[id*='fb-service-name-input'] input").first(), "echo-svc", ajax)
        fillAndBlur(svcDialog.locator("[id*='fb-service-resource'] input").first(), "/fr/service/custom/orbeon/echo", ajax)
        val methodSelect = svcDialog.locator("[id*='fb-service-method'] select").first()
        methodSelect.focus()
        methodSelect.selectOption(new SelectOption().setLabel("POST"))
        methodSelect.blur()
        ajax.waitForAllEventsProcessed()

        val bodyTextarea = waitForVisible(svcDialog.locator("[id*='fb-service-body'] textarea").first())
        fillAndBlur(
          bodyTextarea,
          """<request><q>default-seed</q><item label="Option Alpha" value="alpha"/><item label="Option Beta" value="beta"/></request>""",
          ajax
        )

        // Click `Test` (`#fb-service-test-trigger`) and verify status `200` in Test Results
        svcDialog.locator("[id*='fb-service-test-trigger'] button").first().click()
        ajax.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          assert(svcDialog.innerText().contains("200"))
        }

        svcDialog.locator("[id*='fb-service-save'] button").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(svcDialog)

        val httpBadge = page.locator(".fb-tool:has([id$='open-http-services-trigger']) .fb-tool-badge").first()
        assert(httpBadge.innerText().trimAllToEmpty == "1")

        // 3. Create Action `run-echo` triggered when `query-input` changes:
        //    - Step 1: Call Service `echo-svc` passing `query-input` -> `/request/q`
        //    - Step 2: Set Control Value `echoed-output` <- `concat('Echo: ', /request/q)`
        //    - Step 3: Set Control Choices `dynamic-choice` <- items `/request/item`, label `@label`, value `@value`
        val actDialog = fb.openActionsDialog()
        fillAndBlur(actDialog.locator("[id*='fb-action-name-input'] input").first(), "run-echo", ajax)

        // Pick trigger control `Query Input` (`query-input`) in multiselect picker `.fb-action-trigger-controls`
        val triggerControlCaret = actDialog.locator(".fb-action-trigger-controls .fr-select1-picker-caret").first()
        triggerControlCaret.click()
        val triggerPopover = waitForVisible(SelectPickerSupport.openPopoverLocator(page))
        SelectPickerSupport.popoverItemWithText(triggerPopover, "query-input").click()
        ajax.waitForAllEventsProcessed()
        SelectPickerSupport.closeOpenPopover(page)

        // Step 1: Call Service `echo-svc` + parameter `query-input` -> `/request/q`
        val stepRows = actDialog.locator("[id*='fb-action-steps-group'] .fb-action-step-row, [id*='fb-action-step-repeat'] .fb-action-step-bar")
        selectActionStepType(page, ajax, actDialog, stepIndex = 0, stepLabel = "Call Service")

        val servicePickerTrigger = actDialog.locator(".fb-action-step-inline-cols-service .fr-select1-picker-trigger").first()
        val servicePopover       = SelectPickerSupport.openSinglePopover(page, servicePickerTrigger)
        SelectPickerSupport.popoverItemWithText(servicePopover, "echo-svc").click()
        ajax.waitForAllEventsProcessed()

        actDialog.locator(".fb-action-add-subrow-btn button").first().click()
        ajax.waitForAllEventsProcessed()

        val paramRow = waitForVisible(actDialog.locator(".fb-service-call-parameter-row").first())
        fillAndBlur(paramRow.locator("[id*='fb-parameter-destination-path'] input").first(), "/request/q", ajax)
        val paramSourceTrigger = paramRow.locator(".fr-select1-picker-trigger:visible").last()
        val paramSourcePop     = SelectPickerSupport.openSinglePopover(page, paramSourceTrigger)
        SelectPickerSupport.popoverItemWithText(paramSourcePop, "query-input").click()
        ajax.waitForAllEventsProcessed()

        // Add Step 2: Set Control Value (`echoed-output` <- `concat('Echo: ', /request/q)`)
        actDialog.locator(".fb-action-btn-add button").first().click()
        ajax.waitForAllEventsProcessed()
        selectActionStepType(page, ajax, actDialog, stepIndex = 1, stepLabel = "Set Control Value")

        val step2Row      = actDialog.locator(".fb-action-step-iteration").nth(1)
        val setValTrigger = waitForVisible(step2Row.locator("[id*='fb-choose-any-control'] .fr-select1-picker-trigger:visible").first())
        val setValPop     = SelectPickerSupport.openSinglePopover(page, setValTrigger)
        SelectPickerSupport.popoverItemWithText(setValPop, "echoed-output").click()
        ajax.waitForAllEventsProcessed()

        val setValXPathInput = waitForVisible(step2Row.locator(".xbl-fr-xpath-completion input:visible").first())
        fillAndBlur(setValXPathInput, "concat('Echo: ', /request/q)", ajax)

        // Add Step 3: Set Control Choices (`dynamic-choice` <- `/request/item`, `@label`, `@value`)
        actDialog.locator(".fb-action-btn-add button").nth(1).click()
        ajax.waitForAllEventsProcessed()
        selectActionStepType(page, ajax, actDialog, stepIndex = 2, stepLabel = "Set Control Choices")

        val step3Row        = actDialog.locator(".fb-action-step-iteration").nth(2)
        val setItemsTrigger = waitForVisible(step3Row.locator("[id*='fb-choose-selection-control'] .fr-select1-picker-trigger:visible").first())
        val setItemsPop     = SelectPickerSupport.openSinglePopover(page, setItemsTrigger)
        SelectPickerSupport.popoverItemWithText(setItemsPop, "dynamic-choice").click()
        ajax.waitForAllEventsProcessed()

        fillAndBlur(waitForVisible(step3Row.locator("[id*='fb-action-step-items'] input:visible").first()), "/request/item", ajax)
        fillAndBlur(waitForVisible(step3Row.locator("[id*='fb-action-step-label'] input:visible").first()), "@label", ajax)
        fillAndBlur(waitForVisible(step3Row.locator("[id*='fb-action-step-value'] input:visible").first()), "@value", ajax)

        val _ = stepRows
        actDialog.locator("#fb-action-save button").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(actDialog)

        val actionsBadge = page.locator(".fb-tool:has([id$='open-actions-trigger']) .fb-tool-badge").first()
        assert(actionsBadge.innerText().trimAllToEmpty == "1")

        // 4. Rename HTTP Service `echo-svc` -> `echo-service-renamed`, then test delete-in-use confirmation warning
        val svcDialogRename = fb.openHttpServicesDialog()
        fillAndBlur(svcDialogRename.locator("[id*='fb-service-name-input'] input").first(), "echo-service-renamed", ajax)
        svcDialogRename.locator("[id*='fb-service-save'] button").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(svcDialogRename)

        // Attempt to delete `echo-service-renamed` while `run-echo` references it -> confirmation warning appears; click `No` + `Cancel`
        val svcDialogDelete = fb.openHttpServicesDialog()
        svcDialogDelete.locator("[id*='fb-service-delete-trigger'] button").first().click()
        ajax.waitForAllEventsProcessed()
        svcDialogDelete.locator("[id*='fb-service-save'] button").first().click()
        ajax.waitForAllEventsProcessed()

        val deleteInUseConfirm = waitForVisible(page.locator("dialog[id*='dialog-confirmation'][open]"))
        assert(deleteInUseConfirm.innerText().contains("echo-service-renamed"))
        deleteInUseConfirm.locator("button:has-text('No')").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(deleteInUseConfirm)

        svcDialogDelete.locator("[id*='fb-service-cancel'] button").first().click()
        ajax.waitForAllEventsProcessed()
        waitForHidden(svcDialogDelete)

        // Save and publish `e2e-fb-services/echo-lookup`
        fb.saveFormDefinition()
        publishCurrentForm(fb, versionLabelSubstringOpt = None, commentOpt = None)
      }

      // 5. Execute `e2e-fb-services/echo-lookup` in Form Runner: entering `Apollo` calls `echo-service-renamed`,
      //    populates `echoed-output` with `Echo: Apollo`, and populates `dynamic-choice` with `Option Alpha` & `Option Beta`!
      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "fr-echo-lookup-runtime") { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-fb-services/echo-lookup/new")
        assert(res.status() == 200)
        val frPage = new FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        frPage.fillInput("query-input", "Apollo")

        eventually(200.millis, 10.seconds) {
          assert(frPage.inputByName("echoed-output").inputValue() == "Echo: Apollo")
          val optionTexts = frPage.controlByName("dynamic-choice").locator("select option").allInnerTexts().asScala.toList
          assert(optionTexts.exists(_.contains("Option Alpha")), s"Expected `Option Alpha` in itemset, got $optionTexts")
          assert(optionTexts.exists(_.contains("Option Beta")), s"Expected `Option Beta` in itemset, got $optionTexts")
        }
        assertNoXFormsErrorDialog(page)
      }
    }

    it("publishes and embeds Section Templates (`e2e-lib/library`) with repeats & validation, and enforces `form-builder-permissions.xml` app/role restrictions") {
      // 1. Author and publish Section Template library `e2e-lib/library` with required `street-line` and repeated grid `phones-grid`
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-lib"),
        formNameOpt = Some("library"),
        titleOpt    = Some("E2E Shared Address Library")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(0)
        val secDlg = fb.openEnclosingSectionSettings()
        fillAndBlur(secDlg.locator("[id*='control-name-input'] input").first(), "mailing-address", ajax)
        switchTabbableTab(secDlg, ajax, "Label")
        fillAndBlur(secDlg.locator(".tab-pane.active input[type='text']:visible").first(), "Mailing Address", ajax)
        fb.applyContainerSettings(secDlg)

        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        val csStreet = fb.openControlSettings(0)
        fillAndBlur(csStreet.locator("[id*='control-name-input'] input").first(), "street-line", ajax)
        switchTabbableTab(csStreet, ajax, "Label")
        fillAndBlur(csStreet.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), "Street Address", ajax)
        switchTabbableTab(csStreet, ajax, "Validations and Alerts")
        csStreet.locator(".fb-validations-tab [id*='validations-grid'] tr")
          .filter(new Locator.FilterOptions().setHasText("Required"))
          .first()
          .locator("button:has-text('Yes'), label:has-text('Yes'), input[value='true']")
          .first()
          .click()
        ajax.waitForAllEventsProcessed()
        fb.applyControlSettings(csStreet)

        fb.insertNewRepeatedGrid()
        val repeatCellIdx = fb.canvasCells.count() - 2
        fb.selectGridCell(repeatCellIdx)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = repeatCellIdx, name = "phone-number", label = "Phone Number")

        if (Version.isPE) {
          page.locator("#fb-add-language button").first().click()
          ajax.waitForAllEventsProcessed()
          val addLangDlg = waitForVisible(page.locator("dialog#fb-add-language-dialog[open]"))
          val langPop    = SelectPickerSupport.openSinglePopover(page, SelectPickerSupport.singleTrigger(page, "fb-add-language-select1"))
          SelectPickerSupport.searchInput(langPop).fill("Français")
          SelectPickerSupport.popoverItemWithText(langPop, "Français").click()
          ajax.waitForAllEventsProcessed()
          addLangDlg.locator("#fb-language-add button").first().click()
          ajax.waitForAllEventsProcessed()
          waitForHidden(addLangDlg)

          fb.selectGridCell(0)
          val secDlgFr = fb.openEnclosingSectionSettings()
          switchTabbableTab(secDlgFr, ajax, "Label")
          fillAndBlur(secDlgFr.locator(".tab-pane.active input[type='text']:visible").first(), "Adresse Postale", ajax)
          fb.applyContainerSettings(secDlgFr)

          val csStreetFr = fb.openControlSettings(0)
          switchTabbableTab(csStreetFr, ajax, "Label")
          fillAndBlur(csStreetFr.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), "Rue", ajax)
          fb.applyControlSettings(csStreetFr)
        }

        fb.saveFormDefinition()
        publishCurrentForm(fb, versionLabelSubstringOpt = None, commentOpt = Some("Initial library v1"))
      }

      // 2. Create consuming form `e2e-lib/customer-intake`, insert `Mailing Address` section template, publish, and test in Form Runner
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-lib"),
        formNameOpt = Some("customer-intake"),
        titleOpt    = Some("Customer Intake Form")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        if (Version.isPE) {
          page.locator("#fb-add-language button").first().click()
          ajax.waitForAllEventsProcessed()
          val addLangDlg = waitForVisible(page.locator("dialog#fb-add-language-dialog[open]"))
          val langPop    = SelectPickerSupport.openSinglePopover(page, SelectPickerSupport.singleTrigger(page, "fb-add-language-select1"))
          SelectPickerSupport.searchInput(langPop).fill("Français")
          SelectPickerSupport.popoverItemWithText(langPop, "Français").click()
          ajax.waitForAllEventsProcessed()
          addLangDlg.locator("#fb-language-add button").first().click()
          ajax.waitForAllEventsProcessed()
          waitForHidden(addLangDlg)

          val selector = page.locator("[id*='fb-resources-language-select']").first()
          val toggle   = selector.locator(".dropdown-toggle").first()
          if (! toggle.innerText().trimAllToEmpty.contains("English")) {
            toggle.click()
            selector.locator(".dropdown-menu .dropdown-item:not(.disabled) button")
              .filter(new Locator.FilterOptions().setHasText("English"))
              .first()
              .click()
            ajax.waitForAllEventsProcessed()
          }
        }

        fb.switchToolboxTab("Controls")
        val templateBtn = waitForVisible(
          page.locator("#fb-toolbox-tabs .fb-insert-template button")
            .filter(new Locator.FilterOptions().setHasText("Mailing Address"))
            .first()
        )
        templateBtn.click()
        ajax.waitForAllEventsProcessed()

        eventually(200.millis, 10.seconds) {
          assert(page.locator(".fb-body").innerText().contains("Street Address"))
        }

        fb.saveFormDefinition()
        publishCurrentForm(fb, versionLabelSubstringOpt = None, commentOpt = None)
      }

      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "fr-section-template-consumer") { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-lib/customer-intake/new")
        assert(res.status() == 200)
        val frPage = new FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        assert(page.locator("body").innerText().contains("Mailing Address"))
        assert(page.locator("body").innerText().contains("Street Address"))

        // Blank required `street-line` inside the embedded section template blocks final Save!
        frPage.clickProcessButtonByClass("fr-save-final-button")
        val blockedDlg = waitForVisible(page.locator("dialog#fr-validation-dialog[open]"))
        blockedDlg.locator("[id$='fr-validation-dialog-cancel'] button, button:has-text('Double Check')").first().click()
        frPage.ajaxServer.waitForAllEventsProcessed()
        waitForHidden(blockedDlg)
        assert(frPage.errorSummaryItemsByLevel("error").count() == 1)

        // Add a second repeated phone iteration inside the embedded section template and populate required `street-line`
        val phoneInputs = page.locator("[id*='phone-number-control'] input[type='text']:visible")
        assert(phoneInputs.count() == 1)
        phoneInputs.nth(0).fill("650-555-0100")
        phoneInputs.nth(0).blur()
        frPage.ajaxServer.waitForAllEventsProcessed()

        page.locator(".xbl-fr-grid [id*='fr-grid-add'] button, .xbl-fr-grid .fr-grid-add button").first().click()
        frPage.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(page.locator("[id*='phone-number-control'] input[type='text']:visible").count() == 2)
        }

        val streetInput = page.locator("[id*='street-line-control'] input[type='text']:visible").first()
        streetInput.fill("100 Marine Pkwy")
        streetInput.blur()
        frPage.ajaxServer.waitForAllEventsProcessed()

        if (Version.isPE) {
          val langContainer = page.locator(".fr-language-choice").first()
          langContainer.locator(".dropdown-toggle").first().click()
          langContainer.locator(".dropdown-menu .dropdown-item button")
            .filter(new Locator.FilterOptions().setHasText("Français"))
            .first()
            .click()
          frPage.ajaxServer.waitForAllEventsProcessed()
          eventually(200.millis, 5.seconds) {
            assert(page.locator("body").innerText().contains("Adresse Postale"))
            assert(page.locator("body").innerText().contains("Rue"))
          }
        }

        frPage.clickProcessButtonByClass("fr-save-final-button")
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-lib/customer-intake/edit/")
        assertNoXFormsErrorDialog(page)
      }

      // 3. Form Builder Permissions (`form-builder-permissions.xml`):
      //    - Anonymous gets 403 on `/fr/orbeon/builder/new`
      //    - `orbeon-sales` sees dropdown `#fb-app-name-select1` with ONLY `billing` & `sales`
      //    - `orbeon-hr` sees read-only app output locked to `hr` and gets 403 on `sales` form definition
      withBrowserPage(credentialsOpt = None, label = "fb-permissions-anon-403") { anonPage =>
        val res = anonPage.navigate(resolvedOrbeonServerUrl + "/fr/orbeon/builder/new")
        assert(res.status() == 403, s"Expected 403 on Form Builder `/new` for anonymous user, got ${res.status()}")
      }

      var salesBuilderDocId = ""
      val salesOnly         = TestCredentials(username = s"sales-rep-${UUID.randomUUID()}", roles = List("orbeon-sales"))
      withBrowserPage(
        credentialsOpt = Some(salesOnly),
        viewportOpt    = Some((1440, 900)),
        label          = "fb-permissions-sales"
      ) { salesPage =>
        val (res, _) = navigateToXFormsPage(salesPage, "/fr/orbeon/builder/new")
        assert(res.status() == 200)
        val fbSales   = FormBuilderPage(FormRunnerWindow(salesPage))
        val ajax      = fbSales.ajaxServer
        val newDialog = waitForVisible(salesPage.locator("dialog.fb-dialog-form-settings[open]"))
        PlaywrightLocatorSupport.suppressBeforeUnload(salesPage)

        // Advance from template chooser to form details if template cards are shown
        val salesDetailsBtn = newDialog.locator("[id*='fb-form-details-button'] button").first()
        if (salesDetailsBtn.isVisible) {
          salesDetailsBtn.click()
          ajax.waitForAllEventsProcessed()
        }

        assert(! newDialog.locator("[id*='fb-app-name-input'] input").isVisible, "Expected free-text app input to be hidden for `orbeon-sales`")
        val appSelect  = waitForVisible(newDialog.locator("[id*='fb-app-name-select1'] select"))
        val appChoices = appSelect.locator("option").allInnerTexts().asScala.toList.map(_.trimAllToEmpty).filter(s => s.nonEmpty && ! s.startsWith("Please select"))
        assert(appChoices.sorted == List("billing", "sales"), s"Expected `orbeon-sales` app choices `List(billing, sales)`, got $appChoices")

        appSelect.focus()
        appSelect.selectOption(new SelectOption().setLabel("sales"))
        appSelect.blur()
        ajax.waitForAllEventsProcessed()
        fillAndBlur(newDialog.locator("[id*='fb-form-name-input'] input").first(), "quote-request", ajax)
        fillAndBlur(newDialog.locator("[id*='fb-title-input'] input").first(), "Sales Quote Request", ajax)
        newDialog.locator("[id*='fb-continue-button'] button").first().click()
        ajax.waitForAllEventsProcessed()
        newDialog.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN))
        fbSales.dismissFoundDocumentDialogIfOpen()

        fbSales.saveFormDefinition()
        val editUrl       = PlaywrightLocatorSupport.waitForUrlContaining(salesPage, "/fr/orbeon/builder/edit/")
        salesBuilderDocId = extractIdAfter(editUrl, "/edit/")
      }

      val hrOnly = TestCredentials(username = s"hr-user-${UUID.randomUUID()}", roles = List("orbeon-hr"))
      withBrowserPage(
        credentialsOpt = Some(hrOnly),
        viewportOpt    = Some((1440, 900)),
        label          = "fb-permissions-hr-user"
      ) { hrPage =>
        // `orbeon-hr` (`hr` only) gets 403 when attempting to edit `salesBuilderDocId`
        val crossAppRes = hrPage.navigate(resolvedOrbeonServerUrl + s"/fr/orbeon/builder/edit/$salesBuilderDocId")
        assert(crossAppRes.status() == 403, s"Expected 403 when `orbeon-hr` opens `sales` Form Builder doc, got ${crossAppRes.status()}")

        // On `/fr/orbeon/builder/new`, `orbeon-hr` has a single allowed app (`hr`) -> read-only output locked to `hr`
        val (newRes, _) = navigateToXFormsPage(hrPage, "/fr/orbeon/builder/new")
        assert(newRes.status() == 200)
        val fbHr      = FormBuilderPage(FormRunnerWindow(hrPage))
        val ajax      = fbHr.ajaxServer
        val newDialog = waitForVisible(hrPage.locator("dialog.fb-dialog-form-settings[open]"))
        val hrDetailsBtn = newDialog.locator("[id*='fb-form-details-button'] button").first()
        if (hrDetailsBtn.isVisible) {
          hrDetailsBtn.click()
          ajax.waitForAllEventsProcessed()
        }
        assert(! newDialog.locator("[id*='fb-app-name-input'] input").isVisible)
        assert(! newDialog.locator("[id*='fb-app-name-select1'] select").isVisible)
        assert(newDialog.locator("[id*='fb-general-settings-grid']").first().innerText().contains("hr"))
      }
    }
  }

  private object Private {

    val OrderSchemaXml: String =
      """<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
        |           targetNamespace="http://example.org/order"
        |           xmlns:ord="http://example.org/order">
        |  <xs:simpleType name="order-code">
        |    <xs:restriction base="xs:string">
        |      <xs:pattern value="[A-Z]{3}-[0-9]{3}"/>
        |    </xs:restriction>
        |  </xs:simpleType>
        |</xs:schema>""".stripMargin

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

    def fetchText(fullUrl: String): String = {
      val (hName, hVal) = TestCredentials.toHeaderPair(TestCredentials.Admin)
      val client        = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build()
      val request       = HttpRequest.newBuilder()
        .uri(URI.create(fullUrl))
        .timeout(Duration.ofSeconds(30))
        .header(hName, hVal)
        .GET()
        .build()
      val response = client.send(request, HttpResponse.BodyHandlers.ofString())
      assert(response.statusCode() == 200, s"Expected 200 from `$fullUrl`, got ${response.statusCode()}")
      response.body()
    }
  }
}
