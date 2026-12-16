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

import com.microsoft.playwright.{Download, Page, Response}
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.PlaywrightLocatorSupport.assertNoXFormsErrorDialog
import org.orbeon.fr.*
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.StringUtils.*
import org.w3c.dom.Element

import java.io.{ByteArrayInputStream, StringWriter}
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.{OutputKeys, TransformerFactory}
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Try
import scala.util.control.NonFatal


/**
  * Comprehensive `/view` and PDF rendering sweep across every bundled demo and feature form
  * in `orbeon-demo.sqlite`:
  *   - Dynamically discovers all published `orbeon-demos` (>= 24 forms) and `orbeon-features` (>= 16 forms)
  *     definitions via `/fr/service/persistence/form` so newly added demo forms are automatically covered.
  *   - For forms with pre-seeded sample data, opens `/fr/<app>/<form>/view/<docId>` directly in Chromium;
  *     for zero-data feature showcase forms (e.g. `orbeon-features/controls`, `formulas`, `repeated-grids`),
  *     temporarily seeds the published form's initial `fr-form-instance` XML via CRUD, verifies `/fr/<app>/<form>/view/<docId>`
  *     and PDF output, and deletes the temporary document afterward so zero-data state is preserved.
  *   - Verifies HTTP `200`, `ORBEON.fr.API.getForm()` readiness, zero JS `pageerror`s, and zero XForms error dialogs
  *     on every `/view` page.
  *   - Renders PDF output for every single form (both Automatic PDFs and PDF Templates such as `dmv-14`, `w4`, `w9`)
  *     and parses the bytes with Apache PDFBox 3.0.8 (`Loader.loadPDF`) to verify valid multi/single-page PDF structure.
  */
class AllDemoFormsViewAndPdfE2eTest extends E2eFunSpec {

  import Private.*

  describe("All bundled `orbeon-demos` and `orbeon-features` forms: `/view` page and PDF output") {

    it("renders `/view` with zero JS/XForms errors and produces a valid PDFBox-verified PDF for every `orbeon-demos/*` form") {
      val demoForms            = discoverPublishedForms("orbeon-demos")
      val minExpectedDemoForms = if (Version.isPE) 24 else 17
      assert(
        demoForms.size >= minExpectedDemoForms,
        s"Expected at least $minExpectedDemoForms published `orbeon-demos` forms in `orbeon-demo.sqlite`, found ${demoForms.size}: $demoForms"
      )

      val failures = sweepAppForms("orbeon-demos", demoForms)
      assert(
        failures.isEmpty,
        s"${failures.size} of ${demoForms.size} `orbeon-demos` forms failed `/view` or PDF verification:\n  - ${failures.mkString("\n  - ")}"
      )
    }

    it("renders `/view` with zero JS/XForms errors and produces a valid PDFBox-verified PDF for every `orbeon-features/*` form") {
      val featureForms = discoverPublishedForms("orbeon-features")
      assert(
        featureForms.size >= 16,
        s"Expected at least 16 published `orbeon-features` forms in `orbeon-demo.sqlite`, found ${featureForms.size}: $featureForms"
      )

      val failures = sweepAppForms("orbeon-features", featureForms)
      assert(
        failures.isEmpty,
        s"${failures.size} of ${featureForms.size} `orbeon-features` forms failed `/view` or PDF verification:\n  - ${failures.mkString("\n  - ")}"
      )
    }
  }

  private object Private {

    lazy val httpClient: HttpClient =
      HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(30))
        .build()

    def adminHeaderPair: (String, String) =
      TestCredentials.toHeaderPair(TestCredentials.Admin)

