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
import com.microsoft.playwright.Locator
import com.microsoft.playwright.options.FilePayload
import jakarta.mail.{Message, Multipart, Part}
import jakarta.mail.internet.MimeMessage
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.text.PDFTextStripper
import org.orbeon.fr.PlaywrightLocatorSupport.{assertNoXFormsErrorDialog, waitForVisible}
import org.orbeon.fr.*
import org.orbeon.fr.e2e.{E2eEnvironment, E2eFunSpec}
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.util.StringUtils.*

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.{ByteArrayOutputStream, InputStream}
import java.nio.charset.StandardCharsets
import javax.imageio.ImageIO


/**
  * Phase 3 E2E coverage for Form Runner's `email` process button against a live GreenMail SMTP server
  * (`0.0.0.0:30250`, bridged into Docker Tomcat via `host.docker.internal`):
  *   - Recipient (`to`), `cc`, and `bcc` control bindings
  *   - Dynamic localized subject and HTML body templates (`en` & `fr`)
  *   - Multipart attachments: form `data.xml`, generated PDF, and user-uploaded PNG attachment
  */
class EmailIntegrationE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Runner Email process button end-to-end via GreenMail SMTP") {

    it("delivers multipart emails with To/CC/BCC recipients, localized HTML body & subject templates, and XML/PDF/file attachments") {
      RestSeedSupport.publishRawFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-email",
        form      = "order-notification",
        xhtml     = OrderEmailFormXhtml
      )

      val samplePngBytes = createSamplePngBytes()

      withGreenMailServer(E2eEnvironment.E2eSmtpPort) { greenMail =>
        // 1. Send in English (`en`) with To, CC, BCC, dynamic parameter, and uploaded PNG attachment
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "email-send-en"
        ) { page =>
          val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-email/order-notification/new?fr-language=en")
          assert(res.status() == 200)
          val frPage = FormRunnerPage(FormRunnerWindow(page))
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          fillField(frPage.inputByName("customer-name"),   "Grace Hopper",   xf.ajaxServer)
          fillField(frPage.inputByName("recipient-email"), "to@example.org", xf.ajaxServer)
          fillField(frPage.inputByName("cc-email"),        "cc@example.org", xf.ajaxServer)
          fillField(frPage.inputByName("bcc-email"),       "bcc@example.org", xf.ajaxServer)

          val uploadInput = page.locator("[id*='supporting-doc-control'] input.xforms-upload-select[type='file']").first()
          uploadInput.setInputFiles(new FilePayload("diagram.png", "image/png", samplePngBytes))
          xf.ajaxServer.waitForAllEventsProcessed()
          waitForVisible(page.locator("[id*='supporting-doc-control'] .fr-attachment-filename a").first())

          frPage.clickProcessButtonByClass("fr-email-button")

          // 1 message delivered to 3 SMTP envelope recipients (`to`, `cc`, `bcc`)
          assert(greenMail.waitForIncomingEmail(20000L, 3), "Timed out waiting for GreenMail to receive 3 recipient deliveries")
          val received = greenMail.getReceivedMessages
          assert(received.length == 3, s"Expected 3 envelope deliveries (To + CC + BCC), got ${received.length}")

          val msg       = received.head
          val toHeader  = Option(msg.getRecipients(Message.RecipientType.TO)).toList.flatten.map(_.toString)
          val ccHeader  = Option(msg.getRecipients(Message.RecipientType.CC)).toList.flatten.map(_.toString)
          val bccHeader = Option(msg.getRecipients(Message.RecipientType.BCC)).toList.flatten.map(_.toString)

          assert(toHeader.exists(_.contains("to@example.org")), s"Expected `to@example.org` in To header: $toHeader")
          assert(ccHeader.exists(_.contains("cc@example.org")), s"Expected `cc@example.org` in Cc header: $ccHeader")
          assert(bccHeader.isEmpty, s"Expected BCC to be omitted from MIME headers, got: $bccHeader")

          val bccUserInbox = greenMail.getManagers.getUserManager.getUserByEmail("bcc@example.org")
          assert(bccUserInbox ne null, "Expected GreenMail mailbox to be created for `bcc@example.org`")

          assert(msg.getSubject == "Order Confirmation for Grace Hopper", s"Unexpected English subject: `${msg.getSubject}`")

          val parts = collectMimeParts(msg)
          val htmlBodies = parts.collect { case ExtractedPart(ct, None, bytes) if ct.startsWith("text/html") =>
            new String(bytes, StandardCharsets.UTF_8)
          }
          assert(
            htmlBodies.exists(b => b.contains("<b>Hello Grace Hopper</b>")),
            s"Expected rendered HTML template body `<b>Hello Grace Hopper</b>`, got: $htmlBodies"
          )

          // Verify attached XML form data
          val xmlPartOpt = parts.find(p => p.contentType.contains("xml") || p.filenameOpt.exists(_.toLowerCase.endsWith(".xml")))
          assert(xmlPartOpt.isDefined, s"Expected attached XML form data in MIME parts: ${parts.map(p => (p.contentType, p.filenameOpt))}")
          val xmlContent = new String(xmlPartOpt.get.bytes, StandardCharsets.UTF_8)
          assert(xmlContent.contains("<customer-name>Grace Hopper</customer-name>"))

          // Verify attached generated PDF
          val pdfPartOpt = parts.find(p => p.contentType.contains("application/pdf") || p.filenameOpt.exists(_.toLowerCase.endsWith(".pdf")))
          assert(pdfPartOpt.isDefined, s"Expected attached PDF in MIME parts: ${parts.map(p => (p.contentType, p.filenameOpt))}")
          useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdfPartOpt.get.bytes))) { pdd =>
            assert(pdd.getNumberOfPages >= 1)
            val pdfText = new PDFTextStripper().getText(pdd)
            assert(pdfText.contains("Grace Hopper"))
          }

          // Verify attached user-uploaded `diagram.png`
          val pngPartOpt = parts.find(p => p.filenameOpt.contains("diagram.png") || p.contentType.startsWith("image/png"))
          assert(pngPartOpt.isDefined, s"Expected attached `diagram.png` in MIME parts: ${parts.map(p => (p.contentType, p.filenameOpt))}")
          assert(pngPartOpt.get.bytes.sameElements(samplePngBytes), "Expected attached `diagram.png` bytes to match uploaded image")

          assertNoXFormsErrorDialog(page)
        }

        greenMail.purgeEmailFromAllMailboxes()

        // 2. Send in French (`fr-language=fr`) and verify localized French subject & HTML body templates
        withBrowserPage(
          credentialsOpt = Some(TestCredentials.Admin),
          viewportOpt    = Some((1440, 900)),
          label          = "email-send-fr"
        ) { page =>
          val (res, xf) = navigateToXFormsPage(page, "/fr/e2e-email/order-notification/new?fr-language=fr")
          assert(res.status() == 200)
          val frPage = FormRunnerPage(FormRunnerWindow(page))
          PlaywrightLocatorSupport.suppressBeforeUnload(page)

          fillField(frPage.inputByName("customer-name"),   "Jean Bartik",       xf.ajaxServer)
          fillField(frPage.inputByName("recipient-email"), "french@example.org", xf.ajaxServer)

          frPage.clickProcessButtonByClass("fr-email-button")

          assert(greenMail.waitForIncomingEmail(20000L, 1), "Timed out waiting for French localized email in GreenMail")
          val frMsg = greenMail.getReceivedMessages.head
          assert(frMsg.getSubject == "Confirmation de commande pour Jean Bartik", s"Unexpected French subject: `${frMsg.getSubject}`")

          val frParts = collectMimeParts(frMsg)
          val frHtml  = frParts.collect { case ExtractedPart(ct, None, bytes) if ct.startsWith("text/html") =>
            new String(bytes, StandardCharsets.UTF_8)
          }
          assert(frHtml.exists(_.contains("<b>Bonjour Jean Bartik</b>")), s"Expected French HTML body, got: $frHtml")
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

    def createSamplePngBytes(): Array[Byte] = {
      val img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB)
      val g2d = img.createGraphics()
      try {
        g2d.setColor(new Color(42, 86, 198))
        g2d.fillRect(0, 0, 16, 16)
      } finally {
        g2d.dispose()
      }
      val baos = new ByteArrayOutputStream()
      ImageIO.write(img, "png", baos)
      baos.toByteArray
    }

    val OrderEmailFormXhtml: String =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<xh:html
        |    xmlns:xh="http://www.w3.org/1999/xhtml"
        |    xmlns:xf="http://www.w3.org/2002/xforms"
        |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
        |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        |  <xh:head>
        |    <xh:title>Order Email Notification</xh:title>
        |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
        |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
        |        <form>
        |          <order-section>
        |            <order-grid>
        |              <customer-name/>
        |              <recipient-email/>
        |              <cc-email/>
        |              <bcc-email/>
        |              <supporting-doc filename="" mediatype="" size=""/>
        |            </order-grid>
        |          </order-section>
        |        </form>
        |      </xf:instance>
        |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
        |        <xf:bind id="order-section-bind" name="order-section" ref="order-section">
        |          <xf:bind id="order-grid-bind" name="order-grid" ref="order-grid">
        |            <xf:bind id="customer-name-bind" name="customer-name" ref="customer-name" required="true()"/>
        |            <xf:bind id="recipient-email-bind" name="recipient-email" ref="recipient-email" type="xf:email" required="true()"/>
        |            <xf:bind id="cc-email-bind" name="cc-email" ref="cc-email"/>
        |            <xf:bind id="bcc-email-bind" name="bcc-email" ref="bcc-email"/>
        |            <xf:bind id="supporting-doc-bind" name="supporting-doc" ref="supporting-doc" type="xf:anyURI"/>
        |          </xf:bind>
        |        </xf:bind>
        |      </xf:bind>
        |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
        |        <metadata>
        |          <application-name>e2e-email</application-name>
        |          <form-name>order-notification</form-name>
        |          <title xml:lang="en">Order Email Notification</title>
        |          <title xml:lang="fr">Notification de commande</title>
        |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
        |          <email>
        |            <templates>
        |              <template name="default" xml:lang="en">
        |                <headers>
        |                  <header name="to" type="control-value">recipient-email</header>
        |                  <header name="cc" type="control-value">cc-email</header>
        |                  <header name="bcc" type="control-value">bcc-email</header>
        |                </headers>
        |                <subject>Order Confirmation for {$customer}</subject>
        |                <body mediatype="text/html">&lt;b&gt;Hello {$customer}&lt;/b&gt;</body>
        |                <attach pdf="true" xml="true">
        |                  <control type="control-value">supporting-doc</control>
        |                </attach>
        |                <exclude-from-all-control-values/>
        |              </template>
        |              <template name="default" xml:lang="fr">
        |                <headers>
        |                  <header name="to" type="control-value">recipient-email</header>
        |                  <header name="cc" type="control-value">cc-email</header>
        |                  <header name="bcc" type="control-value">bcc-email</header>
        |                </headers>
        |                <subject>Confirmation de commande pour {$customer}</subject>
        |                <body mediatype="text/html">&lt;b&gt;Bonjour {$customer}&lt;/b&gt;</body>
        |                <attach pdf="true" xml="true">
        |                  <control type="control-value">supporting-doc</control>
        |                </attach>
        |                <exclude-from-all-control-values/>
        |              </template>
        |            </templates>
        |            <parameters>
        |              <param type="ControlValueParam">
        |                <name>customer</name>
        |                <controlName>customer-name</controlName>
        |              </param>
        |            </parameters>
        |          </email>
        |          <migration version="2019.1.0">{"migrations":[{"containerPath":[{"value":"order-section"}],"newGridElem":{"value":"order-grid"},"afterElem":null,"content":[{"value":"customer-name"},{"value":"recipient-email"},{"value":"cc-email"},{"value":"bcc-email"},{"value":"supporting-doc"}],"topLevel":true}]}</migration>
        |        </metadata>
        |      </xf:instance>
        |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
        |        <attachments/>
        |      </xf:instance>
        |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
        |        <resources>
        |          <resource xml:lang="en">
        |            <order-section><label>Order Details</label></order-section>
        |            <customer-name><label>Customer Name</label><hint/></customer-name>
        |            <recipient-email><label>Recipient Email</label><hint/></recipient-email>
        |            <cc-email><label>CC Email</label><hint/></cc-email>
        |            <bcc-email><label>BCC Email</label><hint/></bcc-email>
        |            <supporting-doc><label>Supporting Document</label><hint/></supporting-doc>
        |          </resource>
        |          <resource xml:lang="fr">
        |            <order-section><label>Détails de la commande</label></order-section>
        |            <customer-name><label>Nom du client</label><hint/></customer-name>
        |            <recipient-email><label>Courriel destinataire</label><hint/></recipient-email>
        |            <cc-email><label>Courriel CC</label><hint/></cc-email>
        |            <bcc-email><label>Courriel CCI</label><hint/></bcc-email>
        |            <supporting-doc><label>Document justificatif</label><hint/></supporting-doc>
        |          </resource>
        |        </resources>
        |      </xf:instance>
        |    </xf:model>
        |  </xh:head>
        |  <xh:body>
        |    <fr:view>
        |      <fr:body>
        |        <fr:section id="order-section-section" bind="order-section-bind">
        |          <xf:label ref="$form-resources/order-section/label"/>
        |          <fr:grid id="order-grid-grid" bind="order-grid-bind">
        |            <fr:c x="1" y="1" w="6">
        |              <xf:input id="customer-name-control" bind="customer-name-bind">
        |                <xf:label ref="$form-resources/customer-name/label"/>
        |                <xf:hint ref="$form-resources/customer-name/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="7" y="1" w="6">
        |              <xf:input id="recipient-email-control" bind="recipient-email-bind" class="fr-email-recipient">
        |                <xf:label ref="$form-resources/recipient-email/label"/>
        |                <xf:hint ref="$form-resources/recipient-email/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="1" y="2" w="6">
        |              <xf:input id="cc-email-control" bind="cc-email-bind" class="fr-email-cc">
        |                <xf:label ref="$form-resources/cc-email/label"/>
        |                <xf:hint ref="$form-resources/cc-email/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="7" y="2" w="6">
        |              <xf:input id="bcc-email-control" bind="bcc-email-bind" class="fr-email-bcc">
        |                <xf:label ref="$form-resources/bcc-email/label"/>
        |                <xf:hint ref="$form-resources/bcc-email/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </xf:input>
        |            </fr:c>
        |            <fr:c x="1" y="3" w="12">
        |              <fr:attachment id="supporting-doc-control" bind="supporting-doc-bind" class="fr-attachment fr-email-attachment">
        |                <xf:label ref="$form-resources/supporting-doc/label"/>
        |                <xf:hint ref="$form-resources/supporting-doc/hint"/>
        |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
        |              </fr:attachment>
        |            </fr:c>
        |          </fr:grid>
        |        </fr:section>
        |      </fr:body>
        |    </fr:view>
        |  </xh:body>
        |</xh:html>""".stripMargin
  }
}
