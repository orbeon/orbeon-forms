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
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.fr.permission.{AnyOperation, Operation, Operations, SpecificOperations}
import org.orbeon.oxf.fr.persistence.api.PersistenceApi.DataDetails
import org.orbeon.oxf.fr.{FormDefinitionHash, FormRunnerSupport, Version}
import org.orbeon.oxf.http.{Headers, HttpMethod, StatusCode}
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.{ContentTypes, XPath}
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsCrossPlatformSupport
import org.scalatest.funspec.AnyFunSpecLike

import java.nio.charset.StandardCharsets
import java.time.Instant


class LandingUnifiedFormsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private def buildFormBytes(app: String, form: String, title: String, includeHash: Boolean = true): Array[Byte] = {
    val xmlStr =
      s"""<xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
         |         xmlns:xf="http://www.w3.org/2002/xforms"
         |         xmlns:xs="http://www.w3.org/2001/XMLSchema"
         |         xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
         |         xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
         |    <xh:head>
         |        <xh:title>$title</xh:title>
         |        <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:custom-mips="fr:persist">
         |            <xf:instance id="fr-form-instance" xxf:index="id">
         |                <form><section-1><grid-1><control-1/></grid-1></section-1></form>
         |            </xf:instance>
         |            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
         |                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
         |                    <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
         |                        <xf:bind id="control-1-bind" name="control-1" ref="control-1"/>
         |                    </xf:bind>
         |                </xf:bind>
         |            </xf:bind>
         |            <xf:instance id="fr-form-metadata" xxf:readonly="true">
         |                <metadata>
         |                    <application-name>$app</application-name>
         |                    <form-name>$form</form-name>
         |                    <title xml:lang="en">$title</title>
         |                    <description xml:lang="en"/>
         |                    <email><templates><template name="default"><headers/><exclude-from-all-control-values/></template></templates><parameters/></email>
         |                </metadata>
         |            </xf:instance>
         |            <xf:instance id="fr-form-attachments"><attachments/></xf:instance>
         |            <xf:instance id="fr-form-resources" xxf:readonly="false">
         |                <resources>
         |                    <resource xml:lang="en">
         |                        <section-1><label>Section 1</label></section-1>
         |                        <control-1><label>$title Field</label><hint/></control-1>
         |                    </resource>
         |                </resources>
         |            </xf:instance>
         |        </xf:model>
         |    </xh:head>
         |    <xh:body>
         |        <fr:view>
         |            <fr:body>
         |                <fr:section id="section-1-section" bind="section-1-bind">
         |                    <xf:label ref="$$form-resources/section-1/label"/>
         |                    <fr:grid id="grid-1-grid" bind="grid-1-bind">
         |                        <fr:c x="1" y="1" w="12">
         |                            <xf:input id="control-1-control" bind="control-1-bind">
         |                                <xf:label ref="$$form-resources/control-1/label"/>
         |                                <xf:hint ref="$$form-resources/control-1/hint"/>
         |                                <xf:alert ref="$$fr-resources/detail/labels/alert"/>
         |                            </xf:input>
         |                        </fr:c>
         |                    </fr:grid>
         |                </fr:section>
         |            </fr:body>
         |        </fr:view>
         |    </xh:body>
         |</xh:html>""".stripMargin

    val finalXml =
      if (includeHash) {
        val doc  = XFormsCrossPlatformSupport.stringToTinyTree(XPath.GlobalConfiguration, xmlStr, handleXInclude = false, handleLexical = false)
        val hash = FormDefinitionHash.canonicalFormContentHash(doc)
        xmlStr.replace("</metadata>", s"<content-hash>$hash</content-hash></metadata>")
      } else {
        xmlStr
      }

