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
package org.orbeon.fr.e2e.integration

import com.icegreen.greenmail.util.{GreenMail, ServerSetup}
import com.microsoft.playwright.options.{FilePayload, SelectOption}
import com.microsoft.playwright.{Locator, Page}
import jakarta.mail.{Multipart, Part}
import jakarta.mail.internet.MimeMessage
import com.lowagie.text.{Document as OpenPdfDocument, PageSize as OpenPdfPageSize, Paragraph as OpenPdfParagraph, Rectangle as OpenPdfRectangle}
import com.lowagie.text.pdf.{PdfWriter as OpenPdfWriter, TextField as OpenPdfTextField}
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.util.CellReference
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{
  assertNoXFormsErrorDialog,
  capturePdfResponse,
  capturePopupOrPageDownloadBytes,
  captureTiffResponse,
  isPdfBytes,
  isTiffBytes,
  waitForUrlContaining,
  waitForVisible
}
import org.orbeon.fr.*
import org.orbeon.fr.e2e.{E2eEnvironment, E2eFunSpec}
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, InputStream}
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import javax.imageio.ImageIO
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


/**
  * Phase 4 E2E coverage (#8237) for:
  *   - A.1: TIFF output on Detail & Summary (both automatic layout and PDF-template-backed), custom
  *     `oxf.fr.detail.tiff.filename` & `oxf.fr.email.tiff.filename`, and GreenMail `oxf.fr.email.attach-tiff = true` (#7891)
  *   - A.3: Multi-template PDF selection by language (`standard` `en` vs. `fr`) and by `pdf-template-name` via
  *     binary `send(..., content = "pdf", pdf-template-name = "advanced")` captured by `HttpCaptureServer`,
  *     Summary row PDF generation, and Summary `form-version` dropdown switching (`v2` <-> `v1`) with `?form-version=1`
  *     propagation across `Summary` <-> `New`
  *   - A.4: Excel Export from Form Builder, Detail page, `/fr/<app>/<form>/export` (`oxf.fr.export.page.enable` `403` vs.
  *     `200`, blank vs. `<docId>`, `export-initialize-form=true` vs. `false`), and `/fr/service/<app>/<form>/excel-export`;
  *     plus Excel Import with Named Ranges round-trip (`?allowed-formats=excel-named-ranges` -> Review Data),
  *     multi-version target selector (`v1` vs. `v2`), and 250-row batch import progress & validation
  */
class RenderedFormatsAndExcelVariantsE2eTest extends E2eFunSpec {

  import Private.*

