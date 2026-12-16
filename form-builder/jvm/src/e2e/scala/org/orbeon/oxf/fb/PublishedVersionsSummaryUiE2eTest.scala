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

import org.orbeon.connection.StreamedContent
import org.orbeon.dom.Element
import org.orbeon.dom.saxon.{DocumentWrapper, NodeWrapper}
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.fr.{FormDefinitionHash, FormRunnerSupport, Version}
import org.orbeon.oxf.http.{Headers, HttpMethod, StatusCode}
import org.orbeon.oxf.processor.ProcessorUtils
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.{ContentTypes, XPath}
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsCrossPlatformSupport
import org.scalatest.funspec.AnyFunSpecLike

import java.nio.charset.StandardCharsets


class PublishedVersionsSummaryUiE2eTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  import Private.*

  describe("Form Builder `/fr/orbeon/builder/summary` published versions and stale library badges (#1795)") {

    it("must render live published versions (including unavailable and library forms) on `/fr/orbeon/builder/summary` (#1795)") {
      withTempSQLite { _ =>
        val sqliteOverrides =
          propertiesOverride(
            PropertyParams(Map.empty, "oxf.fr.persistence.provider._.library.form",      XS_STRING_QNAME, "sqlite"),
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon.builder.data", XS_STRING_QNAME, "sqlite")
          )

        val multiDocId = "1795000000000000000000000000000000000002"

        val unpubBytes = buildFormDefinitionBytes("sqlite", "form-unpublished")
        val multiBytes = buildFormDefinitionBytes("sqlite", "form-multi")
        val libBytes   = buildFormDefinitionBytes("sqlite", "library")

        saveInFormBuilder("1795000000000000000000000000000000000001", unpubBytes, sqliteOverrides)
        saveInFormBuilder(multiDocId,                                 multiBytes, sqliteOverrides)
        saveInFormBuilder("1795000000000000000000000000000000000003", libBytes,   sqliteOverrides)

        publishFormDefinition(multiDocId,                                 multiBytes, version = "next", available = true,  sqliteOverrides)
        publishFormDefinition(multiDocId,                                 multiBytes, version = "next", available = false, sqliteOverrides)
        publishFormDefinition("1795000000000000000000000000000000000003", libBytes,   version = "next", available = true,  sqliteOverrides)

        // Re-save `multiDocId` strictly after publishing so it triggers the Tier 1 `Modified` badge, while `library` does not
        Thread.sleep(25L)
        saveInFormBuilder(multiDocId, multiBytes, sqliteOverrides)

        val (_, summaryResponse, _, _) =
          TestHttpClient.connect(
            url        = "/fr/orbeon/builder/summary",
            method     = HttpMethod.GET,
            headers    = Map.empty,
            content    = None,
            attributes = sqliteOverrides
          )

        try {
          assert(summaryResponse.statusCode == StatusCode.Ok)
          val html = useAndClose(summaryResponse.content.stream) { is =>
            new String(is.readAllBytes(), StandardCharsets.UTF_8)
          }

          assert(html.contains("form-unpublished"))
          assert(html.contains("form-multi"))
          assert(html.contains("fr-version-empty"))
          assert(html.contains("Not published"))
          assert(html.contains("""<span class="visually-hidden fr-pills-popover-title">Published versions</span>"""))
          assert(html.contains("Published version 1 — Available"))
          assert(html.contains("Published version 2 — Unavailable"))
          assert(html.contains("""href="/orbeon/fr/sqlite/form-multi/summary?form-version=1""""))
          assert(html.contains("Open Summary"))
          assert(! html.contains("form-multi/summary?form-version=2"))
          assert(! html.contains("form-multi/new?form-version=2"))
          assert(! html.contains("/fr/sqlite/library/summary"))
          assert(! html.contains("/fr/sqlite/library/new"))
          assert(html.contains("fr-th-hint-icon"))
          assert(html.contains("Locally published versions for this application and form name."))
          assert(html.contains("fr-pill-success"))
          assert(html.contains("fr-pill-unavailable"))
          assert(html.contains(">v1<"))
          assert(html.contains(">v2<"))
          // Exactly one row (`form-multi`) should render the trailing `Modified` badge (citing `v2`)
          val badges = """<span[^>]*fr-pills-trailing-badge[^>]*>.*?</span>""".r.findAllIn(html).toList
          assert(badges.size == 1, s"Expected 1 badge, got ${badges.size}: ${badges.mkString(" | ")}")
          assert(html.contains("after latest publish of v2"))
          assert(html.contains(">Modified<"))
          assert(! html.contains("Form Thumbnail"))
          assert(! html.contains("fr-image-attachment-summary-frame"))
        } finally {
          summaryResponse.disconnect()
        }
      }
    }

    it("must detect same-version section library republishes via `@content-hash` on `<library-versions>/*` end-to-end (#1795)") {
      withTempSQLite { connection =>
        val sqliteOverrides =
          propertiesOverride(
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon.builder.data", XS_STRING_QNAME, "sqlite"),
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.sqlite.*.form",       XS_STRING_QNAME, "sqlite")
          )

        def buildLibraryBytes(labelText: String): Array[Byte] = {
          val xmlStr =
            s"""<xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
               |         xmlns:xf="http://www.w3.org/2002/xforms"
               |         xmlns:xs="http://www.w3.org/2001/XMLSchema"
               |         xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
               |         xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
               |    <xh:head>
               |        <xh:title>Library</xh:title>
               |        <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:custom-mips="fr:persist">
               |            <xf:instance id="fr-form-instance" xxf:index="id">
               |                <form><addr><grid-1><street/></grid-1></addr></form>
               |            </xf:instance>
               |            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
               |                <xf:bind id="addr-bind" name="addr" ref="addr">
               |                    <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
               |                        <xf:bind id="street-bind" name="street" ref="street"/>
               |                    </xf:bind>
               |                </xf:bind>
               |            </xf:bind>
               |            <xf:instance id="fr-form-metadata" xxf:readonly="true">
               |                <metadata>
               |                    <application-name>sqlite</application-name>
               |                    <form-name>library</form-name>
               |                    <title xml:lang="en">Library</title>
               |                    <description xml:lang="en"/>
               |                    <email><templates><template name="default"><headers/><exclude-from-all-control-values/></template></templates><parameters/></email>
               |                </metadata>
               |            </xf:instance>
               |            <xf:instance id="fr-form-attachments"><attachments/></xf:instance>
               |            <xf:instance id="fr-form-resources" xxf:readonly="false">
               |                <resources>
               |                    <resource xml:lang="en">
               |                        <addr><label>Address</label></addr>
               |                        <street><label>$labelText</label><hint/></street>
               |                    </resource>
               |                </resources>
               |            </xf:instance>
               |        </xf:model>
               |    </xh:head>
               |    <xh:body>
               |        <fr:view>
               |            <fr:body>
               |                <fr:section id="addr-section" bind="addr-bind">
               |                    <xf:label ref="$$form-resources/addr/label"/>
               |                    <fr:grid id="grid-1-grid" bind="grid-1-bind">
               |                        <fr:c x="1" y="1" w="12">
               |                            <xf:input id="street-control" bind="street-bind">
               |                                <xf:label ref="$$form-resources/street/label"/>
               |                                <xf:hint ref="$$form-resources/street/hint"/>
               |                                <xf:alert ref="$$fr-resources/detail/labels/alert"/>
               |                            </xf:input>
               |                        </fr:c>
               |                    </fr:grid>
               |                </fr:section>
               |            </fr:body>
               |        </fr:view>
               |    </xh:body>
               |</xh:html>""".stripMargin
          val doc = XFormsCrossPlatformSupport.stringToTinyTree(XPath.GlobalConfiguration, xmlStr, handleXInclude = false, handleLexical = false)
          val hash = FormDefinitionHash.canonicalFormContentHash(doc)
          xmlStr.replace("</metadata>", s"<content-hash>$hash</content-hash></metadata>").getBytes(StandardCharsets.UTF_8)
        }

        def buildConsumingFormBytes(formName: String, useTemplate: Boolean): Array[Byte] = {
          val (instanceXml, bindsXml, sectionXml) =
            if (useTemplate)
              (
                "<form><addr/></form>",
                """<xf:bind id="addr-bind" name="addr" ref="addr"/>""",
                """<fr:section id="addr-section" bind="addr-bind">
                  |    <xf:label ref="$form-resources/addr/label"/>
                  |    <component:addr xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/sqlite/library"/>
                  |</fr:section>""".stripMargin
              )
            else
              (
                "<form><addr><grid-1><street/></grid-1></addr></form>",
                """<xf:bind id="addr-bind" name="addr" ref="addr">
                  |    <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
                  |        <xf:bind id="street-bind" name="street" ref="street"/>
                  |    </xf:bind>
                  |</xf:bind>""".stripMargin,
                """<fr:section id="addr-section" bind="addr-bind">
                  |    <xf:label ref="$form-resources/addr/label"/>
                  |    <fr:grid id="grid-1-grid" bind="grid-1-bind">
                  |        <fr:c x="1" y="1" w="12">
                  |            <xf:input id="street-control" bind="street-bind">
                  |                <xf:label ref="$form-resources/street/label"/>
                  |                <xf:hint ref="$form-resources/street/hint"/>
                  |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
                  |            </xf:input>
                  |        </fr:c>
                  |    </fr:grid>
                  |</fr:section>""".stripMargin
              )

          val libVersionsXml =
            if (useTemplate) "<library-versions/>" else "<library-versions><app>1</app></library-versions>"

          val xmlStr =
            s"""<xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
               |         xmlns:xf="http://www.w3.org/2002/xforms"
               |         xmlns:xs="http://www.w3.org/2001/XMLSchema"
               |         xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
               |         xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
               |    <xh:head>
               |        <xh:title>$formName</xh:title>
               |        <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:custom-mips="fr:persist">
               |            <xf:instance id="fr-form-instance" xxf:index="id">
               |                $instanceXml
               |            </xf:instance>
               |            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
               |                $bindsXml
               |            </xf:bind>
               |            <xf:instance id="fr-form-metadata" xxf:readonly="true">
               |                <metadata>
               |                    <application-name>sqlite</application-name>
               |                    <form-name>$formName</form-name>
               |                    <title xml:lang="en">$formName</title>
               |                    <description xml:lang="en"/>
               |                    $libVersionsXml
               |                    <email><templates><template name="default"><headers/><exclude-from-all-control-values/></template></templates><parameters/></email>
               |                </metadata>
               |            </xf:instance>
               |            <xf:instance id="fr-form-attachments"><attachments/></xf:instance>
               |            <xf:instance id="fr-form-resources" xxf:readonly="false">
               |                <resources>
               |                    <resource xml:lang="en">
               |                        <addr><label>Address</label></addr>
               |                        <street><label>Street</label><hint/></street>
               |                    </resource>
               |                </resources>
               |            </xf:instance>
               |        </xf:model>
               |    </xh:head>
               |    <xh:body>
               |        <fr:view>
               |            <fr:body>
               |                $sectionXml
               |            </fr:body>
               |        </fr:view>
               |    </xh:body>
               |</xh:html>""".stripMargin
          val doc = XFormsCrossPlatformSupport.stringToTinyTree(XPath.GlobalConfiguration, xmlStr, handleXInclude = false, handleLexical = false)
          val hash = FormDefinitionHash.canonicalFormContentHash(doc)
          xmlStr.replace("</metadata>", s"<content-hash>$hash</content-hash></metadata>").getBytes(StandardCharsets.UTF_8)
        }

        def fetchSummaryHtml(): String = {
          val (_, resp, _, _) =
            TestHttpClient.connect(
              url        = "/fr/orbeon/builder/summary",
              method     = HttpMethod.GET,
              headers    = Map.empty,
              content    = None,
              attributes = sqliteOverrides
            )
          try {
            assert(resp.statusCode == StatusCode.Ok)
            useAndClose(resp.content.stream)(is => new String(is.readAllBytes(), StandardCharsets.UTF_8))
          } finally {
            resp.disconnect()
          }
        }

        def readFormMetadata(formName: String): String =
          useAndClose(
            connection.prepareStatement(
              "SELECT form_metadata FROM orbeon_form_definition WHERE app = 'sqlite' AND form = ? ORDER BY last_modified_time DESC LIMIT 1"
            )
          ) { ps =>
            ps.setString(1, formName)
            useAndClose(ps.executeQuery()) { rs =>
              assert(rs.next())
              rs.getString(1)
            }
          }

        val libDocId   = "1795400000000000000000000000000000000001"
        val usesDocId  = "1795400000000000000000000000000000000002"
        val noTplDocId = "1795400000000000000000000000000000000003"

        val libV1Bytes   = buildLibraryBytes("Street")
        val usesBytes    = buildConsumingFormBytes("uses-template", useTemplate = true)
        val noTplBytes   = buildConsumingFormBytes("no-template",   useTemplate = false)

        // 1. Save & publish library v1, then save & publish both forms
        saveInFormBuilder(libDocId,   libV1Bytes, sqliteOverrides)
        publishFormDefinition(libDocId, libV1Bytes, version = "1", available = true, sqliteOverrides)

        saveInFormBuilder(usesDocId,  usesBytes,  sqliteOverrides)
        saveInFormBuilder(noTplDocId, noTplBytes, sqliteOverrides)
        publishFormDefinition(usesDocId,  usesBytes,  version = "1", available = true, sqliteOverrides)
        publishFormDefinition(noTplDocId, noTplBytes, version = "1", available = true, sqliteOverrides)

        val usesMeta  = readFormMetadata("uses-template")
        val noTplMeta = readFormMetadata("no-template")
        assert(usesMeta.contains("<library-versions>"))
        assert(usesMeta.contains("""<app content-hash=""""))
        assert(! noTplMeta.contains("""content-hash=""""))

        // Initially everything is up to date -> 0 trailing badges
        val initialHtml = fetchSummaryHtml()
        assert(initialHtml.contains("uses-template"))
        assert(initialHtml.contains("no-template"))
        assert(! initialHtml.contains("fr-pills-trailing-badge"))

        // 2. Edit & republish `sqlite/library` under the SAME version `1`
        Thread.sleep(25L)
        val libV1UpdatedBytes = buildLibraryBytes("Street Address")
        saveInFormBuilder(libDocId, libV1UpdatedBytes, sqliteOverrides)
        publishFormDefinition(libDocId, libV1UpdatedBytes, version = "1", available = true, sqliteOverrides)

        // Now ONLY `uses-template` shows `Library updated` (`.fr-pill-info`); `no-template` has no badge
        val afterLibUpdateHtml = fetchSummaryHtml()
        val badgesAfterLibUpdate = """<span[^>]*fr-pills-trailing-badge[^>]*>.*?</span>""".r.findAllIn(afterLibUpdateHtml).toList
        assert(badgesAfterLibUpdate.size == 1, s"Expected 1 badge, got ${badgesAfterLibUpdate.size}: ${badgesAfterLibUpdate.mkString(" | ")}")
        assert(badgesAfterLibUpdate.head.contains("fr-pill-info"))
        assert(badgesAfterLibUpdate.head.contains("Section library sqlite/library v1 was updated after v1 was published. Republish to apply changes."))
        assert(badgesAfterLibUpdate.head.contains(">Library updated<"))

        // 3. `/fr/admin` availability toggle (`upgrade-form-definition=false`) must preserve the old `@content-hash` so `Library updated` remains
        Thread.sleep(25L)
        val (_, getPubResp, _, _) =
          TestHttpClient.connect(
            url        = "/fr/service/persistence/crud/sqlite/uses-template/form/form.xhtml",
            method     = HttpMethod.GET,
            headers    = Map(Version.OrbeonFormDefinitionVersion -> List("1")),
            content    = None,
            attributes = sqliteOverrides
          )
        val pubUsesBytes =
          try {
            assert(getPubResp.statusCode == StatusCode.Ok)
            useAndClose(getPubResp.content.stream)(_.readAllBytes())
          } finally {
            getPubResp.disconnect()
          }

        val (_, adminToggleResp, _, _) =
          TestHttpClient.connect(
            url        = "/fr/service/publish?document-id=&form-definition-version=1&available=false&upgrade-form-definition=false",
            method     = HttpMethod.POST,
            headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
            content    = Some(StreamedContent.fromBytes(pubUsesBytes, Some(ContentTypes.XmlContentType))),
            attributes = sqliteOverrides
          )
        try {
          assert(adminToggleResp.statusCode == StatusCode.Ok)
        } finally {
          adminToggleResp.disconnect()
        }

        val afterToggleHtml = fetchSummaryHtml()
        assert(afterToggleHtml.contains(">Library updated<"))

        // 4. Republish `uses-template` (`upgrade-form-definition=true`) -> updates `@content-hash` and clears `Library updated`
        Thread.sleep(25L)
        publishFormDefinition(usesDocId, usesBytes, version = "1", available = true, sqliteOverrides)

        val afterRepublishHtml = fetchSummaryHtml()
        assert(! afterRepublishHtml.contains("fr-pills-trailing-badge"))
      }
    }
  }

  private object Private {

    val SampleFormUrl = "oxf:/org/orbeon/oxf/fb/template-with-sections-repeats.xhtml"

    def buildFormDefinitionBytes(app: String, form: String): Array[Byte] = {
      val doc        = org.orbeon.dom.Document(ProcessorUtils.createDocumentFromURL(SampleFormUrl, null).getRootElement.createCopy)
      val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)

      (docWrapper.rootElement descendant "application-name").head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText(app)
      (docWrapper.rootElement descendant "form-name")       .head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText(form)

      doc.getRootElement.serializeToString().getBytes(StandardCharsets.UTF_8)
    }

    def saveInFormBuilder(documentId: String, formBytes: Array[Byte], attributes: Map[String, AnyRef]): Unit = {
      val (_, response, _, _) =
        TestHttpClient.connect(
          url        = s"/fr/service/persistence/crud/orbeon/builder/data/$documentId/data.xml",
          method     = HttpMethod.PUT,
          headers    = Map(
            Headers.ContentType                 -> List(ContentTypes.XmlContentType),
            Version.OrbeonFormDefinitionVersion -> List("1")
          ),
          content    = Some(StreamedContent.fromBytes(formBytes, Some(ContentTypes.XmlContentType))),
          attributes = attributes
        )
      try {
        assert(response.statusCode == StatusCode.Created || response.statusCode == StatusCode.NoContent)
      } finally {
        response.disconnect()
      }
    }

    def publishFormDefinition(
      documentId: String,
      formBytes : Array[Byte],
      version   : String,
      available : Boolean,
      attributes: Map[String, AnyRef]
    ): Unit = {
      val (_, response, _, _) =
        TestHttpClient.connect(
          url        = s"/fr/service/publish?document-id=$documentId&form-definition-version=$version&available=$available",
          method     = HttpMethod.POST,
          headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
          content    = Some(StreamedContent.fromBytes(formBytes, Some(ContentTypes.XmlContentType))),
          attributes = attributes
        )
      try {
        assert(response.statusCode == StatusCode.Ok)
      } finally {
        response.disconnect()
      }
    }
  }
}
