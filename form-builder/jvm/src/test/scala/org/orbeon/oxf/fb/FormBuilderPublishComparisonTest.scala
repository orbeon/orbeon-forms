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

import cats.syntax.option.*
import org.orbeon.connection.StreamedContent
import org.orbeon.oxf.fb.FormBuilderPublishComparison.{ComparisonStatus, PublishComparisonResult, PublishMode}
import org.orbeon.oxf.fr.persistence.relational.RelationalUtils
import org.orbeon.oxf.fr.{FormDefinitionHash, FormRunnerSupport, Version}
import org.orbeon.oxf.http.{Headers, HttpMethod, StatusCode}
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.{ContentTypes, IndentedLogger}
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.controls.XFormsSelect1Control
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.io.File
import java.nio.file.Files
import java.time.Instant
import scala.util.{Failure, Success}


class FormBuilderPublishComparisonTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private implicit val indentedLogger: IndentedLogger = RelationalUtils.newIndentedLogger

  private def sampleForm(labelText: String, withTemplate: Boolean = false) =
    elemToDocumentInfo(
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
               xmlns:xf="http://www.w3.org/2002/xforms"
               xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        <xh:head>
          <xh:title>Order</xh:title>
          <xf:model id="fr-form-model">
            <xf:instance id="fr-form-metadata">
              <metadata>
                <application-name>acme</application-name>
                <form-name>order</form-name>
                <library-versions><app>1</app></library-versions>
              </metadata>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <fr:view>
            <fr:body>
              {
                if (withTemplate)
                  <fr:section id="addr-section" bind="addr-bind">
                    <xf:label>{labelText}</xf:label>
                    <component:addr xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"/>
                  </fr:section>
                else
                  <fr:section id="s1-section" bind="s1-bind">
                    <xf:label>{labelText}</xf:label>
                  </fr:section>
              }
            </fr:body>
          </fr:view>
        </xh:body>
      </xh:html>
    )

  private def samplePublishedFormWithTemplate(
    labelText         : String,
    addrStreetLabel   : String,
    addrLogoUrl       : String = "/fr/service/persistence/crud/acme/order/form/logo.png",
    sourceDocIdOpt    : Option[String] = Some("doc-1")
  ) =
    elemToDocumentInfo(
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
               xmlns:xf="http://www.w3.org/2002/xforms"
               xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
               xmlns:xbl="http://www.w3.org/ns/xbl">
        <xh:head>
          <xh:title>Order</xh:title>
          <xf:model id="fr-form-model">
            <xf:instance id="fr-form-metadata">
              <metadata>
                <application-name>acme</application-name>
                <form-name>order</form-name>
                <library-versions><app content-hash="lib-hash-old">1</app></library-versions>
                {sourceDocIdOpt.map(id => <source-document-id>{id}</source-document-id>).toSeq}
              </metadata>
            </xf:instance>
          </xf:model>
          <xbl:xbl>
            <xbl:binding
              xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"
              id="acme-addr-component"
              element="component|addr"
              class="fr-section-component">
              <xbl:implementation>
                <xf:model id="addr-model">
                  <xf:instance id="fr-form-resources">
                    <resources><resource xml:lang="en"><street><label>{addrStreetLabel}</label></street></resource></resources>
                  </xf:instance>
                  <xf:instance id="fr-form-metadata">
                    <metadata><logo>{addrLogoUrl}</logo></metadata>
                  </xf:instance>
                </xf:model>
              </xbl:implementation>
            </xbl:binding>
          </xbl:xbl>
        </xh:head>
        <xh:body>
          <fr:view>
            <fr:body>
              <fr:section id="addr-section" bind="addr-bind">
                <xf:label>{labelText}</xf:label>
                <component:addr xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"/>
              </fr:section>
            </fr:body>
          </fr:view>
        </xh:body>
      </xh:html>
    )

  private def sampleToolbox(
    addrStreetLabel: String,
    sigLabel       : String,
    addrLogoUrl    : String = "/fr/service/persistence/crud/acme/library/form/logo.png"
  ) =
    elemToDocumentInfo(
      <components xmlns:xbl="http://www.w3.org/ns/xbl"
                  xmlns:xf="http://www.w3.org/2002/xforms"
                  xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
        <xbl:xbl>
          <xbl:binding
            xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"
            id="acme-addr-component"
            element="component|addr"
            class="fr-section-component">
            <fb:metadata><fb:display-name lang="en">Address</fb:display-name></fb:metadata>
            <xbl:implementation>
              <xf:model id="addr-model">
                <xf:instance id="fr-form-resources">
                  <resources><resource xml:lang="en"><street><label>{addrStreetLabel}</label></street></resource></resources>
                </xf:instance>
                <xf:instance id="fr-form-metadata">
                  <metadata><logo>{addrLogoUrl}</logo></metadata>
                </xf:instance>
              </xf:model>
            </xbl:implementation>
          </xbl:binding>
          <xbl:binding
            xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"
            id="acme-sig-component"
            element="component|sig"
            class="fr-section-component">
            <fb:metadata><fb:display-name lang="en">Signature</fb:display-name></fb:metadata>
            <xbl:implementation>
              <xf:model id="sig-model">
                <xf:instance id="fr-form-resources">
                  <resources><resource xml:lang="en"><sig><label>{sigLabel}</label></sig></resource></resources>
                </xf:instance>
              </xf:model>
            </xbl:implementation>
          </xbl:binding>
        </xbl:xbl>
      </components>
    )

  private val noFetchLib: Set[org.orbeon.oxf.fr.AppForm] => scala.util.Try[org.orbeon.saxon.om.DocumentInfo] =
    _ => Failure(new AssertionError("unexpected library metadata fetch"))
  private val noFetchPub: (String, String, Int) => scala.util.Try[org.orbeon.saxon.om.DocumentInfo] =
    (_, _, _) => Failure(new AssertionError("unexpected published form fetch"))
  private val noFetchToolbox: (String, String, org.orbeon.saxon.om.NodeInfo) => scala.util.Try[org.orbeon.saxon.om.DocumentInfo] =
    (_, _, _) => Failure(new AssertionError("unexpected toolbox fetch"))

  describe("FormBuilderPublishComparison") {

    it("must return None for unpublished forms and unselected versions") {
      val fbDoc = sampleForm("Section 1")
      assert(
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(fbDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "next",
          latestVersion        = -1,
          versioningSupported  = true,
          formsMetadataOpt     = None,
          publishedFormOpt     = None,
          fetchLibraryMetadata = noFetchLib,
          fetchPublishedForm   = noFetchPub,
          fetchToolbox         = noFetchToolbox
        ).status == ComparisonStatus.None
      )

      assert(
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(fbDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "",
          latestVersion        = 2,
          versioningSupported  = true,
          formsMetadataOpt     = None,
          publishedFormOpt     = None,
          fetchLibraryMetadata = noFetchLib,
          fetchPublishedForm   = noFetchPub,
          fetchToolbox         = noFetchToolbox
        ).status == ComparisonStatus.None
      )
    }

    it("must detect Identical, Changed, and Diverged forms across new and overwrite modes") {
      val fbDoc      = sampleForm("Section 1")
      val fbHash     = FormDefinitionHash.canonicalFormContentHash(fbDoc)
      val editedDoc  = sampleForm("Section 1 Edited")
      val ts         = Instant.parse("2026-12-01T10:00:00Z").toString

      val formsMetadata =
        elemToDocumentInfo(
          <forms search-total="2">
            <form operations="*">
              <application-name>acme</application-name>
              <form-name>order</form-name>
              <form-version>1</form-version>
              <last-modified-time>{ts}</last-modified-time>
              <available>true</available>
              <source-document-id>doc-other</source-document-id>
              <content-hash>{fbHash}</content-hash>
            </form>
            <form operations="*">
              <application-name>acme</application-name>
              <form-name>order</form-name>
              <form-version>2</form-version>
              <last-modified-time>{ts}</last-modified-time>
              <available>true</available>
              <source-document-id>doc-1</source-document-id>
              <content-hash>{fbHash}</content-hash>
            </form>
          </forms>
        )

      // 1. Creating `next` when identical to latest v2 (zero extra fetches!)
      assert(
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(fbDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "next",
          latestVersion        = 2,
          versioningSupported  = true,
          formsMetadataOpt     = Some(formsMetadata),
          publishedFormOpt     = None,
          fetchLibraryMetadata = noFetchLib,
          fetchPublishedForm   = noFetchPub,
          fetchToolbox         = noFetchToolbox
        ) == PublishComparisonResult(ComparisonStatus.Identical, PublishMode.New, 2)
      )

      // 2. Overwriting v2 when identical
      assert(
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(fbDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "2",
          latestVersion        = 2,
          versioningSupported  = true,
          formsMetadataOpt     = Some(formsMetadata),
          publishedFormOpt     = None,
          fetchLibraryMetadata = noFetchLib,
          fetchPublishedForm   = noFetchPub,
          fetchToolbox         = noFetchToolbox
        ) == PublishComparisonResult(ComparisonStatus.Identical, PublishMode.Overwrite, 2)
      )

      // 3. Overwriting v2 with edited content from the same FB document -> Changed
      assert(
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(editedDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "2",
          latestVersion        = 2,
          versioningSupported  = true,
          formsMetadataOpt     = Some(formsMetadata),
          publishedFormOpt     = None,
          fetchLibraryMetadata = noFetchLib,
          fetchPublishedForm   = noFetchPub,
          fetchToolbox         = noFetchToolbox
        ) == PublishComparisonResult(ComparisonStatus.Changed, PublishMode.Overwrite, 2)
      )

      // 4. Overwriting v1 (published from `doc-other`) with edited content from `doc-1` -> Diverged
      assert(
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(editedDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "1",
          latestVersion        = 2,
          versioningSupported  = true,
          formsMetadataOpt     = Some(formsMetadata),
          publishedFormOpt     = None,
          fetchLibraryMetadata = noFetchLib,
          fetchPublishedForm   = noFetchPub,
          fetchToolbox         = noFetchToolbox
        ) == PublishComparisonResult(ComparisonStatus.Diverged, PublishMode.Overwrite, 1)
      )

      // 5. Legacy published form (no `<content-hash>` in metadata) falls back to hashing `publishedFormOpt` directly
      val legacyMetadata =
        elemToDocumentInfo(
          <forms search-total="1">
            <form operations="*">
              <application-name>acme</application-name>
              <form-name>order</form-name>
              <form-version>1</form-version>
              <last-modified-time>{ts}</last-modified-time>
              <available>true</available>
            </form>
          </forms>
        )
      assert(
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(fbDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "1",
          latestVersion        = 1,
          versioningSupported  = false,
          formsMetadataOpt     = Some(legacyMetadata),
          publishedFormOpt     = Some(fbDoc),
          fetchLibraryMetadata = noFetchLib,
          fetchPublishedForm   = noFetchPub,
          fetchToolbox         = noFetchToolbox
        ) == PublishComparisonResult(ComparisonStatus.Identical, PublishMode.Overwrite, 1)
      )
    }

    it("must perform exact per-section-template comparison with zero false positives when an unrelated template in the same library changed") {
      val fbDoc  = sampleForm("Address Section", withTemplate = true)
      val fbHash = FormDefinitionHash.canonicalFormContentHash(fbDoc)
      val pubDoc = samplePublishedFormWithTemplate("Address Section", addrStreetLabel = "Street")
      val ts     = Instant.parse("2026-12-01T10:00:00Z").toString

      val formsMetadata =
        elemToDocumentInfo(
          <forms search-total="1">
            <form operations="*">
              <application-name>acme</application-name>
              <form-name>order</form-name>
              <form-version>1</form-version>
              <last-modified-time>{ts}</last-modified-time>
              <available>true</available>
              <source-document-id>doc-1</source-document-id>
              <content-hash>{fbHash}</content-hash>
              <library-versions>
                <app content-hash="lib-hash-old">1</app>
              </library-versions>
            </form>
          </forms>
        )

      val updatedLibMetadata =
        elemToDocumentInfo(
          <forms search-total="1">
            <form operations="*">
              <application-name>acme</application-name>
              <form-name>library</form-name>
              <form-version>1</form-version>
              <last-modified-time>{ts}</last-modified-time>
              <available>true</available>
              <content-hash>lib-hash-new</content-hash>
            </form>
          </forms>
        )

      // 1. Only `sig` changed in `acme/library v1`; `addr` (the only template used by this form) is unchanged
      //    (even though toolbox has `<fb:metadata>` and CRUD attachment URL under `acme/library/form/logo.png` vs `acme/order/form/logo.png`).
      //    Exact per-template check must report `Identical`!
      val unrelatedChangeRes =
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(fbDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "1",
          latestVersion        = 1,
          versioningSupported  = true,
          formsMetadataOpt     = Some(formsMetadata),
          publishedFormOpt     = Some(pubDoc),
          fetchLibraryMetadata = _ => Success(updatedLibMetadata),
          fetchPublishedForm   = noFetchPub,
          fetchToolbox         = (_, _, _) => Success(sampleToolbox(addrStreetLabel = "Street", sigLabel = "Signature Updated"))
        )
      assert(unrelatedChangeRes == PublishComparisonResult(ComparisonStatus.Identical, PublishMode.Overwrite, 1))

      // 2. When `addr` itself changed in `acme/library v1`, report `TemplatesUpdated` naming `addr`
      val usedTemplateChangedRes =
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(fbDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "next",
          latestVersion        = 1,
          versioningSupported  = true,
          formsMetadataOpt     = Some(formsMetadata),
          publishedFormOpt     = None,
          fetchLibraryMetadata = _ => Success(updatedLibMetadata),
          fetchPublishedForm   = (_, _, _) => Success(pubDoc),
          fetchToolbox         = (_, _, _) => Success(sampleToolbox(addrStreetLabel = "Street Address", sigLabel = "Signature"))
        )
      assert(
        usedTemplateChangedRes ==
          PublishComparisonResult(
            status           = ComparisonStatus.TemplatesUpdated,
            mode             = PublishMode.New,
            targetVersion    = 1,
            updatedTemplates = List("addr"),
            staleLibraries   = List("acme/library v1")
          )
      )

      // 3. If toolbox fetch fails while `staleLibraries` is non-empty, degrade gracefully to library-level warning
      val fallbackRes =
        FormBuilderPublishComparison.compareWithPublished(
          fbDeannotatedForm    = Some(fbDoc),
          fbDocumentIdOpt      = Some("doc-1"),
          app                  = "acme",
          form                 = "order",
          selectedVersion      = "next",
          latestVersion        = 1,
          versioningSupported  = true,
          formsMetadataOpt     = Some(formsMetadata),
          publishedFormOpt     = None,
          fetchLibraryMetadata = _ => Success(updatedLibMetadata),
          fetchPublishedForm   = (_, _, _) => Success(pubDoc),
          fetchToolbox         = (_, _, _) => Failure(new RuntimeException("toolbox unavailable"))
        )
      assert(
        fallbackRes ==
          PublishComparisonResult(
            status           = ComparisonStatus.TemplatesUpdated,
            mode             = PublishMode.New,
            targetVersion    = 1,
            updatedTemplates = Nil,
            staleLibraries   = List("acme/library v1")
          )
      )
    }

    it("must detect an unmodified demo form (`orbeon-demos/emergency-medical-consent`) as identical in the Publish dialog end-to-end") {
      withTempSQLite { _ =>
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.persistence.provider.orbeon.builder.data" -> ("string", "sqlite"),
          "oxf.fr.persistence.provider.orbeon-demos.*.form" -> ("string", "sqlite"),
          "oxf.fr.persistence.provider._.library.form"      -> ("string", "sqlite")
        ) {
          org.orbeon.oxf.fr.persistence.PersistencePropertyProvider.invalidateCache()
          try {
            val frDir =
              List(new File("data/orbeon/fr"), new File("../data/orbeon/fr"))
                .find(_.isDirectory)
                .getOrElse(fail("Could not find `data/orbeon/fr`"))

            def putXml(url: String, file: File): Unit = {
              val bytes = Files.readAllBytes(file.toPath)
              val (_, resp, _, _) =
                TestHttpClient.connect(
                  url        = url,
                  method     = HttpMethod.PUT,
                  headers    = Map(
                    Headers.ContentType                 -> List(ContentTypes.XmlContentType),
                    Version.OrbeonFormDefinitionVersion -> List("1")
                  ),
                  content    = Some(StreamedContent.fromBytes(bytes, Some(ContentTypes.XmlContentType))),
                  attributes = Map.empty
                )
              try {
                assert(resp.statusCode == StatusCode.Created || resp.statusCode == StatusCode.NoContent)
              } finally {
                resp.disconnect()
              }
            }

            val docId = "ff784f7a3727e1df1c4be1bbc55830f118c49ca6"
            putXml(s"/fr/service/persistence/crud/orbeon/builder/data/$docId/data.xml",       new File(frDir, s"orbeon/builder/data/$docId/data.xml"))
            putXml("/fr/service/persistence/crud/_/library/form/form.xhtml",                  new File(frDir, "_/library/form/form.xhtml"))
            putXml("/fr/service/persistence/crud/orbeon-demos/emergency-medical-consent/form/form.xhtml", new File(frDir, "orbeon-demos/emergency-medical-consent/form/form.xhtml"))

            val (processorService, docOpt, _) =
              runFormRunner(
                app        = "orbeon",
                form       = "builder",
                mode       = "edit",
                documentId = Some(docId),
                attributes = Map.empty
              )

            withTestExternalContext { _ =>
              val doc = docOpt.get
              withFormRunnerDocument(processorService, doc) {
                doc.withOutermostActionHandler {
                  XFormsAPI.show(
                    dialogId   = "fb-publish-dialog",
                    properties = Map(
                      "app"  -> Some("orbeon-demos"),
                      "form" -> Some("emergency-medical-consent")
                    )
                  )
                }

                val publishInstance = XFormsAPI.topLevelInstance("fb-publish-model", "fb-publish-instance").get.rootElement
                val deannotatedDoc  = XFormsAPI.topLevelInstance("fb-publish-model", "fb-publish-deannotated-form-instance").get.rootElement
                val formsMetaDoc    = XFormsAPI.topLevelInstance("fb-publish-model", "fb-publish-forms-metadata-instance").get.rootElement

                assert(FormDefinitionHash.canonicalFormContentHash(deannotatedDoc) == (formsMetaDoc descendant "content-hash").stringValue)

                val versionDropdown =
                  doc.controls.getCurrentControlTree.effectiveIdsToControls.values
                    .find(_.getId == "fb-publish-selected-version")
                    .get

                val versionSelect1 =
                  ControlsIterator(versionDropdown, includeSelf = true)
                    .collectFirst { case s: XFormsSelect1Control => s }
                    .get

                def selectVersion(rawValue: String): Unit = {
                  val item =
                    versionSelect1
                      .getItemset(EventCollector.Throw)
                      .allItemsWithValueIterator(reverse = false)
                      .find(_._2 == Left(rawValue))
                      .getOrElse(fail(s"Could not find item `$rawValue` in version select1"))
                      ._1
                  setControlValueWithEventSearchNested(versionSelect1.effectiveId, item.externalValue(versionSelect1.mustEncodeValues))
                }

                // Select version 1 (overwrite) -> must detect `identical` and `data-compatibility="compatible"` (including `_/library` section templates!)
                selectVersion("1")
                val overwriteComp = (publishInstance / "comparison").head
                val overwriteVal  = (publishInstance / "validation").head
                assert(overwriteComp.attValue("status") == "identical",
                  s"publishInstance=${org.orbeon.oxf.xml.TransformerUtils.tinyTreeToString(publishInstance)}")
                assert(overwriteComp.attValue("mode") == "overwrite")
                assert(overwriteComp.attValue("target-version") == "1")
                assert(overwriteVal.attValue("data-compatibility") == "compatible",
                  s"validation=${org.orbeon.oxf.xml.TransformerUtils.tinyTreeToString(overwriteVal)}")

                // Switch to "next" (create new version) -> must still detect `identical` against latest v1
                selectVersion("next")
                val newComp = (publishInstance / "comparison").head
                assert(newComp.attValue("status") == "identical")
                assert(newComp.attValue("mode") == "new")
                assert(newComp.attValue("target-version") == "1")
              }
            }
          } finally {
            org.orbeon.oxf.fr.persistence.PersistencePropertyProvider.invalidateCache()
          }
        }
      }
    }
  }
}
