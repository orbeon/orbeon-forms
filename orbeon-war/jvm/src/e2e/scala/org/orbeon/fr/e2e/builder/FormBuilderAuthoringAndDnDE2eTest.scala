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

import com.microsoft.playwright.{Locator, Mouse, Page}
import com.microsoft.playwright.options.SelectOption
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, hasClass, switchTabbableTab, waitForHidden, waitForVisible}
import org.orbeon.fr.{FormBuilderPage, PlaywrightLocatorSupport, SelectPickerSupport}
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


class FormBuilderAuthoringAndDnDE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Builder structure authoring, DropIndicatorDnD, Control Settings, and Control Overview") {

    it("authors sections, grids, repeated grids (min/max), cell expand/shrink,Undo/Redo dynamic hints (#6343), and verifies XML in Edit Source") {
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-authoring"),
        formNameOpt = Some("structure-and-undo"),
        titleOpt    = Some("E2E Structure and Undo")
      ) { window =>
        val fb         = FormBuilderPage(window)
        val page       = fb.page
        val ajaxServer = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // 1. Insert a Text Field in cell 0 and verify Undo/Redo toolbar actions + dynamic hint titles (#6343)
        assert(fb.undoButton.isDisabled)
        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        waitForVisible(page.locator("[id$='control-1-control']"))

        eventually(200.millis, 5.seconds) {
          assert(! fb.undoButton.isDisabled)
          val undoTitle = buttonTooltipOrTitle(fb.undoButton)
          assert(undoTitle.toLowerCase.contains("undo"), s"Expected dynamic Undo hint title (#6343), got `$undoTitle`")
        }

        fb.clickUndo()
        assert(! page.locator("[id$='control-1-control']").isVisible)
        eventually(200.millis, 5.seconds) {
          assert(! fb.redoButton.isDisabled)
          val redoTitle = buttonTooltipOrTitle(fb.redoButton)
          assert(redoTitle.toLowerCase.contains("redo"), s"Expected dynamic Redo hint title (#6343), got `$redoTitle`")
        }

        fb.clickRedo()
        waitForVisible(page.locator("[id$='control-1-control']"))

        // 2. Grid cell expand & shrink: a blank Form Builder grid starts with 2 cells (6 + 6);
        //    `.fb-x-merge` expands cell 0 into 1 full-width cell (12), and `.fb-x-split` splits it back into 2 cells (6 + 6)
        assert(fb.canvasCells.count() == 2)
        fb.hoverCanvasCell(0)
        val mergeBtn = waitForVisible(page.locator(".fb-control-editor-left .fb-x-merge"))
        mergeBtn.click()
        ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(fb.canvasCells.count() == 1)
        }

        fb.hoverCanvasCell(0)
        val splitBtn = waitForVisible(page.locator(".fb-control-editor-left .fb-x-split"))
        splitBtn.click()
        ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(fb.canvasCells.count() == 2)
        }

        // 3. Rename `section-1` -> `customer-section` (label "Customer Details") via Container Settings
        fb.selectGridCell(0)
        val sectionDialog = fb.openEnclosingSectionSettings()
        fillInputAndBlur(sectionDialog.locator("[id*='control-name-input'] input").first(), "customer-section", ajaxServer)
        switchTabbableTab(sectionDialog, ajaxServer, "Label")
        val secLabelInput = sectionDialog.locator("[id*='label-help-tab'] input[type='text']:visible, .tab-pane.active input[type='text']:visible").first()
        fillInputAndBlur(secLabelInput, "Customer Details", ajaxServer)
        fb.applyContainerSettings(sectionDialog)

        waitForVisible(page.locator("[id$='customer-section-section']"))

        // 4. Rename `control-1` -> `customer-name` in Control Settings
        val csDialog = fb.openControlSettings(0)
        fillInputAndBlur(csDialog.locator("[id*='control-name-input'] input").first(), "customer-name", ajaxServer)
        fb.applyControlSettings(csDialog)
        waitForVisible(page.locator("[id$='customer-name-control']"))

        // 5. Insert a Repeated Grid and configure min="2" and XPath max="1 + 2"
        fb.insertNewRepeatedGrid()
        val lastCellIdx = fb.canvasCells.count() - 1
        fb.selectGridCell(lastCellIdx)
        val repeatGridDialog = fb.openEnclosingRepeatedGridSettings()
        fillInputAndBlur(repeatGridDialog.locator("[id*='control-name-input'] input").first(), "line-items-grid", ajaxServer)
        switchTabbableTab(repeatGridDialog, ajaxServer, "Repeated Content")

        // Select "Other" on Minimum & Maximum segmented controls to set integer min and XPath max
        repeatGridDialog.locator("[id*='min-repeat'] button, [id*='min-repeat'] label").filter(new Locator.FilterOptions().setHasText("Other")).first().click()
        ajaxServer.waitForAllEventsProcessed()
        fillInputAndBlur(repeatGridDialog.locator("[id*='min-input'] input").first(), "2", ajaxServer)

        repeatGridDialog.locator("[id*='max-repeat'] button, [id*='max-repeat'] label").filter(new Locator.FilterOptions().setHasText("Other")).first().click()
        ajaxServer.waitForAllEventsProcessed()
        fillInputAndBlur(repeatGridDialog.locator("[id*='max-input'] input").first(), "1 + 2", ajaxServer)

        fb.applyContainerSettings(repeatGridDialog)

        // 6. Open Edit Source (CodeMirror) and verify renamed section, bind, and repeated grid min/max attributes in XML
        val editSourceDialog = fb.openEditSourceDialog()
        val xmlSource        = fb.readEditSourceXml(editSourceDialog)
        assert(xmlSource.contains("""id="customer-section-section""""), s"Expected renamed section in XML source")
        assert(xmlSource.contains("""id="customer-name-bind""""), s"Expected renamed control bind in XML source")
        assert(xmlSource.contains("""id="line-items-grid-grid""""), s"Expected renamed repeated grid in XML source")
        assert(xmlSource.contains("""min="2""""), s"Expected `min=\"2\"` on repeated grid in XML source")
        assert(xmlSource.contains("""max="{1 + 2}""""), s"Expected AVT XPath `max=\"{1 + 2}\"` on repeated grid in XML source")
        fb.closeEditSourceCancel(editSourceDialog)
        assertNoXFormsErrorDialog(page)
      }
    }

    it("reorders sections via smooth multi-step DropIndicatorDnD pointer drags without live DOM shifting") {
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-authoring"),
        formNameOpt = Some("drop-indicator-dnd"),
        titleOpt    = Some("E2E DropIndicatorDnD")
      ) { window =>
        val fb         = FormBuilderPage(window)
        val page       = fb.page
        val ajaxServer = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Name first section `alpha-section` ("Alpha Section")
        fb.selectGridCell(0)
        val sec1Dlg = fb.openEnclosingSectionSettings()
        fillInputAndBlur(sec1Dlg.locator("[id*='control-name-input'] input").first(), "alpha-section", ajaxServer)
        switchTabbableTab(sec1Dlg, ajaxServer, "Label")
        fillInputAndBlur(sec1Dlg.locator(".tab-pane.active input[type='text']:visible").first(), "Alpha Section", ajaxServer)
        fb.applyContainerSettings(sec1Dlg)

        // Add second section `beta-section` ("Beta Section")
        fb.insertNewSection()
        val lastCellIdx = fb.canvasCells.count() - 1
        fb.selectGridCell(lastCellIdx)
        val sec2Dlg = fb.openEnclosingSectionSettings()
        fillInputAndBlur(sec2Dlg.locator("[id*='control-name-input'] input").first(), "beta-section", ajaxServer)
        switchTabbableTab(sec2Dlg, ajaxServer, "Label")
        fillInputAndBlur(sec2Dlg.locator(".tab-pane.active input[type='text']:visible").first(), "Beta Section", ajaxServer)
        fb.applyContainerSettings(sec2Dlg)

        assert(canvasSectionIds(page) == List("fb≡alpha-section-section", "fb≡beta-section-section"))

        val alphaSection = page.locator("[id='fb≡alpha-section-section']")
        val betaSection  = page.locator("[id='fb≡beta-section-section']")
        alphaSection.scrollIntoViewIfNeeded()
        alphaSection.hover()
        val alphaMoveHandle = waitForVisible(alphaSection.locator(".fb-section-move-handle").first())

        val handleBox = alphaMoveHandle.boundingBox()
        val betaBox   = betaSection.boundingBox()
        assert((handleBox ne null) && (betaBox ne null))

        val startX = handleBox.x + handleBox.width  / 2.0
        val startY = handleBox.y + handleBox.height / 2.0

        // Smooth multi-step pointer drag:
        // Step A: Move +15px vertically (past drag threshold, still at original no-op slot)
        page.mouse().move(startX, startY)
        page.mouse().down()
        try {
          page.mouse().move(startX, startY + 15.0, new Mouse.MoveOptions().setSteps(10))

          // Source section dims in place (`.fr-dnd-source`), pill ghost & dimmer no-op drop indicator line appear,
          // and DOM order does NOT shift live mid-drag!
          assert(hasClass(alphaSection, "fr-dnd-source"), "Expected dragged section to carry `.fr-dnd-source`")
          val ghost = waitForVisible(page.locator(".fr-dnd-ghost.fb-canvas-dnd"))
          assert(ghost.innerText().contains("Alpha Section"))

          val indicatorLine = waitForVisible(page.locator(".fr-dnd-drop-indicator-line.fb-canvas-dnd"))
          assert(hasClass(indicatorLine, "fr-dnd-drop-indicator-noop"), "Expected `.fr-dnd-drop-indicator-noop` at original slot")
          assert(canvasSectionIds(page) == List("fb≡alpha-section-section", "fb≡beta-section-section"))

          // Step B: Smoothly drag below `beta-section`'s bottom edge
          val dropY = betaBox.y + betaBox.height + 18.0
          page.mouse().move(startX, dropY, new Mouse.MoveOptions().setSteps(18))

          assert(! hasClass(indicatorLine, "fr-dnd-drop-indicator-noop"), "Expected active non-noop drop indicator below Beta Section")
          // DOM still has NOT shifted prior to pointer release
          assert(canvasSectionIds(page) == List("fb≡alpha-section-section", "fb≡beta-section-section"))
        } finally {
          page.mouse().up()
        }

        ajaxServer.waitForAllEventsProcessed()

        // After drop: drag artifacts are cleaned up and `beta-section` precedes `alpha-section`
        eventually(200.millis, 10.seconds) {
          assert(page.locator(".fr-dnd-ghost").count() == 0)
          assert(! page.locator(".fr-dnd-drop-indicator-line").isVisible)
          assert(! hasClass(page.locator("[id='fb≡alpha-section-section']"), "fr-dnd-source"))
          assert(canvasSectionIds(page) == List("fb≡beta-section-section", "fb≡alpha-section-section"))
        }
        assertNoXFormsErrorDialog(page)
      }
    }

    it("configures HTML labels/help (HugeRTE), custom warning constraints (#1829/#1830), Check Form XPath errors (#7871), appearances (#4607), control conversion (#2412), and Control Overview (#4573)") {
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-authoring"),
        formNameOpt = Some("control-settings-and-overview"),
        titleOpt    = Some("E2E Control Settings & Overview")
      ) { window =>
        val fb         = FormBuilderPage(window)
        val page       = fb.page
        val ajaxServer = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Default blank grid starts with 2 cells (6 + 6): insert two Text Fields (`amount` in cell 0, `notes` in cell 1)
        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        fb.selectGridCell(1)
        fb.insertControlByTitle("Text Field")

        // 1. Configure cell 0 (`amount`): HTML label via HugeRTE, Required=Yes, custom warning constraint (#1829/#1830),
        //    and an intentionally broken Calculated Value XPath (`1 + (`) for Check Form (#7871).
        val csAmount = fb.openControlSettings(0)
        fillInputAndBlur(csAmount.locator("[id*='control-name-input'] input").first(), "amount", ajaxServer)

        // Switch to Label / Hint / Help tab and enable HTML label via HugeRTE
        switchTabbableTab(csAmount, ajaxServer, "Label")
        val labelHtmlCheckbox = csAmount.locator(".fb-label-hint-help-tab .fb-lhh-use-html input[type='checkbox']").first()
        labelHtmlCheckbox.check()
        ajaxServer.waitForAllEventsProcessed()
        fb.setTinyMceHtml(csAmount.locator(".fb-label-hint-help-tab"), "<p><strong>Budget Amount</strong></p>")

        // Switch to Validations and Alerts tab: set Required = Yes and populate the formula constraint row
        switchTabbableTab(csAmount, ajaxServer, "Validations and Alerts")
        val requiredYes = csAmount.locator(".fb-validations-tab [id*='validations-grid'] tr")
          .filter(new Locator.FilterOptions().setHasText("Required"))
          .first()
          .locator("button:has-text('Yes'), label:has-text('Yes'), input[value='true']")
          .first()
        requiredYes.click()
        ajaxServer.waitForAllEventsProcessed()

        // Control Settings pre-populates an empty formula row at the end of `validations-grid`
        val customRow       = csAmount.locator("[id*='validations-grid'] tbody tr").last()
        val formulaTextarea = waitForVisible(customRow.locator("textarea:visible").first())
        fillInputAndBlur(formulaTextarea, "string-length(.) le 10", ajaxServer)

        val levelSelect = customRow.locator("[id*='fb-validation-level-control'] select").first()
        levelSelect.focus()
        levelSelect.selectOption(new SelectOption().setLabel("Warning"))
        levelSelect.blur()
        ajaxServer.waitForAllEventsProcessed()

        val warningAlertInput = customRow.locator(".fb-control-settings-alert-block input[type='text']:visible").first()
        fillInputAndBlur(warningAlertInput, "Recommended max 10 characters", ajaxServer)

        // Switch to Formulas tab: syntax-invalid XPath `1 + (` blocks Apply inline in Control Settings,
        // while referencing `$control-2` and then deleting `control-2` is caught by Check Form (#7871)
        switchTabbableTab(csAmount, ajaxServer, "Formulas")
        val calcTextarea = csAmount.locator("[id*='fb-calculate-control'] textarea").first()
        fillInputAndBlur(calcTextarea, "1 + (", ajaxServer)
        csAmount.locator("[id$='save-button'] button").first().click()
        ajaxServer.waitForAllEventsProcessed()
        assert(csAmount.isVisible, "Expected syntax-invalid XPath `1 + (` to block closing Control Settings")

        fillInputAndBlur(calcTextarea, "$control-2", ajaxServer)
        fb.applyControlSettings(csAmount)

        // Verify HTML `<strong>Budget Amount</strong>` rendered on the Form Builder canvas
        assert(page.locator("[id$='amount-control'] label strong").first().innerText().contains("Budget Amount"))

        // 2. Delete `control-2` in cell 1 -> Check Form (#7871) flags the dangling `$control-2` variable on `amount`
        fb.canvasCells.nth(1).hover()
        waitForVisible(page.locator(".fb-control-editor-right .fb-control-delete").first()).click()
        ajaxServer.waitForAllEventsProcessed()

        val checkDialog1 = fb.openCheckFormDialog()
        val errorGroup   = waitForVisible(checkDialog1.locator(".fb-validation-group-error"))
        assert(errorGroup.innerText().contains("amount"))
        assert(errorGroup.innerText().contains("control-2"))
        fb.closeCheckFormDialog(checkDialog1)

        // Undo deletion of `control-2` -> Check Form reports zero issues
        // NOTE: Switch cell selection so `fr-form-model` recalculates `$dialog-opened` after `#fb-check-form-dialog` closes.
        fb.selectGridCell(0)
        fb.clickUndo()
        waitForVisible(page.locator("[id$='control-2-control']"))

        val checkDialog2 = fb.openCheckFormDialog()
        assert(waitForVisible(checkDialog2.locator(".fb-validation-success")).innerText().contains("No issues were found"))
        fb.closeCheckFormDialog(checkDialog2)

        // 3. Configure cell 1 (`control-2` with label "Internal Notes"):
        //    Test Appearance toggle ("Character Counter", #4607) and Change Control Type ("Plain Text Area", #2412)
        val csNotes = fb.openControlSettings(1)
        switchTabbableTab(csNotes, ajaxServer, "Label")
        fillInputAndBlur(csNotes.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), "Internal Notes", ajaxServer)
        switchTabbableTab(csNotes, ajaxServer, "Basic Settings")

        // Toggle Character Counter appearance (#4607)
        val charCounterAppearance = csNotes.locator(".fb-base-tab-right label")
          .filter(new Locator.FilterOptions().setHasText("Character Counter"))
          .first()
        if (charCounterAppearance.isVisible) {
          charCounterAppearance.click()
          ajaxServer.waitForAllEventsProcessed()
        }

        // Convert Text Field -> Plain Text Area via `#fb-control-conversion-compatible` searchable picker (#2412)
        val conversionTrigger = SelectPickerSupport.singleTrigger(page, "fb-control-conversion-compatible")
        val popover           = SelectPickerSupport.openSinglePopover(page, conversionTrigger)
        SelectPickerSupport.popoverItemWithText(popover, "Plain Text Area").click()
        ajaxServer.waitForAllEventsProcessed()

        fb.applyControlSettings(csNotes)

        // Verify cell 1 control converted from `<input type="text">` to `<textarea>`
        eventually(200.millis, 5.seconds) {
          assert(fb.canvasCells.nth(1).locator("textarea").count() >= 1)
        }

        // 4. Control Overview dialog (#4573): PE opens `dialog.fb-dialog-controls`, CE opens `#fb-pe-dialog`
        if (Version.isPE) {
          val overviewDialog = fb.openControlOverviewDialog()

          // Filter to `Unnamed` (`control-2` has label "Internal Notes" and default name `control-2`)
          overviewDialog.locator(".fb-controls-filter-group button:visible, .fb-controls-filter-group label.radio:visible")
            .filter(new Locator.FilterOptions().setHasText("Unnamed"))
            .first()
            .click()
          ajaxServer.waitForAllEventsProcessed()

          // Click `Suggest Names` (`#fb-controls-suggest-all-trigger`) -> renames `control-2` -> `internal-notes`
          val suggestBtn = waitForVisible(overviewDialog.locator("[id*='fb-controls-suggest-all-trigger'] button"))
          suggestBtn.click()
          ajaxServer.waitForAllEventsProcessed()

          // Toggle PDF and Excel mapping columns
          overviewDialog.locator("[id*='fb-controls-toggle-pdf-col'] button").first().click()
          ajaxServer.waitForAllEventsProcessed()
          assert(overviewDialog.locator("th.fb-col-pdf").isVisible)

          overviewDialog.locator("[id*='save-trigger'] button, .fr-dialog-buttons button:has-text('Apply')").first().click()
          ajaxServer.waitForAllEventsProcessed()
          waitForHidden(overviewDialog)

          waitForVisible(page.locator("[id$='internal-notes-control']"))
        } else {
          page.locator("#open-controls-trigger button").first().click()
          ajaxServer.waitForAllEventsProcessed()
          val peDialog = waitForVisible(page.locator("dialog[id*='fb-pe-dialog'][open]"))
          peDialog.locator(".fr-dialog-buttons button").first().click()
          ajaxServer.waitForAllEventsProcessed()
        }

        assertNoXFormsErrorDialog(page)
      }
    }
  }

  private object Private {

    def fillInputAndBlur(input: Locator, value: String, ajaxServer: org.orbeon.fr.AjaxServer): Unit = {
      input.fill(value)
      input.blur()
      ajaxServer.waitForAllEventsProcessed()
    }

    def buttonTooltipOrTitle(locator: Locator): String =
      Option(locator.getAttribute("title")).flatMap(_.trimAllToOpt)
        .orElse(Option(locator.getAttribute("data-orbeon-bs-original-title")).flatMap(_.trimAllToOpt))
        .orElse(Option(locator.getAttribute("aria-label")).flatMap(_.trimAllToOpt))
        .getOrElse("")

    def canvasSectionIds(page: Page): List[String] =
      page.locator(".fb-body .xbl-fr-section")
        .evaluateAll("els => els.map(e => e.id)")
        .asInstanceOf[java.util.List[String]]
        .asScala
        .toList
  }
}