    def parseXmlDocument(xmlBytes: Array[Byte]): org.w3c.dom.Document = {
      val dbf = DocumentBuilderFactory.newInstance()
      dbf.setNamespaceAware(true)
      dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xmlBytes))
    }

    def discoverPublishedForms(targetApp: String): List[String] = {
      val (hdrName, hdrVal) = adminHeaderPair
      val req = HttpRequest.newBuilder()
        .uri(URI.create(s"$resolvedOrbeonServerUrl/fr/service/persistence/form/$targetApp"))
        .timeout(Duration.ofSeconds(60))
        .header(hdrName, hdrVal)
        .GET()
        .build()

      val res = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray())
      assert(res.statusCode() == 200, s"Expected HTTP 200 from `/fr/service/persistence/form/$targetApp`, got ${res.statusCode()}")

      val doc       = parseXmlDocument(res.body())
      val formNodes = doc.getElementsByTagName("form")
      val names     =
        (0 until formNodes.getLength).flatMap { idx =>
          val el        = formNodes.item(idx).asInstanceOf[Element]
          val appText   = childTextOpt(el, "application-name").getOrElse("")
          val formText  = childTextOpt(el, "form-name").getOrElse("")
          val available = childTextOpt(el, "available").forall(_ != "false")
          if (appText == targetApp && formText.nonEmpty && available) Some(formText) else None
        }
      names.distinct.sorted.toList
    }

    def findFirstSampleDocumentIdOpt(app: String, form: String): Option[String] = {
      val (hdrName, hdrVal) = adminHeaderPair
      val searchXml =
        """<search>
          |  <query/>
          |  <page-size>1</page-size>
          |  <page-number>1</page-number>
          |  <lang>en</lang>
          |</search>""".stripMargin

      val req = HttpRequest.newBuilder()
        .uri(URI.create(s"$resolvedOrbeonServerUrl/fr/service/persistence/search/$app/$form"))
        .timeout(Duration.ofSeconds(60))
        .header(hdrName, hdrVal)
        .header("Content-Type", "application/xml; charset=utf-8")
        .header("Orbeon-Form-Definition-Version", "1")
        .POST(HttpRequest.BodyPublishers.ofString(searchXml, StandardCharsets.UTF_8))
        .build()

      val res = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray())
      if (res.statusCode() != 200) {
        None
      } else {
        val doc      = parseXmlDocument(res.body())
        val docNodes = doc.getElementsByTagName("document")
        if (docNodes.getLength > 0)
          Option(docNodes.item(0).asInstanceOf[Element].getAttribute("name")).flatMap(_.trimAllToOpt)
        else
          None
      }
    }

    def fetchDirectPdfBytes(app: String, form: String, docId: String): Array[Byte] = {
      val (hdrName, hdrVal) = adminHeaderPair
      val req = HttpRequest.newBuilder()
        .uri(URI.create(s"$resolvedOrbeonServerUrl/fr/$app/$form/pdf/$docId"))
        .timeout(Duration.ofSeconds(120))
        .header(hdrName, hdrVal)
        .GET()
        .build()

      val res = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray())
      assert(res.statusCode() == 200, s"Expected HTTP 200 from `/fr/$app/$form/pdf/$docId`, got ${res.statusCode()}")
      val ct = res.headers().firstValue("content-type").orElse("").toLowerCase
      assert(ct.contains("application/pdf"), s"Expected `application/pdf` content-type for `$app/$form`, got `$ct`")
      res.body()
    }

    def childTextOpt(parent: Element, tagName: String): Option[String] = {
      val nl = parent.getElementsByTagName(tagName)
      if (nl.getLength > 0) Option(nl.item(0).getTextContent).flatMap(_.trimAllToOpt) else None
    }

    def withSampleOrEphemeralDocumentId[T](app: String, form: String)(body: String => T): T =
      findFirstSampleDocumentIdOpt(app, form) match {
        case Some(existingDocId) =>
          body(existingDocId)
        case None =>
          val tempDocId = s"e2e-sweep-${UUID.randomUUID().toString.replace("-", "")}"
          seedEphemeralDefaultFormData(app, form, tempDocId)
          try {
            body(tempDocId)
          } finally {
            deleteEphemeralFormData(app, form, tempDocId)
          }
      }

    def seedEphemeralDefaultFormData(app: String, form: String, docId: String): Unit = {
      val (hdrName, hdrVal) = adminHeaderPair
      val getFormReq = HttpRequest.newBuilder()
        .uri(URI.create(s"$resolvedOrbeonServerUrl/fr/service/persistence/crud/$app/$form/form/form.xhtml"))
        .timeout(Duration.ofSeconds(60))
        .header(hdrName, hdrVal)
        .header("Orbeon-Form-Definition-Version", "1")
        .GET()
        .build()

      val formRes = httpClient.send(getFormReq, HttpResponse.BodyHandlers.ofByteArray())
      assert(
        formRes.statusCode() == 200,
        s"Expected HTTP 200 reading `/fr/service/persistence/crud/$app/$form/form/form.xhtml`, got ${formRes.statusCode()}"
      )

      val formDoc       = parseXmlDocument(formRes.body())
      val instanceNodes = formDoc.getElementsByTagNameNS("http://www.w3.org/2002/xforms", "instance")
      val formDataElemOpt =
        (0 until instanceNodes.getLength)
          .map(instanceNodes.item(_).asInstanceOf[Element])
          .find(_.getAttribute("id") == "fr-form-instance")
          .flatMap { instElem =>
            val children = instElem.getChildNodes
            (0 until children.getLength)
              .map(children.item)
              .collectFirst { case el: Element => el }
          }

      val formDataElem = formDataElemOpt.getOrElse(
        throw new IllegalStateException(s"Missing `<xf:instance id='fr-form-instance'>/*` in `$app/$form`")
      )

      val transformer = TransformerFactory.newInstance().newTransformer()
      transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
      transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
      val writer = new StringWriter()
      transformer.transform(new DOMSource(formDataElem), new StreamResult(writer))
      val xmlPayload = writer.toString

      val putDataReq = HttpRequest.newBuilder()
        .uri(URI.create(s"$resolvedOrbeonServerUrl/fr/service/persistence/crud/$app/$form/data/$docId/data.xml"))
        .timeout(Duration.ofSeconds(60))
        .header(hdrName, hdrVal)
        .header("Content-Type", "application/xml; charset=utf-8")
        .header("Orbeon-Form-Definition-Version", "1")
        .PUT(HttpRequest.BodyPublishers.ofString(xmlPayload, StandardCharsets.UTF_8))
        .build()

      val putRes = httpClient.send(putDataReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
      assert(
        putRes.statusCode() == 201 || putRes.statusCode() == 204,
        s"Expected HTTP 201/204 seeding ephemeral data for `$app/$form`, got ${putRes.statusCode()}: ${putRes.body()}"
      )
    }

    def deleteEphemeralFormData(app: String, form: String, docId: String): Unit =
      Try {
        val (hdrName, hdrVal) = adminHeaderPair
        val delReq = HttpRequest.newBuilder()
          .uri(URI.create(s"$resolvedOrbeonServerUrl/fr/service/persistence/crud/$app/$form/data/$docId/data.xml"))
          .timeout(Duration.ofSeconds(30))
          .header(hdrName, hdrVal)
          .header("Orbeon-Form-Definition-Version", "1")
          .DELETE()
          .build()
        httpClient.send(delReq, HttpResponse.BodyHandlers.discarding())
      }

    def sweepAppForms(app: String, forms: List[String]): List[String] = {
      val failures = ListBuffer.empty[String]

      withBrowserPage(
        credentialsOpt = Some(TestCredentials.Admin),
        viewportOpt    = Some((1440, 900)),
        label          = s"sweep-$app-view-and-pdf"
      ) { page =>
        val currentFormPageErrors = ListBuffer.empty[String]
        page.onPageError(err => currentFormPageErrors += err)

        forms.foreach { form =>
          currentFormPageErrors.clear()
          val formId = s"$app/$form"
          try {
            withSampleOrEphemeralDocumentId(app, form) { docId =>
              // 1. Open `/fr/<app>/<form>/view/<docId>` in Chromium and verify clean XForms + Form Runner initialization
              val (viewRes, xfView) = navigateToXFormsPage(page, s"/fr/$app/$form/view/$docId")
              assert(viewRes.status() == 200, s"Expected HTTP 200 on `/fr/$formId/view/$docId`, got ${viewRes.status()}")
              PlaywrightLocatorSupport.suppressBeforeUnload(page)
              awaitFormRunnerApiReady(page, xfView.ajaxServer)
              assertNoXFormsErrorDialog(page)
              assert(
                currentFormPageErrors.isEmpty,
                s"JS page errors on `/fr/$formId/view/$docId`: ${currentFormPageErrors.mkString("; ")}"
              )

              // 2. Render PDF from `/view/<docId>` (clicking `.fr-pdf-button` when visible, or `/fr/<app>/<form>/pdf/<docId>` when hidden by wizard rules)
              val pdfBtn = page.locator("button.fr-pdf-button:visible, .fr-pdf-button button:visible")
              val pdfBytes =
                if (pdfBtn.count() > 0)
                  capturePdfBytesFromButton(page, formId)(pdfBtn.first().click())
                else
                  fetchDirectPdfBytes(app, form, docId)

              verifyPdfWithPdfBox(formId, pdfBytes)
            }
          } catch {
            case NonFatal(t) =>
              val msg = Option(t.getMessage).map(_.replaceAll("\\s+", " ").trim).getOrElse(t.getClass.getSimpleName)
              println(s"[Demo Sweep Failure] $formId -> $msg")
              failures += s"$formId: $msg"
          }
        }
      }

      failures.toList
    }

    def awaitFormRunnerApiReady(page: Page, ajax: AjaxServer): Unit = {
      eventually(200.millis, 15.seconds) {
        assert(page.evaluate("() => Boolean(ORBEON.fr && ORBEON.fr.API && ORBEON.fr.API.getForm())").asInstanceOf[Boolean])
      }
      ajax.waitForAllEventsProcessed()
    }

    def capturePdfBytesFromButton(page: Page, formId: String)(trigger: => Unit): Array[Byte] = {
      val context     = page.context()
      val pagesBefore = context.pages().asScala.toSet
      val capturedRef = new AtomicReference[Option[Array[Byte]]](None)

      val responseListener: java.util.function.Consumer[Response] = { (res: Response) =>
        val ct = Option(res.headers().get("content-type")).getOrElse("").toLowerCase
        if (ct.contains("application/pdf") && capturedRef.get().isEmpty) {
          Try(res.body()).toOption.filter(_.nonEmpty).foreach { bytes =>
            capturedRef.compareAndSet(None, Some(bytes))
          }
        }
      }
      val downloadListener: java.util.function.Consumer[Download] = { (dl: Download) =>
        if (capturedRef.get().isEmpty) {
          Try(Option(dl.path()).map(Files.readAllBytes)).toOption.flatten.filter(_.nonEmpty).foreach { bytes =>
            capturedRef.compareAndSet(None, Some(bytes))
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
        val deadline = System.currentTimeMillis() + 60000L
        while (capturedRef.get().isEmpty && System.currentTimeMillis() < deadline)
          page.waitForTimeout(200.0)
        assert(capturedRef.get().isDefined, s"Timed out waiting for `application/pdf` response on `$formId`")
        capturedRef.get().get
      } finally {
        context.offResponse(responseListener)
        context.offPage(popupListener)
        page.offDownload(downloadListener)
        context.pages().asScala.foreach { p =>
          if (! pagesBefore.contains(p) && ! p.isClosed)
            Try(p.close())
        }
      }
    }

    def verifyPdfWithPdfBox(formId: String, pdfBytes: Array[Byte]): Unit = {
      assert(pdfBytes.length > 500, s"Expected non-trivial PDF byte payload for `$formId`, got ${pdfBytes.length} bytes")
      useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdfBytes))) { pdd =>
        assert(pdd.getNumberOfPages >= 1, s"Expected >= 1 page in PDF for `$formId`, got ${pdd.getNumberOfPages}")
        val mediaBox = pdd.getPage(0).getMediaBox
        assert(mediaBox.getWidth > 0 && mediaBox.getHeight > 0, s"Invalid MediaBox on `$formId`: $mediaBox")
      }
    }
  }
}
