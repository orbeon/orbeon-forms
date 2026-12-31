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
package org.orbeon.oxf.fr

import cats.syntax.option.*
import org.apache.commons.io.IOUtils
import org.orbeon.connection.{BufferedContent, StreamedContent}
import org.orbeon.io.CharsetNames
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.fr.FormRunnerPersistence.{OrbeonFormDefinitionApp, OrbeonFormDefinitionForm}
import org.orbeon.oxf.fr.persistence.ReadFormProcessor
import org.orbeon.oxf.fr.persistence.ReadFormProcessor.{OutgoingRequest, ReadFormProcessorState}
import org.orbeon.oxf.fr.process.SimpleProcess
import org.orbeon.oxf.http.{Headers, HttpMethod, HttpResponse, StatusCode}
import org.orbeon.oxf.test.TestHttpClient.StaticState
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient, XFormsSupport}
import org.orbeon.oxf.util.ContentTypes
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.control.XFormsValueControl
import org.orbeon.oxf.xforms.control.controls.XFormsUploadControl
import org.orbeon.oxf.xforms.event.events.XXFormsUploadStoreEvent
import org.orbeon.oxf.xforms.event.{Dispatch, EventCollector}
import org.orbeon.oxf.xforms.model.XFormsInstance
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.sql.{Connection, Timestamp}
import java.time.Instant


class AppFormCaseNormalizationTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport
     with XFormsSupport {

  import Private.*

  describe("ReadFormProcessor unit tests (#7172)") {

    it("must normalize `updatedParams` and cache `key` when persistence returns app/form headers") {
      val incomingParams = FormRunnerParams(
        app            = "Acme",
        form           = "Sales",
        formVersionOpt = 1.some,
        document       = "doc-123".some,
        isDraft        = false.some,
        mode           = "edit"
      )

      val lastModified = Instant.parse("2026-03-04T12:00:00Z")

      val state = new ReadFormProcessorState(
        computeParams        = () => incomingParams,
        computeRequest       = p => OutgoingRequest(Nil, s"/fr/service/persistence/crud/${p.app}/${p.form}/form/form.xhtml"),
        computeResponse      = _ => (lastModified.some, AppForm("acme", "sales").some, FormDefinitionVersion.Specific(2).some),
        computeUpdatedParams = ReadFormProcessor.computeUpdatedParams
      )

      assert(state.updatedParams.app            == "acme")
      assert(state.updatedParams.form           == "sales")
      assert(state.updatedParams.formVersionOpt.contains(2))
      assert(state.updatedParams.document.contains("doc-123"))
      assert(state.updatedParams.isDraft.contains(false))
      assert(state.updatedParams.mode           == "edit")
      assert(state.key                          == "acme|sales|2")
      assert(state.validity.contains(lastModified.toEpochMilli))
    }

    it("must fall back to incoming `params.appForm` when persistence omits app/form headers") {
      val incomingParams = FormRunnerParams(
        app            = "Acme",
        form           = "Sales",
        formVersionOpt = None,
        document       = None,
        isDraft        = None,
        mode           = "new"
      )

      val state = new ReadFormProcessorState(
        computeParams        = () => incomingParams,
        computeRequest       = p => OutgoingRequest(Nil, s"/fr/service/persistence/crud/${p.app}/${p.form}/form/form.xhtml"),
        computeResponse      = _ => (None, None, None),
        computeUpdatedParams = ReadFormProcessor.computeUpdatedParams
      )

      assert(state.updatedParams.app == "Acme")
      assert(state.updatedParams.form == "Sales")
      assert(state.updatedParams.formVersionOpt.isEmpty)
      assert(state.key == "Acme|Sales|")
      assert(state.validity.isEmpty)
    }

    it("must parse response headers case-insensitively, trim whitespace, and reject partial app/form headers") {
      val (lastModifiedOpt, appFormOpt, versionOpt) =
        ReadFormProcessor.parseHeadResponseHeaders(
          Map(
            "orbeon-last-modified"           -> List("2026-03-04T12:30:00.123Z"),
            "orbeon-form-definition-app"     -> List("  acme  "),
            "ORBEON-FORM-DEFINITION-FORM"    -> List("\tsales\n"),
            "Orbeon-Form-Definition-Version" -> List("3")
          )
        )

      assert(lastModifiedOpt.contains(Instant.parse("2026-03-04T12:30:00.123Z")))
      assert(appFormOpt.contains(AppForm("acme", "sales")))
      assert(versionOpt.contains(FormDefinitionVersion.Specific(3)))

      // Blank or missing headers fall back to `None`
      val (_, blankAppFormOpt, _) =
        ReadFormProcessor.parseHeadResponseHeaders(
          Map(
            OrbeonFormDefinitionApp  -> List("   "),
            OrbeonFormDefinitionForm -> List("")
          )
        )
      assert(blankAppFormOpt.isEmpty)

      // Only one of the two headers present throws `IllegalArgumentException` via `AppForm.apply`
      intercept[IllegalArgumentException] {
        ReadFormProcessor.parseHeadResponseHeaders(Map(OrbeonFormDefinitionApp -> List("acme")))
      }
      intercept[IllegalArgumentException] {
        ReadFormProcessor.parseHeadResponseHeaders(Map(OrbeonFormDefinitionForm -> List("sales")))
      }
    }
  }

  describe("Persistence CRUD response headers (#7172)") {

    it("must return stored database `app` and `form` case on `HEAD` and `GET` across form, data, draft, attachment, and history") {
      withCaseInsensitiveSqlite { _ =>
        publishForm("acme", "sales", versionHeaderOpt = None,   title = "Sales v1")
        publishForm("acme", "sales", versionHeaderOpt = "next".some, title = "Sales v2")

        val docV1Id    = "1111111111111111111111111111111111111111"
        val draftV2Id  = "2222222222222222222222222222222222222222"
        val attachName = "sample.bin"

        // Store v1 data (two revisions so we can also test `?last-modified-time=...`)
        putXml(s"/fr/service/persistence/crud/acme/sales/data/$docV1Id/data.xml", formVersion = 1, sampleDataXml("first"))
        val (_, rev1GetResponse) = connect(HttpMethod.GET, s"/fr/service/persistence/crud/acme/sales/data/$docV1Id/data.xml")
        assert(rev1GetResponse.statusCode == StatusCode.Ok)
        val rev1LastModified = Headers.firstItemIgnoreCase(rev1GetResponse.headers, Headers.OrbeonLastModified).get

        Thread.sleep(10L)
        putXml(s"/fr/service/persistence/crud/acme/sales/data/$docV1Id/data.xml", formVersion = 1, sampleDataXml("second"))

        // Store v1 attachment and v2 draft
        putBinary(s"/fr/service/persistence/crud/acme/sales/data/$docV1Id/$attachName", formVersion = 1, Array[Byte](1, 2, 3, 4))
        putXml(s"/fr/service/persistence/crud/acme/sales/draft/$draftV2Id/data.xml",    formVersion = 2, sampleDataXml("draft-v2"))

        for (method <- List(HttpMethod.HEAD, HttpMethod.GET)) {
          // 1. Form definition: latest (version 2)
          assertAppFormVersionHeaders(
            method          = method,
            path            = "/fr/service/persistence/crud/Acme/Sales/form/form.xhtml",
            headers         = Map.empty,
            expectedApp     = "acme",
            expectedForm    = "sales",
            expectedVersion = 2
          )

          // 2. Form definition: specific version 1
          assertAppFormVersionHeaders(
            method          = method,
            path            = "/fr/service/persistence/crud/ACME/SALES/form/form.xhtml",
            headers         = Map(Version.OrbeonFormDefinitionVersion -> List("1")),
            expectedApp     = "acme",
            expectedForm    = "sales",
            expectedVersion = 1
          )

          // 3. Form definition: for document (non-draft v1 and draft v2)
          assertAppFormVersionHeaders(
            method          = method,
            path            = "/fr/service/persistence/crud/Acme/Sales/form/form.xhtml",
            headers         = Map(
              Version.OrbeonForDocumentId      -> List(docV1Id),
              Version.OrbeonForDocumentIsDraft -> List("false")
            ),
            expectedApp     = "acme",
            expectedForm    = "sales",
            expectedVersion = 1
          )
          assertAppFormVersionHeaders(
            method          = method,
            path            = "/fr/service/persistence/crud/Acme/Sales/form/form.xhtml",
            headers         = Map(
              Version.OrbeonForDocumentId      -> List(draftV2Id),
              Version.OrbeonForDocumentIsDraft -> List("true")
            ),
            expectedApp     = "acme",
            expectedForm    = "sales",
            expectedVersion = 2
          )

          // 4. Form data, draft, attachment, and historical revision (`req.lastModifiedOpt.isDefined`)
          assertAppFormVersionHeaders(
            method          = method,
            path            = s"/fr/service/persistence/crud/Acme/Sales/data/$docV1Id/data.xml",
            headers         = Map.empty,
            expectedApp     = "acme",
            expectedForm    = "sales",
            expectedVersion = 1
          )
          assertAppFormVersionHeaders(
            method          = method,
            path            = s"/fr/service/persistence/crud/Acme/Sales/draft/$draftV2Id/data.xml",
            headers         = Map.empty,
            expectedApp     = "acme",
            expectedForm    = "sales",
            expectedVersion = 2
          )
          assertAppFormVersionHeaders(
            method          = method,
            path            = s"/fr/service/persistence/crud/Acme/Sales/data/$docV1Id/$attachName",
            headers         = Map.empty,
            expectedApp     = "acme",
            expectedForm    = "sales",
            expectedVersion = 1
          )
          assertAppFormVersionHeaders(
            method          = method,
            path            = s"/fr/service/persistence/crud/Acme/Sales/data/$docV1Id/data.xml?last-modified-time=$rev1LastModified",
            headers         = Map.empty,
            expectedApp     = "acme",
            expectedForm    = "sales",
            expectedVersion = 1
          )
        }
      }
    }

    it("must not match mismatched-case URLs when the database columns are case-sensitive") {
      withCaseSensitiveSqlite { _ =>
        publishForm("acme", "sales", versionHeaderOpt = None, title = "Sales")

        val (_, exactResp) = connect(HttpMethod.GET, "/fr/service/persistence/crud/acme/sales/form/form.xhtml")
        assert(exactResp.statusCode == StatusCode.Ok)

        val (_, mismatchResp) = connect(HttpMethod.GET, "/fr/service/persistence/crud/Acme/Sales/form/form.xhtml")
        assert(mismatchResp.statusCode == StatusCode.NotFound)
      }
    }
  }

  describe("Form Runner Detail modes, saving, properties, and static state cache (#7172)") {

    it("must normalize app/form in `new` mode, apply canonical properties, and save data, drafts, and attachments with canonical case") {
      withCaseInsensitiveSqlite { connection =>
        publishForm("acme", "sales", versionHeaderOpt = None, title = "Sales Form")

        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.detail.buttons.acme.sales" -> ("string", "summary clear save-progress save-final")
        ) {
          val (processorService, docOpt, _, response) = runFormRunnerReturnAll("Acme", "Sales", "new")
          assert(response.statusCode == StatusCode.Ok)
          val doc = docOpt.get

          val savedDocId =
            withTestExternalContext { _ =>
              withFormRunnerDocument(processorService, doc) {
                val params = FormRunnerParams()
                assert(params.app  == "acme")
                assert(params.form == "sales")
                assert(params.formVersion == 1)

                // `oxf.fr.detail.buttons.acme.sales` matched because `FormRunnerConfigProcessor` and `fr-parameters-instance` received `acme`/`sales`
                assert(doc.controls.getCurrentControlTree.effectiveIdsToControls.values.exists(_.effectiveId.contains("clear")))

                val titleControl = resolveObject[XFormsValueControl]("title-control").get
                XFormsAPI.setvalue(titleControl.boundNodeOpt.toList, "Draft Deal")

                // Save draft first (`draft = 'Y'`)
                SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-progress")

                // Then attach a file and save final data (`draft = 'N'`)
                XFormsAPI.setvalue(titleControl.boundNodeOpt.toList, "Quarterly Deal")
                simulateDirectUpload(
                  controlId = "file-control",
                  filename  = "quote.txt",
                  mediatype = "text/plain",
                  content   = "Quote attachment content"
                )
                SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")

                params.document.get
              }
            }

          // Every row in `orbeon_form_data`, `orbeon_form_data_attach`, and `orbeon_i_current` must use `acme`/`sales`
          assert(distinctAppFormsInTable(connection, "orbeon_form_data",        savedDocId) == List("acme" -> "sales"))
          assert(distinctAppFormsInTable(connection, "orbeon_form_data_attach", savedDocId) == List("acme" -> "sales"))
          assert(distinctAppFormsInTable(connection, "orbeon_i_current",        savedDocId) == List("acme" -> "sales"))
        }
      }
    }

    it("must normalize app/form in `edit` and `view` modes, normalize legacy mismatched-case data rows upon save, and reindex cleanly") {
      withCaseInsensitiveSqlite { connection =>
        publishForm("acme", "sales", versionHeaderOpt = None, title = "Sales Form")

        // Insert a legacy pre-#7172 data row whose `app`/`form` columns were saved with wrong capitalization `ACME`/`SALES`
        val legacyDocId = "3333333333333333333333333333333333333333"
        insertRawFormDataRow(
          connection = connection,
          app        = "ACME",
          form       = "SALES",
          version    = 1,
          documentId = legacyDocId,
          xml        = sampleDataXml("Legacy Deal")
        )

        // 1. `view` mode with different URL case loads data and normalizes `FormRunnerParams` to `acme`/`sales`
        locally {
          val (processorService, docOpt, _, response) =
            runFormRunnerReturnAll("Acme", "sales", "view", documentId = legacyDocId.some)
          assert(response.statusCode == StatusCode.Ok)
          val doc = docOpt.get

          withTestExternalContext { _ =>
            withFormRunnerDocument(processorService, doc) {
              assert(FormRunnerParams().app  == "acme")
              assert(FormRunnerParams().form == "sales")
              val titleValue = (FormRunner.formInstance.rootElement / "section-1" / "title").stringValue
              assert(titleValue == "Legacy Deal")
            }
          }
        }

        // 2. `edit` mode via `/fr/ACME/SALES/edit/<legacyDocId>` normalizes to `acme`/`sales` and writes normalized revision + index row on save
        locally {
          val (processorService, docOpt, _, response) =
            runFormRunnerReturnAll("ACME", "SALES", "edit", documentId = legacyDocId.some)
          assert(response.statusCode == StatusCode.Ok)
          val doc = docOpt.get

          withTestExternalContext { _ =>
            withFormRunnerDocument(processorService, doc) {
              assert(FormRunnerParams().app  == "acme")
              assert(FormRunnerParams().form == "sales")

              val titleControl = resolveObject[XFormsValueControl]("title-control").get
              assert(titleControl.getValue(EventCollector.Throw) == "Legacy Deal")

              XFormsAPI.setvalue(titleControl.boundNodeOpt.toList, "Normalized Deal")
              SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
            }
          }

          assert(latestDataRowAppForm(connection, legacyDocId)                   == ("acme" -> "sales"))
          assert(distinctAppFormsInTable(connection, "orbeon_i_current", legacyDocId) == List("acme" -> "sales"))
        }

        // 3. Reindexing succeeds cleanly and keeps `acme`/`sales` in `orbeon_i_current`
        val (_, reindexResp) =
          connect(
            method  = HttpMethod.POST,
            path    = "/fr/service/persistence/reindex/acme/sales",
            headers = Map(Version.OrbeonFormDefinitionVersion -> List("1"))
          )
        assert(reindexResp.statusCode == StatusCode.Ok)
        assert(distinctAppFormsInTable(connection, "orbeon_i_current", legacyDocId) == List("acme" -> "sales"))
      }
    }

    it("must share the XForms static state cache entry across differently-cased URLs") {
      withCaseInsensitiveSqlite { _ =>
        publishForm("acme", "cache-sales", versionHeaderOpt = None, title = "Cache Sales")

        val (_, firstDocOpt, firstEvents) = runFormRunner("acme", "cache-sales", "new")
        assert(firstDocOpt.isDefined)
        assert(firstEvents.collectFirst { case StaticState(read, found, _) => (read, found) }.contains((true, false)))

        val (_, secondDocOpt, secondEvents) = runFormRunner("Acme", "Cache-Sales", "new")
        assert(secondDocOpt.isDefined)
        assert(secondEvents.collectFirst { case StaticState(read, found, _) => (read, found) }.contains((false, true)))
      }
    }
  }

  describe("Form Runner Summary page normalization (#7172)") {

    it("must normalize app/form on Summary page, honor canonical properties (including `show-version-selector`), and emit canonical links") {
      withCaseInsensitiveSqlite { _ =>
        publishForm("acme", "sales", versionHeaderOpt = None,        title = "Sales v1")
        publishForm("acme", "sales", versionHeaderOpt = "next".some, title = "Sales v2")

        val docV2Id = "4444444444444444444444444444444444444444"
        putXml(s"/fr/service/persistence/crud/acme/sales/data/$docV2Id/data.xml", formVersion = 2, sampleDataXml("Summary Deal"))

        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.summary.show-version-selector.acme.sales" -> ("boolean", "true"),
          "oxf.fr.summary.page-size.acme.sales"             -> ("integer", "20")
        ) {
          val (processorService, docOpt, _, response) = runFormRunnerReturnAll("Acme", "Sales", "summary")
          assert(response.statusCode == StatusCode.Ok)
          val doc = docOpt.get

          val html = new String(BufferedContent(response.content)(IOUtils.toByteArray).body, CharsetNames.Utf8)
          assert(html.contains(s"/fr/acme/sales/edit/$docV2Id"))
          assert(! html.contains("/fr/Acme/Sales/edit/"))
          assert(! html.contains("/fr/Acme/Sales/view/"))

          withTestExternalContext { _ =>
            withFormRunnerDocument(processorService, doc) {
              val params = FormRunnerParams()
              assert(params.app         == "acme")
              assert(params.form        == "sales")
              assert(params.formVersion == 2)

              // `oxf.fr.summary.page-size.acme.sales` matched
              val searchInst = doc.findInstance("fr-search-instance").get
              assert((searchInst.rootElement / "page-size").stringValue == "20")

              // `oxf.fr.summary.show-version-selector.acme.sales` matched and reloaded all versions (1 and 2)
              val versioningMetadataInst =
                doc.findObjectByEffectiveId("fr-versioning-form-metadata").get.asInstanceOf[XFormsInstance]
              val loadedVersions =
                (versioningMetadataInst.rootElement / "form" / "form-version").map(_.stringValue.toInt).sorted
              assert(loadedVersions == List(1, 2))

              // Search results loaded under canonical `acme`/`sales`
              val resultsInst = doc.findInstance("fr-search-results-instance").get
              assert((resultsInst.rootElement / "document" /@ "name").map(_.stringValue) == List(docV2Id))

              // `New` action navigates to canonical `/fr/acme/sales/new`
              XFormsAPI.dispatch(name = "fr-summary-create", targetId = "fr-form-model")
              assert(doc.getNonJavaScriptLoadsToRun.map(_.resource) == List("/orbeon/fr/acme/sales/new"))
            }
          }
        }
      }
    }

    it("must return 404 on Summary page when URL case mismatches and database columns are case-sensitive") {
      withCaseSensitiveSqlite { _ =>
        publishForm("acme", "sales", versionHeaderOpt = None, title = "Sales")

        val (_, _, _, response) = runFormRunnerReturnAll("Acme", "Sales", "summary")
        assert(response.statusCode == StatusCode.NotFound)
      }
    }
  }

  private object Private {

    def withCaseInsensitiveSqlite[T](thunk: Connection => T): T =
      withTempSQLite(caseInsensitiveAppForm = true) { connection =>
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.persistence.provider.*.*.*" -> ("string", "sqlite")
        ) {
          thunk(connection)
        }
      }

    def withCaseSensitiveSqlite[T](thunk: Connection => T): T =
      withTempSQLite(caseInsensitiveAppForm = false) { connection =>
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.persistence.provider.*.*.*" -> ("string", "sqlite")
        ) {
          thunk(connection)
        }
      }

    def buildFormDefinitionXml(app: String, form: String, title: String): String =
      s"""<xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
         |         xmlns:xf="http://www.w3.org/2002/xforms"
         |         xmlns:xs="http://www.w3.org/2001/XMLSchema"
         |         xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
         |         xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
         |  <xh:head>
         |    <xh:title>$title</xh:title>
         |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true">
         |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
         |        <form>
         |          <section-1>
         |            <title/>
         |            <file filename="" mediatype="" size=""/>
         |          </section-1>
         |        </form>
         |      </xf:instance>
         |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
         |        <xf:bind id="section-1-bind" name="section-1" ref="section-1">
         |          <xf:bind id="title-bind" name="title" ref="title"/>
         |          <xf:bind id="file-bind"  name="file"  ref="file" type="xf:anyURI"/>
         |        </xf:bind>
         |      </xf:bind>
         |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
         |        <metadata>
         |          <application-name>$app</application-name>
         |          <form-name>$form</form-name>
         |          <title xml:lang="en">$title</title>
         |          <description xml:lang="en"/>
         |        </metadata>
         |      </xf:instance>
         |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
         |        <attachments/>
         |      </xf:instance>
         |      <xf:instance id="fr-form-resources" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
         |        <resources>
         |          <resource xml:lang="en">
         |            <section-1><label>Section 1</label></section-1>
         |            <title><label>Title</label><hint/></title>
         |            <file><label>File</label><hint/></file>
         |          </resource>
         |        </resources>
         |      </xf:instance>
         |    </xf:model>
         |  </xh:head>
         |  <xh:body>
         |    <fr:view>
         |      <fr:body>
         |        <fr:section id="section-1-section" bind="section-1-bind">
         |          <xf:label ref="$$form-resources/section-1/label"/>
         |          <fr:grid id="grid-1-grid">
         |            <fr:c x="1" y="1" w="6">
         |              <xf:input id="title-control" bind="title-bind" class="fr-summary fr-search">
         |                <xf:label ref="$$form-resources/title/label"/>
         |                <xf:hint ref="$$form-resources/title/hint"/>
         |              </xf:input>
         |            </fr:c>
         |            <fr:c x="7" y="1" w="6">
         |              <xf:upload id="file-control" bind="file-bind">
         |                <xf:filename ref="@filename"/>
         |                <xf:mediatype ref="@mediatype"/>
         |                <xxf:size ref="@size"/>
         |                <xf:label ref="$$form-resources/file/label"/>
         |                <xf:hint ref="$$form-resources/file/hint"/>
         |              </xf:upload>
         |            </fr:c>
         |          </fr:grid>
         |        </fr:section>
         |      </fr:body>
         |    </fr:view>
         |  </xh:body>
         |</xh:html>""".stripMargin

    def sampleDataXml(title: String): String =
      s"""<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
         |  <section-1>
         |    <title>$title</title>
         |    <file filename="" mediatype="" size=""/>
         |  </section-1>
         |</form>""".stripMargin

    def connect(
      method : HttpMethod,
      path   : String,
      headers: Map[String, List[String]] = Map.empty,
      content: Option[StreamedContent]   = None
    ): (Array[Byte], HttpResponse) = {
      val (_, response, _, _) =
        TestHttpClient.connect(
          url     = path,
          method  = method,
          headers = headers,
          content = content
        )
      val bytes =
        try BufferedContent(response.content)(IOUtils.toByteArray).body
        finally response.disconnect()
      (bytes, response)
    }

    def publishForm(app: String, form: String, versionHeaderOpt: Option[String], title: String): Unit = {
      val xmlBytes = buildFormDefinitionXml(app, form, title).getBytes(StandardCharsets.UTF_8)
      val headers  = versionHeaderOpt.map(v => Version.OrbeonFormDefinitionVersion -> List(v)).toMap
      val (_, response) =
        connect(
          method  = HttpMethod.PUT,
          path    = s"/fr/service/persistence/crud/$app/$form/form/form.xhtml",
          headers = headers,
          content = StreamedContent.fromBytes(xmlBytes, ContentTypes.XmlContentType.some).some
        )
      assert(StatusCode.isSuccessCode(response.statusCode))
    }

    def putXml(path: String, formVersion: Int, xml: String): Unit = {
      val (_, response) =
        connect(
          method  = HttpMethod.PUT,
          path    = path,
          headers = Map(Version.OrbeonFormDefinitionVersion -> List(formVersion.toString)),
          content = StreamedContent.fromBytes(xml.getBytes(StandardCharsets.UTF_8), ContentTypes.XmlContentType.some).some
        )
      assert(StatusCode.isSuccessCode(response.statusCode))
    }

    def putBinary(path: String, formVersion: Int, bytes: Array[Byte]): Unit = {
      val (_, response) =
        connect(
          method  = HttpMethod.PUT,
          path    = path,
          headers = Map(Version.OrbeonFormDefinitionVersion -> List(formVersion.toString)),
          content = StreamedContent.fromBytes(bytes, ContentTypes.OctetStreamContentType.some).some
        )
      assert(StatusCode.isSuccessCode(response.statusCode))
    }

    def assertAppFormVersionHeaders(
      method         : HttpMethod,
      path           : String,
      headers        : Map[String, List[String]],
      expectedApp    : String,
      expectedForm   : String,
      expectedVersion: Int
    ): Unit = {
      val (_, response) = connect(method, path, headers)
      assert(response.statusCode == StatusCode.Ok)
      assert(Headers.firstItemIgnoreCase(response.headers, OrbeonFormDefinitionApp).contains(expectedApp))
      assert(Headers.firstItemIgnoreCase(response.headers, OrbeonFormDefinitionForm).contains(expectedForm))
      assert(Headers.firstItemIgnoreCase(response.headers, Version.OrbeonFormDefinitionVersion).contains(expectedVersion.toString))
    }

    def simulateDirectUpload(
      controlId: String,
      filename : String,
      mediatype: String,
      content  : String
    )(implicit
      doc      : XFormsContainingDocument
    ): Unit = {
      val bytes    = content.getBytes(StandardCharsets.UTF_8)
      val tempPath = Files.createTempFile("orbeon-upload-test-", ".tmp")
      tempPath.toFile.deleteOnExit()
      Files.write(tempPath, bytes)

      val uploadControl = resolveObject[XFormsUploadControl](controlId).get

      doc.withOutermostActionHandler {
        Dispatch.dispatchEvent(
          new XXFormsUploadStoreEvent(
            uploadControl,
            Map(
              "file"                     -> tempPath.toUri.toString.some,
              "filename"                 -> filename.some,
              Headers.ContentTypeLower   -> mediatype.some,
              Headers.ContentLengthLower -> bytes.length.toString.some
            )
          ),
          EventCollector.Throw
        )
      }
    }

    def insertRawFormDataRow(
      connection: Connection,
      app       : String,
      form      : String,
      version   : Int,
      documentId: String,
      xml       : String
    ): Unit = {
      val now = new Timestamp(System.currentTimeMillis())

      val insertDataSql =
        """|INSERT INTO orbeon_form_data (
           |    created, last_modified_time, app, form, form_version, document_id, draft, deleted, xml
           |) VALUES (
           |    ?, ?, ?, ?, ?, ?, 'N', 'N', ?
           |)""".stripMargin
      useAndClose(connection.prepareStatement(insertDataSql)) { ps =>
        ps.setTimestamp(1, now)
        ps.setTimestamp(2, now)
        ps.setString   (3, app)
        ps.setString   (4, form)
        ps.setInt      (5, version)
        ps.setString   (6, documentId)
        ps.setString   (7, xml)
        ps.executeUpdate()
      }

      val insertIndexSql =
        """|INSERT INTO orbeon_i_current (
           |    data_id, created, last_modified_time, app, form, form_version, document_id, draft
           |) VALUES (
           |    (SELECT max(id) FROM orbeon_form_data), ?, ?, ?, ?, ?, ?, 'N'
           |)""".stripMargin
      useAndClose(connection.prepareStatement(insertIndexSql)) { ps =>
        ps.setTimestamp(1, now)
        ps.setTimestamp(2, now)
        ps.setString   (3, app)
        ps.setString   (4, form)
        ps.setInt      (5, version)
        ps.setString   (6, documentId)
        ps.executeUpdate()
      }
    }

    def distinctAppFormsInTable(connection: Connection, tableName: String, documentId: String): List[(String, String)] = {
      val sql = s"SELECT app, form FROM $tableName WHERE document_id = ?"
      useAndClose(connection.prepareStatement(sql)) { ps =>
        ps.setString(1, documentId)
        useAndClose(ps.executeQuery()) { rs =>
          val builder = List.newBuilder[(String, String)]
          while (rs.next())
            builder += (rs.getString("app") -> rs.getString("form"))
          builder.result().distinct
        }
      }
    }

    def latestDataRowAppForm(connection: Connection, documentId: String): (String, String) = {
      val sql = "SELECT app, form FROM orbeon_form_data WHERE document_id = ? ORDER BY id DESC"
      useAndClose(connection.prepareStatement(sql)) { ps =>
        ps.setString(1, documentId)
        useAndClose(ps.executeQuery()) { rs =>
          assert(rs.next())
          rs.getString("app") -> rs.getString("form")
        }
      }
    }
  }
}
