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

import org.orbeon.oxf.fb.FormBuilderPullSupport.*
import org.orbeon.oxf.fr.persistence.relational.RelationalUtils
import org.orbeon.oxf.fr.persistence.relational.form.adt.{Form, FormMetadata, OperationsList}
import org.orbeon.oxf.fr.{AppForm, FormDefinitionHash, FormDefinitionVersion, FormRunner, InProgressFormSummary, Names, XMLNames}
import org.orbeon.oxf.test.ResourceManagerSupport
import org.orbeon.oxf.util.IndentedLogger
import org.orbeon.oxf.xml.TransformerUtils
import org.orbeon.saxon.om.DocumentInfo
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.io.File
import java.time.Instant
import scala.collection.immutable.ListMap
import scala.util.Success


class FormBuilderPullSupportTest extends ResourceManagerSupport with AnyFunSpecLike {

  private implicit val indentedLogger: IndentedLogger = RelationalUtils.newIndentedLogger

  private def publishedFormXml(
    withSectionTemplate : Boolean = true,
    withCustomXbl       : Boolean = false,
    templateBindingBody : String  = "<xf:input id='street-control'/>",
    libVersion          : Int     = 2
  ): DocumentInfo =
    elemToDocumentInfo(
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
               xmlns:xf="http://www.w3.org/2002/xforms"
               xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
               xmlns:xbl="http://www.w3.org/ns/xbl"
               xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
        <xh:head>
          <xh:title>Order</xh:title>
          <xf:model id="fr-form-model">
            <xf:instance id="fr-form-instance">
              <form>
                <main>
                  <photo filename="cat.png" mediatype="image/png" size="123">/fr/service/persistence/crud/acme/order/form/abc123.bin</photo>
                  <photo-dup filename="cat.png" mediatype="image/png" size="123">/fr/service/persistence/crud/acme/order/form/abc123.bin</photo-dup>
                </main>
              </form>
            </xf:instance>
            <xf:instance id="fr-form-metadata">
              <metadata>
                <application-name>acme</application-name>
                <form-name>order</form-name>
                <title xml:lang="en">Order Form</title>
                <created-with-version>2025.1 PE</created-with-version>
                <updated-with-version>2026.1-SNAPSHOT PE</updated-with-version>
                <allow-template-use>true</allow-template-use>
                <thumbnail filename="thumb.webp" mediatype="image/webp" size="456">/fr/service/persistence/crud/acme/order/form/thumb1.bin</thumbnail>
                <library-versions>
                  <app content-hash="deadbeef1234">{libVersion}</app>
                </library-versions>
                <available>false</available>
                <version-comment>Initial release</version-comment>
                <migration version="2019.1.0">{"""{"migrations":[]}"""}</migration>
                <source-document-id>origdoc999</source-document-id>
                <content-hash>oldhash</content-hash>
              </metadata>
            </xf:instance>
            <xf:instance id="fr-form-attachments">
              <attachments>
                <pdf filename="order.pdf" mediatype="application/pdf" size="789">/fr/service/persistence/crud/acme/order/form/pdf999.bin</pdf>
              </attachments>
            </xf:instance>
          </xf:model>
          {
            if (withSectionTemplate)
              <xbl:xbl>
                <xbl:binding id="acme-address-component" element="component|address" class="fr-section-component">
                  <xbl:template>
                    {scala.xml.XML.loadString(s"<xh:div xmlns:xh='http://www.w3.org/1999/xhtml' xmlns:xf='http://www.w3.org/2002/xforms'>$templateBindingBody</xh:div>")}
                  </xbl:template>
                </xbl:binding>
              </xbl:xbl>
            else
              scala.xml.NodeSeq.Empty
          }
          {
            if (withCustomXbl)
              <xbl:xbl>
                <xbl:binding id="custom-widget" element="fr|custom-widget">
                  <xbl:template><xh:span>Custom</xh:span></xbl:template>
                </xbl:binding>
              </xbl:xbl>
            else
              scala.xml.NodeSeq.Empty
          }
        </xh:head>
        <xh:body>
          <fr:view>
            <fr:body>
              {
                if (withSectionTemplate)
                  <fr:section id="addr-section" bind="addr-bind">
                    <component:address/>
                  </fr:section>
                else
                  <fr:section id="main-section" bind="main-bind"/>
              }
            </fr:body>
          </fr:view>
        </xh:body>
      </xh:html>
    )