    finalXml.getBytes(StandardCharsets.UTF_8)
  }

  private def putBuilderForm(docId: String, bytes: Array[Byte], attributes: Map[String, AnyRef]): Unit = {
    val (_, resp, _, _) =
      TestHttpClient.connect(
        url        = s"/fr/service/persistence/crud/orbeon/builder/data/$docId/data.xml",
        method     = HttpMethod.PUT,
        headers    = Map(
          Headers.ContentType                 -> List(ContentTypes.XmlContentType),
          Version.OrbeonFormDefinitionVersion -> List("1")
        ),
        content    = Some(StreamedContent.fromBytes(bytes, Some(ContentTypes.XmlContentType))),
        attributes = attributes
      )
    try assert(resp.statusCode == StatusCode.Created)
    finally resp.disconnect()
  }

  private def publishForm(bytes: Array[Byte], documentIdOpt: Option[String], attributes: Map[String, AnyRef]): Unit = {
    val query = documentIdOpt.map(id => s"?document-id=$id").getOrElse("")
    val (_, resp, _, _) =
      TestHttpClient.connect(
        url        = s"/fr/service/publish$query",
        method     = HttpMethod.POST,
        headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
        content    = Some(StreamedContent.fromBytes(bytes, Some(ContentTypes.XmlContentType))),
        attributes = attributes
      )
    try assert(resp.statusCode == StatusCode.Ok)
    finally resp.disconnect()
  }

  private def postLandingForms(
    includeInProgress    : Boolean,
    includeAuthoringLinks: Boolean,
    appOpt               : Option[String]            = None,
    excludeApps          : List[String]              = Nil,
    queryOpt             : Option[String]            = None,
    attributes           : Map[String, AnyRef],
    extraHeaders         : Map[String, List[String]] = Map.empty
  ) = {
    val appFilters =
      appOpt.map(a => <filter metadata="application-name" match="exact">{a}</filter>).toSeq ++
      excludeApps.map(ea => <filter metadata="application-name" match="exact" exclude="true">{ea}</filter>)
    val queryNode =
      queryOpt.map(q => <query>{q}</query>).toSeq

    val bodyXml =
      <search ignore-admin-permissions="true" xml:lang="en"
              include-in-progress={includeInProgress.toString}
              include-authoring-links={includeAuthoringLinks.toString}>
        {queryNode}
        {appFilters}
        <filter metadata="form-version" match="exact">latest</filter>
        <filter metadata="operations" match="token" combinator="or">create list</filter>
        <sort metadata="last-modified" direction="desc"/>
        <pagination page-number="1" page-size="20"/>
      </search>.toString.getBytes(StandardCharsets.UTF_8)

    val (_, resp, _, _) =
      TestHttpClient.connect(
        url        = "/fr/service/landing/forms",
        method     = HttpMethod.POST,
        headers    = extraHeaders + (Headers.ContentType -> List(ContentTypes.XmlContentType)),
        content    = Some(StreamedContent.fromBytes(bodyXml, Some(ContentTypes.XmlContentType))),
        attributes = attributes
      )
    try {
      assert(resp.statusCode == StatusCode.Ok)
      useAndClose(resp.content.stream) { is =>
        XFormsCrossPlatformSupport.readTinyTree(
          XPath.GlobalConfiguration,
          is,
          "/fr/service/landing/forms",
          handleXInclude = false,
          handleLexical  = false
        ).rootElement
      }
    } finally {
      resp.disconnect()
    }
  }

  describe("Landing unified forms service & page") {

    it("returns the union of published and in-progress forms, excludes libraries, and renders badges & edit links on /fr/") {
      withTempSQLite { _ =>
        val sqliteOverrides =
          propertiesOverride(
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.sqlite.*.form",       XS_STRING_QNAME, "sqlite"),
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon-demos.*.form", XS_STRING_QNAME, "sqlite"),
            PropertyParams(Map.empty, "oxf.fr.persistence.provider._.library.form",      XS_STRING_QNAME, "sqlite"),
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon.builder.data", XS_STRING_QNAME, "sqlite")
          )

        val orderDocId   = "1111111111111111111111111111111111111101"
        val invoiceDocId = "1111111111111111111111111111111111111102"
        val draftDocId   = "1111111111111111111111111111111111111103"
        val libDocId     = "1111111111111111111111111111111111111104"
        val demoDocId    = "1111111111111111111111111111111111111105"

        // 1. Published + up-to-date in Form Builder
        val orderBytes = buildFormBytes("sqlite", "order", "Customer Order")
        putBuilderForm(orderDocId, orderBytes, sqliteOverrides)
        publishForm(orderBytes, Some(orderDocId), sqliteOverrides)

        // 2. Published + modified in Form Builder
        val invoiceV1Bytes = buildFormBytes("sqlite", "invoice", "Invoice v1")
        val invoiceV2Bytes = buildFormBytes("sqlite", "invoice", "Invoice v2 Edited")
        putBuilderForm(invoiceDocId, invoiceV2Bytes, sqliteOverrides)
        publishForm(invoiceV1Bytes, Some(invoiceDocId), sqliteOverrides)

        // 3. Unpublished in Form Builder only
        val draftBytes = buildFormBytes("sqlite", "new-survey", "New Survey")
        putBuilderForm(draftDocId, draftBytes, sqliteOverrides)

        // 4. Published-only form (no Form Builder doc)
        val deployedBytes = buildFormBytes("sqlite", "deployed-only", "Deployed Only")
        publishForm(deployedBytes, None, sqliteOverrides)

        // 5. Library form in Form Builder (must be excluded by default)
        val libBytes = buildFormBytes("sqlite", "library", "SQLite Library")
        putBuilderForm(libDocId, libBytes, sqliteOverrides)

        // 6. Demo form (published + in Form Builder)
        val demoBytes = buildFormBytes("orbeon-demos", "sample-demo", "Sample Demo")
        putBuilderForm(demoDocId, demoBytes, sqliteOverrides)
        publishForm(demoBytes, Some(demoDocId), sqliteOverrides)

        // Query unified workspace forms (excluding demo apps)
        val workspaceRoot = postLandingForms(
          includeInProgress     = true,
          includeAuthoringLinks = true,
          excludeApps           = List("orbeon", "orbeon-demos", "orbeon-features", "orbeon-screenshots"),
          attributes            = sqliteOverrides
        )

        val workspaceForms = (workspaceRoot / "form").toList
        val byFormName     = workspaceForms.map(f => (f / "form-name").stringValue -> f).toMap

        assert(byFormName.keySet == Set("order", "invoice", "new-survey", "deployed-only"))
        assert(! byFormName.contains("library"))

        // Up-to-date merged form
        val orderElem = byFormName("order")
        assert(orderElem.attValue("published") == "true")
        assert((orderElem / "authoring-href").stringValue == s"/fr/orbeon/builder/edit/$orderDocId")
        assert((orderElem / "has-unpublished-changes").isEmpty)

        // Modified merged form
        val invoiceElem = byFormName("invoice")
        assert(invoiceElem.attValue("published") == "true")
        assert((invoiceElem / "authoring-href").stringValue == s"/fr/orbeon/builder/edit/$invoiceDocId")
        assert((invoiceElem / "has-unpublished-changes").stringValue == "true")

        // Unpublished-only form
        val draftElem = byFormName("new-survey")
        assert(draftElem.attValue("published") == "false")
        assert((draftElem / "authoring-href").stringValue == s"/fr/orbeon/builder/edit/$draftDocId")

        // Published-only form (no edit link)
        val deployedElem = byFormName("deployed-only")
        assert(deployedElem.attValue("published") == "true")
        assert((deployedElem / "authoring-href").isEmpty)

        // Query demo forms (union + edit icon enabled)
        val demosRoot = postLandingForms(
          includeInProgress     = true,
          includeAuthoringLinks = true,
          appOpt                = Some("orbeon-demos"),
          attributes            = sqliteOverrides
        )
        val demoFormOpt = (demosRoot / "form").find(f => (f / "form-name").stringValue == "sample-demo")
        assert(demoFormOpt.isDefined)
        assert((demoFormOpt.get / "authoring-href").stringValue == s"/fr/orbeon/builder/edit/$demoDocId")

        // Published-only mode with edit links enabled: excludes unpublished-only `new-survey`, keeps edit link on `order`
        val pubWithEditRoot = postLandingForms(
          includeInProgress     = false,
          includeAuthoringLinks = true,
          excludeApps           = List("orbeon", "orbeon-demos", "orbeon-features", "orbeon-screenshots"),
          attributes            = sqliteOverrides
        )
        val pubWithEditByName = (pubWithEditRoot / "form").map(f => (f / "form-name").stringValue -> f).toMap
        assert(pubWithEditByName.keySet == Set("order", "invoice", "deployed-only"))
        assert((pubWithEditByName("order") / "authoring-href").stringValue == s"/fr/orbeon/builder/edit/$orderDocId")

        // Free-text query matches unpublished title as well as published title
        val surveyQueryRoot = postLandingForms(
          includeInProgress     = true,
          includeAuthoringLinks = true,
          excludeApps           = List("orbeon", "orbeon-demos", "orbeon-features", "orbeon-screenshots"),
          queryOpt              = Some("Survey"),
          attributes            = sqliteOverrides
        )
        assert((surveyQueryRoot / "form" / "form-name").map(_.stringValue).toList == List("new-survey"))

        // Render actual Landing page `/fr/` and verify cards, edit links, and badges appear
        val (_, landingResp, landingSessionOpt, _) =
          TestHttpClient.connect(
            url        = "/fr/",
            method     = HttpMethod.GET,
            headers    = Map.empty,
            content    = None,
            attributes = sqliteOverrides
          )
        val landingHtml =
          try {
            assert(landingResp.statusCode == StatusCode.Ok)
            useAndClose(landingResp.content.stream)(is => new String(is.readAllBytes(), StandardCharsets.UTF_8))
          } finally {
            landingResp.disconnect()
          }

        assert(landingHtml.contains(s"/fr/orbeon/builder/edit/$orderDocId"))
        assert(landingHtml.contains(s"/fr/orbeon/builder/edit/$invoiceDocId"))
        assert(landingHtml.contains(s"/fr/orbeon/builder/edit/$draftDocId"))
        // Demos tab is detected as non-empty (panel not `xforms-hidden`) but initially hidden and lazy-loaded until activated
        assert(landingHtml.contains("""data-initial-tab="workspace""""))
        assert(landingHtml.contains("""id="fr-landing-panel-demos" class="fr-landing-panel  fr-landing-panel-initial-hidden""""))
        assert(! landingHtml.contains(s"/fr/orbeon/builder/edit/$demoDocId"))
        assert(landingHtml.contains("Unpublished"))
        assert(landingHtml.contains("Modified"))
        assert(landingHtml.contains("/fr/sqlite/deployed-only/summary"))
        assert(landingHtml.contains("""<div class="fr-card-row-actions """))
        assert(landingHtml.contains("""class="fr-card-row-secondary fr-card-row-published """))
        assert(landingHtml.contains("""class="fr-card-row-secondary fr-card-row-edit """))

        // Dispatch `fr-landing-activate-demos` via `/xforms-server` and verify Demo Forms loads
        val uuidRe   = """<script src="/orbeon/xforms-server/form/dynamic/([^.]+)\.js"""".r
        val pageUuid = uuidRe.findFirstMatchIn(landingHtml).map(_.group(1)).getOrElse(fail("Missing XForms UUID in /fr/ HTML"))
        val activateReqBody =
          s"""<xxf:event-request xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
             |    <xxf:uuid>$pageUuid</xxf:uuid>
             |    <xxf:sequence>1</xxf:sequence>
             |    <xxf:action>
             |        <xxf:event name="fr-landing-activate-demos" source-control-id="fr-form-model"/>
             |    </xxf:action>
             |</xxf:event-request>""".stripMargin.getBytes(StandardCharsets.UTF_8)

        val (_, activateResp, _, _) =
          TestHttpClient.connect(
            url             = "/xforms-server",
            method          = HttpMethod.POST,
            headers         = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
            content         = Some(StreamedContent.fromBytes(activateReqBody, Some(ContentTypes.XmlContentType))),
            providedSession = landingSessionOpt,
            attributes      = sqliteOverrides
          )
        try {
          assert(activateResp.statusCode == StatusCode.Ok)
          val ajaxXml = useAndClose(activateResp.content.stream)(is => new String(is.readAllBytes(), StandardCharsets.UTF_8))
          assert(ajaxXml.contains("Sample Demo"), s"Expected Sample Demo in activate response, got: $ajaxXml")
          assert(ajaxXml.contains(s"/fr/orbeon/builder/edit/$demoDocId"), s"Expected demo edit href in activate response, got: $ajaxXml")
        } finally {
          activateResp.disconnect()
        }
      }
    }

    it("auto-selects Demos on an empty Workspace, honors `oxf.fr.landing.default-tab` and `?tab=` param, and lazy-loads Workspace symmetrically") {
      withTempSQLite { _ =>
        val baseProps = List(
          PropertyParams(Map.empty, "oxf.fr.persistence.provider.sqlite.*.form",       XS_STRING_QNAME, "sqlite"),
          PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon-demos.*.form", XS_STRING_QNAME, "sqlite"),
          PropertyParams(Map.empty, "oxf.fr.persistence.provider._.library.form",      XS_STRING_QNAME, "sqlite"),
          PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon.builder.data", XS_STRING_QNAME, "sqlite")
        )

        def attrsWithDefaultTab(defaultTabOpt: Option[String]): Map[String, AnyRef] =
          propertiesOverride(
            (baseProps ++ defaultTabOpt.map(v => PropertyParams(Map.empty, "oxf.fr.landing.default-tab", XS_STRING_QNAME, v)))*
          )

        def getLanding(url: String, defaultTabOpt: Option[String] = None): (String, Option[org.orbeon.oxf.externalcontext.ExternalContext.Session]) = {
          val (_, resp, sessionOpt, _) =
            TestHttpClient.connect(
              url        = url,
              method     = HttpMethod.GET,
              headers    = Map.empty,
              content    = None,
              attributes = attrsWithDefaultTab(defaultTabOpt)
            )
          val html =
            try {
              assert(resp.statusCode == StatusCode.Ok)
              useAndClose(resp.content.stream)(is => new String(is.readAllBytes(), StandardCharsets.UTF_8))
            } finally {
              resp.disconnect()
            }
          (html, sessionOpt)
        }

        val attrs = attrsWithDefaultTab(None)

        // Seed only a demo form and global `_` library (matching a fresh install with zero workspace forms)
        val demoDocId = "2222222222222222222222222222222222222201"
        val demoBytes = buildFormBytes("orbeon-demos", "sample-demo", "Sample Demo")
        putBuilderForm(demoDocId, demoBytes, attrs)
        publishForm(demoBytes, Some(demoDocId), attrs)

        val libDocId = "2222222222222222222222222222222222222202"
        val libBytes = buildFormBytes("_", "library", "Global Library")
        putBuilderForm(libDocId, libBytes, attrs)
        publishForm(libBytes, Some(libDocId), attrs)

        // 1. Fresh install (`default-tab = auto`): lands on Demos, eagerly loads Demo Forms, lazy-loads Workspace
        val (freshHtml, freshSessionOpt) = getLanding("/fr/")
        assert(freshHtml.contains("""data-initial-tab="demos""""))
        assert(freshHtml.contains("""data-tab-param="""""))
        assert(freshHtml.contains("""id="fr-landing-panel-workspace" class="fr-landing-panel  fr-landing-panel-initial-hidden""""))
        assert(freshHtml.contains("""id="fr-landing-panel-demos" class="fr-landing-panel  """"))
        assert(freshHtml.contains("Sample Demo"))

        // Dispatch `fr-landing-activate-workspace` and verify Workspace card loads cleanly
        val uuidRe   = """<script src="/orbeon/xforms-server/form/dynamic/([^.]+)\.js"""".r
        val pageUuid = uuidRe.findFirstMatchIn(freshHtml).map(_.group(1)).getOrElse(fail("Missing XForms UUID in /fr/ HTML"))
        val activateWsReqBody =
          s"""<xxf:event-request xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
             |    <xxf:uuid>$pageUuid</xxf:uuid>
             |    <xxf:sequence>1</xxf:sequence>
             |    <xxf:action>
             |        <xxf:event name="fr-landing-activate-workspace" source-control-id="fr-form-model"/>
             |    </xxf:action>
             |</xxf:event-request>""".stripMargin.getBytes(StandardCharsets.UTF_8)

        val (_, activateWsResp, _, _) =
          TestHttpClient.connect(
            url             = "/xforms-server",
            method          = HttpMethod.POST,
            headers         = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
            content         = Some(StreamedContent.fromBytes(activateWsReqBody, Some(ContentTypes.XmlContentType))),
            providedSession = freshSessionOpt,
            attributes      = attrs
          )
        try {
          assert(activateWsResp.statusCode == StatusCode.Ok)
          val ajaxXml = useAndClose(activateWsResp.content.stream)(is => new String(is.readAllBytes(), StandardCharsets.UTF_8))
          assert(ajaxXml.contains("No forms yet"), s"Expected empty Workspace onboarding message after activation, got: $ajaxXml")
        } finally {
          activateWsResp.disconnect()
        }

        // 2. `?tab=workspace` overrides `auto` even when Workspace is empty
        val (paramWsHtml, _) = getLanding("/fr/?tab=workspace")
        assert(paramWsHtml.contains("""data-initial-tab="workspace""""))
        assert(paramWsHtml.contains("""data-tab-param="workspace""""))
        assert(paramWsHtml.contains("No forms yet"))

        // 3. `oxf.fr.landing.default-tab = workspace` forces Workspace even when empty
        val (propWsHtml, _) = getLanding("/fr/", defaultTabOpt = Some("workspace"))
        assert(propWsHtml.contains("""data-initial-tab="workspace""""))
        assert(propWsHtml.contains("""data-tab-param="""""))

        // 4. Add a single unpublished in-progress form in Workspace: `auto` now switches to Workspace
        val draftBytes = buildFormBytes("sqlite", "first-draft", "First Draft Form")
        putBuilderForm("2222222222222222222222222222222222222203", draftBytes, attrs)

        val (autoWithDraftHtml, _) = getLanding("/fr/")
        assert(autoWithDraftHtml.contains("""data-initial-tab="workspace""""))
        assert(autoWithDraftHtml.contains("First Draft Form"))
        assert(! autoWithDraftHtml.contains("Sample Demo"))

        // 5. `oxf.fr.landing.default-tab = demos` (demo.orbeon.com scenario): lands on Demos even when Workspace has forms
        val (propDemosHtml, _) = getLanding("/fr/", defaultTabOpt = Some("demos"))
        assert(propDemosHtml.contains("""data-initial-tab="demos""""))
        assert(propDemosHtml.contains("Sample Demo"))
        assert(! propDemosHtml.contains("First Draft Form"))

        // 6. `?tab=demos` overrides `auto` when Workspace has forms, and `?tab=workspace` overrides `default-tab = demos`
        val (paramDemosHtml, _) = getLanding("/fr/?tab=demos")
        assert(paramDemosHtml.contains("""data-initial-tab="demos""""))
        assert(paramDemosHtml.contains("""data-tab-param="demos""""))
        assert(paramDemosHtml.contains("Sample Demo"))

        val (paramWsOverPropDemosHtml, _) = getLanding("/fr/?tab=workspace", defaultTabOpt = Some("demos"))
        assert(paramWsOverPropDemosHtml.contains("""data-initial-tab="workspace""""))
        assert(paramWsOverPropDemosHtml.contains("""data-tab-param="workspace""""))
        assert(paramWsOverPropDemosHtml.contains("First Draft Form"))
      }
    }

    it("enforces form-builder-permissions.xml roles, document operations, app filters, and library exclusion") {
      val now = Instant.parse("2026-04-01T12:00:00Z")

      def mkDoc(docId: String, app: String, form: String, title: String, ops: Option[Operations]): DataDetails =
        DataDetails(
          createdTime        = now,
          createdBy          = Some("alice"),
          createdByGroupname = None,
          modifiedTime       = now,
          lastModifiedBy     = Some("alice"),
          workflowStage      = None,
          documentId         = docId,
          isDraft            = false,
          operations         = ops,
          details            = List(app, form, title, "hash-" + docId)
        )

      val fbConfigDoc =
        XFormsCrossPlatformSupport.stringToTinyTree(
          XPath.GlobalConfiguration,
          """<roles>
            |  <role name="acme-author" app="acme" form="*"/>
            |  <role name="hr-viewer"   app="hr"   form="onboarding"/>
            |</roles>""".stripMargin,
          handleXInclude = false,
          handleLexical  = false
        )

      val docs = List(
        mkDoc("d1", "acme", "order",      "Acme Order",     Some(AnyOperation)),
        mkDoc("d2", "acme", "library",    "Acme Library",   Some(AnyOperation)),
        mkDoc("d3", "hr",   "onboarding", "HR Onboarding",  Some(SpecificOperations(Set(Operation.Read)))),
        mkDoc("d4", "hr",   "payroll",    "HR Payroll",     Some(AnyOperation)),
        mkDoc("d5", "acme", "secret",     "Acme No Ops",    None),
        mkDoc("d6", "orbeon-demos", "demo", "Demo Form",    Some(AnyOperation))
      )

      // Role `acme-author` + `hr-viewer`: sees `acme/order` (edit) and `hr/onboarding` (view-only);
      // excludes `acme/library` (library), `hr/payroll` (not permitted by role), `acme/secret` (no operations), `orbeon-demos/demo` (not permitted by role)
      val filtered =
        FormBuilderInProgressFormsProvider.filterAndMapDocuments(
          docs             = docs,
          fbConfigOpt      = Some(fbConfigDoc),
          incomingRoles    = Set("acme-author", "hr-viewer"),
          appOpt           = None,
          excludeApps      = Set("orbeon-demos"),
          includeLibraries = false
        )

      assert(filtered.map(r => (r.app, r.form, r.editHrefOpt.isDefined, r.viewHrefOpt.isDefined)) == List(
        ("acme", "order",      true,  true),
        ("hr",   "onboarding", false, true)
      ))

      // Unprivileged user with no matching role sees nothing
      val unprivileged =
        FormBuilderInProgressFormsProvider.filterAndMapDocuments(
          docs             = docs,
          fbConfigOpt      = Some(fbConfigDoc),
          incomingRoles    = Set("guest"),
          appOpt           = None,
          excludeApps      = Set.empty,
          includeLibraries = false
        )
      assert(unprivileged.isEmpty)
    }
  }
}
