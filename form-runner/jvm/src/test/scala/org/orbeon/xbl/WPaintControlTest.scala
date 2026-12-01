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
package org.orbeon.xbl

import org.orbeon.oxf.http.Headers
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.control.controls.XFormsTriggerControl
import org.orbeon.oxf.xforms.event.events.XXFormsUploadStoreEvent
import org.orbeon.oxf.xforms.event.{Dispatch, EventCollector}
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.nio.charset.StandardCharsets
import java.nio.file.Files


class WPaintControlTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with XFormsSupport {

  import Private.*

  describe("fr:wpaint XBL component") {

    it("initializes template elements, syncs upload, updates/resets annotation, handles readonly, and clears on remove") {
      val xhtml = buildTestDocument()

      withTestExternalContext { implicit ec =>
        withXFormsDocument(xhtml) { doc =>
          withActionAndDoc(doc) {

            // 1. Template initialization creates <image> and <annotation>
            assert(imageHolderValue == "")
            assert(annotationHolderValue == "")

            // 2. Upload an image -> populates <image> metadata and copies URI to <annotation>
            simulateUpload("wpaint-control", "diagram.png", "image/png", "PNGDATA")
            val uploadedUri = imageHolderValue
            assert(uploadedUri.nonAllBlank)
            assert(imageHolderAttr("filename") == "diagram.png")
            assert(imageHolderAttr("mediatype") == "image/png")
            assert(annotationHolderValue == uploadedUri)

            // 3. Dispatch `fr-update-annotation` with annotated PNG data URL -> updates <annotation>, preserves <image>
            val customDataUrl = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
            dispatchUpdateAnnotation("wpaint-control", customDataUrl)
            assert(imageHolderValue == uploadedUri)
            assert(annotationHolderValue == customDataUrl)

            // 4. Dispatch `fr-update-annotation` with empty value (Clear) -> resets <annotation> back to <image>
            dispatchUpdateAnnotation("wpaint-control", "")
            assert(imageHolderValue == uploadedUri)
            assert(annotationHolderValue == uploadedUri)

            // 5. Re-apply custom annotation and toggle readonly -> preserves both <image> and <annotation>, hides remove trigger
            dispatchUpdateAnnotation("wpaint-control", customDataUrl)
            assert(findRemoveTriggers("wpaint-control").size == 1)

            withAction {
              val roElem = (doc.findInstance("fr-form-instance").get.rootElement / "readonly").head
              XFormsAPI.setvalue(List(roElem), "true")
            }
            assert(findRemoveTriggers("wpaint-control").isEmpty)
            assert(annotationHolderValue == customDataUrl)

            // Toggle back to readwrite -> remove trigger returns and values remain intact
            withAction {
              val roElem = (doc.findInstance("fr-form-instance").get.rootElement / "readonly").head
              XFormsAPI.setvalue(List(roElem), "false")
            }
            val removeTriggers = findRemoveTriggers("wpaint-control")
            assert(removeTriggers.size == 1)
            assert(imageHolderValue == uploadedUri)
            assert(annotationHolderValue == customDataUrl)

            // 6. Click remove attachment -> clears both <image> and <annotation>
            activateControlWithEvent(removeTriggers.head.effectiveId)
            assert(imageHolderValue == "")
            assert(annotationHolderValue == "")
          }
        }
      }
    }
  }

  private object Private {

    def buildTestDocument() =
      <xh:html
        xmlns:xf="http://www.w3.org/2002/xforms"
        xmlns:xh="http://www.w3.org/1999/xhtml"
        xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        <xh:head>
          <xf:model
            id="fr-form-model"
            xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary"
            xxf:custom-mips="upload-mediatypes">
            <xf:instance id="fr-form-instance">
              <form>
                <diagram/>
                <readonly>false</readonly>
              </form>
            </xf:instance>
            <xf:bind ref="diagram" readonly="../readonly = 'true'"/>
          </xf:model>
          <xf:model id="fr-parameters-model">
            <xf:instance id="fr-parameters-instance">
              <request>
                <app>acme</app>
                <form>wpaint-test</form>
                <form-version>1</form-version>
                <document/>
                <mode>new</mode>
              </request>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <fr:wpaint id="wpaint-control" ref="diagram" start-stroke-color="#3b82f6">
            <xf:label>Annotate Diagram</xf:label>
          </fr:wpaint>
        </xh:body>
      </xh:html>.toDocument

    def imageHolderValue(implicit doc: XFormsContainingDocument): String =
      (doc.findInstance("fr-form-instance").get.rootElement / "diagram" / "image").stringValue

    def imageHolderAttr(attr: String)(implicit doc: XFormsContainingDocument): String =
      (doc.findInstance("fr-form-instance").get.rootElement / "diagram" / "image" /@ attr).stringValue

    def annotationHolderValue(implicit doc: XFormsContainingDocument): String =
      (doc.findInstance("fr-form-instance").get.rootElement / "diagram" / "annotation").stringValue

    def simulateUpload(
      controlId : String,
      filename  : String,
      mediatype : String,
      content   : String
    )(implicit
      doc       : XFormsContainingDocument
    ): Unit = {
      val bytes    = content.getBytes(StandardCharsets.UTF_8)
      val tempPath = Files.createTempFile("orbeon-wpaint-upload-test-", ".tmp")
      tempPath.toFile.deleteOnExit()
      Files.write(tempPath, bytes)

      val uploadControl =
        doc.controls.getCurrentControlTree.getRelevantUploadControls
          .find(_.effectiveId.startsWith(s"$controlId≡"))
          .get

      withAction {
        Dispatch.dispatchEvent(
          new XXFormsUploadStoreEvent(
            uploadControl,
            Map(
              "file"                    -> Some(tempPath.toUri.toString),
              "filename"                -> Some(filename),
              Headers.ContentTypeLower   -> Some(mediatype),
              Headers.ContentLengthLower -> Some(bytes.length.toString)
            )
          ),
          EventCollector.Throw
        )
      }
    }

    def dispatchUpdateAnnotation(
      controlId : String,
      value     : String
    ): Unit =
      withAction {
        dispatch(
          name        = "fr-update-annotation",
          effectiveId = controlId,
          properties  = Map("value" -> Some(value))
        )
      }

    def findRemoveTriggers(controlId: String)(implicit doc: XFormsContainingDocument): List[XFormsTriggerControl] =
      doc.controls.getCurrentControlTree.effectiveIdsToControls.values
        .collect {
          case t: XFormsTriggerControl
            if t.isRelevant &&
               t.effectiveId.startsWith(s"$controlId≡") &&
               t.staticControl.attributeValueOpt("class").exists(_.splitTo[Set]().contains("fr-attachment-remove")) => t
        }
        .toList
        .sortBy(_.effectiveId)
  }
}
