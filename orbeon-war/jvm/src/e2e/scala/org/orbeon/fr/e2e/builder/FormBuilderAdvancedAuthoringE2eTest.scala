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

import com.icegreen.greenmail.util.{GreenMail, ServerSetup}
import com.microsoft.playwright.options.{FilePayload, SelectOption}
import com.microsoft.playwright.{Locator, Mouse, Page}
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.{Multipart, Part}
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.text.PDFTextStripper
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, switchTabbableTab, waitForHidden, waitForVisible}
import org.orbeon.fr.*
import org.orbeon.fr.e2e.{E2eEnvironment, E2eFunSpec}
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.nio.charset.StandardCharsets
import javax.imageio.ImageIO
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


/**
  * Phase 5 (A.6) — Advanced Form Builder authoring & runtime workflows:
  *   1. Repeated Sections (`min = 1`, XPath `max = "1 + 2"`) & Section Templates containing a repeated section with a nested repeated grid
  *   2. Smooth multi-step pointer control drag-and-drop move & `Shift`+drag copy across grids (`ControlDnD.scala`, `.fb-control-handle`)
  *   3. Legacy `field-width` (`#4213` -> `#6706` `fr:c/@horizontal-align`) & `xf:input` (`xs:date`) -> `fr:date` Edit Source migrations
  *   4. Hidden Field (`fr:hidden`), Static Image (`fr:image`), and pre-attached `fr:image-attachment` across `v1`/`v2`, PDF, and Email
  *   5. Form Builder Summary (`/fr/orbeon/builder/summary`) duplicate + `en`/`fr` UI language switch & non-versioned publish (`#3071`)
  *   6. Per-control Maximum Attachment Size & wildcard Supported File Types authored in Control Settings
  *   7. Live XForms state cache eviction via `/fr/console` (`#1894`) mid-authoring without error dialogs
  *   8. Non-relevant multi-cell grid row `0px` collapse (`#3650`) & 120-character unbroken word wrapping in `/view` and PDF
  */