  describe("depublishFormDefinition") {
    it("strips embedded section template XBL, publish-only metadata, and library @content-hash while preserving custom XBL and authoring metadata") {
      val published   = publishedFormXml(withSectionTemplate = true, withCustomXbl = true, libVersion = 3)
      val depublished = depublishFormDefinition(published)

      val headXbls = depublished.rootElement / XMLNames.XHHeadTest / XMLNames.XBLXBLTest
      assert(headXbls.size == 1)
      assert((headXbls / XMLNames.XBLBindingTest).head.attValue("id") == "custom-widget")

      val metadata = FormRunner.metadataInstanceRootOpt(depublished).get
      assert((metadata / "available").isEmpty)
      assert((metadata / "version-comment").isEmpty)
      assert((metadata / "migration").isEmpty)
      assert((metadata / FormDefinitionHash.SourceDocumentIdElementName).isEmpty)

      assert((metadata / "created-with-version").stringValue == "2025.1 PE")
      assert((metadata / "updated-with-version").stringValue == "2026.1-SNAPSHOT PE")
      assert((metadata / "allow-template-use").stringValue == "true")
      assert((metadata / "thumbnail").stringValue == "/fr/service/persistence/crud/acme/order/form/thumb1.bin")

      val appLibElem = (metadata / Names.LibraryVersionsElemName / "app").head
      assert(appLibElem.stringValue == "3")
      assert(appLibElem.attValueOpt(FormDefinitionHash.ContentHashElementName).isEmpty)
      assert((metadata / FormDefinitionHash.ContentHashElementName).nonEmpty)
    }

    it("produces the exact same canonical content hash after depublishing and rewriting attachments") {
      val published   = publishedFormXml(withSectionTemplate = true)
      val depublished = depublishFormDefinition(published)

      val fromBase = FormRunner.createFormDefinitionBasePath("acme", "order")
      val toBase   = FormRunner.createFormDataBasePath("orbeon", "builder", isDraft = false, "newdoc42")
      val mappings = collectDistinctAttachmentMappings(depublished, fromBase, toBase)

      // 3 distinct attachments (abc123.bin deduplicated, thumb1.bin, pdf999.bin)
      assert(mappings.size == 3)
      assert(mappings.map(_._1).toSet == Set(
        "/fr/service/persistence/crud/acme/order/form/abc123.bin",
        "/fr/service/persistence/crud/acme/order/form/thumb1.bin",
        "/fr/service/persistence/crud/acme/order/form/pdf999.bin"
      ))

      rewriteAttachmentPathsInDoc(depublished, mappings.toMap)
      val recomputedHash = updateContentHash(depublished)
      val publishedHash  = FormDefinitionHash.canonicalFormContentHash(published)

      assert(recomputedHash == publishedHash)
      assert((FormRunner.metadataInstanceRootOpt(depublished).get / FormDefinitionHash.ContentHashElementName).stringValue == publishedHash)

      // Both duplicate holders were rewritten
      val formInst = (depublished.rootElement / XMLNames.XHHeadTest / XMLNames.XFModelTest / XMLNames.XFInstanceTest).find(_.attValue("id") == "fr-form-instance").get
      assert((formInst / "form" / "main" / "photo").stringValue == "/fr/service/persistence/crud/orbeon/builder/data/newdoc42/abc123.bin")
      assert((formInst / "form" / "main" / "photo-dup").stringValue == "/fr/service/persistence/crud/orbeon/builder/data/newdoc42/abc123.bin")
    }

    it("matches canonical content hash when depublishing real demo forms with section templates and attachments") {
      val demoFormsDir =
        List(new File("data/orbeon/fr"), new File("../data/orbeon/fr"), new File("../../data/orbeon/fr"))
          .find(_.isDirectory)
          .getOrElse(fail("Could not find `data/orbeon/fr` directory"))

      val demoForms = List(
        ("orbeon-demos",    "emergency-medical-consent"),
        ("orbeon-features", "controls"),
        ("orbeon-demos",    "w9")
      )

      demoForms.foreach { case (app, form) =>
        val file = new File(demoFormsDir, s"$app/$form/form/form.xhtml")
        assert(file.exists(), s"expected demo form at ${file.getPath}")
        val published   = TransformerUtils.readTinyTree(org.orbeon.oxf.util.XPath.GlobalConfiguration, file.toURI.toURL.openStream(), file.toURI.toString, false, false)
        val depublished = depublishFormDefinition(published)

        val fromBase = FormRunner.createFormDefinitionBasePath(app, form)
        val toBase   = FormRunner.createFormDataBasePath("orbeon", "builder", isDraft = false, "pulleddemo1")
        val mappings = collectDistinctAttachmentMappings(depublished, fromBase, toBase)
        rewriteAttachmentPathsInDoc(depublished, mappings.toMap)
        val pulledHash    = updateContentHash(depublished)
        val publishedHash = FormDefinitionHash.canonicalFormContentHash(published)

        assert(pulledHash == publishedHash, s"hash mismatch for $app/$form")
        val remainingSectionXbl =
          (depublished.rootElement / XMLNames.XHHeadTest / XMLNames.XBLXBLTest / XMLNames.XBLBindingTest)
            .filter(_.attClasses("fr-section-component"))
        assert(remainingSectionXbl.isEmpty, s"embedded section template XBL remained in $app/$form")
      }
    }
  }