  describe("Rendered formats (TIFF & Multi-Template PDF / binary send) and Excel Import/Export variants") {

    it("renders TIFF outputs on Detail & Summary (automatic and PDF-template) with custom filenames and sends TIFF email attachments (#7891)") {
      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-tiff",
        form      = "auto-tiff",
        xhtml     = AutoTiffEmailFormXhtml
      )

      if (! Version.isPE) {
        withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "tiff-hidden-on-ce") { page =>
          val (res, _) = navigateToXFormsPage(page, "/fr/e2e-tiff/auto-tiff/new")
          assert(res.status() == 200)
          assert(
            page.locator("button.fr-tiff-button:visible, .fr-tiff-button button:visible").count() == 0,
            "Expected `.fr-tiff-button` to remain hidden on CE"
          )
        }
      } else {
        // 1. Automatic-layout TIFF on Detail, GreenMail TIFF attachment (#7891), and TIFF from Summary
        withGreenMailServer(E2eEnvironment.E2eSmtpPort) { greenMail =>
          withBrowserPage(
            credentialsOpt = Some(TestCredentials.Admin),
            viewportOpt    = Some((1440, 900)),
            label          = "tiff-detail-email-summary"
          ) { page =>
            val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-tiff/auto-tiff/new")
            assert(res.status() == 200)
            val frPage = FormRunnerPage(FormRunnerWindow(page))
            PlaywrightLocatorSupport.suppressBeforeUnload(page)

            fillField(frPage.inputByName("doc-code"),        "AUTO-701",         xf.ajaxServer)
            fillField(frPage.inputByName("customer-name"),   "Katherine Johnson", xf.ajaxServer)
            fillField(frPage.inputByName("recipient-email"), "tiff@example.org", xf.ajaxServer)

            val (detailTiffMeta, detailTiffBytes) = captureTiffResponse(page) {
              clickTiffButton(page)
            }
            val decodedDetailMeta = URLDecoder.decode(detailTiffMeta, StandardCharsets.UTF_8)
            assert(
              decodedDetailMeta.contains("custom-tiff-AUTO-701"),
              s"Expected TIFF metadata `$decodedDetailMeta` to carry custom filename `custom-tiff-AUTO-701`"
            )
            assertValidDecodedTiff(detailTiffBytes, "Detail automatic TIFF")

            // Trigger `email` with `oxf.fr.email.attach-tiff.e2e-tiff.* = true` (#7891)
            frPage.clickProcessButtonByClass("fr-email-button")
            assert(greenMail.waitForIncomingEmail(30000L, 1), "Timed out waiting for GreenMail to receive TIFF email")
            val emailMsg  = greenMail.getReceivedMessages.head
            val mimeParts = collectMimeParts(emailMsg)
            val tiffPartOpt =
              mimeParts.find { p =>
                p.contentType.contains("image/tiff") ||
                  p.filenameOpt.exists(fn => fn.toLowerCase.endsWith(".tiff") || fn.toLowerCase.endsWith(".tif"))
              }
            assert(
              tiffPartOpt.isDefined,
              s"Expected `image/tiff` attachment in MIME parts (#7891), got: ${mimeParts.map(p => (p.contentType, p.filenameOpt))}"
            )
            assert(
              tiffPartOpt.get.filenameOpt.exists(_.contains("email-tiff-AUTO-701")),
              s"Expected custom email TIFF filename `email-tiff-AUTO-701.tiff`, got `${tiffPartOpt.get.filenameOpt}`"
            )
            assertValidDecodedTiff(tiffPartOpt.get.bytes, "Email MIME TIFF attachment")

            // Save record and render TIFF directly from the Summary page
            frPage.clickProcessButtonByClass("fr-save-final-button")
            val (sumRes, _) = navigateToXFormsPage(page, "/fr/e2e-tiff/auto-tiff/summary")
            assert(sumRes.status() == 200)
            val summary = SummaryPage(FormRunnerWindow(page))
            eventually(200.millis, 10.seconds) {
              assert(summary.rows.count() == 1)
            }
            summary.selectRowContaining("AUTO-701")

            val (_, summaryTiffBytes) = captureTiffResponse(page) {
              clickTiffButton(page)
            }
            assertValidDecodedTiff(summaryTiffBytes, "Summary selected-row TIFF")
            assertNoXFormsErrorDialog(page)
          }
        }

        // 2. PDF-template-backed TIFF on Detail
        val templateBinPath  = "/fr/service/persistence/crud/e2e-tiff/template-tiff/form/a000000000000000000000000000000000000001.bin"
        val templatePdfBytes = createAcroFormPdfTemplateBytes(
          bannerText = "TIFF_TEMPLATE_BANNER",
          fieldName  = "main-section$doc-code",
          landscape  = false
        )
        val putBinStatus = RestSeedSupport.putBinary(
          serverUrl      = resolvedOrbeonServerUrl,
          crudPath       = templateBinPath,
          contentType    = "application/pdf",
          bytes          = templatePdfBytes,
          formVersionOpt = Some(1)
        )
        assert(putBinStatus == 201 || putBinStatus == 204, s"Expected 201/204 uploading PDF template `.bin`, got $putBinStatus")

        RestSeedSupport.publishRawFormDefinition(
          serverUrl = resolvedOrbeonServerUrl,
          app       = "e2e-tiff",
          form      = "template-tiff",
          xhtml     = buildTemplateTiffFormXhtml(templateBinPath, templatePdfBytes.length)
        )

        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "tiff-from-pdf-template"
        ) { page =>
          val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-tiff/template-tiff/new")
          assert(res.status() == 200)
          val frPage = FormRunnerPage(FormRunnerWindow(page))
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          fillField(frPage.inputByName("doc-code"), "TMPL-902", xf.ajaxServer)

          val (tmplTiffMeta, tmplTiffBytes) = captureTiffResponse(page) {
            clickTiffButton(page)
          }
          val decodedTmplMeta = URLDecoder.decode(tmplTiffMeta, StandardCharsets.UTF_8)
          assert(
            decodedTmplMeta.contains("custom-tiff-TMPL-902"),
            s"Expected template TIFF metadata `$decodedTmplMeta` to contain `custom-tiff-TMPL-902`"
          )
          assertValidDecodedTiff(tmplTiffBytes, "PDF-template-backed TIFF")
          assertNoXFormsErrorDialog(page)
        }
      }
    }

    it("selects named/localized PDF templates (`en`/`fr` & `send(content = 'pdf', pdf-template-name = 'advanced')`), renders PDF from Summary, and switches Summary form versions") {
      assume(Version.isPE, "PDF templates and form-definition versioning require PE")

      val standardEnBytes = createAcroFormPdfTemplateBytes("PDF_MARKER_STANDARD_EN", "main-section$applicant-name", landscape = false)
      val standardFrBytes = createAcroFormPdfTemplateBytes("PDF_MARKER_STANDARD_FR", "main-section$applicant-name", landscape = false)
      val advancedEnBytes = createAcroFormPdfTemplateBytes("PDF_MARKER_ADVANCED_EN", "main-section$applicant-name", landscape = true)

      val stdEnPath = "/fr/service/persistence/crud/e2e-pdf-multi/multi-template/form/b000000000000000000000000000000000000001.bin"
      val stdFrPath = "/fr/service/persistence/crud/e2e-pdf-multi/multi-template/form/b000000000000000000000000000000000000002.bin"
      val advEnPath = "/fr/service/persistence/crud/e2e-pdf-multi/multi-template/form/b000000000000000000000000000000000000003.bin"

      // Publish v1 and v2 of `e2e-pdf-multi/multi-template` with all 3 named/localized PDF templates attached
      for (ver <- List(1, 2)) {
        for ((path, bytes) <- List(stdEnPath -> standardEnBytes, stdFrPath -> standardFrBytes, advEnPath -> advancedEnBytes)) {
          val st = RestSeedSupport.putBinary(
            serverUrl      = resolvedOrbeonServerUrl,
            crudPath       = path,
            contentType    = "application/pdf",
            bytes          = bytes,
            formVersionOpt = Some(ver)
          )
          assert(st == 201 || st == 204, s"Expected 201/204 uploading `$path` for v$ver, got $st")
        }

        RestSeedSupport.publishRawFormDefinition(
          serverUrl   = resolvedOrbeonServerUrl,
          app         = "e2e-pdf-multi",
          form        = "multi-template",
          xhtml       = buildMultiTemplateFormXhtml(
            includeV2Field = ver == 2,
            stdEn          = stdEnPath -> standardEnBytes.length,
            stdFr          = stdFrPath -> standardFrBytes.length,
            advEn          = advEnPath -> advancedEnBytes.length
          ),
          formVersion = ver
        )
      }

      HttpCaptureServer.withServer(port = E2eEnvironment.E2eHttpCapturePort) { httpCapture =>
        // 1. English (`?fr-language=en`) default template selection -> portrait `standard` (`en`)
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "pdf-multi-template-en"
        ) { page =>
          val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-pdf-multi/multi-template/new?form-version=1&fr-language=en")
          assert(res.status() == 200)
          val frPage = FormRunnerPage(FormRunnerWindow(page))
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          fillField(frPage.inputByName("applicant-name"), "Ada Lovelace", xf.ajaxServer)

          val (_, enPdfBytes) = capturePdfResponse(page) {
            clickPdfButton(page)
          }
          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(enPdfBytes))) { pdd =>
            val box  = pdd.getPage(0).getMediaBox
            val text = new PDFTextStripper().getText(pdd)
            assert(box.getWidth < box.getHeight, s"Expected portrait `standard` template for `en`, got ${box.getWidth}x${box.getHeight}")
            assert(text.contains("PDF_MARKER_STANDARD_EN"), s"Expected `PDF_MARKER_STANDARD_EN` in PDF text, got: $text")
            assert(text.contains("Ada Lovelace"), s"Expected stamped `Ada Lovelace` in PDF text, got: $text")
          }
          assertNoXFormsErrorDialog(page)
        }

        // 2. French (`?fr-language=fr`) default template selection -> portrait `standard` (`fr`),
        //    followed by `send(..., content = "pdf", pdf-template-name = "advanced", replace = "none")` -> landscape `advanced`
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "pdf-multi-template-fr-and-send"
        ) { page =>
          val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-pdf-multi/multi-template/new?form-version=1&fr-language=fr")
          assert(res.status() == 200)
          val frPage = FormRunnerPage(FormRunnerWindow(page))
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          fillField(frPage.inputByName("applicant-name"), "Blaise Pascal", xf.ajaxServer)

          val (_, frPdfBytes) = capturePdfResponse(page) {
            clickPdfButton(page)
          }
          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(frPdfBytes))) { pdd =>
            val box  = pdd.getPage(0).getMediaBox
            val text = new PDFTextStripper().getText(pdd)
            assert(box.getWidth < box.getHeight, s"Expected portrait `standard` template for `fr`, got ${box.getWidth}x${box.getHeight}")
            assert(text.contains("PDF_MARKER_STANDARD_FR"), s"Expected `PDF_MARKER_STANDARD_FR` in French PDF text, got: $text")
            assert(text.contains("Blaise Pascal"), s"Expected stamped `Blaise Pascal` in French PDF text, got: $text")
          }

          httpCapture.clear()
          frPage.clickProcessButtonByClass("fr-send-button")

          val captured = httpCapture.awaitRequests(minCount = 1).head
          assert(captured.method == "POST", s"Expected POST delivery from `send`, got `${captured.method}`")
          assert(captured.path == "/capture-pdf", s"Expected `/capture-pdf` path, got `${captured.path}`")
          assert(
            captured.contentTypeLower.contains("application/pdf"),
            s"Expected `application/pdf` Content-Type from `send(content = 'pdf')`, got `${captured.contentTypeLower}`"
          )
          val queryStr = captured.rawQueryOpt.getOrElse("")
          assert(queryStr.contains("app=e2e-pdf-multi") && queryStr.contains("form-version=1"), s"Unexpected query params: `$queryStr`")
          assert(isPdfBytes(captured.body), "Expected raw `%PDF-` payload in POST body")

          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(captured.body))) { pdd =>
            val box  = pdd.getPage(0).getMediaBox
            val text = new PDFTextStripper().getText(pdd)
            assert(
              box.getWidth > box.getHeight,
              s"Expected landscape `advanced` template from `pdf-template-name = 'advanced'`, got ${box.getWidth}x${box.getHeight}"
            )
            assert(text.contains("PDF_MARKER_ADVANCED_EN"), s"Expected `PDF_MARKER_ADVANCED_EN` in sent PDF, got: $text")
            assert(text.contains("Blaise Pascal"), s"Expected stamped `Blaise Pascal` in sent PDF, got: $text")
          }
          assert(
            PlaywrightLocatorSupport.liveUrl(page).contains("/fr/e2e-pdf-multi/multi-template/"),
            "Expected browser to remain on Detail page with `replace = 'none'`"
          )
          assertNoXFormsErrorDialog(page)
        }
      }

      // 3. Seed a v2 record (4.0.0 persistence data format omits non-repeated `<main-grid>` wrappers),
      //    then verify Summary row-selected PDF generation & Summary version switcher (`v2` <-> `v1`)
      val putV2Status = RestSeedSupport.putFormData(
        serverUrl   = resolvedOrbeonServerUrl,
        app         = "e2e-pdf-multi",
        form        = "multi-template",
        documentId  = "v2-doc-001",
        dataXml     =
          """<?xml version="1.0" encoding="UTF-8"?>
            |<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
            |  <main-section>
            |    <applicant-name>Edsger Dijkstra</applicant-name>
            |    <reviewer-code>REV-200</reviewer-code>
            |  </main-section>
            |</form>""".stripMargin,
        formVersion = 2
      )
      assert(putV2Status == 201 || putV2Status == 204, s"Expected 201/204 seeding v2 data, got $putV2Status")

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "summary-pdf-and-version-switcher"
      ) { page =>
        val (sumRes, _) = navigateToXFormsPage(page, "/fr/e2e-pdf-multi/multi-template/summary?fr-language=en")
        assert(sumRes.status() == 200)
        PlaywrightLocatorSupport.suppressBeforeUnload(page)
        val summary = SummaryPage(FormRunnerWindow(page))

        // Summary defaults to latest version (v2), listing `Edsger Dijkstra` and excluding v1 `Blaise Pascal`
        val versionSelect = waitForVisible(page.locator(".fr-summary-form-version select").first())
        val selectedLabel = versionSelect.locator("option:checked").first().innerText().trimAllToEmpty
        assert(selectedLabel.contains("2"), s"Expected Summary version selector to default to `Version 2`, got `$selectedLabel`")
        eventually(200.millis, 10.seconds) {
          assert(summary.rows.count() == 1)
          assert(summary.resultsText.contains("Edsger Dijkstra"))
          assert(! summary.resultsText.contains("Blaise Pascal"))
        }

        // Select the v2 row on Summary and click `.fr-pdf-button` directly from Summary
        summary.selectRowContaining("Edsger Dijkstra")
        val (_, summaryPdfBytes) = capturePdfResponse(page) {
          clickPdfButton(page)
        }
        useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(summaryPdfBytes))) { pdd =>
          val text = new PDFTextStripper().getText(pdd)
          assert(text.contains("PDF_MARKER_STANDARD_EN"), s"Expected `PDF_MARKER_STANDARD_EN` from Summary PDF, got: $text")
          assert(text.contains("Edsger Dijkstra"), s"Expected `Edsger Dijkstra` in Summary PDF, got: $text")
        }

        // Switch Summary version dropdown from `Version 2` to `Version 1` -> reloads `/summary?form-version=1`
        val v1OptionValue =
          versionSelect
            .locator("option")
            .all()
            .asScala
            .find(_.innerText().trimAllToEmpty.endsWith("1"))
            .map(_.getAttribute("value"))
            .getOrElse(throw new NoSuchElementException("Expected `Version 1` option in `.fr-summary-form-version select`"))
        navigateViaActionAndWaitForXForms(page, "form-version=1") {
          versionSelect.selectOption(v1OptionValue)
        }
        val summaryV1 = SummaryPage(FormRunnerWindow(page))
        eventually(200.millis, 10.seconds) {
          assert(summaryV1.rows.count() == 1)
          assert(summaryV1.resultsText.contains("Blaise Pascal"))
          assert(! summaryV1.resultsText.contains("Edsger Dijkstra"))
        }

        // Clicking `New` while Summary is on `v1` navigates to `/new?form-version=1`, and `Summary` returns to `?form-version=1`
        navigateViaActionAndWaitForXForms(page, "/fr/e2e-pdf-multi/multi-template/new?form-version=1") {
          page.locator(".fr-buttons .fr-new-button button").first().click()
        }
        assert(
          page.locator("[id$='reviewer-code-control']").count() == 0,
          "Expected v2-only `reviewer-code` control to be absent on `/new?form-version=1`"
        )

        navigateViaActionAndWaitForXForms(page, "/fr/e2e-pdf-multi/multi-template/summary?form-version=1") {
          page.locator(".fr-buttons .fr-summary-button button").first().click()
        }
        assertNoXFormsErrorDialog(page)
      }
    }

    it("imports multi-version, Named Ranges, and 250-row batch `.xlsx` workbooks, and exports `.xlsx` from Form Builder, Detail, `/export`, and `/fr/service/.../excel-export`") {
      // 1. Form Builder `Excel Export` split-button action (`form-definition-xhtml-export|excel-export|xml-export`)
      withNewFormBuilderForm(
        appNameOpt  = Some("e2e-excel"),
        formNameOpt = Some("fb-export-check"),
        titleOpt    = Some("FB Excel Export Check")
      ) { window =>
        val fb   = FormBuilderPage(window)
        val page = fb.page
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")
        waitForVisible(page.locator("[id$='control-1-control']"))

        val exportGroupToggle = waitForVisible(
          page.locator(".fr-buttons .btn-group:has(.fr-form-definition-xhtml-export-button) .dropdown-toggle").first()
        )
        exportGroupToggle.click()
        val fbExcelLink = waitForVisible(page.locator(".fr-buttons a.fr-excel-export-button").first())

        val (fbExportFilename, fbExportBytes) = capturePopupOrPageDownloadBytes(page) {
          fbExcelLink.click()
        }
        assert(fbExportFilename.toLowerCase.endsWith(".xlsx"), s"Expected `.xlsx` filename from FB export, got `$fbExportFilename`")
        useAndClose(new XSSFWorkbook(new ByteArrayInputStream(fbExportBytes))) { wb =>
          assert(wb.getName("control_1") ne null, "Expected Named Range `control_1` in Form Builder Excel export")
        }
        assertNoXFormsErrorDialog(page)
      }

      // 2. Detail `excel-export`, `/fr/.../export` (`oxf.fr.export.page.enable` 403 vs. 200, blank vs. `<docId>`,
      //    `export-initialize-form=true` vs. `false`), and `/fr/service/.../excel-export` REST service
      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-excel",
        form      = "export-disabled",
        xhtml     = buildNamedRangesExportFormXhtml("export-disabled")
      )
      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-excel",
        form      = "export-enabled",
        xhtml     = buildNamedRangesExportFormXhtml("export-enabled")
      )

      val sampleExportDataXml =
        """<?xml version="1.0" encoding="UTF-8"?>
          |<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
          |  <part-section>
          |    <part-number>BOLT-42</part-number>
          |    <unit-price>99</unit-price>
          |    <init-tag>SAVED-TAG</init-tag>
          |  </part-section>
          |</form>""".stripMargin

      for (formName <- List("export-disabled", "export-enabled")) {
        val st = RestSeedSupport.putFormData(
          serverUrl  = resolvedOrbeonServerUrl,
          app        = "e2e-excel",
          form       = formName,
          documentId = "doc-exp-1",
          dataXml    = sampleExportDataXml
        )
        assert(st == 201 || st == 204)
      }

      // When `oxf.fr.export.page.enable` is `false` (default): data & initialized `/export` return 403, while blank `/export`
      // and `/fr/service/.../excel-export/<docId>` succeed with 200
      val (disabledDocStatus, _, _)  = RestSeedSupport.getBytes(resolvedOrbeonServerUrl, "/fr/e2e-excel/export-disabled/export/doc-exp-1")
      val (disabledInitStatus, _, _) = RestSeedSupport.getBytes(resolvedOrbeonServerUrl, "/fr/e2e-excel/export-disabled/export?export-initialize-form=true")
      assert(disabledDocStatus == 403,  s"Expected 403 on `/export/<docId>` when `export.page.enable = false`, got $disabledDocStatus")
      assert(disabledInitStatus == 403, s"Expected 403 on `/export?export-initialize-form=true` when `export.page.enable = false`, got $disabledInitStatus")

      val (serviceStatus, _, serviceXlsxBytes) =
        RestSeedSupport.getBytes(resolvedOrbeonServerUrl, "/fr/service/e2e-excel/export-disabled/excel-export/doc-exp-1")
      assert(serviceStatus == 200, s"Expected 200 from `/fr/service/.../excel-export/<docId>`, got $serviceStatus")
      assert(readNamedRangeValue(serviceXlsxBytes, "part_number") == "BOLT-42")
      assert(readNamedRangeValue(serviceXlsxBytes, "unit_price") == "99")

      // When `oxf.fr.export.page.enable.e2e-excel.export-enabled = true`: compare blank vs. `export-initialize-form=true` vs. `<docId>`
      val (blankStatus, _, blankTemplateXlsxBytes) =
        RestSeedSupport.getBytes(resolvedOrbeonServerUrl, "/fr/e2e-excel/export-enabled/export?export-initialize-form=false")
      assert(blankStatus == 200)
      assert(readNamedRangeValue(blankTemplateXlsxBytes, "init_tag") == "", "Expected uninitialized blank export `init_tag` to be empty")

      val (initStatus, _, initializedXlsxBytes) =
        RestSeedSupport.getBytes(resolvedOrbeonServerUrl, "/fr/e2e-excel/export-enabled/export?export-initialize-form=true")
      assert(initStatus == 200)
      assert(
        readNamedRangeValue(initializedXlsxBytes, "init_tag") == "INITIALIZED-BY-XFORMS",
        s"Expected `export-initialize-form=true` to evaluate `xxf:default`, got `${readNamedRangeValue(initializedXlsxBytes, "init_tag")}`"
      )

      val (docPageStatus, _, docPageXlsxBytes) =
        RestSeedSupport.getBytes(resolvedOrbeonServerUrl, "/fr/e2e-excel/export-enabled/export/doc-exp-1")
      assert(docPageStatus == 200)
      assert(readNamedRangeValue(docPageXlsxBytes, "part_number") == "BOLT-42")
      assert(readNamedRangeValue(docPageXlsxBytes, "init_tag") == "SAVED-TAG")

      // Browser Detail page `.fr-excel-export-button`
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "detail-excel-export"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-excel/export-enabled/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fillField(frPage.inputByName("part-number"), "GEAR-88", xf.ajaxServer)
        fillField(frPage.inputByName("unit-price"),  "145",     xf.ajaxServer)

        val (detailExportFilename, detailExportBytes) = capturePopupOrPageDownloadBytes(page) {
          page.locator("button.fr-excel-export-button:visible, .fr-excel-export-button button:visible").first().click()
        }
        assert(detailExportFilename.toLowerCase.endsWith(".xlsx"))
        assert(readNamedRangeValue(detailExportBytes, "part_number") == "GEAR-88")
        assert(readNamedRangeValue(detailExportBytes, "unit_price") == "145")
        assertNoXFormsErrorDialog(page)
      }

      if (Version.isPE) {
        // 3a. Named Ranges `.xlsx` round-trip Import (`?allowed-formats=excel-named-ranges` -> Validate -> Review Data -> Save)
        val populatedNamedRangesXlsx = populateNamedRangesWorkbook(
          templateBytes = blankTemplateXlsxBytes,
          updates       = Map(
            "part_number" -> "NAMED-RANGE-555",
            "unit_price"  -> "321"
          )
        )

        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "excel-named-ranges-import"
        ) { page =>
          val (impRes, xfImp) = navigateToXFormsPage(
            page,
            "/fr/e2e-excel/export-enabled/import?allowed-formats=excel-named-ranges"
          )
          assert(impRes.status() == 200)
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          val fileInput = page.locator("input.xforms-upload-select[type='file']").first()
          fileInput.setInputFiles(
            new FilePayload(
              "part-named-ranges.xlsx",
              "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
              populatedNamedRangesXlsx
            )
          )
          xfImp.ajaxServer.waitForAllEventsProcessed()

          val validateBtn = waitForVisible(page.locator("[id*='fr-button-wizard-next'] button:visible").first())
          eventually(200.millis, 10.seconds) {
            assert(! validateBtn.isDisabled())
          }
          validateBtn.click()
          xfImp.ajaxServer.waitForAllEventsProcessed()

          // Wait for Named Ranges validation success callout and `Review Data` submit button
          waitForVisible(page.locator(".fr-import-validation-details .fr-callout-success"), timeoutMsOpt = Some(30000.0))
          val reviewDataBtn = waitForVisible(
            page.locator(".xforms-submit button:visible, .xforms-submit input[type='submit']:visible").first()
          )
          eventually(200.millis, 10.seconds) {
            assert(! reviewDataBtn.isDisabled())
          }

          // `fr-import-submit-new-form-submission` (`replace="all"`) forwards internally on the server
          // to render the target `/new` Detail form populated with the imported Named Ranges values
          PlaywrightLocatorSupport.suppressBeforeUnload(page)
          reviewDataBtn.click()
          waitForVisible(page.locator("[id$='part-number-control']"), timeoutMsOpt = Some(30000.0))
          page.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined'")
          val xfNew = XFormsWindow(page)
          xfNew.ajaxServer.waitForAllEventsProcessed()
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          val frNew = FormRunnerPage(FormRunnerWindow(page))
          assert(frNew.inputByName("part-number").inputValue() == "NAMED-RANGE-555")
          assert(frNew.inputByName("unit-price").inputValue() == "321")

          frNew.clickProcessButtonByClass("fr-save-final-button")
          val (sumRes, _) = navigateToXFormsPage(page, "/fr/e2e-excel/export-enabled/summary")
          assert(sumRes.status() == 200)
          val summary = SummaryPage(FormRunnerWindow(page))
          eventually(200.millis, 10.seconds) {
            assert(summary.resultsText.contains("NAMED-RANGE-555"))
          }
          assertNoXFormsErrorDialog(page)
        }

        // 3b. Multi-Version (`v1` vs `v2`) + 250-Row Batch Import (`245` valid + `5` invalid rows)
        val v1Fields = List(
          RestSeedSupport.SeedField(name = "sku-code", labelEn = "SKU Code", required = true, inSummary = true),
          RestSeedSupport.SeedField(name = "qty",      labelEn = "Quantity", required = true, xsdTypeOpt = Some("xf:integer"), inSummary = true)
        )
        val v2Fields = v1Fields :+ RestSeedSupport.SeedField(name = "warehouse-bin", labelEn = "Warehouse Bin", required = true, inSummary = true)

        RestSeedSupport.publishFormDefinition(
          serverUrl   = resolvedOrbeonServerUrl,
          app         = "e2e-excel",
          form        = "versioned-batch",
          titleEn     = "Versioned Batch Import v1",
          sections    = List(RestSeedSupport.SeedSection(name = "batch-section", labelEn = "Batch Items", fields = v1Fields)),
          formVersion = 1
        )
        RestSeedSupport.publishFormDefinition(
          serverUrl   = resolvedOrbeonServerUrl,
          app         = "e2e-excel",
          form        = "versioned-batch",
          titleEn     = "Versioned Batch Import v2",
          sections    = List(RestSeedSupport.SeedSection(name = "batch-section", labelEn = "Batch Items", fields = v2Fields)),
          formVersion = 2
        )

        val validBatchRows   = (1 to 245).toList.map(i => f"BATCH-$i%03d" -> (i % 50 + 1).toString)
        val invalidBatchRows = (1 to 5).toList.map(_ => "" -> "not-an-int")
        val batchWorkbook    = buildBatchHeadingsWorkbook(validBatchRows ++ invalidBatchRows)

        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "excel-versioned-250-row-batch-import"
        ) { page =>
          val (impRes, xfImp) = navigateToXFormsPage(page, "/fr/e2e-excel/versioned-batch/import")
          assert(impRes.status() == 200)
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          // Step 1: Version selection (`v1` vs `v2`) starts with `Upload` disabled until a target version is chosen
          val versionSection = waitForVisible(page.locator("[id$='version-section']").first())
          val uploadStepBtn  = waitForVisible(page.locator("[id*='fr-button-wizard-next'] button:visible").first())
          assert(uploadStepBtn.isDisabled(), "Expected `Upload` button to start disabled until form version is selected")

          selectDropdownOptionInScope(page, versionSection, xfImp.ajaxServer, "1")
          eventually(200.millis, 10.seconds) {
            assert(! uploadStepBtn.isDisabled(), "Expected `Upload` button to enable after selecting form version `1`")
          }
          uploadStepBtn.click()
          xfImp.ajaxServer.waitForAllEventsProcessed()

          // Step 2: Upload 250-row workbook (`input.xforms-upload-select` inside `fr:attachment` is visually hidden)
          waitForVisible(page.locator("[id$='upload-section']").first())
          val fileInput = page.locator("input.xforms-upload-select[type='file']").first()
          fileInput.setInputFiles(
            new FilePayload(
              "batch-250.xlsx",
              "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
              batchWorkbook
            )
          )
          xfImp.ajaxServer.waitForAllEventsProcessed()

          val validateBtn = waitForVisible(page.locator("[id*='fr-button-wizard-next'] button:visible").first())
          eventually(200.millis, 10.seconds) {
            assert(! validateBtn.isDisabled())
          }
          validateBtn.click()
          xfImp.ajaxServer.waitForAllEventsProcessed()

          // Step 3: Wait for 250-row batch validation to complete (245 valid, 5 invalid; `fr:number` renders readonly `<input>` values)
          waitForVisible(page.locator("table.fr-import-errors-table"), timeoutMsOpt = Some(60000.0))
          val statValues =
            page
              .locator("[id*='validate-section'] .xbl-fr-number input:visible")
              .all()
              .asScala
              .map(_.inputValue().trimAllToEmpty)
              .toList
          assert(statValues.contains("250"), s"Expected `250` total rows in `fr:number` stats, got: $statValues")
          assert(statValues.contains("245"), s"Expected `245` valid rows in `fr:number` stats, got: $statValues")
          assert(statValues.contains("5"),   s"Expected `5` invalid rows in `fr:number` stats, got: $statValues")

          val importBtn = waitForVisible(page.locator("[id*='fr-button-wizard-next'] button:visible").first())
          eventually(200.millis, 10.seconds) {
            assert(! importBtn.isDisabled())
          }
          importBtn.click()
          xfImp.ajaxServer.waitForAllEventsProcessed()

          // Step 4: Wait for 245-row batch import completion callout (245 imported, 5 skipped)
          val completeCallout = waitForVisible(
            page.locator("[id*='import-section'] .fr-callout-success"),
            timeoutMsOpt = Some(90000.0)
          )
          val completionText = completeCallout.innerText()
          assert(completionText.contains("245"), s"Expected 245 imported records in completion callout, got: $completionText")
          assert(completionText.contains("5"),   s"Expected 5 skipped records in completion callout, got: $completionText")

          // Verify all 245 records landed in `form-version=1` while `form-version=2` remains empty
          val (sumV1Res, _) = navigateToXFormsPage(page, "/fr/e2e-excel/versioned-batch/summary?form-version=1")
          assert(sumV1Res.status() == 200)
          val summaryV1 = SummaryPage(FormRunnerWindow(page))
          eventually(200.millis, 15.seconds) {
            assert(summaryV1.totalCountText.contains("245"), s"Expected `245` total count on v1 Summary, got `${summaryV1.totalCountText}`")
          }

          val (sumV2Res, _) = navigateToXFormsPage(page, "/fr/e2e-excel/versioned-batch/summary?form-version=2")
          assert(sumV2Res.status() == 200)
          val summaryV2 = SummaryPage(FormRunnerWindow(page))
          assert(summaryV2.rows.count() == 0, s"Expected 0 records in v2 Summary, got ${summaryV2.rows.count()}")
          assertNoXFormsErrorDialog(page)
        }
      }
    }
  }

  private object Private {

    case class ExtractedPart(
      contentType: String,
      filenameOpt: Option[String],
      bytes      : Array[Byte]
    )

    def fillField(input: Locator, value: String, ajax: AjaxServer): Unit = {
      input.fill(value)
      input.blur()
      ajax.waitForAllEventsProcessed()
    }

    def clickPdfButton(page: Page): Unit =
      page.locator("button.fr-pdf-button:visible, .fr-pdf-button button:visible").first().click()

    def clickTiffButton(page: Page): Unit =
      page.locator("button.fr-tiff-button:visible, .fr-tiff-button button:visible").first().click()

    def navigateViaActionAndWaitForXForms(
      page                : Page,
      expectedUrlSubstring: String
    )(
      trigger             : => Unit
    ): XFormsWindow = {
      PlaywrightLocatorSupport.suppressBeforeUnload(page)
      trigger
      waitForUrlContaining(page, expectedUrlSubstring)
      page.waitForSelector(".orbeon")
      page.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined'")
      val xf = XFormsWindow(page)
      xf.ajaxServer.waitForAllEventsProcessed()
      PlaywrightLocatorSupport.suppressBeforeUnload(page)
      xf
    }

    def selectDropdownOptionInScope(
      page       : Page,
      scope      : Locator,
      ajaxServer : AjaxServer,
      optionValue: String
    ): Unit = {
      val nativeSelect = scope.locator("select:visible")
      if (nativeSelect.count() > 0) {
        nativeSelect.first().selectOption(new SelectOption().setLabel(optionValue))
        ajaxServer.waitForAllEventsProcessed()
      } else {
        val trigger = waitForVisible(scope.locator(".fr-select1-picker-trigger").first())
        val popover = SelectPickerSupport.openSinglePopover(page, trigger)
        SelectPickerSupport.popoverItemWithText(popover, optionValue).click()
        ajaxServer.waitForAllEventsProcessed()
      }
    }

    def assertValidDecodedTiff(bytes: Array[Byte], contextLabel: String): Unit = {
      assert(isTiffBytes(bytes), s"Expected `$contextLabel` to start with TIFF magic bytes (`II*\\0` or `MM\\0*`)")
      val img = useAndClose(new ByteArrayInputStream(bytes))(ImageIO.read)
      assert(img ne null, s"Expected `ImageIO.read` to decode `$contextLabel` into a non-null `BufferedImage`")
      assert(
        img.getWidth > 400 && img.getHeight > 400,
        s"Expected `$contextLabel` pixel dimensions > 400x400, got ${img.getWidth}x${img.getHeight}"
      )
    }

    def withGreenMailServer[T](port: Int)(body: GreenMail => T): T = {
      val setup     = new ServerSetup(port, "0.0.0.0", ServerSetup.PROTOCOL_SMTP)
      setup.setServerStartupTimeout(10000L)
      val greenMail = new GreenMail(setup)
      greenMail.start()
      try {
        body(greenMail)
      } finally {
        greenMail.stop()
      }
    }

    def collectMimeParts(part: Part): List[ExtractedPart] = {
      val ct          = Option(part.getContentType).getOrElse("").toLowerCase
      val filenameOpt = Option(part.getFileName).flatMap(_.trimAllToOpt)
      part.getContent match {
        case mp: Multipart =>
          (0 until mp.getCount).toList.flatMap(idx => collectMimeParts(mp.getBodyPart(idx)))
        case s: String =>
          List(ExtractedPart(ct, filenameOpt, s.getBytes(StandardCharsets.UTF_8)))
        case is: InputStream =>
          val bytes = useAndClose(is)(_.readAllBytes())
          List(ExtractedPart(ct, filenameOpt, bytes))
        case _: MimeMessage =>
          Nil
        case _ =>
          val bytes = useAndClose(part.getInputStream)(_.readAllBytes())
          List(ExtractedPart(ct, filenameOpt, bytes))
      }
    }

    /**
      * Build a 1-page PDF template containing both a static banner marker and an AcroForm text field
      * (`<section-name>$<control-name>`) stamped by `PDFTemplateProcessor`.
      */
    def createAcroFormPdfTemplateBytes(
      bannerText: String,
      fieldName : String,
      landscape : Boolean
    ): Array[Byte] = {
      val baos     = new ByteArrayOutputStream()
      val pageSize =
        if (landscape)
          new OpenPdfRectangle(OpenPdfPageSize.LETTER.getHeight, OpenPdfPageSize.LETTER.getWidth)
        else
          OpenPdfPageSize.LETTER
      val doc      = new OpenPdfDocument(pageSize)
      val writer   = OpenPdfWriter.getInstance(doc, baos)
      doc.open()
      try {
        doc.add(new OpenPdfParagraph(bannerText))
        val tf = new OpenPdfTextField(
          writer,
          new OpenPdfRectangle(50f, pageSize.getHeight - 140f, 380f, pageSize.getHeight - 105f),
          fieldName
        )
        writer.addAnnotation(tf.getTextField)
      } finally {
        doc.close()
      }
      baos.toByteArray
    }

    def readNamedRangeValue(xlsxBytes: Array[Byte], rangeName: String): String =
      useAndClose(new XSSFWorkbook(new ByteArrayInputStream(xlsxBytes))) { wb =>
        val named = wb.getName(rangeName)
        assert(named ne null, s"Expected Named Range `$rangeName` in exported workbook")
        val ref       = new CellReference(named.getRefersToFormula)
        val sheet     = wb.getSheet(ref.getSheetName)
        val row       = Option(sheet.getRow(ref.getRow)).orNull
        val cell      = if (row ne null) row.getCell(ref.getCol.toInt) else null
        val formatter = new DataFormatter()
        if (cell eq null) "" else formatter.formatCellValue(cell).trimAllToEmpty
      }

    def populateNamedRangesWorkbook(
      templateBytes: Array[Byte],
      updates      : Map[String, String]
    ): Array[Byte] =
      useAndClose(new XSSFWorkbook(new ByteArrayInputStream(templateBytes))) { wb =>
        updates.foreach { case (rangeName, newValue) =>
          val named = wb.getName(rangeName)
          assert(named ne null, s"Expected Named Range `$rangeName` in template workbook")
          val ref   = new CellReference(named.getRefersToFormula)
          val sheet = wb.getSheet(ref.getSheetName)
          val row   = Option(sheet.getRow(ref.getRow)).getOrElse(sheet.createRow(ref.getRow))
          val cell  = Option(row.getCell(ref.getCol.toInt)).getOrElse(row.createCell(ref.getCol.toInt))
          cell.setCellValue(newValue)
        }
        val baos = new ByteArrayOutputStream()
        wb.write(baos)
        baos.toByteArray
      }

    def buildBatchHeadingsWorkbook(rows: List[(String, String)]): Array[Byte] =
      useAndClose(new XSSFWorkbook()) { wb =>
        val _     = wb.getSharedStringSource
        val sheet = wb.createSheet("Batch")
        val hdr   = sheet.createRow(0)
        hdr.createCell(0).setCellValue("sku-code")
        hdr.createCell(1).setCellValue("qty")

        rows.zipWithIndex.foreach { case ((sku, qty), idx) =>
          val row = sheet.createRow(idx + 1)
          row.createCell(0).setCellValue(sku)
          row.createCell(1).setCellValue(qty)
        }

        val baos = new ByteArrayOutputStream()
        wb.write(baos)
        baos.toByteArray
      }

    val AutoTiffEmailFormXhtml: String =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<xh:html
        |    xmlns:xh="http://www.w3.org/1999/xhtml"
        |    xmlns:xf="http://www.w3.org/2002/xforms"
        |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
        |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        |  <xh:head>
        |    <xh:title>Automatic TIFF and Email Form</xh:title>
        |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
        |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
        |        <form>
        |          <main-section>
        |            <main-grid>
        |              <doc-code/>
        |              <customer-name/>
        |              <recipient-email/>
        |            </main-grid>
        |          </main-section>
        |        </form>
        |      </xf:instance>
        |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
        |        <xf:bind id="main-section-bind" name="main-section" ref="main-section">
        |          <xf:bind id="main-grid-bind" name="main-grid" ref="main-grid">
        |            <xf:bind id="doc-code-bind" name="doc-code" ref="doc-code" required="true()"/>
        |            <xf:bind id="customer-name-bind" name="customer-name" ref="customer-name" required="true()"/>
        |            <xf:bind id="recipient-email-bind" name="recipient-email" ref="recipient-email" type="xf:email"/>
        |          </xf:bind>
        |        </xf:bind>
        |      </xf:bind>
        |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
        |        <metadata>
        |          <application-name>e2e-tiff</application-name>
        |          <form-name>auto-tiff</form-name>
        |          <title xml:lang="en">Automatic TIFF and Email Form</title>
        |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
        |          <email>
        |            <templates>
        |              <template name="default" xml:lang="en">
        |                <headers>
        |                  <header name="to" type="control-value">recipient-email</header>
        |                </headers>
        |                <subject>TIFF Notification</subject>
        |                <body mediatype="text/plain">TIFF document attached</body>
        |                <attach pdf="false" xml="false"/>
        |                <exclude-from-all-control-values/>
        |              </template>
        |            </templates>
        |            <parameters/>
        |          </email>
        |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"main-section"}],"newGridElem":{"value":"main-grid"},"afterElem":null,"content":[{"value":"doc-code"},{"value":"customer-name"},{"value":"recipient-email"}],"topLevel":true}]}</migration>
        |        </metadata>
        |      </xf:instance>
        |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
        |        <attachments/>
        |      </xf:instance>
        |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
        |        <resources>
        |          <resource xml:lang="en">
        |            <main-section><label>Main Details</label></main-section>
        |            <doc-code><label>Document Code</label><hint/></doc-code>
        |            <customer-name><label>Customer Name</label><hint/></customer-name>
        |            <recipient-email><label>Recipient Email</label><hint/></recipient-email>
        |          </resource>
        |        </resources>
        |      </xf:instance>
        |    </xf:model>
        |  </xh:head>
        |  <xh:body>
        |    <fr:view>
        |      <fr:body>
        |        <fr:section id="main-section-section" bind="main-section-bind">
        |          <xf:label ref="$form-resources/main-section/label"/>
        |          <fr:grid id="main-grid-grid" bind="main-grid-bind">
        |            <fr:c x="1" y="1" w="4">
        |              <xf:input id="doc-code-control" bind="doc-code-bind" class="fr-summary fr-search">
        |                <xf:label ref="$form-resources/doc-code/label"/>
        |                <xf:hint ref="$form-resources/doc-code/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="5" y="1" w="4">
        |              <xf:input id="customer-name-control" bind="customer-name-bind" class="fr-summary fr-search">
        |                <xf:label ref="$form-resources/customer-name/label"/>
        |                <xf:hint ref="$form-resources/customer-name/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="9" y="1" w="4">
        |              <xf:input id="recipient-email-control" bind="recipient-email-bind" class="fr-email-recipient">
        |                <xf:label ref="$form-resources/recipient-email/label"/>
        |                <xf:hint ref="$form-resources/recipient-email/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |          </fr:grid>
        |        </fr:section>
        |      </fr:body>
        |    </fr:view>
        |  </xh:body>
        |</xh:html>""".stripMargin

    def buildTemplateTiffFormXhtml(templateBinPath: String, templateSize: Int): String =
      s"""<?xml version="1.0" encoding="UTF-8"?>
         |<xh:html
         |    xmlns:xh="http://www.w3.org/1999/xhtml"
         |    xmlns:xf="http://www.w3.org/2002/xforms"
         |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
         |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
         |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
         |  <xh:head>
         |    <xh:title>PDF Template TIFF Form</xh:title>
         |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
         |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
         |        <form>
         |          <main-section>
         |            <main-grid>
         |              <doc-code/>
         |            </main-grid>
         |          </main-section>
         |        </form>
         |      </xf:instance>
         |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
         |        <xf:bind id="main-section-bind" name="main-section" ref="main-section">
         |          <xf:bind id="main-grid-bind" name="main-grid" ref="main-grid">
         |            <xf:bind id="doc-code-bind" name="doc-code" ref="doc-code" required="true()"/>
         |          </xf:bind>
         |        </xf:bind>
         |      </xf:bind>
         |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
         |        <metadata>
         |          <application-name>e2e-tiff</application-name>
         |          <form-name>template-tiff</form-name>
         |          <title xml:lang="en">PDF Template TIFF Form</title>
         |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
         |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"main-section"}],"newGridElem":{"value":"main-grid"},"afterElem":null,"content":[{"value":"doc-code"}],"topLevel":true}]}</migration>
         |        </metadata>
         |      </xf:instance>
         |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
         |        <attachments>
         |          <pdf name="" lang="en" filename="template.pdf" mediatype="application/pdf" size="$templateSize">$templateBinPath</pdf>
         |        </attachments>
         |      </xf:instance>
         |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
         |        <resources>
         |          <resource xml:lang="en">
         |            <main-section><label>Main Section</label></main-section>
         |            <doc-code><label>Document Code</label><hint/></doc-code>
         |          </resource>
         |        </resources>
         |      </xf:instance>
         |    </xf:model>
         |  </xh:head>
         |  <xh:body>
         |    <fr:view>
         |      <fr:body>
         |        <fr:section id="main-section-section" bind="main-section-bind">
         |          <xf:label ref="$$form-resources/main-section/label"/>
         |          <fr:grid id="main-grid-grid" bind="main-grid-bind">
         |            <fr:c x="1" y="1" w="12">
         |              <xf:input id="doc-code-control" bind="doc-code-bind" class="fr-summary fr-search">
         |                <xf:label ref="$$form-resources/doc-code/label"/>
         |                <xf:hint ref="$$form-resources/doc-code/hint"/>
         |                <xf:alert ref="$$fr-resources/detail/labels/alert"/>
         |              </xf:input>
         |            </fr:c>
         |          </fr:grid>
         |        </fr:section>
         |      </fr:body>
         |    </fr:view>
         |  </xh:body>
         |</xh:html>""".stripMargin

    def buildMultiTemplateFormXhtml(
      includeV2Field: Boolean,
      stdEn         : (String, Int),
      stdFr         : (String, Int),
      advEn         : (String, Int)
    ): String = {
      val v2InstanceElem = if (includeV2Field) "<reviewer-code/>" else ""
      val v2BindElem     = if (includeV2Field) """<xf:bind id="reviewer-code-bind" name="reviewer-code" ref="reviewer-code"/>""" else ""
      val v2Migration    = if (includeV2Field) """[{"value":"applicant-name"},{"value":"reviewer-code"}]""" else """[{"value":"applicant-name"}]"""
      val v2ResEn        = if (includeV2Field) "<reviewer-code><label>Reviewer Code</label><hint/></reviewer-code>" else ""
      val v2ResFr        = if (includeV2Field) "<reviewer-code><label>Code réviseur</label><hint/></reviewer-code>" else ""
      val v2ControlXml   =
        if (includeV2Field)
          """<fr:c x="7" y="1" w="6">
            |  <xf:input id="reviewer-code-control" bind="reviewer-code-bind" class="fr-summary fr-search">
            |    <xf:label ref="$form-resources/reviewer-code/label"/>
            |    <xf:hint ref="$form-resources/reviewer-code/hint"/>
            |    <xf:alert ref="$fr-resources/detail/labels/alert"/>
            |  </xf:input>
            |</fr:c>""".stripMargin
        else
          ""

      s"""<?xml version="1.0" encoding="UTF-8"?>
         |<xh:html
         |    xmlns:xh="http://www.w3.org/1999/xhtml"
         |    xmlns:xf="http://www.w3.org/2002/xforms"
         |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
         |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
         |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
         |  <xh:head>
         |    <xh:title>Multi-Template PDF Form</xh:title>
         |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
         |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
         |        <form>
         |          <main-section>
         |            <main-grid>
         |              <applicant-name/>
         |              $v2InstanceElem
         |            </main-grid>
         |          </main-section>
         |        </form>
         |      </xf:instance>
         |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
         |        <xf:bind id="main-section-bind" name="main-section" ref="main-section">
         |          <xf:bind id="main-grid-bind" name="main-grid" ref="main-grid">
         |            <xf:bind id="applicant-name-bind" name="applicant-name" ref="applicant-name" required="true()"/>
         |            $v2BindElem
         |          </xf:bind>
         |        </xf:bind>
         |      </xf:bind>
         |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
         |        <metadata>
         |          <application-name>e2e-pdf-multi</application-name>
         |          <form-name>multi-template</form-name>
         |          <title xml:lang="en">Multi-Template PDF Form</title>
         |          <title xml:lang="fr">Formulaire PDF multi-modèles</title>
         |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
         |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"main-section"}],"newGridElem":{"value":"main-grid"},"afterElem":null,"content":$v2Migration,"topLevel":true}]}</migration>
         |        </metadata>
         |      </xf:instance>
         |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
         |        <attachments>
         |          <pdf name="standard" lang="en" filename="standard-en.pdf" mediatype="application/pdf" size="${stdEn._2}">${stdEn._1}</pdf>
         |          <pdf name="standard" lang="fr" filename="standard-fr.pdf" mediatype="application/pdf" size="${stdFr._2}">${stdFr._1}</pdf>
         |          <pdf name="advanced" lang="en" filename="advanced-en.pdf" mediatype="application/pdf" size="${advEn._2}">${advEn._1}</pdf>
         |        </attachments>
         |      </xf:instance>
         |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
         |        <resources>
         |          <resource xml:lang="en">
         |            <main-section><label>Applicant Section</label></main-section>
         |            <applicant-name><label>Applicant Name</label><hint/></applicant-name>
         |            $v2ResEn
         |          </resource>
         |          <resource xml:lang="fr">
         |            <main-section><label>Section candidat</label></main-section>
         |            <applicant-name><label>Nom du candidat</label><hint/></applicant-name>
         |            $v2ResFr
         |          </resource>
         |        </resources>
         |      </xf:instance>
         |    </xf:model>
         |  </xh:head>
         |  <xh:body>
         |    <fr:view>
         |      <fr:body>
         |        <fr:section id="main-section-section" bind="main-section-bind">
         |          <xf:label ref="$$form-resources/main-section/label"/>
         |          <fr:grid id="main-grid-grid" bind="main-grid-bind">
         |            <fr:c x="1" y="1" w="6">
         |              <xf:input id="applicant-name-control" bind="applicant-name-bind" class="fr-summary fr-search">
         |                <xf:label ref="$$form-resources/applicant-name/label"/>
         |                <xf:hint ref="$$form-resources/applicant-name/hint"/>
         |                <xf:alert ref="$$fr-resources/detail/labels/alert"/>
         |              </xf:input>
         |            </fr:c>
         |            $v2ControlXml
         |          </fr:grid>
         |        </fr:section>
         |      </fr:body>
         |    </fr:view>
         |  </xh:body>
         |</xh:html>""".stripMargin
    }

    def buildNamedRangesExportFormXhtml(formName: String): String =
      s"""<?xml version="1.0" encoding="UTF-8"?>
         |<xh:html
         |    xmlns:xh="http://www.w3.org/1999/xhtml"
         |    xmlns:xf="http://www.w3.org/2002/xforms"
         |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
         |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
         |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
         |  <xh:head>
         |    <xh:title>Excel Named Ranges Export ($formName)</xh:title>
         |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
         |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
         |        <form>
         |          <part-section>
         |            <part-grid>
         |              <part-number/>
         |              <unit-price/>
         |              <init-tag/>
         |            </part-grid>
         |          </part-section>
         |        </form>
         |      </xf:instance>
         |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
         |        <xf:bind id="part-section-bind" name="part-section" ref="part-section">
         |          <xf:bind id="part-grid-bind" name="part-grid" ref="part-grid">
         |            <xf:bind id="part-number-bind" name="part-number" ref="part-number" required="true()"/>
         |            <xf:bind id="unit-price-bind" name="unit-price" ref="unit-price" type="xf:integer"/>
         |            <xf:bind id="init-tag-bind" name="init-tag" ref="init-tag" xxf:default="'INITIALIZED-BY-XFORMS'"/>
         |          </xf:bind>
         |        </xf:bind>
         |      </xf:bind>
         |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
         |        <metadata>
         |          <application-name>e2e-excel</application-name>
         |          <form-name>$formName</form-name>
         |          <title xml:lang="en">Excel Named Ranges Export ($formName)</title>
         |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
         |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"part-section"}],"newGridElem":{"value":"part-grid"},"afterElem":null,"content":[{"value":"part-number"},{"value":"unit-price"},{"value":"init-tag"}],"topLevel":true}]}</migration>
         |        </metadata>
         |      </xf:instance>
         |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
         |        <attachments/>
         |      </xf:instance>
         |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
         |        <resources>
         |          <resource xml:lang="en">
         |            <part-section><label>Part Details</label></part-section>
         |            <part-number><label>Part Number</label><hint/></part-number>
         |            <unit-price><label>Unit Price</label><hint/></unit-price>
         |            <init-tag><label>Initialization Tag</label><hint/></init-tag>
         |          </resource>
         |        </resources>
         |      </xf:instance>
         |    </xf:model>
         |  </xh:head>
         |  <xh:body>
         |    <fr:view>
         |      <fr:body>
         |        <fr:section id="part-section-section" bind="part-section-bind">
         |          <xf:label ref="$$form-resources/part-section/label"/>
         |          <fr:grid id="part-grid-grid" bind="part-grid-bind">
         |            <fr:c x="1" y="1" w="4">
         |              <xf:input id="part-number-control" bind="part-number-bind" class="fr-summary fr-search">
         |                <xf:label ref="$$form-resources/part-number/label"/>
         |                <xf:hint ref="$$form-resources/part-number/hint"/>
         |                <xf:alert ref="$$fr-resources/detail/labels/alert"/>
         |              </xf:input>
         |            </fr:c>
         |            <fr:c x="5" y="1" w="4">
         |              <xf:input id="unit-price-control" bind="unit-price-bind" class="fr-summary fr-search">
         |                <xf:label ref="$$form-resources/unit-price/label"/>
         |                <xf:hint ref="$$form-resources/unit-price/hint"/>
         |                <xf:alert ref="$$fr-resources/detail/labels/alert"/>
         |              </xf:input>
         |            </fr:c>
         |            <fr:c x="9" y="1" w="4">
         |              <xf:input id="init-tag-control" bind="init-tag-bind" class="fr-summary fr-search">
         |                <xf:label ref="$$form-resources/init-tag/label"/>
         |                <xf:hint ref="$$form-resources/init-tag/hint"/>
         |                <xf:alert ref="$$fr-resources/detail/labels/alert"/>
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