class FormBuilderAdvancedAuthoringE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Builder advanced authoring, migrations, media publishing, and runtime layout edge cases") {

    it("authors repeated sections (`min = 1`, XPath `max = 1 + 2`) and embeds a Section Template with a repeated section and nested repeated grid") {
      // 1. Publish library `e2e-nested-lib/library` with a repeated section (`work-history`) containing a standard grid
      //    (`employer-name`) and a nested repeated grid (`projects-grid` -> `project-title`)
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-nested-lib"),
        formNameOpt = Some("library"),
        titleOpt    = Some("Nested Repeat Section Library")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(0)
        val libSecDlg = fb.openEnclosingSectionSettings()
        fillAndBlur(libSecDlg.locator("[id*='control-name-input'] input").first(), "work-history", ajax)
        switchTabbableTab(libSecDlg, ajax, "Label")
        fillAndBlur(libSecDlg.locator(".tab-pane.active input[type='text']:visible").first(), "Work History", ajax)
        fb.applyContainerSettings(libSecDlg)

        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 0, name = "employer-name", label = "Employer Name")

        fb.insertNewRepeatedGrid()
        val repeatCellIdx = fb.canvasCells.count() - 2
        fb.selectGridCell(repeatCellIdx)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = repeatCellIdx, name = "project-title", label = "Project Title")

        fb.saveFormDefinition()
        publishCurrentForm(fb)
      }

      // 2. Author consumer form `e2e-nested-lib/candidate-profile`:
      //    - Configure Section 1 as repeated `certifications` (`min = 1`, `max = "1 + 2"`) with `cert-name`
      //    - Embed Section Template `Work History`
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-nested-lib"),
        formNameOpt = Some("candidate-profile"),
        titleOpt    = Some("Candidate Profile")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(0)
        configureEnclosingSectionAsRepeat(
          fb      = fb,
          name    = "certifications",
          label   = "Certifications",
          maxExpr = Some("1 + 2")
        )

        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 0, name = "cert-name", label = "Certification Name")

        fb.switchToolboxTab("Controls")
        val templateBtn = waitForVisible(
          page.locator("#fb-toolbox-tabs .fb-insert-template button")
            .filter(new Locator.FilterOptions().setHasText("Work History"))
            .first()
        )
        templateBtn.click()
        ajax.waitForAllEventsProcessed()

        eventually(200.millis, 10.seconds) {
          assert(page.locator(".fb-body").innerText().contains("Employer Name"))
          assert(page.locator(".fb-body").innerText().contains("Project Title"))
        }

        // Enable Repeated Content on the embedded `Work History` Section Template section (`work-history-repeat`).
        // Move the pointer smoothly onto `[id='fb≡work-history-section'] .fr-section-title` so `SectionGridEditor`
        // positions `.fb-section-grid-editor` on `Work History` even when `<input class="fb-edit-section-label">` overlays the title.
        val workTitle = waitForVisible(page.locator("[id='fb≡work-history-section'] .fr-section-title").first())
        workTitle.scrollIntoViewIfNeeded()
        val titleBox  = workTitle.boundingBox()
        assert(titleBox ne null, "Expected bounding box on `fb≡work-history-section .fr-section-title`")
        page.mouse().move(titleBox.x + 24.0, titleBox.y + titleBox.height / 2.0, new Mouse.MoveOptions().setSteps(5))
        waitForVisible(page.locator(".fb-section-grid-editor .fb-container-edit-details").first()).click()
        ajax.waitForAllEventsProcessed()
        val tplSecDlg = waitForVisible(page.locator("dialog[id*='dialog-container-settings'][open]"))
        switchTabbableTab(tplSecDlg, ajax, "Basic Settings")
        fillAndBlur(tplSecDlg.locator("[id*='control-name-input'] input").first(), "work-history-repeat", ajax)
        switchTabbableTab(tplSecDlg, ajax, "Repeated Content")
        val tplRepeatChk = tplSecDlg.locator("[id*='repeat-tab-grid-1'] input[type='checkbox']").first()
        if (! tplRepeatChk.isChecked) {
          tplRepeatChk.check()
          ajax.waitForAllEventsProcessed()
        }
        fb.applyContainerSettings(tplSecDlg)

        fb.saveFormDefinition()
        publishCurrentForm(fb)
      }

      // 3. Exercise repeated section `min = 1` / `max = 3` (`1 + 2`), iteration reorder/remove, and nested Section Template repeats
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "fr-repeated-sections-nested-template"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-nested-lib/candidate-profile/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        val certSection = page.locator("[id*='certifications-section']").first()
        val certInputs  = certSection.locator("[id*='cert-name-control'] input[type='text']:visible")
        assert(certInputs.count() == 1, "Expected 1 initial iteration on `certifications`")

        // At `min = 1` (count = 1), `Remove` in the section iteration dropdown menu is disabled/hidden
        certSection.locator(".fr-repeater-dropdown-button:visible").first().click()
        val minMenu = waitForVisible(page.locator(".fr-repeater-dropdown-menu:visible, .dropdown-menu:visible").last())
        assert(
          minMenu.locator("li:not(.disabled) a:has-text('Remove'), li:not(.disabled) button:has-text('Remove')").count() == 0,
          "Expected `Remove` menu action to be disabled when repeated section is at `min = 1`"
        )
        page.keyboard().press("Escape")

        fillAndBlur(certInputs.nth(0), "Cert Alpha", xf.ajaxServer)

        val certAddBtn = certSection.locator(".fr-repeater-top-buttons .fr-repeater-add button").first()
        certAddBtn.click()
        xf.ajaxServer.waitForAllEventsProcessed()
        assert(certInputs.count() == 2)
        fillAndBlur(certInputs.nth(1), "Cert Beta", xf.ajaxServer)

        certAddBtn.click()
        xf.ajaxServer.waitForAllEventsProcessed()
        assert(certInputs.count() == 3)
        fillAndBlur(certInputs.nth(2), "Cert Gamma", xf.ajaxServer)

        // At `count = 3` (`max = 1 + 2`), `.fr-repeater-add` becomes non-relevant/disabled
        eventually(200.millis, 5.seconds) {
          val addBtns = certSection.locator(".fr-repeater-top-buttons .fr-repeater-add:not(.xforms-disabled) button:visible")
          assert(addBtns.count() == 0 || addBtns.first().isDisabled(), "Expected Add Another button to disable at XPath `max = 1 + 2` (3)")
        }

        // Move iteration 3 (`Cert Gamma`) up via `.fr-repeater-dropdown-button` -> order becomes Alpha, Gamma, Beta
        certSection.locator(".fr-repeater-dropdown-button:visible").nth(2).click()
        val repeatMenu = waitForVisible(page.locator(".fr-repeater-dropdown-menu:visible, .dropdown-menu:visible").last())
        repeatMenu.locator("a:has-text('Move Up'), button:has-text('Move Up')").first().click()
        xf.ajaxServer.waitForAllEventsProcessed()

        eventually(200.millis, 5.seconds) {
          val values = (0 until 3).map(i => certInputs.nth(i).inputValue()).toList
          assert(values == List("Cert Alpha", "Cert Gamma", "Cert Beta"), s"Unexpected reordered section values: $values")
        }

        // Remove last iteration (`Cert Beta`) via `.fr-repeater-dropdown-button` -> `Remove` -> count drops to 2 and Add Another re-enables
        certSection.locator(".fr-repeater-dropdown-button:visible").nth(2).click()
        val removeMenu = waitForVisible(page.locator(".fr-repeater-dropdown-menu:visible, .dropdown-menu:visible").last())
        removeMenu.locator("a:has-text('Remove'), button:has-text('Remove')").first().click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(certInputs.count() == 2)
        }
        assert(certSection.locator(".fr-repeater-top-buttons .fr-repeater-add:not(.xforms-disabled) button:visible").count() == 1)

        // Exercise nested Section Template (`Work History` outer repeated section + inner `Project Title` repeated grid)
        fillAndBlur(page.locator("[id*='employer-name-control'] input[type='text']:visible").nth(0), "Acme Robotics", xf.ajaxServer)
        fillAndBlur(page.locator("[id*='project-title-control'] input[type='text']:visible").nth(0), "Atlas v1", xf.ajaxServer)

        // Add inner project row inside Employer 1
        page.locator(".xbl-fr-grid [id*='fr-grid-add'] button, .xbl-fr-grid .fr-grid-add button").first().click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(page.locator("[id*='project-title-control'] input[type='text']:visible").count() == 2)
        }
        fillAndBlur(page.locator("[id*='project-title-control'] input[type='text']:visible").nth(1), "Atlas v2", xf.ajaxServer)

        // Add second outer `Work History` section iteration wrapping the embedded Section Template
        val workSectionAddBtn = page.locator("[id*='work-history-repeat'] .fr-repeater-top-buttons .fr-repeater-add button:visible").first()
        workSectionAddBtn.click()
        xf.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(page.locator("[id*='employer-name-control'] input[type='text']:visible").count() == 2)
        }
        fillAndBlur(page.locator("[id*='employer-name-control'] input[type='text']:visible").nth(1), "Orbital Labs", xf.ajaxServer)
        fillAndBlur(page.locator("[id*='project-title-control'] input[type='text']:visible").nth(2), "Helios", xf.ajaxServer)

        frPage.clickProcessButtonByClass("fr-save-final-button")
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-nested-lib/candidate-profile/edit/")
        assertNoXFormsErrorDialog(page)
      }
    }

    it("moves and Shift+drag copies controls across grids via smooth multi-step pointer drags (.fb-control-handle)") {
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-adv"),
        formNameOpt = Some("control-dnd"),
        titleOpt    = Some("Pointer Control Drag and Copy")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Grid 1 has cells 0 and 1. Insert `badge-code` in cell 0 with label & hint, then insert Grid 2 (cells 2 and 3).
        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        val cs = fb.openControlSettings(0)
        fillAndBlur(cs.locator("[id*='control-name-input'] input").first(), "badge-code", ajax)
        switchTabbableTab(cs, ajax, "Label")
        val lhhInputs = cs.locator(".fb-label-hint-help-tab input[type='text']:not([readonly]):visible")
        fillAndBlur(lhhInputs.nth(0), "Badge Code", ajax)
        fillAndBlur(lhhInputs.nth(1), "Employee badge ID", ajax)
        fb.applyControlSettings(cs)

        fb.insertNewGrid()
        assert(fb.canvasCells.count() == 4, s"Expected 4 grid cells across 2 grids, got ${fb.canvasCells.count()}")

        // 1. Plain smooth pointer drag from cell 0 `.fb-control-handle` -> empty cell 2 (moves `badge-code` across grids)
        dragControlBetweenCells(fb, sourceCellIdx = 0, targetCellIdx = 2, holdShift = false)

        eventually(200.millis, 10.seconds) {
          assert(fb.canvasCells.nth(0).locator("[id$='badge-code-control']").count() == 0, "Expected cell 0 to be empty after move")
          assert(fb.canvasCells.nth(2).locator("[id$='badge-code-control']").count() == 1, "Expected `badge-code` in cell 2 after move")
        }
        assert(fb.canvasCells.nth(2).innerText().contains("Badge Code"))
        assert(fb.canvasCells.nth(2).innerText().contains("Employee badge ID"))

        // 2. `Shift` + smooth pointer drag from cell 2 `.fb-control-handle` -> empty cell 3 (copies control with deduplicated name)
        dragControlBetweenCells(fb, sourceCellIdx = 2, targetCellIdx = 3, holdShift = true)

        eventually(200.millis, 10.seconds) {
          assert(fb.canvasCells.nth(2).locator("[id$='badge-code-control']").count() == 1, "Expected original `badge-code` to stay in cell 2")
          assert(fb.canvasCells.nth(3).locator(".xforms-input").count() == 1, "Expected copied control in cell 3")
        }
        assert(fb.canvasCells.nth(3).innerText().contains("Badge Code"))
        assert(fb.canvasCells.nth(3).innerText().contains("Employee badge ID"))

        val checkDlg = fb.openCheckFormDialog()
        assert(waitForVisible(checkDlg.locator(".fb-validation-success")).innerText().contains("No issues were found"))
        fb.closeCheckFormDialog(checkDlg)
        assertNoXFormsErrorDialog(page)
      }
    }

    it("migrates legacy `field-width` (#4213 -> #6706 `horizontal-align`) and `xf:input` (`xs:date`) -> `fr:date` via Edit Source") {
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-adv"),
        formNameOpt = Some("source-migrations"),
        titleOpt    = Some("Source Migrations & Alignment")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Author 3 controls: `dept-choice` (Dropdown), `amount-due` (Currency), and `start-date` (Text Field)
        fb.selectGridCell(0)
        fb.insertControlByTitle("Dropdown")
        fb.dismissItemsetsDialogIfOpen()
        renameControlAndLabel(fb, cellIdx = 0, name = "dept-choice", label = "Department")

        fb.selectGridCell(1)
        fb.insertControlByTitle("Currency")
        renameControlAndLabel(fb, cellIdx = 1, name = "amount-due", label = "Amount Due")

        fb.insertNewGrid()
        fb.selectGridCell(2)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 2, name = "start-date", label = "Start Date")

        // Inject legacy `created-with-version="2017.2"`, `<xbl><fr:dropdown-select1 field-width="natural"/></xbl>`,
        // per-control `field-width="natural"` on `fr:currency`, and `type="xs:date"` on `<xf:bind id="start-date-bind">`
        val srcDlg1  = fb.openEditSourceDialog()
        val origXml  = fb.readEditSourceXml(srcDlg1)
        val patched1 = origXml
          .replaceAll("""<created-with-version>[^<]*</created-with-version>""", "<created-with-version>2017.2</created-with-version>")
          .replace("</metadata>", "<xbl><fr:dropdown-select1 field-width=\"natural\"/></xbl></metadata>")
          .replaceAll("""(<fr:c\b[^>]*?)\s+horizontal-align="[^"]*"([^>]*>)""", "$1$2")
          .replace("""<fr:currency id="amount-due-control"""", """<fr:currency id="amount-due-control" field-width="natural"""")
          .replaceAll("""(<xf:bind\b[^>]*\bid="start-date-bind")""", """$1 type="xs:date"""")

        assert(patched1.contains("""field-width="natural""""), "Expected patched source XML to contain legacy `field-width`")
        assert(patched1.contains("""type="xs:date""""), "Expected patched source XML to set `type=\"xs:date\"` on `start-date-bind`")
        assert(patched1.contains("""<xf:input id="start-date-control""""), "Expected `start-date-control` to start as `<xf:input>`")
        fb.writeEditSourceXmlAndApply(srcDlg1, patched1)

        // Verify `fr:date` component now renders on the canvas for `start-date-control`
        waitForVisible(page.locator("[id$='start-date-control'].xbl-fr-date"))

        // Re-open Edit Source and verify `annotate-migrate.xsl` migrated:
        //   - `<metadata><xbl><fr:dropdown-select1 field-width="natural"/></xbl>` & `fr:currency/@field-width="natural"`
        //     -> `fr:c/@horizontal-align="left"` (#6706), stripping `@field-width` and `<xbl>`
        //   - `<xf:input id="start-date-control" ...>` -> `<fr:date id="start-date-control" ...>`
        val srcDlg2     = fb.openEditSourceDialog()
        val migratedXml = fb.readEditSourceXml(srcDlg2)
        fb.closeEditSourceCancel(srcDlg2)

        assert(! migratedXml.contains("field-width="), s"Expected `@field-width` attributes to be stripped on migration (#6706)")
        assert(migratedXml.contains("""<fr:date id="start-date-control""""), s"Expected `<xf:input>` with `xs:date` bind to migrate to `<fr:date>`")
        val leftAlignedCount = """horizontal-align="left"""".r.findAllIn(migratedXml).size
        assert(leftAlignedCount >= 2, s"Expected >= 2 `horizontal-align=\"left\"` cells after `field-width=\"natural\"` migration, got $leftAlignedCount")

        // Open Control Settings on `amount-due` (cell 1), switch Horizontal Alignment from `Left` -> `Full`, and verify
        val csAmount = fb.openControlSettings(1)
        val hAlign   = waitForVisible(csAmount.locator("[id*='fb-horizontal-align-control']").first())
        hAlign.locator("button:has-text('Full'), label:has-text('Full')").first().click()
        ajax.waitForAllEventsProcessed()
        fb.applyControlSettings(csAmount)

        val srcDlg3  = fb.openEditSourceDialog()
        val afterXml = fb.readEditSourceXml(srcDlg3)
        fb.closeEditSourceCancel(srcDlg3)
        assert(
          """horizontal-align="left"""".r.findAllIn(afterXml).size == leftAlignedCount - 1,
          "Expected switching `amount-due` Horizontal Alignment to `Full` to clear `horizontal-align=\"left\"` on its cell"
        )
        assertNoXFormsErrorDialog(page)
      }
    }

    it("publishes Hidden Field (`fr:hidden`), Static Image (`fr:image`), and pre-attached `fr:image-attachment` across v1 & v2, PDF, and Email") {
      val staticLogoBytes   = createColoredPngBytes(width = 48, height = 24, color = new Color(35, 85, 195))
      val preloadedImgBytes = createColoredPngBytes(width = 40, height = 40, color = new Color(215, 95, 35))

      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-images"),
        formNameOpt = Some("media-and-hidden"),
        titleOpt    = Some("Hidden & Media Controls Form")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Cell 0: Hidden Field (`fr:hidden`) with default `'SECRET-42'` — visible at design time (`fa-eye-slash`)
        fb.selectGridCell(0)
        fb.insertControlByTitle("Hidden Field")
        waitForVisible(fb.canvasCells.nth(0).locator(".xbl-fr-hidden .fa-eye-slash").first())
        val csHidden = fb.openControlSettings(0)
        fillAndBlur(csHidden.locator("[id*='control-name-input'] input").first(), "secret-token", ajax)
        switchTabbableTab(csHidden, ajax, "Formulas")
        fillAndBlur(csHidden.locator("[id*='fb-default-control'] textarea:visible").first(), "'SECRET-42'", ajax)
        fb.applyControlSettings(csHidden)

        // Cell 1: Static Image (`fr:image`) — upload `static-logo.png` inside Form Builder
        fb.selectGridCell(1)
        fb.insertControlByTitle("Static Image")
        val staticUploadInput = fb.canvasCells.nth(1).locator("input.xforms-upload-select[type='file']").first()
        staticUploadInput.setInputFiles(new FilePayload("static-logo.png", "image/png", staticLogoBytes))
        ajax.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          val imgLoaded = fb.canvasCells.nth(1).locator(".xbl-fr-image img").first()
            .evaluate("el => el.complete && el.naturalWidth > 0").asInstanceOf[Boolean]
          assert(imgLoaded, "Expected `Static Image` preview to render on Form Builder canvas")
        }
        renameControlAndLabel(fb, cellIdx = 1, name = "company-logo", label = "Company Logo")

        // New grid Cell 2: Single Image Attachment (`fr:image-attachment`) — pre-attach `default-photo.png` in Form Builder
        fb.insertNewGrid()
        fb.selectGridCell(2)
        fb.insertControlByTitle("Single Image Attachment")
        val attachUploadInput = fb.canvasCells.nth(2).locator("input.xforms-upload-select[type='file']").first()
        attachUploadInput.setInputFiles(new FilePayload("default-photo.png", "image/png", preloadedImgBytes))
        ajax.waitForAllEventsProcessed()
        eventually(200.millis, 10.seconds) {
          val imgLoaded = fb.canvasCells.nth(2).locator(".fr-image-attachment-single-preview img").first()
            .evaluate("el => el.complete && el.naturalWidth > 0").asInstanceOf[Boolean]
          assert(imgLoaded, "Expected pre-attached `Single Image Attachment` preview to render on Form Builder canvas")
        }
        renameControlAndLabel(fb, cellIdx = 2, name = "preloaded-photo", label = "Preloaded Photo")

        // Publish Version 1
        fb.saveFormDefinition()
        publishCurrentForm(fb)

        // Add a v2 field in Cell 3 and publish as new Version 2 (`create a new form definition with version number 2`) to verify media carry-over
        fb.selectGridCell(3)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 3, name = "v2-caption", label = "V2 Caption")
        fb.saveFormDefinition()
        val v2Msg = publishCurrentForm(fb, versionLabelSubstringOpt = Some("create a new form definition"))
        assert(v2Msg.contains("version 2"), s"Expected Publish dialog to report `version 2`, got: $v2Msg")
      }

      withGreenMailServer(E2eEnvironment.E2eSmtpPort) { greenMail =>
        // Verify `?form-version=1` still loads both images cleanly
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "fr-media-hidden-v1"
        ) { pageV1 =>
          val (res1, _) = navigateToXFormsPage(pageV1, "/fr/e2e-fb-images/media-and-hidden/new?form-version=1")
          assert(res1.status() == 200)
          eventually(200.millis, 10.seconds) {
            assert(imageLoaded(pageV1.locator("[id*='company-logo-control'] img").first()))
            assert(imageLoaded(pageV1.locator("[id*='preloaded-photo-control'] .fr-image-attachment-single-preview img").first()))
          }
        }

        // Verify latest (`v2`) `/new`: `fr:hidden` invisible to end user, both images decoded, PDF embeds XObject images,
        // and Email attaches `default-photo.png` (`fr:image-attachment`) while NOT attaching `static-logo.png` (`fr:image`)!
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "fr-media-hidden-v2-pdf-email"
        ) { page =>
          val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-fb-images/media-and-hidden/new")
          assert(res.status() == 200)
          val frPage = FormRunnerPage(FormRunnerWindow(page))
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          // `fr:hidden` must not be visible on Form Runner `/new`
          val hiddenIconCount = page.locator("[id*='secret-token-control'] .fa-eye-slash:visible").count()
          assert(hiddenIconCount == 0, "Expected `fr:hidden` design-time icon to be stripped at runtime")
          val hiddenHeight = page.locator("[id*='secret-token-control']").first()
            .evaluate("el => el.getBoundingClientRect().height").asInstanceOf[Number].doubleValue()
          assert(hiddenHeight <= 1.0, s"Expected `fr:hidden` control to take 0px visible height on `/new`, got $hiddenHeight")

          eventually(200.millis, 10.seconds) {
            assert(imageLoaded(page.locator("[id*='company-logo-control'] img").first()), "Expected `fr:image` to load in v2")
            assert(imageLoaded(page.locator("[id*='preloaded-photo-control'] .fr-image-attachment-single-preview img").first()), "Expected `fr:image-attachment` to load in v2")
          }

          frPage.fillInput("v2-caption", "Media Verification V2")

          // Capture PDF and assert embedded `PDImageXObject` count >= 2
          val (_, pdfBytes) = PlaywrightLocatorSupport.capturePdfResponse(page) {
            frPage.clickProcessButtonByClass("fr-pdf-button")
          }
          assert(PlaywrightLocatorSupport.isPdfBytes(pdfBytes))
          assert(countPdfImages(pdfBytes) >= 2, s"Expected >= 2 embedded images in PDF, got ${countPdfImages(pdfBytes)}")

          // Send Email -> verify `default-photo.png` is attached and `static-logo.png` is NOT attached as a file
          frPage.clickProcessButtonByClass("fr-email-button")
          assert(greenMail.waitForIncomingEmail(20000L, 1), "Timed out waiting for GreenMail email")
          val msg   = greenMail.getReceivedMessages.head
          val parts = collectMimeParts(msg)
          val attachedFilenames = parts.flatMap(_.filenameOpt)
          assert(
            attachedFilenames.contains("default-photo.png"),
            s"Expected `default-photo.png` (`fr:image-attachment`) in email attachments, got $attachedFilenames"
          )
          assert(
            ! attachedFilenames.contains("static-logo.png"),
            s"Expected static `fr:image` (`static-logo.png`) NOT to be attached to email, got $attachedFilenames"
          )

          // Save and confirm `secret-token` (`SECRET-42`) is persisted in the saved XML document
          frPage.clickProcessButtonByClass("fr-save-final-button")
          PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-fb-images/media-and-hidden/edit/")
          val docId = page.url().split("/edit/")(1).takeWhile(c => c != '?' && c != '#')
          val (xmlStatus, _, savedXmlBytes) = RestSeedSupport.getBytes(
            serverUrl      = resolvedOrbeonServerUrl,
            pathAndQuery   = s"/fr/service/persistence/crud/e2e-fb-images/media-and-hidden/data/$docId/data.xml",
            credentialsOpt = Some(TestCredentials.Admin)
          )
          val savedXml = new String(savedXmlBytes, StandardCharsets.UTF_8)
          assert(xmlStatus == 200)
          assert(savedXml.contains("<secret-token>SECRET-42</secret-token>"), s"Expected `fr:hidden` value in XML: $savedXml")
          val _ = xf
          assertNoXFormsErrorDialog(page)
        }
      }
    }

    it("duplicates a bilingual form on `/fr/orbeon/builder/summary` with `en` <-> `fr` UI switching and publishes to an unversioned provider (#3071)") {
      // Part A: Author a bilingual (`en` + `fr`) form and exercise `/fr/orbeon/builder/summary` search, duplicate, and language switch
      val uniqueSlug = s"expense-card-${System.currentTimeMillis() % 100000}"
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-summary"),
        formNameOpt = Some(uniqueSlug),
        titleOpt    = Some(s"Travel Claim $uniqueSlug")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 0, name = "trip-city", label = "Destination City")

        if (Version.isPE) {
          addFormLanguage(page, ajax, "Français")
          val fsFr = fb.openFormSettingsDialog()
          fillAndBlur(fsFr.locator("[id*='fb-title-input'] input").first(), s"Note de frais $uniqueSlug", ajax)
          fsFr.locator("[id*='fb-continue-button'] button, .fr-dialog-buttons button:has-text('Apply')").first().click()
          ajax.waitForAllEventsProcessed()
          waitForHidden(fsFr)
        }

        fb.saveFormDefinition()
      }

      withBrowserPage(
        credentialsOpt = Some(E2eEnvironment.freshFormBuilderAdminCredentials()),
        viewportOpt    = Some((1440, 900)),
        label          = "fb-summary-duplicate-and-lang"
      ) { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/orbeon/builder/summary?fr-language=en")
        assert(res.status() == 200)
        val summary = SummaryPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        summary.searchFreeText(uniqueSlug)
        eventually(200.millis, 10.seconds) {
          assert(summary.rows.count() == 1, s"Expected 1 Form Builder summary row for `$uniqueSlug`, got ${summary.rows.count()}")
          assert(summary.rows.first().innerText().contains(s"Travel Claim $uniqueSlug"))
        }

        // Select row and click Duplicate -> row count increments from 1 to 2
        summary.selectRowContaining(uniqueSlug)
        page.locator(".fr-buttons .fr-duplicate-button button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 15.seconds) {
          assert(summary.rows.count() == 2, s"Expected 2 Form Builder summary rows after Duplicate, got ${summary.rows.count()}")
        }

        if (Version.isPE) {
          val (resFr, _) = navigateToXFormsPage(page, "/fr/orbeon/builder/summary?fr-language=fr")
          assert(resFr.status() == 200)
          val summaryFr = SummaryPage(FormRunnerWindow(page))
          summaryFr.searchFreeText(uniqueSlug)
          eventually(200.millis, 10.seconds) {
            assert(summaryFr.rows.count() == 2)
            assert(
              summaryFr.rows.first().innerText().contains(s"Note de frais $uniqueSlug"),
              s"Expected French form title in `/fr/orbeon/builder/summary?fr-language=fr`, got: ${summaryFr.rows.first().innerText()}"
            )
          }
        }
        assertNoXFormsErrorDialog(page)
      }

      // Part B (#3071): Publish a form under `e2e-unversioned` (`sqlite-unversioned`, `versioning = false`),
      // verifying the Publish dialog hides version selection and overwrites v1 in place on re-publish!
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-unversioned"),
        formNameOpt = Some("in-place-form"),
        titleOpt    = Some("Unversioned Persistence Form")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 0, name = "first-field", label = "First Field")
        fb.saveFormDefinition()

        // First publish: `#fb-publish-selected-version` and `#fb-publish-comment` must NOT be visible
        val pubDlg1 = fb.openPublishDialog()
        assert(! pubDlg1.locator("[id*='fb-publish-selected-version']").first().isVisible, "Expected version selector to be hidden for unversioned provider (#3071)")
        assert(! pubDlg1.locator("[id*='fb-publish-comment']").first().isVisible, "Expected version comment to be hidden for unversioned provider (#3071)")
        pubDlg1.locator("#fb-publish-publish button").first().click()
        fb.ajaxServer.waitForAllEventsProcessed()
        waitForVisible(pubDlg1.locator("#fb-publish-close button")).click()
        fb.ajaxServer.waitForAllEventsProcessed()
        waitForHidden(pubDlg1)

        // Add `second-field` and re-open Publish dialog: even with an existing published form, version selection stays hidden!
        fb.selectGridCell(1)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 1, name = "second-field", label = "Second Field")
        fb.saveFormDefinition()

        val pubDlg2 = fb.openPublishDialog()
        assert(! pubDlg2.locator("[id*='fb-publish-selected-version']").first().isVisible, "Expected re-publish on unversioned provider to omit version selector (#3071)")
        pubDlg2.locator("#fb-publish-publish button").first().click()
        fb.ajaxServer.waitForAllEventsProcessed()
        waitForVisible(pubDlg2.locator("#fb-publish-close button")).click()
        fb.ajaxServer.waitForAllEventsProcessed()
        waitForHidden(pubDlg2)
      }

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "fr-unversioned-republished"
      ) { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-unversioned/in-place-form/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        frPage.fillInput("first-field",  "Alpha")
        frPage.fillInput("second-field", "Beta")
        frPage.clickProcessButtonByClass("fr-save-final-button")
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-unversioned/in-place-form/edit/")
        assertNoXFormsErrorDialog(page)
      }
    }

    it("configures distinct per-control Maximum Attachment Size and wildcard Supported File Types in Control Settings") {
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-adv"),
        formNameOpt = Some("per-control-uploads"),
        titleOpt    = Some("Per-Control Upload Constraints")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Cell 0: `media-upload` (`max = 8000` bytes, `mediatypes = "image/* application/pdf"`)
        fb.selectGridCell(0)
        fb.insertControlByTitle("Single File Attachment")
        configureAttachmentConstraints(
          fb          = fb,
          cellIdx     = 0,
          name        = "media-upload",
          label       = "Media Upload",
          maxBytes    = "8000",
          mediatypes  = "image/* application/pdf"
        )

        // Cell 1: `notes-upload` (`max = 2000` bytes, `mediatypes = "text/plain"`)
        fb.selectGridCell(1)
        fb.insertControlByTitle("Single File Attachment")
        configureAttachmentConstraints(
          fb          = fb,
          cellIdx     = 1,
          name        = "notes-upload",
          label       = "Notes Upload",
          maxBytes    = "2000",
          mediatypes  = "text/plain"
        )

        val _ = ajax
        fb.saveFormDefinition()
        publishCurrentForm(fb)
      }

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "fr-per-control-upload-constraints"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-fb-adv/per-control-uploads/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // 1. Disallowed mediatype (`text/plain` vs `image/* application/pdf`) on `media-upload` -> rejected with modal dialog!
        page.locator("[id*='media-upload-control'] input.xforms-upload-select[type='file']").first().setInputFiles(
          new FilePayload("bad.txt", "text/plain", new Array[Byte](100))
        )
        dismissUploadRejectionDialog(page, xf.ajaxServer)
        assert(
          ! page.locator("[id*='media-upload-control'] .fr-attachment-filename a").isVisible,
          "Expected disallowed `text/plain` upload on `media-upload` not to populate attachment"
        )

        // Upload valid `image/png` (matches `image/*` wildcard and <= 8000B) -> accepted!
        val validPng = createColoredPngBytes(width = 24, height = 24, color = Color.BLUE)
        assert(validPng.length < 4000)
        uploadToAttachmentControl(page, xf.ajaxServer, "media-upload", new FilePayload("ok.png", "image/png", validPng))

        // 2. Oversized 3500-byte `text/plain` on `notes-upload` (`max = 2000` bytes, even though `media-upload` allows 8000B) -> rejected!
        page.locator("[id*='notes-upload-control'] input.xforms-upload-select[type='file']").first().setInputFiles(
          new FilePayload("too-big.txt", "text/plain", Array.fill[Byte](3500)('x'.toByte))
        )
        dismissUploadRejectionDialog(page, xf.ajaxServer)
        assert(
          ! page.locator("[id*='notes-upload-control'] .fr-attachment-filename a").isVisible,
          "Expected 3500B upload on `notes-upload` (`max = 2000B`) not to populate attachment"
        )

        // Upload valid 500-byte `text/plain` on `notes-upload` (`<= 2000B` including multipart headers) -> accepted, and Save succeeds!
        uploadToAttachmentControl(page, xf.ajaxServer, "notes-upload", new FilePayload("small.txt", "text/plain", Array.fill[Byte](500)('y'.toByte)))

        frPage.clickProcessButtonByClass("fr-save-final-button")
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-fb-adv/per-control-uploads/edit/")
        assertNoXFormsErrorDialog(page)
      }
    }

    it("survives live XForms state & static-state cache eviction via `/fr/console` (#1894) mid-authoring without error dialogs") {
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-adv"),
        formNameOpt = Some("cache-eviction"),
        titleOpt    = Some("Cache Eviction Resilience")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 0, name = "before-evict", label = "Before Eviction")

        // Open `/fr/console` as `orbeon-console` operator and click `Clear` on every clearable cache row
        // (`xforms.cache.live-documents`, `xforms.cache.static-states`, etc.), forcing deserialization on next FB event
        val consoleCreds = TestCredentials(username = "sre-evictor", roles = List("orbeon-console"))
        withBrowserPage(
          credentialsOpt = Some(consoleCreds),
          viewportOpt    = Some((1440, 900)),
          label          = "console-evict-all-caches"
        ) { consolePage =>
          val (res, xfConsole) = navigateToXFormsPage(consolePage, "/fr/console")
          assert(res.status() == 200)
          val clearButtons = consolePage
            .locator("table.fr-console-table:visible tbody td button:visible")
            .filter(new Locator.FilterOptions().setHasText("Clear"))
          val count = clearButtons.count()
          assert(count >= 2, s"Expected >= 2 clearable caches on `/fr/console`, got $count")
          (0 until count).foreach { idx =>
            clearButtons.nth(idx).click()
            xfConsole.ajaxServer.waitForAllEventsProcessed()
          }
          assertNoXFormsErrorDialog(consolePage)
        }

        // Continue authoring in the evicted Form Builder session: insert, rename, save, and publish!
        fb.selectGridCell(1)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 1, name = "after-evict", label = "After Eviction")

        fb.saveFormDefinition()
        publishCurrentForm(fb)
        assertNoXFormsErrorDialog(page)
      }
    }

    it("collapses non-relevant multi-cell grid rows to `0px` height (#3650) and wraps 120-character unbroken tokens in `/view` and PDF") {
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-fb-adv"),
        formNameOpt = Some("layout-edge-cases"),
        titleOpt    = Some("Row Collapse & Word Wrapping")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        val ajax = fb.ajaxServer
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Row 1: `visible-note` (cell 0) and `long-token` (cell 1)
        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 0, name = "visible-note", label = "Visible Note")

        fb.selectGridCell(1)
        fb.insertControlByTitle("Text Field")
        renameControlAndLabel(fb, cellIdx = 1, name = "long-token", label = "Long Token")

        // Insert a second row inside the SAME grid via `.fb-insert-below` so cells 2 & 3 share Row 2 (`y = 2`)
        fb.hoverCanvasCell(0)
        val insertRowBelowBtn = waitForVisible(page.locator(".fb-grid-row-menu .fb-insert-below, [title='Insert Row Below']").first())
        insertRowBelowBtn.click()
        ajax.waitForAllEventsProcessed()
        assert(fb.canvasCells.count() == 4, s"Expected 4 cells in 2x2 grid after Insert Row Below, got ${fb.canvasCells.count()}")

        // Populate both Row 2 cells (`hidden-a`, `hidden-b`) with Visibility = `No` (`false()`)
        List((2, "hidden-a"), (3, "hidden-b")).foreach { case (idx, ctrlName) =>
          fb.selectGridCell(idx)
          fb.insertControlByTitle("Text Field")
          val cs = fb.openControlSettings(idx)
          switchTabbableTab(cs, ajax, "Basic Settings")
          fillAndBlur(cs.locator("[id*='control-name-input'] input").first(), ctrlName, ajax)
          switchTabbableTab(cs, ajax, "Formulas")
          // Click index 1 (`No`) in `<fr:boolean-or-formula>` segmented radio items (`0 = Yes`, `1 = No`, `2 = Formula`)
          cs.locator("[id*='fb-relevant-control'] .xbl-fr-segmented-select1 label.radio")
            .nth(1)
            .click()
          ajax.waitForAllEventsProcessed()
          fb.applyControlSettings(cs)
        }

        fb.saveFormDefinition()
        publishCurrentForm(fb)
      }

      val unbroken120 = ("ABCDEFGHIJ0123456789" * 6)
      assert(unbroken120.length == 120)

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1280, 800)),
        label          = "fr-row-collapse-and-wrap"
      ) { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-fb-adv/layout-edge-cases/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        // Verify non-relevant Row 2 cells collapse to `0px` height (#3650)
        val hiddenAHeight = page.locator("[id*='hidden-a-control']").first()
          .evaluate("el => (el.closest('.fr-grid-td') || el).getBoundingClientRect().height").asInstanceOf[Number].doubleValue()
        val hiddenBHeight = page.locator("[id*='hidden-b-control']").first()
          .evaluate("el => (el.closest('.fr-grid-td') || el).getBoundingClientRect().height").asInstanceOf[Number].doubleValue()
        assert(hiddenAHeight == 0.0 && hiddenBHeight == 0.0, s"Expected non-relevant grid row cells to collapse to 0px (#3650), got ($hiddenAHeight, $hiddenBHeight)")

        frPage.fillInput("visible-note", "Short Label")
        frPage.fillInput("long-token",   unbroken120)
        frPage.clickProcessButtonByClass("fr-save-final-button")
        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-fb-adv/layout-edge-cases/edit/")
        val docId = page.url().split("/edit/")(1).takeWhile(c => c != '?' && c != '#')

        // Open `/view/<docId>` and assert the 120-character unbroken token wraps within its grid cell (`scrollWidth <= clientWidth + 4`)
        val (viewRes, _) = navigateToXFormsPage(page, s"/fr/e2e-fb-adv/layout-edge-cases/view/$docId")
        assert(viewRes.status() == 200)

        val overflowsCell = page.locator("[id*='long-token-control']").first().evaluate(
          """el => {
            |  const cell = el.closest('.fr-grid-td') || el.parentElement;
            |  return cell ? (cell.scrollWidth > cell.clientWidth + 4) : false;
            |}""".stripMargin
        ).asInstanceOf[Boolean]
        assert(! overflowsCell, "Expected 120-char unbroken token to wrap inside `.fr-grid-td` on `/view` without horizontal overflow")

        // Fetch PDF via REST `/pdf/<docId>` (or button) and verify the 120-char token renders cleanly into PDF text
        val (pdfStatus, _, pdfBytes) = RestSeedSupport.getBytes(
          serverUrl      = resolvedOrbeonServerUrl,
          pathAndQuery   = s"/fr/e2e-fb-adv/layout-edge-cases/pdf/$docId",
          credentialsOpt = Some(TestCredentials.Admin)
        )
        assert(pdfStatus == 200 && PlaywrightLocatorSupport.isPdfBytes(pdfBytes))
        val pdfTextNormalized = extractPdfText(pdfBytes).replaceAll("\\s+", "")
        assert(
          pdfTextNormalized.contains(unbroken120),
          s"Expected PDF output to contain all 120 characters of wrapped unbroken token"
        )
        assertNoXFormsErrorDialog(page)
      }
    }
  }

  private object Private {

    case class ExtractedPart(contentType: String, filenameOpt: Option[String], bytes: Array[Byte])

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

    def configureEnclosingSectionAsRepeat(
      fb     : FormBuilderPage,
      name   : String,
      label  : String,
      maxExpr: Option[String]
    ): Unit = {
      val ajax   = fb.ajaxServer
      val secDlg = fb.openEnclosingSectionSettings()
      fillAndBlur(secDlg.locator("[id*='control-name-input'] input").first(), name, ajax)
      switchTabbableTab(secDlg, ajax, "Label")
      fillAndBlur(secDlg.locator(".tab-pane.active input[type='text']:visible").first(), label, ajax)

      switchTabbableTab(secDlg, ajax, "Repeated Content")
      val repeatCheckbox = secDlg.locator("[id*='repeat-tab-grid-1'] input[type='checkbox']").first()
      if (! repeatCheckbox.isChecked) {
        repeatCheckbox.check()
        ajax.waitForAllEventsProcessed()
      }

      maxExpr.foreach { expr =>
        val maxGroup = waitForVisible(secDlg.locator("[id*='max-repeat']").first())
        maxGroup.locator("button:has-text('Other'), label:has-text('Other')").first().click()
        ajax.waitForAllEventsProcessed()
        val maxInput = waitForVisible(secDlg.locator("[id*='max-input'] input:visible").first())
        fillAndBlur(maxInput, expr, ajax)
      }

      fb.applyContainerSettings(secDlg)
    }

    def dragControlBetweenCells(
      fb           : FormBuilderPage,
      sourceCellIdx: Int,
      targetCellIdx: Int,
      holdShift    : Boolean,
      steps        : Int = 16
    ): Unit = {
      val page       = fb.page
      val sourceCell = fb.canvasCells.nth(sourceCellIdx)
      val targetCell = fb.canvasCells.nth(targetCellIdx)

      sourceCell.scrollIntoViewIfNeeded()
      targetCell.scrollIntoViewIfNeeded()

      // Hover populated cell to reveal `.fb-control-editor-left .fb-control-handle`
      sourceCell.hover()
      val handle    = waitForVisible(page.locator(".fb-control-handle:visible").first())
      val handleBox = handle.boundingBox()
      val targetBox = targetCell.boundingBox()
      assert((handleBox ne null) && (targetBox ne null), "Expected non-null bounding boxes for control handle and target cell")

      val startX = handleBox.x + handleBox.width  / 2.0
      val startY = handleBox.y + handleBox.height / 2.0
      // Land away from exact cell center `(0.5, 0.5)` so we don't hit `.fb-cell-quick-insert-btn` on empty cells (#8126)
      val endX   = targetBox.x + targetBox.width  * 0.25
      val endY   = targetBox.y + targetBox.height * 0.50

      if (holdShift)
        page.keyboard().down("Shift")
      try {
        page.mouse().move(startX, startY)
        page.mouse().down()
        try {
          page.mouse().move(endX, endY, new Mouse.MoveOptions().setSteps(steps))
        } finally {
          page.mouse().up()
        }
      } finally {
        if (holdShift)
          page.keyboard().up("Shift")
      }
      fb.ajaxServer.waitForAllEventsProcessed()
    }

    def configureAttachmentConstraints(
      fb        : FormBuilderPage,
      cellIdx   : Int,
      name      : String,
      label     : String,
      maxBytes  : String,
      mediatypes: String
    ): Unit = {
      val ajax = fb.ajaxServer
      val cs   = fb.openControlSettings(cellIdx)
      fillAndBlur(cs.locator("[id*='control-name-input'] input").first(), name, ajax)
      switchTabbableTab(cs, ajax, "Label")
      fillAndBlur(cs.locator(".fb-label-hint-help-tab input[type='text']:visible").first(), label, ajax)

      switchTabbableTab(cs, ajax, "Validations and Alerts")

      // Use the pre-populated 3rd row for `Maximum Attachment Size`
      val maxRow    = cs.locator("[id*='validations-grid'] tbody tr").last()
      val maxSelect = maxRow.locator("[id*='fb-validation-type-control'] select").first()
      maxSelect.focus()
      maxSelect.selectOption(new SelectOption().setLabel("Maximum Attachment Size"))
      maxSelect.blur()
      ajax.waitForAllEventsProcessed()
      fillAndBlur(waitForVisible(maxRow.locator(".xbl-fr-number input:visible").first()), maxBytes, ajax)

      // Add a 4th validation row for `Supported File Types`
      cs.locator("[id*='validations-grid'] [id*='fr-grid-add'] button, [id*='validations-grid'] .fr-grid-add button").first().click()
      ajax.waitForAllEventsProcessed()

      val mediaRow    = cs.locator("[id*='validations-grid'] tbody tr").last()
      val mediaSelect = mediaRow.locator("[id*='fb-validation-type-control'] select").first()
      mediaSelect.focus()
      mediaSelect.selectOption(new SelectOption().setLabel("Supported File Types"))
      mediaSelect.blur()
      ajax.waitForAllEventsProcessed()
      fillAndBlur(waitForVisible(mediaRow.locator(".xforms-input input:visible").first()), mediatypes, ajax)

      fb.applyControlSettings(cs)
    }

    def uploadToAttachmentControl(
      page       : Page,
      ajax       : AjaxServer,
      controlName: String,
      payload    : FilePayload
    ): Unit = {
      val input = page.locator(s"[id*='$controlName-control'] input.xforms-upload-select[type='file']").first()
      input.setInputFiles(payload)
      ajax.waitForAllEventsProcessed()
      waitForVisible(page.locator(s"[id*='$controlName-control'] .fr-attachment-filename a").first())
    }

    def dismissUploadRejectionDialog(page: Page, ajax: AjaxServer): Unit = {
      val dlg = waitForVisible(page.locator("dialog[open]"))
      assert(dlg.innerText().nonEmpty)
      dlg.locator("button").first().click()
      ajax.waitForAllEventsProcessed()
      waitForHidden(dlg)
    }

    def addFormLanguage(page: Page, ajax: AjaxServer, langLabel: String): Unit = {
      page.locator("#fb-add-language button").first().click()
      ajax.waitForAllEventsProcessed()
      val addLangDlg = waitForVisible(page.locator("dialog#fb-add-language-dialog[open]"))
      val langPop    = SelectPickerSupport.openSinglePopover(page, SelectPickerSupport.singleTrigger(page, "fb-add-language-select1"))
      SelectPickerSupport.searchInput(langPop).fill(langLabel)
      SelectPickerSupport.popoverItemWithText(langPop, langLabel).click()
      ajax.waitForAllEventsProcessed()
      addLangDlg.locator("#fb-language-add button").first().click()
      ajax.waitForAllEventsProcessed()
      waitForHidden(addLangDlg)
    }

    def publishCurrentForm(fb: FormBuilderPage, versionLabelSubstringOpt: Option[String] = None): String = {
      val pubDialog = fb.openPublishDialog()
      versionLabelSubstringOpt.foreach { labelSubstring =>
        val verSelect = waitForVisible(pubDialog.locator("[id*='fb-publish-selected-version'] select").first())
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
      pubDialog.locator("#fb-publish-publish button").first().click()
      fb.ajaxServer.waitForAllEventsProcessed()
      val closeBtn   = waitForVisible(pubDialog.locator("#fb-publish-close button"))
      val successMsg = pubDialog.locator(".fb-publish-dialog-body:visible").first().innerText().trimAllToEmpty
      closeBtn.click()
      fb.ajaxServer.waitForAllEventsProcessed()
      waitForHidden(pubDialog)
      successMsg
    }

    def imageLoaded(imgLocator: Locator): Boolean =
      imgLocator.count() > 0 &&
        imgLocator.evaluate("el => el.complete && el.naturalWidth > 0").asInstanceOf[Boolean]

    def createColoredPngBytes(width: Int, height: Int, color: Color): Array[Byte] = {
      val img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
      val g2d = img.createGraphics()
      try {
        g2d.setColor(color)
        g2d.fillRect(0, 0, width, height)
      } finally {
        g2d.dispose()
      }
      val out = new ByteArrayOutputStream()
      ImageIO.write(img, "png", out)
      out.toByteArray
    }

    def countPdfImages(pdfBytes: Array[Byte]): Int = {
      val doc = Loader.loadPDF(new RandomAccessReadBuffer(pdfBytes))
      try {
        doc.getPages.asScala.map { p =>
          val res = p.getResources
          if (res eq null) 0
          else res.getXObjectNames.asScala.count(name => res.getXObject(name).isInstanceOf[PDImageXObject])
        }.sum
      } finally {
        doc.close()
      }
    }

    def extractPdfText(pdfBytes: Array[Byte]): String = {
      val doc = Loader.loadPDF(new RandomAccessReadBuffer(pdfBytes))
      try {
        new PDFTextStripper().getText(doc)
      } finally {
        doc.close()
      }
    }

    def withGreenMailServer[T](port: Int)(body: GreenMail => T): T = {
      val setup = new ServerSetup(port, "0.0.0.0", ServerSetup.PROTOCOL_SMTP)
      setup.setServerStartupTimeout(15000L)
      val greenMail = new GreenMail(setup)
      greenMail.start()
      try {
        body(greenMail)
      } finally {
        greenMail.stop()
      }
    }

    def collectMimeParts(part: Part): List[ExtractedPart] = {
      val contentType = Option(part.getContentType).getOrElse("").toLowerCase
      val filenameOpt = Option(part.getFileName).map(_.trim).filter(_.nonEmpty)
      part.getContent match {
        case mp: MimeMultipart =>
          (0 until mp.getCount).toList.flatMap(i => collectMimeParts(mp.getBodyPart(i)))
        case mp: Multipart =>
          (0 until mp.getCount).toList.flatMap(i => collectMimeParts(mp.getBodyPart(i)))
        case s: String =>
          List(ExtractedPart(contentType, filenameOpt, s.getBytes(StandardCharsets.UTF_8)))
        case _ =>
          val in  = part.getInputStream
          val out = new ByteArrayOutputStream()
          try {
            in.transferTo(out)
          } finally {
            in.close()
          }
          List(ExtractedPart(contentType, filenameOpt, out.toByteArray))
      }
    }
  }
}
