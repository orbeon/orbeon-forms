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
package org.orbeon.oxf.fb

import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.controls.XXFormsDialogControl
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsControl}
import org.orbeon.oxf.xforms.event.ClientEvents
import org.orbeon.oxf.xforms.event.events.DOMActivateEvent
import org.orbeon.xforms.XFormsNames.CLASS_QNAME
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import scala.xml.Elem


class DialogPdfTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  import Private.*

  describe("Form Builder PDF Templates dialog (`<fb:dialog-pdf>`)") {

    it("must clear `@name` and `@lang` when removing the attachment on the sole row and allow Apply") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc(
          <pdfs>
            <pdf mediatype="application/pdf" filename="template-1.pdf" size="42" name="main" lang="en">file:/tmp/template-1.pdf</pdf>
          </pdfs>
        ))
        withActionAndDoc(doc) {
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-pdf",
              properties  = Map(
                "pdf-attachments"         -> Some(seedPdfs(doc)),
                "pdf-template-references" -> Some(Nil)
              )
            )
          }
          assert(dialogControl(doc).isDialogVisible)

          val pdfBefore = dialogPdfs(doc).head
          assert(pdfBefore.stringValue == "file:/tmp/template-1.pdf")
          assert(pdfBefore.attValue("name") == "main")
          assert(pdfBefore.attValue("lang") == "en")

          // Activate `.fr-attachment-remove` inside `<fr:attachment id="pdf-upload-control">`
          val removeTrigger = attachmentRemoveTriggers(doc).head
          doc.withExternalEvents(ec.getResponse, None) {
            ClientEvents.processEvent(doc, new DOMActivateEvent(removeTrigger))
          }
          doc.afterUpdateResponse()

          val pdfAfter = dialogPdfs(doc).head
          assert(pdfAfter.stringValue == "")
          assert(pdfAfter.attValue("name") == "")
          assert(pdfAfter.attValue("lang") == "")

          // Apply now succeeds and hides the dialog with 0 applied attachments
          doc.withExternalEvents(ec.getResponse, None) {
            ClientEvents.processEvent(doc, new DOMActivateEvent(saveTrigger(doc)))
          }
          doc.afterUpdateResponse()

          assert(! dialogControl(doc).isDialogVisible)
          assert((appliedRoot(doc) / "count").stringValue == "0")
        }
      }
    }

    it("must preserve `@name` and `@lang` when removing a file on a multi-row grid and block Apply while invalid (`#7628`)") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc(
          <pdfs>
            <pdf mediatype="application/pdf" filename="template-1.pdf" size="42" name="main" lang="en">file:/tmp/template-1.pdf</pdf>
            <pdf mediatype="application/pdf" filename="template-2.pdf" size="43" name="summary" lang="fr">file:/tmp/template-2.pdf</pdf>
          </pdfs>
        ))
        withActionAndDoc(doc) {
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-pdf",
              properties  = Map(
                "pdf-attachments"         -> Some(seedPdfs(doc)),
                "pdf-template-references" -> Some(Nil)
              )
            )
          }
          assert(dialogControl(doc).isDialogVisible)
          assert(dialogPdfs(doc).size == 2)

          // Clear row 2's file (e.g. before uploading a replacement PDF): `@name` and `@lang` stay intact
          val row2Remove = attachmentRemoveTriggers(doc)(1)
          doc.withExternalEvents(ec.getResponse, None) {
            ClientEvents.processEvent(doc, new DOMActivateEvent(row2Remove))
          }
          doc.afterUpdateResponse()

          val row2AfterClear = dialogPdfs(doc)(1)
          assert(row2AfterClear.stringValue == "")
          assert(row2AfterClear.attValue("name") == "summary")
          assert(row2AfterClear.attValue("lang") == "fr")

          // Clicking Apply with an empty file on a multi-row grid must keep the dialog open (`#7628`)
          doc.withExternalEvents(ec.getResponse, None) {
            ClientEvents.processEvent(doc, new DOMActivateEvent(saveTrigger(doc)))
          }
          doc.afterUpdateResponse()

          assert(dialogControl(doc).isDialogVisible)
          assert((appliedRoot(doc) / "count").stringValue == "")
        }
      }
    }
  }

  private object Private {

    def buildHostDoc(seedPdfs: Elem) =
      NodeConversions.elemToOrbeonDom(
        <xh:html
          xml:lang="en"
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
          <xh:head>
            <xf:model
              id="fr-form-model"
              xxf:expose-xpath-types="true"
              xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary">
              <xf:instance id="fr-parameters-instance">
                <parameters>
                  <app>orbeon</app>
                  <form>builder</form>
                  <form-version>1</form-version>
                  <document>test-doc</document>
                  <mode>edit</mode>
                </parameters>
              </xf:instance>
              <xf:instance id="fr-language-instance"><language>en</language></xf:instance>
              <xf:instance
                id="fr-form-resources"
                src="oxf:/forms/orbeon/builder/form/resources.xml"
                xxf:readonly="true"
                xxf:cache="true"
                xxf:xinclude="true"/>
              <xf:instance
                id="fr-fr-resources"
                src="oxf:/apps/fr/i18n/resources.xml"
                xxf:readonly="true"
                xxf:cache="true"
                xxf:xinclude="true"/>
              <xf:instance id="seed-pdfs" xxf:exclude-result-prefixes="#all">
                {seedPdfs}
              </xf:instance>
              <xf:instance id="applied-result" xxf:exclude-result-prefixes="#all">
                <applied>
                  <count/>
                </applied>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fb:dialog-pdf
              id="dialog-pdf"
              resources-ref="instance('fr-form-resources')/resource[@xml:lang = 'en']">
              <xf:action event="fb-apply">
                <xf:setvalue
                  ref="instance('applied-result')/count"
                  value="count(event('pdf-attachments'))"/>
              </xf:action>
            </fb:dialog-pdf>
          </xh:body>
        </xh:html>
      )

    def dialogComponent(doc: XFormsContainingDocument): XFormsComponentControl =
      doc.resolveObjectByIdInScope("#document", "dialog-pdf", None)
        .collect { case c: XFormsComponentControl => c }
        .get

    def dialogControl(doc: XFormsContainingDocument): XXFormsDialogControl =
      ControlsIterator(dialogComponent(doc), includeSelf = false)
        .collectFirst { case d: XXFormsDialogControl => d }
        .get

    def dialogPdfs(doc: XFormsContainingDocument) =
      dialogComponent(doc).nestedContainerOpt.get.models.head.findInstance("i").get.rootElement / "pdfs" / "pdf"

    def seedPdfs(doc: XFormsContainingDocument) =
      doc.models.head.findInstance("seed-pdfs").get.rootElement / "pdf"

    def appliedRoot(doc: XFormsContainingDocument) =
      doc.models.head.findInstance("applied-result").get.rootElement

    def attachmentRemoveTriggers(doc: XFormsContainingDocument): List[XFormsControl] =
      ControlsIterator(dialogComponent(doc), includeSelf = false)
        .filter(c => c.isRelevant && c.staticControl.attributeValueOpt(CLASS_QNAME).exists(_.contains("fr-attachment-remove")))
        .toList

    def saveTrigger(doc: XFormsContainingDocument): XFormsControl =
      ControlsIterator(dialogComponent(doc), includeSelf = false)
        .find(c => c.isRelevant && c.staticControl.staticId == "save-trigger")
        .get
  }
}
