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

import com.microsoft.playwright.options.FilePayload
import com.microsoft.playwright.{Locator, Page, Response}
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, waitForDownloadBytes, waitForVisible}
import org.orbeon.fr.*
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


/**
  * Phase 3 E2E coverage for:
  *   - Automatic PDF generation (portrait & landscape orientation, page breaks, hyperlinks, custom filenames,
  *     and `fr:handwritten-signature` canvas strokes rendered as embedded PDF images)
  *   - PDF Templates (`orbeon-demos/dmv-14` and PE `orbeon-demos/w9`)
  *   - Excel Import (`/fr/<app>/<form>/import`, `#3249`) with invalid-row diagnostics, reupload, and Summary verification
  *   - Summary Excel Export (`.xlsx` parsed via Apache POI `XSSFWorkbook`)
  */
class PdfAndExcelIntegrationE2eTest extends E2eFunSpec {

  import Private.*

  describe("PDF generation (automatic & templates) and Excel Import/Export") {

    it("renders portrait & landscape automatic PDFs (with hyperlinks, custom filenames, page breaks, and handwritten signatures) and PDF templates") {
      // 1. Portrait Automatic PDF on `orbeon-demos/bookshelf`
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "pdf-bookshelf-portrait"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/orbeon-demos/bookshelf/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fillField(frPage.inputByName("title"), "The Pragmatic Programmer", xf.ajaxServer)
        fillField(frPage.inputByName("author"), "Andrew Hunt", xf.ajaxServer)

        val (_, bookshelfPdfBytes) = capturePdfResponse(page) {
          clickPdfButton(page)
        }
        assert(bookshelfPdfBytes.length > 1000, "Expected non-empty PDF payload from Bookshelf")

        useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(bookshelfPdfBytes))) { pdd =>
          assert(pdd.getNumberOfPages >= 1)
          val mediaBox = pdd.getPage(0).getMediaBox
          assert(mediaBox.getWidth < mediaBox.getHeight, s"Expected portrait dimensions on Bookshelf PDF, got ${mediaBox.getWidth}x${mediaBox.getHeight}")

          val extractedText = new PDFTextStripper().getText(pdd)
          assert(extractedText.contains("The Pragmatic Programmer"), s"Expected book title in PDF text, got: $extractedText")
          assert(extractedText.contains("Andrew Hunt"), s"Expected book author in PDF text, got: $extractedText")
        }
        assertNoXFormsErrorDialog(page)
      }

      // 2. Landscape Automatic PDF with custom filename (`oxf.fr.detail.pdf.filename.e2e-pdf.custom-report`),
      //    multi-page break, clickable `fr:hyperlink`, and smooth-stroke `fr:handwritten-signature` canvas
      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-pdf",
        form      = "custom-report",
        xhtml     = LandscapeCustomReportFormXhtml
      )

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "pdf-landscape-signature-links"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-pdf/custom-report/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fillField(frPage.inputByName("report-code"), "Q4-2026", xf.ajaxServer)
        fillField(frPage.inputByName("summary-note"), "Quarterly Architecture Review", xf.ajaxServer)

        val sigCanvas = waitForVisible(page.locator(".fr-handwritten-signature-canvas-container canvas").first())
        PlaywrightLocatorSupport.drawSmoothStrokeOnCanvas(page, sigCanvas)
        xf.ajaxServer.waitForAllEventsProcessed()

        val (pdfUrl, customPdfBytes) = capturePdfResponse(page) {
          clickPdfButton(page)
        }
        val decodedUrl = URLDecoder.decode(pdfUrl, StandardCharsets.UTF_8)
        assert(
          decodedUrl.contains("report-Q4-2026"),
          s"Expected rendered PDF URL `$decodedUrl` to carry custom filename `report-Q4-2026`"
        )

        useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(customPdfBytes))) { pdd =>
          assert(pdd.getNumberOfPages >= 2, s"Expected CSS `page-break-before: always` to produce >= 2 pages, got ${pdd.getNumberOfPages}")
          val mediaBox = pdd.getPage(0).getMediaBox
          assert(mediaBox.getWidth > mediaBox.getHeight, s"Expected landscape dimensions on `e2e-pdf/custom-report`, got ${mediaBox.getWidth}x${mediaBox.getHeight}")

          val extractedText = new PDFTextStripper().getText(pdd)
          assert(extractedText.contains("Q4-2026"))
          assert(extractedText.contains("Quarterly Architecture Review"))
          assert(extractedText.contains("Appendix Page Two"))

          // Verify clickable URI link annotation (`https://doc.orbeon.com/form-runner`)
          val allLinkUris =
            pdd.getPages.asScala.toList.flatMap { pdPage =>
              pdPage.getAnnotations.asScala.toList.collect {
                case link: PDAnnotationLink =>
                  Option(link.getAction).collect { case uriAct: PDActionURI => uriAct.getURI }
              }.flatten
            }
          assert(
            allLinkUris.exists(_.contains("https://doc.orbeon.com/form-runner")),
            s"Expected PDF link annotation for `https://doc.orbeon.com/form-runner`, got $allLinkUris"
          )

          // Verify drawn handwritten signature was embedded as a `PDImageXObject`
          val imageCount =
            pdd.getPages.asScala.toList.map { pdPage =>
              val resources = pdPage.getResources
              if (resources eq null) 0
              else resources.getXObjectNames.asScala.count(name => resources.getXObject(name).isInstanceOf[PDImageXObject])
            }.sum
          assert(imageCount >= 1, "Expected handwritten signature stroke to embed at least 1 `PDImageXObject` in PDF")
        }
        assertNoXFormsErrorDialog(page)
      }

      // 3. PDF Template forms (`orbeon-demos/dmv-14` and PE `orbeon-demos/w9`)
      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = "pdf-template-dmv14"
      ) { page =>
        val (res, xf) = navigateToXFormsPage(page, "/fr/orbeon-demos/dmv-14/new")
        assert(res.status() == 200)
        val frPage = FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        fillField(frPage.inputByName("last-name"), "TURING", xf.ajaxServer)
        fillField(frPage.inputByName("first-name"), "ALAN", xf.ajaxServer)

        val (_, dmvPdfBytes) = capturePdfResponse(page) {
          clickPdfButton(page)
        }
        useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(dmvPdfBytes))) { pdd =>
          assert(pdd.getNumberOfPages >= 1)
          val extractedText = new PDFTextStripper().getText(pdd)
          assert(extractedText.contains("TURING") || pdd.getDocumentCatalog.getAcroForm != null)
        }
        assertNoXFormsErrorDialog(page)
      }

      if (Version.isPE) {
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "pdf-template-w9"
        ) { page =>
          // `orbeon-demos/w9` exposes `edit pdf` in `/view` mode (`oxf.fr.detail.buttons.view.orbeon-demos.w9`)
          val (res, _) = navigateToXFormsPage(page, "/fr/orbeon-demos/w9/view/4a83b4cf2b905fbe105d7e57ddc5597b5e78c0a3")
          assert(res.status() == 200)
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          val (_, w9PdfBytes) = capturePdfResponse(page) {
            clickPdfButton(page)
          }
          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(w9PdfBytes))) { pdd =>
            assert(pdd.getNumberOfPages >= 4, s"Expected 4+ pages in rendered IRS W-9 PDF template, got ${pdd.getNumberOfPages}")
            val extractedText = new PDFTextStripper().getText(pdd)
            assert(extractedText.contains("Benjamin Franklin") || extractedText.contains("Form W-9") || pdd.getDocumentCatalog.getAcroForm != null)
          }
          assertNoXFormsErrorDialog(page)
        }
      }
    }

    it("imports `.xlsx` workbooks with invalid-row diagnostics (#3249), lists imported records on Summary, and exports `.xlsx` via POI") {
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-excel",
        form      = "allow-invalid",
        titleEn   = "E2E Excel Inventory",
        sections  = List(
          RestSeedSupport.SeedSection(
            name    = "inventory-section",
            labelEn = "Inventory Items",
            fields  = List(
              RestSeedSupport.SeedField(
                name        = "item-code",
                labelEn     = "Item Code",
                required    = true,
                inSummary   = true
              ),
              RestSeedSupport.SeedField(
                name        = "quantity",
                labelEn     = "Quantity",
                required    = true,
                xsdTypeOpt  = Some("xf:integer"),
                inSummary   = true,
                constraints = List(
                  RestSeedSupport.SeedConstraint(
                    id      = "positive-qty",
                    level   = "error",
                    xpath   = "not(. castable as xs:integer) or xs:integer(.) gt 0",
                    alertEn = "Quantity must be positive"
                  )
                )
              )
            )
          )
        )
      )

      if (! Version.isPE) {
        withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "excel-import-ce-404") { page =>
          val res = page.navigate(resolvedOrbeonServerUrl + "/fr/e2e-excel/allow-invalid/import")
          assert(res.status() == 404, s"Expected `/import` to return 404 on CE, got ${res.status()}")
        }
      } else {
        val mixedWorkbookBytes = buildInventoryWorkbook(
          List(
            "SKU-100" -> "5",
            "SKU-200" -> "12",
            ""        -> "-3"
          )
        )
        val cleanWorkbookBytes = buildInventoryWorkbook(
          List(
            "SKU-100" -> "5",
            "SKU-200" -> "12"
          )
        )

        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "excel-import-and-export"
        ) { page =>
          val (importRes, xfImport) = navigateToXFormsPage(page, "/fr/e2e-excel/allow-invalid/import")
          assert(importRes.status() == 200)
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          // 1. Upload workbook containing 2 valid rows + 1 invalid row
          val fileInput = page.locator("input.xforms-upload-select[type='file']").first()
          fileInput.setInputFiles(
            new FilePayload(
              "inventory-mixed.xlsx",
              "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
              mixedWorkbookBytes
            )
          )
          xfImport.ajaxServer.waitForAllEventsProcessed()

          val nextBtn = waitForVisible(page.locator("[id*='fr-button-wizard-next'] button:visible").first())
          eventually(200.millis, 10.seconds) {
            assert(! nextBtn.isDisabled(), "Expected Validate button to enable after `.xlsx` upload completes")
          }
          nextBtn.click()
          xfImport.ajaxServer.waitForAllEventsProcessed()

          // Wait for batch validation polling (`xxf:submission-poll-delay="2000"`) to report invalid rows (#3249)
          val errorsTable = waitForVisible(page.locator("table.fr-import-errors-table"))
          val errorRowsText = errorsTable.innerText()
          assert(errorRowsText.contains("item-code"), s"Expected `item-code` in Spreadsheet Issues table, got: $errorRowsText")
          assert(errorRowsText.contains("quantity"), s"Expected `quantity` in Spreadsheet Issues table, got: $errorRowsText")

          // 2. Click `Re-upload` (`#fr-button-wizard-prev`), upload clean 2-row `.xlsx`, validate, and import
          val prevBtn = waitForVisible(page.locator("[id*='fr-button-wizard-prev'] button:visible").first())
          prevBtn.click()
          xfImport.ajaxServer.waitForAllEventsProcessed()

          val reuploadInput = page.locator("input.xforms-upload-select[type='file']").first()
          reuploadInput.setInputFiles(
            new FilePayload(
              "inventory-clean.xlsx",
              "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
              cleanWorkbookBytes
            )
          )
          xfImport.ajaxServer.waitForAllEventsProcessed()

          val nextBtn2 = waitForVisible(page.locator("[id*='fr-button-wizard-next'] button:visible").first())
          eventually(200.millis, 10.seconds) {
            assert(! nextBtn2.isDisabled())
          }
          nextBtn2.click()
          xfImport.ajaxServer.waitForAllEventsProcessed()

          // Wait for validation success callout, then click `Import` (`#fr-button-wizard-next`)
          waitForVisible(page.locator(".fr-import-validation-details .fr-callout-success"))
          val submitBtn = waitForVisible(page.locator("[id*='fr-button-wizard-next'] button:visible").first())
          eventually(200.millis, 10.seconds) {
            assert(! submitBtn.isDisabled())
          }
          submitBtn.click()
          xfImport.ajaxServer.waitForAllEventsProcessed()

          // Wait for import completion callout (`#import-section .fr-callout-success`)
          val completeCallout = waitForVisible(page.locator("[id*='import-section'] .fr-callout-success"))
          assert(completeCallout.innerText().contains("2"), s"Expected 2 imported records in completion callout, got: ${completeCallout.innerText()}")

          // 3. Open Summary page, verify both imported rows (`SKU-100`, `SKU-200`), and download Excel Export (`.xlsx`)
          val (sumRes, xfSummary) = navigateToXFormsPage(page, "/fr/e2e-excel/allow-invalid/summary")
          assert(sumRes.status() == 200)
          val summary = SummaryPage(FormRunnerWindow(page))
          eventually(200.millis, 10.seconds) {
            assert(summary.rows.count() == 2)
          }
          val summaryBodyText = summary.resultsText
          assert(summaryBodyText.contains("SKU-100"))
          assert(summaryBodyText.contains("SKU-200"))

          val exportBtn = waitForVisible(
            page.locator("button.fr-excel-export-with-search-button:visible, .fr-excel-export-with-search-button button:visible").first()
          )
          exportBtn.click()
          xfSummary.ajaxServer.waitForAllEventsProcessed()

          val exportDlg = waitForVisible(page.locator("dialog[id*='fr-export-with-search-dialog'][open]"))
          val (exportFilename, exportedXlsxBytes) = waitForDownloadBytes(page) {
            exportDlg.locator(".fr-dialog-buttons .btn-primary:visible, .fr-dialog-buttons button:visible").last().click()
          }
          assert(exportFilename.toLowerCase.endsWith(".xlsx"), s"Expected `.xlsx` export filename, got `$exportFilename`")

          useAndClose(new XSSFWorkbook(new ByteArrayInputStream(exportedXlsxBytes))) { wb =>
            assert(wb.getNumberOfSheets >= 1)
            val sheet     = wb.getSheetAt(0)
            val formatter = new DataFormatter()
            val allCells  =
              (0 to sheet.getLastRowNum).flatMap { rIdx =>
                Option(sheet.getRow(rIdx)).toList.flatMap { row =>
                  (0 until row.getLastCellNum.toInt).map(cIdx => formatter.formatCellValue(row.getCell(cIdx)).trimAllToEmpty)
                }
              }
            assert(allCells.contains("SKU-100"), s"Expected `SKU-100` in exported workbook cells: $allCells")
            assert(allCells.contains("SKU-200"), s"Expected `SKU-200` in exported workbook cells: $allCells")
            assert(allCells.contains("5"),       s"Expected `5` in exported workbook cells: $allCells")
            assert(allCells.contains("12"),      s"Expected `12` in exported workbook cells: $allCells")
          }
          assertNoXFormsErrorDialog(page)
        }
      }
    }
  }

  private object Private {

    def fillField(input: Locator, value: String, ajax: AjaxServer): Unit = {
      input.fill(value)
      input.blur()
      ajax.waitForAllEventsProcessed()
    }

    def clickPdfButton(page: Page): Unit =
      page.locator("button.fr-pdf-button:visible, .fr-pdf-button button:visible").first().click()

    /**
      * Capture the `application/pdf` payload produced by Form Runner's `open-rendered-format(format = "pdf")`
      * (`target="_blank"`, `disposition-type="inline"`), handling both inline PDF responses and headless browser
      * downloads while pumping Playwright Java's single-threaded event loop via `page.waitForTimeout`.
      */
    def capturePdfResponse(page: Page)(trigger: => Unit): (String, Array[Byte]) = {
      val context     = page.context()
      val pagesBefore = context.pages().asScala.toSet
      val capturedRef = new AtomicReference[Option[(String, Array[Byte])]](None)

      val responseListener: java.util.function.Consumer[Response] = { (res: Response) =>
        val ct = Option(res.headers().get("content-type")).getOrElse("").toLowerCase
        if (ct.contains("application/pdf") && capturedRef.get().isEmpty) {
          scala.util.Try(res.body()).toOption.filter(_.nonEmpty).foreach { bytes =>
            capturedRef.compareAndSet(None, Some((res.url(), bytes)))
          }
        }
      }
      val downloadListener: java.util.function.Consumer[com.microsoft.playwright.Download] = { (dl: com.microsoft.playwright.Download) =>
        if (capturedRef.get().isEmpty) {
          scala.util.Try(Option(dl.path()).map(java.nio.file.Files.readAllBytes)).toOption.flatten.filter(_.nonEmpty).foreach { bytes =>
            capturedRef.compareAndSet(None, Some((s"${dl.url()}#${dl.suggestedFilename()}", bytes)))
          }
        }
      }
      val popupListener: java.util.function.Consumer[Page] = { (popup: Page) =>
        popup.onDownload(downloadListener)
      }

      context.onResponse(responseListener)
      context.onPage(popupListener)
      page.onDownload(downloadListener)
      try {
        trigger
        val deadline = System.currentTimeMillis() + 30000L
        while (capturedRef.get().isEmpty && System.currentTimeMillis() < deadline)
          page.waitForTimeout(200.0)
        assert(capturedRef.get().isDefined, "Timed out waiting for `application/pdf` response or download")
        capturedRef.get().get
      } finally {
        context.offResponse(responseListener)
        context.offPage(popupListener)
        page.offDownload(downloadListener)
        context.pages().asScala.foreach { p =>
          if (! pagesBefore.contains(p) && ! p.isClosed)
            scala.util.Try(p.close())
        }
      }
    }

    def buildInventoryWorkbook(rows: List[(String, String)]): Array[Byte] =
      useAndClose(new XSSFWorkbook()) { wb =>
        val _     = wb.getSharedStringSource
        val sheet = wb.createSheet("Inventory")
        val hdr   = sheet.createRow(0)
        hdr.createCell(0).setCellValue("item-code")
        hdr.createCell(1).setCellValue("quantity")

        rows.zipWithIndex.foreach { case ((code, qty), idx) =>
          val row = sheet.createRow(idx + 1)
          row.createCell(0).setCellValue(code)
          row.createCell(1).setCellValue(qty)
        }

        val baos = new ByteArrayOutputStream()
        wb.write(baos)
        baos.toByteArray
      }

    val LandscapeCustomReportFormXhtml: String =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<xh:html
        |    xmlns:xh="http://www.w3.org/1999/xhtml"
        |    xmlns:xf="http://www.w3.org/2002/xforms"
        |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
        |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        |  <xh:head>
        |    <xh:title>Custom Landscape PDF Report</xh:title>
        |    <xh:style type="text/css">
        |      .orbeon [id$='appendix-section-section'] {
        |        page-break-before: always;
        |        break-before: page;
        |      }
        |    </xh:style>
        |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
        |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
        |        <form>
        |          <overview-section>
        |            <overview-grid>
        |              <report-code/>
        |              <summary-note/>
        |              <doc-link/>
        |              <drawn-sig/>
        |            </overview-grid>
        |          </overview-section>
        |          <appendix-section>
        |            <appendix-grid>
        |              <appendix-note>Appendix Page Two</appendix-note>
        |            </appendix-grid>
        |          </appendix-section>
        |        </form>
        |      </xf:instance>
        |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
        |        <xf:bind id="overview-section-bind" name="overview-section" ref="overview-section">
        |          <xf:bind id="overview-grid-bind" name="overview-grid" ref="overview-grid">
        |            <xf:bind id="report-code-bind" name="report-code" ref="report-code" required="true()"/>
        |            <xf:bind id="summary-note-bind" name="summary-note" ref="summary-note"/>
        |            <xf:bind id="doc-link-bind" name="doc-link" ref="doc-link"/>
        |            <xf:bind id="drawn-sig-bind" name="drawn-sig" ref="drawn-sig" type="xf:anyURI"/>
        |          </xf:bind>
        |        </xf:bind>
        |        <xf:bind id="appendix-section-bind" name="appendix-section" ref="appendix-section">
        |          <xf:bind id="appendix-grid-bind" name="appendix-grid" ref="appendix-grid">
        |            <xf:bind id="appendix-note-bind" name="appendix-note" ref="appendix-note"/>
        |          </xf:bind>
        |        </xf:bind>
        |      </xf:bind>
        |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
        |        <metadata>
        |          <application-name>e2e-pdf</application-name>
        |          <form-name>custom-report</form-name>
        |          <title xml:lang="en">Custom Landscape PDF Report</title>
        |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
        |          <rendered-page-orientation>landscape</rendered-page-orientation>
        |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"overview-section"}],"newGridElem":{"value":"overview-grid"},"afterElem":null,"content":[{"value":"report-code"},{"value":"summary-note"},{"value":"doc-link"},{"value":"drawn-sig"}],"topLevel":true},{"containerPath":[{"value":"appendix-section"}],"newGridElem":{"value":"appendix-grid"},"afterElem":null,"content":[{"value":"appendix-note"}],"topLevel":true}]}</migration>
        |        </metadata>
        |      </xf:instance>
        |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
        |        <attachments/>
        |      </xf:instance>
        |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
        |        <resources>
        |          <resource xml:lang="en">
        |            <overview-section><label>Overview</label></overview-section>
        |            <report-code><label>Report Code</label><hint/></report-code>
        |            <summary-note><label>Summary Note</label><hint/></summary-note>
        |            <doc-link><label>Form Runner Documentation</label><hint/></doc-link>
        |            <drawn-sig><label>Reviewer Signature</label><hint/></drawn-sig>
        |            <appendix-section><label>Appendix</label></appendix-section>
        |            <appendix-note><label>Appendix Note</label><hint/></appendix-note>
        |          </resource>
        |        </resources>
        |      </xf:instance>
        |    </xf:model>
        |  </xh:head>
        |  <xh:body>
        |    <fr:view>
        |      <fr:body>
        |        <fr:section id="overview-section-section" bind="overview-section-bind">
        |          <xf:label ref="$form-resources/overview-section/label"/>
        |          <fr:grid id="overview-grid-grid" bind="overview-grid-bind">
        |            <fr:c x="1" y="1" w="6">
        |              <xf:input id="report-code-control" bind="report-code-bind">
        |                <xf:label ref="$form-resources/report-code/label"/>
        |                <xf:hint ref="$form-resources/report-code/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="7" y="1" w="6">
        |              <xf:input id="summary-note-control" bind="summary-note-bind">
        |                <xf:label ref="$form-resources/summary-note/label"/>
        |                <xf:hint ref="$form-resources/summary-note/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="1" y="2" w="6">
        |              <fr:hyperlink id="doc-link-control" bind="doc-link-bind" href="https://doc.orbeon.com/form-runner">
        |                <xf:label ref="$form-resources/doc-link/label"/>
        |              </fr:hyperlink>
        |            </fr:c>
        |            <fr:c x="7" y="2" w="6">
        |              <fr:handwritten-signature id="drawn-sig-control" bind="drawn-sig-bind">
        |                <xf:label ref="$form-resources/drawn-sig/label"/>
        |                <xf:hint ref="$form-resources/drawn-sig/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </fr:handwritten-signature>
        |            </fr:c>
        |          </fr:grid>
        |        </fr:section>
        |        <fr:section id="appendix-section-section" bind="appendix-section-bind">
        |          <xf:label ref="$form-resources/appendix-section/label"/>
        |          <fr:grid id="appendix-grid-grid" bind="appendix-grid-bind">
        |            <fr:c x="1" y="1" w="12">
        |              <xf:input id="appendix-note-control" bind="appendix-note-bind">
        |                <xf:label ref="$form-resources/appendix-note/label"/>
        |                <xf:hint ref="$form-resources/appendix-note/hint"/>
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
