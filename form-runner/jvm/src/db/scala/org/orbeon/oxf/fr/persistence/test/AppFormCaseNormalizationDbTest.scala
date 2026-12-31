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
package org.orbeon.oxf.fr.persistence.test

import cats.syntax.option.*
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.externalcontext.SafeRequestContext
import org.orbeon.oxf.fr.FormRunnerPersistence.{OrbeonFormDefinitionApp, OrbeonFormDefinitionForm}
import org.orbeon.oxf.fr.Version.{ForDocument, Next, Specific, Unspecified}
import org.orbeon.oxf.fr.persistence.db.{Connect, SQL}
import org.orbeon.oxf.fr.persistence.http.HttpCall
import org.orbeon.oxf.fr.persistence.relational.{Provider, SqlReader}
import org.orbeon.oxf.fr.persistence.relational.Provider.{MySQL, SQLServer, SQLite}
import org.orbeon.oxf.fr.process.SimpleProcess
import org.orbeon.oxf.fr.{FormRunner, FormRunnerParams, FormRunnerSupport, Version}
import org.orbeon.oxf.http.{Headers, HttpMethod, StatusCode}
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.control.XFormsValueControl
import org.orbeon.oxf.xforms.model.XFormsInstance
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.sql.{Connection, Timestamp}


class AppFormCaseNormalizationDbTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport
     with XFormsSupport {

  import Private.*

  private implicit val Logger: IndentedLogger =
    new IndentedLogger(LoggerFactory.createLogger(classOf[AppFormCaseNormalizationDbTest]), true)

  describe("App/form name case normalization on relational databases with case-insensitive columns (#7172)") {

    it("must return stored `app`/`form` headers and normalize Form Runner Detail & Summary pages") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("app/form case normalization") { (connection, provider) =>
          if (makeAppFormColumnsCaseInsensitiveIfSupported(provider, connection)) {
            DynamicTestPropertyProvider.withOverrides(
              "oxf.fr.persistence.provider.*.*.*"                -> ("string", provider.entryName),
              "oxf.fr.summary.show-version-selector.acme.sales" -> ("boolean", "true")
            ) {
              // 1. Publish `acme`/`sales` versions 1 and 2
              assert(HttpCall.put("crud/acme/sales/form/form.xhtml", Unspecified, None, buildFormBody("Sales v1")).statusCode == StatusCode.Created)
              assert(HttpCall.put("crud/acme/sales/form/form.xhtml", Next,        None, buildFormBody("Sales v2")).statusCode == StatusCode.Created)

              // 2. Store v1 data + attachment and v2 draft
              val docV1Id   = "5555555555555555555555555555555555555555"
              val draftV2Id = "6666666666666666666666666666666666666666"
              assert(HttpCall.put(s"crud/acme/sales/data/$docV1Id/data.xml",   Specific(1), None, buildDataBody("Deal v1")).statusCode == StatusCode.Created)
              assert(HttpCall.put(s"crud/acme/sales/data/$docV1Id/attach.bin", Specific(1), None, HttpCall.Binary(Array[Byte](9, 8, 7))).statusCode == StatusCode.Created)
              assert(HttpCall.put(s"crud/acme/sales/draft/$draftV2Id/data.xml", Specific(2), None, buildDataBody("Draft v2")).statusCode == StatusCode.Created)

              // 3. Verify `HEAD` and `GET` CRUD headers with mismatched URL case (`Acme`/`Sales`)
              for (method <- List(HttpMethod.HEAD, HttpMethod.GET)) {
                assertCrudAppFormHeaders("crud/Acme/Sales/form/form.xhtml", method, Unspecified,                             "acme", "sales", 2)
                assertCrudAppFormHeaders("crud/ACME/SALES/form/form.xhtml", method, Specific(1),                             "acme", "sales", 1)
                assertCrudAppFormHeaders("crud/Acme/Sales/form/form.xhtml", method, ForDocument(docV1Id,   isDraft = false), "acme", "sales", 1)
                assertCrudAppFormHeaders("crud/Acme/Sales/form/form.xhtml", method, ForDocument(draftV2Id, isDraft = true),  "acme", "sales", 2)
                assertCrudAppFormHeaders(s"crud/Acme/Sales/data/$docV1Id/data.xml",    method, Unspecified, "acme", "sales", 1)
                assertCrudAppFormHeaders(s"crud/Acme/Sales/data/$docV1Id/attach.bin",  method, Unspecified, "acme", "sales", 1)
                assertCrudAppFormHeaders(s"crud/Acme/Sales/draft/$draftV2Id/data.xml", method, Unspecified, "acme", "sales", 2)
              }

              // 4. Form Runner `new` mode via `/fr/Acme/Sales/new` saves under canonical `acme`/`sales`
              val newSavedDocId = {
                val (processorService, docOpt, _, response) = runFormRunnerReturnAll("Acme", "Sales", "new")
                assert(response.statusCode == StatusCode.Ok)
                val doc = docOpt.get
                withTestExternalContext { _ =>
                  withFormRunnerDocument(processorService, doc) {
                    assert(FormRunnerParams().app  == "acme")
                    assert(FormRunnerParams().form == "sales")
                    val titleControl = resolveObject[XFormsValueControl]("title-control").get
                    XFormsAPI.setvalue(titleControl.boundNodeOpt.toList, "New Deal")
                    SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
                    FormRunnerParams().document.get
                  }
                }
              }
              assert(distinctAppFormsInTable(connection, "orbeon_form_data", newSavedDocId) == List("acme" -> "sales"))
              assert(distinctAppFormsInTable(connection, "orbeon_i_current", newSavedDocId) == List("acme" -> "sales"))

              // 5. Legacy pre-#7172 row saved as `ACME`/`SALES` normalizes on `edit` + `save-final`, and `reindex` succeeds
              val legacyDocId = "7777777777777777777777777777777777777777"
              insertLegacyMismatchedCaseDataRow(connection, "ACME", "SALES", version = 2, legacyDocId, "Legacy Deal")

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
                    XFormsAPI.setvalue(titleControl.boundNodeOpt.toList, "Updated Legacy Deal")
                    SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
                  }
                }
              }

              assert(latestDataRowAppForm(connection, legacyDocId)                        == ("acme" -> "sales"))
              assert(distinctAppFormsInTable(connection, "orbeon_i_current", legacyDocId) == List("acme" -> "sales"))
              assert(HttpCall.post("reindex/acme/sales", Specific(2), HttpCall.XML(<_/>.toDocument)).statusCode == StatusCode.Ok)

              // 6. Form Runner `summary` mode via `/fr/Acme/Sales/summary` normalizes to `acme`/`sales` and loads all versions
              locally {
                val (processorService, docOpt, _, response) = runFormRunnerReturnAll("Acme", "Sales", "summary")
                assert(response.statusCode == StatusCode.Ok)
                val doc = docOpt.get
                withTestExternalContext { _ =>
                  withFormRunnerDocument(processorService, doc) {
                    assert(FormRunnerParams().app         == "acme")
                    assert(FormRunnerParams().form        == "sales")
                    assert(FormRunnerParams().formVersion == 2)

                    val versioningMetadataInst =
                      doc.findObjectByEffectiveId("fr-versioning-form-metadata").get.asInstanceOf[XFormsInstance]
                    val loadedVersions =
                      (versioningMetadataInst.rootElement / "form" / "form-version").map(_.stringValue.toInt).sorted
                    assert(loadedVersions == List(1, 2))
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  private object Private {

    val TablesWithNullableAppForm = List(
      "orbeon_form_definition",
      "orbeon_form_definition_attach",
      "orbeon_form_data",
      "orbeon_form_data_attach"
    )

    def makeAppFormColumnsCaseInsensitiveIfSupported(provider: Provider, connection: Connection): Boolean =
      provider match {
        case MySQL =>
          val statements =
            TablesWithNullableAppForm.map { t =>
              s"""ALTER TABLE $t
                 |  MODIFY app  VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci,
                 |  MODIFY form VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci""".stripMargin
            } :+
              """ALTER TABLE orbeon_i_current
                |  MODIFY app  VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
                |  MODIFY form VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL""".stripMargin
          runDdlStatements(connection, statements)
          true

        case SQLServer =>
          val dropIndexes = List(
            "DROP INDEX orbeon_form_definition_i1     ON orbeon_form_definition",
            "DROP INDEX orbeon_form_definition_att_i1 ON orbeon_form_definition_attach",
            "DROP INDEX orbeon_form_data_i1           ON orbeon_form_data",
            "DROP INDEX orbeon_form_data_attach_i1    ON orbeon_form_data_attach",
            "DROP INDEX orbeon_i_current_i2           ON orbeon_i_current"
          )
          val alterColumns =
            TablesWithNullableAppForm.flatMap { t =>
              List(
                s"ALTER TABLE $t ALTER COLUMN app  NVARCHAR(255) COLLATE SQL_Latin1_General_CP1_CI_AS",
                s"ALTER TABLE $t ALTER COLUMN form NVARCHAR(255) COLLATE SQL_Latin1_General_CP1_CI_AS"
              )
            } ++ List(
              "ALTER TABLE orbeon_i_current ALTER COLUMN app  NVARCHAR(255) COLLATE SQL_Latin1_General_CP1_CI_AS NOT NULL",
              "ALTER TABLE orbeon_i_current ALTER COLUMN form NVARCHAR(255) COLLATE SQL_Latin1_General_CP1_CI_AS NOT NULL"
            )
          val recreateIndexes = List(
            "CREATE INDEX orbeon_form_definition_i1     ON orbeon_form_definition        (app, form, form_version, last_modified_time)",
            "CREATE INDEX orbeon_form_definition_att_i1 ON orbeon_form_definition_attach (app, form, file_name)",
            "CREATE INDEX orbeon_form_data_i1           ON orbeon_form_data              (app, form, document_id, draft)",
            "CREATE INDEX orbeon_form_data_attach_i1    ON orbeon_form_data_attach       (app, form, document_id, draft)",
            "CREATE INDEX orbeon_i_current_i2           ON orbeon_i_current              (app, form, draft)"
          )
          runDdlStatements(connection, dropIndexes ++ alterColumns ++ recreateIndexes)
          true

        case SQLite =>
          // SQLite does not support `ALTER COLUMN`, so drop and recreate tables with `COLLATE NOCASE` on `app`/`form`
          val dropStatements = Connect.getTableNames(provider, connection).map("DROP TABLE IF EXISTS " + _)
          runDdlStatements(connection, dropStatements)
          val ciDdl = FormRunnerSupport.makeSqliteDdlCaseInsensitiveAppForm(SqlReader.read("2026.1/sqlite-2026_1.sql"))
          useAndClose(connection.createStatement()) { stmt =>
            SQL.executeStatements(provider, stmt, ciDdl)
          }
          true

        case _ =>
          false
      }

    def runDdlStatements(connection: Connection, statements: Seq[String]): Unit =
      useAndClose(connection.createStatement()) { stmt =>
        statements.foreach(stmt.executeUpdate)
      }

    def buildFormBody(title: String): HttpCall.XML =
      HttpCall.XML(
        <xh:html
            xmlns:xh="http://www.w3.org/1999/xhtml"
            xmlns:xf="http://www.w3.org/2002/xforms"
            xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xh:title>{title}</xh:title>
            <xf:model id="fr-form-model" xxf:expose-xpath-types="true">
              <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
                <form>
                  <section-1>
                    <title/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="title-bind" name="title" ref="title"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                <metadata>
                  <application-name>acme</application-name>
                  <form-name>sales</form-name>
                  <title xml:lang="en">{title}</title>
                </metadata>
              </xf:instance>
              <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
                <attachments/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <title><label>Title</label><hint/></title>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12">
                      <xf:input id="title-control" bind="title-bind" class="fr-summary fr-search">
                        <xf:label ref="$form-resources/title/label"/>
                        <xf:hint ref="$form-resources/title/hint"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>.toDocument
      )

    def buildDataBody(title: String): HttpCall.XML =
      HttpCall.XML(
        <form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
          <section-1>
            <title>{title}</title>
          </section-1>
        </form>.toDocument
      )

    def assertCrudAppFormHeaders(
      path           : String,
      method         : HttpMethod,
      version        : Version,
      expectedApp    : String,
      expectedForm   : String,
      expectedVersion: Int
    )(implicit
      safeRequestCtx : SafeRequestContext
    ): Unit =
      HttpCall.assertCall(
        HttpCall.SolicitedRequest(
          path    = path,
          method  = method,
          version = version
        ),
        response => {
          assert(response.code == StatusCode.Ok)
          assert(Headers.firstItemIgnoreCase(response.headers, OrbeonFormDefinitionApp).contains(expectedApp))
          assert(Headers.firstItemIgnoreCase(response.headers, OrbeonFormDefinitionForm).contains(expectedForm))
          assert(response.formVersion.contains(expectedVersion))
        }
      )

    def insertLegacyMismatchedCaseDataRow(
      connection: Connection,
      app       : String,
      form      : String,
      version   : Int,
      documentId: String,
      title     : String
    ): Unit = {
      val now = new Timestamp(System.currentTimeMillis())
      val xml =
        s"""<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0"><section-1><title>$title</title></section-1></form>"""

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
