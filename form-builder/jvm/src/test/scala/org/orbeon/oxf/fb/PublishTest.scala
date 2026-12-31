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
import org.orbeon.oxf.fr.{FormRunnerSupport, NodeInfoCell, Version}
import org.orbeon.oxf.http.{Headers, HttpMethod, StatusCode}
import org.orbeon.oxf.processor.ProcessorUtils
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.{ContentTypes, XPath}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.analysis.controls.AttributeControl
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.XFormsValueControl
import org.orbeon.oxf.xforms.control.controls.{XFormsGroupControl, XXFormsAttributeControl}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsCrossPlatformSupport
import org.scalatest.funspec.AnyFunSpecLike

import java.nio.charset.StandardCharsets


class PublishTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private val UnannotatedFormUrl = "oxf:/org/orbeon/oxf/fb/template-with-sections-repeats.xhtml"

  private def loadFormDefinitionBytes(app: String, form: String): Array[Byte] = {
    val doc        = ProcessorUtils.createDocumentFromURL(UnannotatedFormUrl, null)
    val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)

    // Ensure the input form genuinely contains `<fr:grid>` elements without `@id` so that
    // `annotate.xpl` -> `migrateGridsEnclosingElements` -> `addMissingGridIds` -> `nextIds` -> `readXcvFromClipboard`
    // is exercised with `count > 0`.
    val gridsBeforePublish = docWrapper.rootElement descendant NodeInfoCell.GridTest
    assert(gridsBeforePublish.nonEmpty)
    assert(gridsBeforePublish.exists(! _.hasId))

    (docWrapper.rootElement descendant "application-name").head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText(app)
    (docWrapper.rootElement descendant "form-name")       .head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText(form)

    doc.getRootElement.serializeToString().getBytes(StandardCharsets.UTF_8)
  }

  private def readResponseXml(url: String, response: org.orbeon.oxf.http.HttpResponse): NodeInfo =
    useAndClose(response.content.stream) { is =>
      XFormsCrossPlatformSupport.readTinyTree(
        XPath.GlobalConfiguration,
        is,
        url,
        handleXInclude = false,
        handleLexical  = false
      ).rootElement
    }

  private def assertPublishedFormHasGridIds(app: String, form: String): Unit = {
    val crudFormUrl = s"/fr/service/persistence/crud/$app/$form/form/form.xhtml"
    val (_, getResponse, getSessionOpt, _) =
      TestHttpClient.connect(
        url     = crudFormUrl,
        method  = HttpMethod.GET,
        headers = Map.empty,
        content = None
      )

    try {
      assert(getResponse.statusCode == StatusCode.Ok)
      assert(getSessionOpt.isEmpty)

      val publishedRoot  = readResponseXml(crudFormUrl, getResponse)
      val publishedGrids = publishedRoot descendant NodeInfoCell.GridTest
      assert(publishedGrids.nonEmpty)
      assert(publishedGrids.forall(_.hasId))
    } finally {
      getResponse.disconnect()
    }
  }

  private lazy val sqlitePublishOverrides =
    propertiesOverride(
      PropertyParams(Map.empty, "oxf.fr.persistence.provider._.library.form",      XS_STRING_QNAME, "sqlite"),
      PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon.builder.data", XS_STRING_QNAME, "sqlite")
    )

  describe("Publish API (#8083)") {

    it("must publish a POSTed form definition without creating a session") {
      withTempSQLite { _ =>
        val app       = "sqlite"
        val form      = "issue-8083-posted"
        val formBytes = loadFormDefinitionBytes(app, form)

        val publishUrl = "/fr/service/publish"
        val (_, response, sessionOpt, _) =
          TestHttpClient.connect(
            url        = publishUrl,
            method     = HttpMethod.POST,
            headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
            content    = Some(StreamedContent.fromBytes(formBytes, Some(ContentTypes.XmlContentType))),
            attributes = sqlitePublishOverrides
          )

        try {
          assert(response.statusCode == StatusCode.Ok)
          assert(sessionOpt.isEmpty)

          val responseRoot = readResponseXml(publishUrl, response)
          assert((responseRoot / "app").stringValue               == app)
          assert((responseRoot / "form").stringValue              == form)
          assert((responseRoot / "published-version").stringValue == "1")
        } finally {
          response.disconnect()
        }

        assertPublishedFormHasGridIds(app, form)
      }
    }

    it("must publish a stored Form Builder form definition by document ID without creating a session") {
      withTempSQLite { _ =>
        val app        = "sqlite"
        val form       = "issue-8083-stored"
        val documentId = "8083000000000000000000000000000000000001"
        val formBytes  = loadFormDefinitionBytes(app, form)

        val crudBuilderDataUrl = s"/fr/service/persistence/crud/orbeon/builder/data/$documentId/data.xml"
        val (_, putResponse, putSessionOpt, _) =
          TestHttpClient.connect(
            url        = crudBuilderDataUrl,
            method     = HttpMethod.PUT,
            headers    = Map(
              Headers.ContentType                 -> List(ContentTypes.XmlContentType),
              Version.OrbeonFormDefinitionVersion -> List("1")
            ),
            content    = Some(StreamedContent.fromBytes(formBytes, Some(ContentTypes.XmlContentType))),
            attributes = sqlitePublishOverrides
          )

        try {
          assert(putResponse.statusCode == StatusCode.Created)
          assert(putSessionOpt.isEmpty)
        } finally {
          putResponse.disconnect()
        }

        val publishByIdUrl = s"/fr/service/orbeon/builder/publish/$documentId"
        val (_, publishResponse, publishSessionOpt, _) =
          TestHttpClient.connect(
            url        = publishByIdUrl,
            method     = HttpMethod.POST,
            headers    = Map.empty,
            content    = None,
            attributes = sqlitePublishOverrides
          )

        try {
          assert(publishResponse.statusCode == StatusCode.Ok)
          assert(publishSessionOpt.isEmpty)

          val responseRoot = readResponseXml(publishByIdUrl, publishResponse)
          assert((responseRoot / "app").stringValue               == app)
          assert((responseRoot / "form").stringValue              == form)
          assert((responseRoot / "published-version").stringValue == "1")
        } finally {
          publishResponse.disconnect()
        }

        assertPublishedFormHasGridIds(app, form)
      }
    }
  }

  describe("Canonical whitespace-stripped published form (#1715)") {

    def readPublishedFormXmlString(app: String, form: String): String = {
      val crudFormUrl = s"/fr/service/persistence/crud/$app/$form/form/form.xhtml"
      val (_, getResponse, _, _) =
        TestHttpClient.connect(
          url     = crudFormUrl,
          method  = HttpMethod.GET,
          headers = Map.empty,
          content = None
        )
      try {
        assert(getResponse.statusCode == StatusCode.Ok)
        useAndClose(getResponse.content.stream) { is =>
          new String(is.readAllBytes(), StandardCharsets.UTF_8)
        }
      } finally {
        getResponse.disconnect()
      }
    }

    it("strips inter-element whitespace and XML comments when upgrade-form-definition=true, and preserves them when false") {
      withTempSQLite { _ =>
        val app  = "sqlite"
        val form = "issue-1715-whitespace"
        val rawInput = new String(loadFormDefinitionBytes(app, form), StandardCharsets.UTF_8)
        assert(rawInput.contains("\n"))
        assert(rawInput.contains("<!--"))

        // 1. Default (`upgrade-form-definition=true`): strips inter-element whitespace and XML comments
        val (_, upgradedResp, _, _) =
          TestHttpClient.connect(
            url        = "/fr/service/publish",
            method     = HttpMethod.POST,
            headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
            content    = Some(StreamedContent.fromBytes(rawInput.getBytes(StandardCharsets.UTF_8), Some(ContentTypes.XmlContentType))),
            attributes = sqlitePublishOverrides
          )
        try {
          assert(upgradedResp.statusCode == StatusCode.Ok)
        } finally {
          upgradedResp.disconnect()
        }

        val upgradedPublished = readPublishedFormXmlString(app, form)
        assert(! upgradedPublished.contains("<!--"))
        assert(! upgradedPublished.contains("\n    "))
        assert(upgradedPublished.length < rawInput.length)

        // 2. `upgrade-form-definition=false`: leaves indentation and XML comments untouched
        val formNoUpgrade = "issue-1715-no-upgrade"
        val rawNoUpgrade  = new String(loadFormDefinitionBytes(app, formNoUpgrade), StandardCharsets.UTF_8)
        val (_, noUpgradeResp, _, _) =
          TestHttpClient.connect(
            url        = "/fr/service/publish?upgrade-form-definition=false",
            method     = HttpMethod.POST,
            headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
            content    = Some(StreamedContent.fromBytes(rawNoUpgrade.getBytes(StandardCharsets.UTF_8), Some(ContentTypes.XmlContentType))),
            attributes = sqlitePublishOverrides
          )
        try {
          assert(noUpgradeResp.statusCode == StatusCode.Ok)
        } finally {
          noUpgradeResp.disconnect()
        }

        val noUpgradePublished = readPublishedFormXmlString(app, formNoUpgrade)
        assert(noUpgradePublished.contains("<!--"))
        assert(noUpgradePublished.contains("\n"))
      }
    }
  }

  describe("Publish dialog pre-publish links (#7508)") {

    def publishVersion(app: String, form: String, version: String, available: Boolean): Unit = {
      val bytes = loadFormDefinitionBytes(app, form)
      val (_, resp, _, _) =
        TestHttpClient.connect(
          url        = s"/fr/service/publish?form-definition-version=$version&available=$available",
          method     = HttpMethod.POST,
          headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
          content    = Some(StreamedContent.fromBytes(bytes, Some(ContentTypes.XmlContentType))),
          attributes = Map.empty
        )
      try {
        assert(resp.statusCode == StatusCode.Ok)
      } finally {
        resp.disconnect()
      }
    }

    it("renders normalized New, Summary, and Admin links depending on published state, availability, library, and permissions") {
      withTempSQLite { _ =>
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.persistence.provider.orbeon.builder.data"              -> ("string",  "sqlite"),
          "oxf.fr.persistence.provider.sqlite.*.form"                    -> ("string",  "sqlite"),
          "oxf.fr.persistence.provider._.library.form"                   -> ("string",  "sqlite"),
          "oxf.fr.forms-admin.roles"                                     -> ("string",  "*"),
          "oxf.fr.summary.show-version-selector.sqlite.multi-no-selector" -> ("boolean", "false")
        ) {
          org.orbeon.oxf.fr.persistence.PersistencePropertyProvider.invalidateCache()
          try {
            val docId     = "7508000000000000000000000000000000000001"
            val seedBytes = loadFormDefinitionBytes("sqlite", "single-avail")
            val (_, putResp, _, _) =
              TestHttpClient.connect(
                url        = s"/fr/service/persistence/crud/orbeon/builder/data/$docId/data.xml",
                method     = HttpMethod.PUT,
                headers    = Map(
                  Headers.ContentType                 -> List(ContentTypes.XmlContentType),
                  Version.OrbeonFormDefinitionVersion -> List("1")
                ),
                content    = Some(StreamedContent.fromBytes(seedBytes, Some(ContentTypes.XmlContentType))),
                attributes = Map.empty
              )
            try {
              assert(putResp.statusCode == StatusCode.Created || putResp.statusCode == StatusCode.NoContent)
            } finally {
              putResp.disconnect()
            }

            // Prepare published test forms:
            // - `single-avail`: v1 available
            // - `multi-avail`: v1 available, v2 available (version selector enabled by default)
            // - `multi-no-selector`: v1 available, v2 available (version selector disabled)
            // - `latest-unavail`: v1 available, v2 unavailable
            // - `library`: v1 available (section template library)
            publishVersion("sqlite", "single-avail",      version = "next", available = true)
            publishVersion("sqlite", "multi-avail",       version = "next", available = true)
            publishVersion("sqlite", "multi-avail",       version = "next", available = true)
            publishVersion("sqlite", "multi-no-selector", version = "next", available = true)
            publishVersion("sqlite", "multi-no-selector", version = "next", available = true)
            publishVersion("sqlite", "latest-unavail",    version = "next", available = true)
            publishVersion("sqlite", "latest-unavail",    version = "next", available = false)
            publishVersion("sqlite", "library",           version = "next", available = true)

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

                def findControl(staticId: String) =
                  doc.controls.getCurrentControlTree.effectiveIdsToControls.values
                    .find(_.getId == staticId)
                    .getOrElse(fail(s"Control `$staticId` not found"))

                def findGroup(staticId: String): XFormsGroupControl =
                  findControl(staticId).asInstanceOf[XFormsGroupControl]

                def findHref(anchorStaticId: String, parentGroupStaticId: String): Option[String] = {
                  val group = findGroup(parentGroupStaticId)
                  if (! group.isRelevant)
                    None
                  else
                    ControlsIterator(group, includeSelf = false).collectFirst {
                      case a: XXFormsAttributeControl
                        if a.isRelevant &&
                           a.staticControl.asInstanceOf[AttributeControl].forStaticId == anchorStaticId &&
                           a.staticControl.asInstanceOf[AttributeControl].attributeName == "href" =>
                        a.getValue(EventCollector.Throw)
                    }
                }

                def openPublishDialogFor(app: String, form: String): Unit = {
                  doc.withOutermostActionHandler {
                    XFormsAPI.hide("fb-publish-dialog")
                    XFormsAPI.show(
                      dialogId   = "fb-publish-dialog",
                      properties = Map("app" -> Some(app), "form" -> Some(form))
                    )
                  }
                }

                def latestVersionText(): String =
                  findControl("fb-publish-latest-version-output")
                    .asInstanceOf[XFormsValueControl]
                    .getValue(EventCollector.Throw)

                // 1. Unpublished form: "-" and no links
                openPublishDialogFor("sqlite", "never-published")
                assert(latestVersionText() == "-")
                assert(! findGroup("fb-publish-latest-version-status").isRelevant)
                assert(! findGroup("fb-publish-version-links").isRelevant)

                // 2. Single published available version: v1, New + Summary (no `?form-version=1`) + Admin
                openPublishDialogFor("sqlite", "single-avail")
                assert(latestVersionText() == "1")
                assert(! findGroup("fb-publish-latest-version-status").isRelevant)
                assert(findHref("fb-publish-pre-open-new",     "fb-publish-link-new-group")    .exists(_.endsWith("/fr/sqlite/single-avail/new")))
                assert(findHref("fb-publish-pre-open-summary", "fb-publish-link-summary-group").exists(_.endsWith("/fr/sqlite/single-avail/summary")))
                assert(findHref("fb-publish-pre-view-admin",   "fb-publish-link-admin-group")  .exists(_.endsWith("/fr/admin?fr-search-app=exact:sqlite&fr-search-form=exact:single-avail")))

                // 3. Multi-version available (v2) with version selector enabled: Summary passes `?form-version=2`, New does not
                openPublishDialogFor("sqlite", "multi-avail")
                assert(latestVersionText() == "2")
                assert(findHref("fb-publish-pre-open-new",     "fb-publish-link-new-group")    .exists(_.endsWith("/fr/sqlite/multi-avail/new")))
                assert(findHref("fb-publish-pre-open-summary", "fb-publish-link-summary-group").exists(_.endsWith("/fr/sqlite/multi-avail/summary?form-version=2")))

                // 4. Multi-version available (v2) with version selector disabled: Summary omits `?form-version=2`
                openPublishDialogFor("sqlite", "multi-no-selector")
                assert(latestVersionText() == "2")
                assert(findHref("fb-publish-pre-open-summary", "fb-publish-link-summary-group").exists(_.endsWith("/fr/sqlite/multi-no-selector/summary")))

                // 5. Latest version unavailable (v2 unavailable): shows unavailable status, hides New and Summary, keeps Admin
                openPublishDialogFor("sqlite", "latest-unavail")
                assert(latestVersionText() == "2")
                assert(findGroup("fb-publish-latest-version-status").isRelevant)
                assert(findHref("fb-publish-pre-open-new",     "fb-publish-link-new-group")    .isEmpty)
                assert(findHref("fb-publish-pre-open-summary", "fb-publish-link-summary-group").isEmpty)
                assert(findHref("fb-publish-pre-view-admin",   "fb-publish-link-admin-group")  .exists(_.endsWith("/fr/admin?fr-search-app=exact:sqlite&fr-search-form=exact:latest-unavail")))

                // 6. Section template library (`sqlite/library`): hides New and Summary, keeps Admin
                openPublishDialogFor("sqlite", "library")
                assert(latestVersionText() == "1")
                assert(! findGroup("fb-publish-latest-version-status").isRelevant)
                assert(findHref("fb-publish-pre-open-new",     "fb-publish-link-new-group")    .isEmpty)
                assert(findHref("fb-publish-pre-open-summary", "fb-publish-link-summary-group").isEmpty)
                assert(findHref("fb-publish-pre-view-admin",   "fb-publish-link-admin-group")  .exists(_.endsWith("/fr/admin?fr-search-app=exact:sqlite&fr-search-form=exact:library")))

                // 7. Without Forms Admin authorization: hides Admin link while keeping New and Summary
                DynamicTestPropertyProvider.withOverrides(
                  "oxf.fr.forms-admin.roles" -> ("string", "dedicated-forms-admin")
                ) {
                  openPublishDialogFor("sqlite", "single-avail")
                  assert(findHref("fb-publish-pre-open-new",     "fb-publish-link-new-group")    .isDefined)
                  assert(findHref("fb-publish-pre-open-summary", "fb-publish-link-summary-group").isDefined)
                  assert(findHref("fb-publish-pre-view-admin",   "fb-publish-link-admin-group")  .isEmpty)
                }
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