  describe("checkSectionTemplates") {
    it("returns Nil and does not fetch libraries when no section templates are used") {
      val doc = publishedFormXml(withSectionTemplate = false)
      var fetched = false
      val issues = checkSectionTemplates(
        publishedDoc         = doc,
        app                  = "acme",
        form                 = "order",
        fetchLibraryMetadata = _ => { fetched = true; Success(elemToDocumentInfo(<forms/>)) },
        fetchToolbox         = (_, _, _) => { fetched = true; Success(elemToDocumentInfo(<components/>)) }
      )
      assert(issues.isEmpty)
      assert(! fetched)
    }

    it("reports MissingLibrary when required library is not published") {
      val doc = publishedFormXml(withSectionTemplate = true, libVersion = 2)
      val issues = checkSectionTemplates(
        publishedDoc         = doc,
        app                  = "acme",
        form                 = "order",
        fetchLibraryMetadata = _ => Success(elemToDocumentInfo(<forms/>)),
        fetchToolbox         = (_, _, _) => fail("should not load toolbox when library is missing")
      )
      assert(issues == List(LibraryIssue(LibraryIssueType.MissingLibrary, "acme", 2, Nil, List("address"))))
    }

    it("reports MissingLibraryVersion when library exists but expected version is absent") {
      val doc = publishedFormXml(withSectionTemplate = true, libVersion = 2)
      val libMeta = elemToDocumentInfo(
        <forms>
          <form>
            <application-name>acme</application-name>
            <form-name>library</form-name>
            <form-version>1</form-version>
            <available>true</available>
          </form>
          <form>
            <application-name>acme</application-name>
            <form-name>library</form-name>
            <form-version>3</form-version>
            <available>true</available>
          </form>
        </forms>
      )
      val issues = checkSectionTemplates(
        publishedDoc         = doc,
        app                  = "acme",
        form                 = "order",
        fetchLibraryMetadata = _ => Success(libMeta),
        fetchToolbox         = (_, _, _) => fail("should not load toolbox when version is missing")
      )
      assert(issues == List(LibraryIssue(LibraryIssueType.MissingLibraryVersion, "acme", 2, List(1, 3), List("address"))))
    }

    it("reports no issues when library version and used template binding match (even if unrelated template differs)") {
      val doc = publishedFormXml(withSectionTemplate = true, libVersion = 2, templateBindingBody = "<xf:input id='street-control'/>")
      val libMeta = elemToDocumentInfo(
        <forms>
          <form>
            <application-name>acme</application-name>
            <form-name>library</form-name>
            <form-version>2</form-version>
            <available>true</available>
          </form>
        </forms>
      )
      val toolbox = elemToDocumentInfo(
        <components xmlns:xbl="http://www.w3.org/ns/xbl"
                    xmlns:xh="http://www.w3.org/1999/xhtml"
                    xmlns:xf="http://www.w3.org/2002/xforms"
                    xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
          <xbl:xbl>
            <xbl:binding id="acme-address-component" element="component|address" class="fr-section-component">
              <xbl:template>
                <xh:div><xf:input id="street-control"/></xh:div>
              </xbl:template>
            </xbl:binding>
            <xbl:binding id="acme-other-component" element="component|other" class="fr-section-component">
              <xbl:template>
                <xh:div><xf:input id="changed-unrelated"/></xh:div>
              </xbl:template>
            </xbl:binding>
          </xbl:xbl>
        </components>
      )
      val issues = checkSectionTemplates(
        publishedDoc         = doc,
        app                  = "acme",
        form                 = "order",
        fetchLibraryMetadata = _ => Success(libMeta),
        fetchToolbox         = (_, _, _) => Success(toolbox)
      )
      assert(issues.isEmpty)
    }

    it("reports UpdatedSectionTemplate when used template binding changed in the same library version") {
      val doc = publishedFormXml(withSectionTemplate = true, libVersion = 2, templateBindingBody = "<xf:input id='street-control'/>")
      val libMeta = elemToDocumentInfo(
        <forms>
          <form>
            <application-name>acme</application-name>
            <form-name>library</form-name>
            <form-version>2</form-version>
            <available>true</available>
          </form>
        </forms>
      )
      val toolbox = elemToDocumentInfo(
        <components xmlns:xbl="http://www.w3.org/ns/xbl"
                    xmlns:xh="http://www.w3.org/1999/xhtml"
                    xmlns:xf="http://www.w3.org/2002/xforms"
                    xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
          <xbl:xbl>
            <xbl:binding id="acme-address-component" element="component|address" class="fr-section-component">
              <xbl:template>
                <xh:div><xf:input id="street-control"/><xf:input id="zip-control"/></xh:div>
              </xbl:template>
            </xbl:binding>
          </xbl:xbl>
        </components>
      )
      val issues = checkSectionTemplates(
        publishedDoc         = doc,
        app                  = "acme",
        form                 = "order",
        fetchLibraryMetadata = _ => Success(libMeta),
        fetchToolbox         = (_, _, _) => Success(toolbox)
      )
      assert(issues == List(LibraryIssue(LibraryIssueType.UpdatedSectionTemplate, "acme", 2, List(2), List("address"))))
    }

    it("reports MissingSectionTemplate when library version exists but no longer contains the used template") {
      val doc = publishedFormXml(withSectionTemplate = true, libVersion = 2)
      val libMeta = elemToDocumentInfo(
        <forms>
          <form>
            <application-name>acme</application-name>
            <form-name>library</form-name>
            <form-version>2</form-version>
            <available>true</available>
          </form>
        </forms>
      )
      val toolbox = elemToDocumentInfo(
        <components xmlns:xbl="http://www.w3.org/ns/xbl">
          <xbl:xbl/>
        </components>
      )
      val issues = checkSectionTemplates(
        publishedDoc         = doc,
        app                  = "acme",
        form                 = "order",
        fetchLibraryMetadata = _ => Success(libMeta),
        fetchToolbox         = (_, _, _) => Success(toolbox)
      )
      assert(issues == List(LibraryIssue(LibraryIssueType.MissingSectionTemplate, "acme", 2, List(2), List("address"))))
    }

    it("short-circuits without fetching toolbox when library @content-hash matches live library content-hash") {
      val doc = publishedFormXml(withSectionTemplate = true, libVersion = 2)
      val libMeta = elemToDocumentInfo(
        <forms>
          <form>
            <application-name>acme</application-name>
            <form-name>library</form-name>
            <form-version>2</form-version>
            <available>true</available>
            <content-hash>deadbeef1234</content-hash>
          </form>
        </forms>
      )
      val issues = checkSectionTemplates(
        publishedDoc         = doc,
        app                  = "acme",
        form                 = "order",
        fetchLibraryMetadata = _ => Success(libMeta),
        fetchToolbox         = (_, _, _) => fail("should not load toolbox when library content-hash matches")
      )
      assert(issues.isEmpty)
    }
  }

  describe("matchExistingBuilderDocs and groupPullablePublishedForms") {
    it("orders matching provenance doc first, then content match, then newest last-modified") {
      val t1 = Instant.parse("2026-01-01T10:00:00Z")
      val t2 = Instant.parse("2026-01-02T10:00:00Z")
      val t3 = Instant.parse("2026-01-03T10:00:00Z")

      val docs = List(
        InProgressFormSummary("doc-other",  "acme", "order", Some("Other"),  None, t3, None, Some("h-diff"), Some("/edit/doc-other"), None),
        InProgressFormSummary("doc-match",  "acme", "order", Some("Match"),  None, t1, None, Some("h-pub"),  Some("/edit/doc-match"), None),
        InProgressFormSummary("doc-source", "acme", "order", Some("Source"), None, t2, None, Some("h-diff"), Some("/edit/doc-source"), None),
        InProgressFormSummary("doc-diff",   "acme", "other", Some("Diff"),   None, t3, None, Some("h-pub"),  Some("/edit/doc-diff"), None)
      )

      val matched = matchExistingBuilderDocs(docs, "acme", "order", Some("doc-source"), Some("h-pub"))
      assert(matched.map(_.documentId) == List("doc-source", "doc-match", "doc-other"))
      assert(matched(0).matchesSource && ! matched(0).matchesContent)
      assert(! matched(1).matchesSource && matched(1).matchesContent)
    }

    it("groups local authorized published forms and sorts versions descending") {
      val t1 = Instant.parse("2026-01-01T10:00:00Z")
      val t2 = Instant.parse("2026-01-02T10:00:00Z")
      def makeForm(app: String, form: String, ver: Int, ts: Instant, local: Boolean = true): Form =
        Form(
          appForm           = AppForm(app, form),
          version           = FormDefinitionVersion.Specific(ver),
          localMetadataOpt  = Option.when(local)(FormMetadata(ts, None, None, ListMap("en" -> s"$form v$ver"), available = ver != 1, None, OperationsList(Nil))),
          remoteMetadata    = Map.empty
        )

      val forms = List(
        makeForm("acme",   "order",  1, t1),
        makeForm("acme",   "order",  2, t2),
        makeForm("secret", "hidden", 1, t2),
        makeForm("acme",   "remote", 1, t2, local = false)
      )

      val grouped = groupPullablePublishedForms(forms, (a, _) => a == "acme")
      assert(grouped.size == 1)
      assert(grouped.head.app == "acme" && grouped.head.form == "order")
      assert(grouped.head.versions.map(_.version) == List(2, 1))
      assert(grouped.head.versions.map(_.available) == List(true, false))
    }

    it("validates target document IDs") {
      assert(isValidDocumentId("abc123_def-456"))
      assert(! isValidDocumentId(""))
      assert(! isValidDocumentId("../secret"))
      assert(! isValidDocumentId("a/b"))
      assert(! isValidDocumentId("a b"))
    }
  }
}
