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

import org.orbeon.connection.StreamedContent
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.externalcontext.{ExternalContext, LocalExternalContext, LocalRequest, LocalResponse, SafeRequestContext, ServletURLRewriter}
import org.orbeon.oxf.fr.FormRunnerDatabaseServiceAccess.{AllowedDatasources, AuthoringMode, DenialReason}
import org.orbeon.oxf.http.HttpMethod.POST
import org.orbeon.oxf.http.{HttpStatusCodeException, StatusCode}
import org.orbeon.oxf.pipeline.api.PipelineContext
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, XFormsSupport, XMLSupport}
import org.orbeon.oxf.util.URLRewriterUtils
import org.orbeon.oxf.xml.XMLConstants.{XS_BOOLEAN_QNAME, XS_STRING_QNAME}
import org.orbeon.oxf.xml.dom.IOSupport
import org.scalatest.funspec.AnyFunSpecLike

import java.net.URI
import java.util as ju


class DatabaseServiceAccessTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport
     with XFormsSupport
     with XMLSupport {

  import Private.*

  describe("FormRunnerDatabaseServiceAccess policy and datasource validation") {

    it("must validate datasource tokens and reject unsafe or traversal names") {
      assert(FormRunnerDatabaseServiceAccess.isValidDatasourceName("sqlite"))
      assert(FormRunnerDatabaseServiceAccess.isValidDatasourceName("hr_prod-1.0"))
      assert(FormRunnerDatabaseServiceAccess.isValidDatasourceName("app/hr"))

      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName(""))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("   "))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("*"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("../secret"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("a/../b"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("ldap://evil.example/a"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("java:/jdbc/secret"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("/leading"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("trailing/"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("a//b"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("a\\b"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("a b"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("foo+bar"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("foo%20bar"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourceName("hr;drop"))

      assert(FormRunnerDatabaseServiceAccess.isValidDatasourcesPropertyValue(""))
      assert(FormRunnerDatabaseServiceAccess.isValidDatasourcesPropertyValue("  "))
      assert(FormRunnerDatabaseServiceAccess.isValidDatasourcesPropertyValue("*"))
      assert(FormRunnerDatabaseServiceAccess.isValidDatasourcesPropertyValue("hr crm"))
      assert(FormRunnerDatabaseServiceAccess.isValidDatasourcesPropertyValue("hr, crm, sqlite"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourcesPropertyValue("hr ../secret"))
      assert(! FormRunnerDatabaseServiceAccess.isValidDatasourcesPropertyValue("ldap://evil"))
    }

    it("must deny by default and enforce wildcard precedence across *.*, app.*, and app.form") {
      val ps = PropertySet.forTests(Seq(
        PropertyParams(Map.empty, "oxf.fr.service.database.enable.*.*",                  XS_BOOLEAN_QNAME, "false"),
        PropertyParams(Map.empty, "oxf.fr.service.database.datasources.*.*",             XS_STRING_QNAME,  ""),
        PropertyParams(Map.empty, "oxf.fr.service.database.enable.acme.*",               XS_BOOLEAN_QNAME, "true"),
        PropertyParams(Map.empty, "oxf.fr.service.database.datasources.acme.*",          XS_STRING_QNAME,  "hr, crm hr"),
        PropertyParams(Map.empty, "oxf.fr.service.database.enable.acme.locked",          XS_BOOLEAN_QNAME, "false"),
        PropertyParams(Map.empty, "oxf.fr.service.database.datasources.acme.single",     XS_STRING_QNAME,  "hr"),
        PropertyParams(Map.empty, "oxf.fr.service.database.datasources.acme.blank",      XS_STRING_QNAME,  ""),
        PropertyParams(Map.empty, "oxf.fr.service.database.datasources.acme.unrestricted", XS_STRING_QNAME, "*")
      ))

      // Default denied
      val otherPolicy = FormRunnerDatabaseServiceAccess.policyForAppForm(AppForm("other", "form"), ps)
      assert(! otherPolicy.enabled)
      assert(! otherPolicy.isAllowed)
      assert(otherPolicy.authoringMode == AuthoringMode.Disabled)
      assert(FormRunnerDatabaseServiceAccess.authorize(Some(AppForm("other", "form")), "hr", ps) ==
        Left(DenialReason.DisabledForForm(AppForm("other", "form"))))

      // App-level enabled with deduplicated specific datasources
      val acmePolicy = FormRunnerDatabaseServiceAccess.policyForAppForm(AppForm("acme", "order"), ps)
      assert(acmePolicy.enabled)
      assert(acmePolicy.isAllowed)
      assert(acmePolicy.authoringMode == AuthoringMode.Multiple)
      assert(acmePolicy.allowedDatasources == AllowedDatasources.Specific(List("hr", "crm")))
      assert(FormRunnerDatabaseServiceAccess.authorize(Some(AppForm("acme", "order")), " hr ", ps) == Right("hr"))
      assert(FormRunnerDatabaseServiceAccess.authorize(Some(AppForm("acme", "order")), "crm", ps) == Right("crm"))
      assert(FormRunnerDatabaseServiceAccess.authorize(Some(AppForm("acme", "order")), "sqlite", ps) ==
        Left(DenialReason.DisallowedDatasource(AppForm("acme", "order"), "sqlite")))

      // Form-level explicit disable overrides app-level enable
      val lockedPolicy = FormRunnerDatabaseServiceAccess.policyForAppForm(AppForm("acme", "locked"), ps)
      assert(! lockedPolicy.enabled)
      assert(lockedPolicy.authoringMode == AuthoringMode.Disabled)
      assert(FormRunnerDatabaseServiceAccess.authorize(Some(AppForm("acme", "locked")), "hr", ps) ==
        Left(DenialReason.DisabledForForm(AppForm("acme", "locked"))))

      // Single allowed datasource
      val singlePolicy = FormRunnerDatabaseServiceAccess.policyForAppForm(AppForm("acme", "single"), ps)
      assert(singlePolicy.authoringMode == AuthoringMode.Single)
      assert(singlePolicy.specificDatasourceNames == List("hr"))

      // Enabled with blank datasources still denies everything
      val blankPolicy = FormRunnerDatabaseServiceAccess.policyForAppForm(AppForm("acme", "blank"), ps)
      assert(blankPolicy.enabled)
      assert(! blankPolicy.isAllowed)
      assert(blankPolicy.authoringMode == AuthoringMode.Disabled)
      assert(FormRunnerDatabaseServiceAccess.authorize(Some(AppForm("acme", "blank")), "hr", ps) ==
        Left(DenialReason.DisallowedDatasource(AppForm("acme", "blank"), "hr")))

      // Wildcard `*` allows valid datasources but still rejects unsafe names
      val anyPolicy = FormRunnerDatabaseServiceAccess.policyForAppForm(AppForm("acme", "unrestricted"), ps)
      assert(anyPolicy.authoringMode == AuthoringMode.Any)
      assert(FormRunnerDatabaseServiceAccess.authorize(Some(AppForm("acme", "unrestricted")), "sqlite", ps) == Right("sqlite"))
      assert(FormRunnerDatabaseServiceAccess.authorize(Some(AppForm("acme", "unrestricted")), "../evil", ps) ==
        Left(DenialReason.InvalidDatasourceName("../evil")))

      // Missing or non-specific caller context always fails closed
      assert(FormRunnerDatabaseServiceAccess.authorize(None, "hr", ps) == Left(DenialReason.MissingCallerContext))
      assert(FormRunnerDatabaseServiceAccess.authorize(Some(AppForm("*", "*")), "hr", ps) == Left(DenialReason.MissingCallerContext))
    }

    it("must keep orbeon.builder and orbeon.configuration disabled even if global *.* is enabled") {
      DynamicTestPropertyProvider.withOverrides(
        "oxf.fr.service.database.enable.*.*"      -> ("boolean", "true"),
        "oxf.fr.service.database.datasources.*.*" -> ("string",  "*")
      ) {
        assert(FormRunnerDatabaseServiceAccess.policyForAppForm(AppForm("acme", "order")).isAllowed)
        assert(! FormRunnerDatabaseServiceAccess.policyForAppForm(AppForm.FormBuilder).isAllowed)
        assert(! FormRunnerDatabaseServiceAccess.policyForAppForm(AppForm.FormConfiguration).isAllowed)
      }
    }

    it("must reject unexpected SQL processor elements nested inside <sql:query>") {
      val validQuery = IOSupport.readOrbeonDom(
        """<sql:query xmlns:sql="http://orbeon.org/oxf/xml/sql" xmlns:xs="http://www.w3.org/2001/XMLSchema">SELECT 1 WHERE ? = <sql:param type="xs:string" select="'a'"/></sql:query>"""
      ).getRootElement
      assert(FormRunnerDatabaseServiceAccess.validateSqlQuery(AppForm("acme", "order"), "hr", validQuery).isRight)

      val injectedUpdate = IOSupport.readOrbeonDom(
        """<sql:query xmlns:sql="http://orbeon.org/oxf/xml/sql">SELECT 1<sql:update>DELETE FROM users</sql:update></sql:query>"""
      ).getRootElement
      assert(FormRunnerDatabaseServiceAccess.validateSqlQuery(AppForm("acme", "order"), "hr", injectedUpdate).isLeft)
    }
  }

  describe("FormRunnerConnectionContextProvider") {

    it("must preserve nested AppForm stacks and clean up on pop") {
      assert(FormRunnerConnectionContextProvider.currentAppFormOpt.isEmpty)
      val provider = new FormRunnerConnectionContextProvider
      val ctx1     = FormRunnerConnectionContext(AppForm("app1", "form1"))
      val ctx2     = FormRunnerConnectionContext(AppForm("app2", "form2"))
      val uri      = URI.create("/fr/service/custom/orbeon/database")

      provider.pushContext(ctx1, uri, "POST", ju.Collections.emptyMap(), ju.Collections.emptyMap())
      assert(FormRunnerConnectionContextProvider.currentAppFormOpt.contains(AppForm("app1", "form1")))
      provider.pushContext(ctx2, uri, "POST", ju.Collections.emptyMap(), ju.Collections.emptyMap())
      assert(FormRunnerConnectionContextProvider.currentAppFormOpt.contains(AppForm("app2", "form2")))
      provider.popContext(ctx2)
      assert(FormRunnerConnectionContextProvider.currentAppFormOpt.contains(AppForm("app1", "form1")))
      provider.popContext(ctx1)
      assert(FormRunnerConnectionContextProvider.currentAppFormOpt.isEmpty)
    }
  }

  describe("DatabaseServiceRoute runtime enforcement and SQLite execution") {

    val validSqliteBody =
      """<sql:config xmlns:sql="http://orbeon.org/oxf/xml/sql">
        |  <sql:datasource>sqlite</sql:datasource>
        |  <sql:query xmlns:xs="http://www.w3.org/2001/XMLSchema">SELECT 42 AS answer</sql:query>
        |</sql:config>""".stripMargin

    it("must return 403 Forbidden when invoked without a verified Form Runner caller context even if globally enabled") {
      DynamicTestPropertyProvider.withOverrides(
        "oxf.fr.service.database.enable.*.*"      -> ("boolean", "true"),
        "oxf.fr.service.database.datasources.*.*" -> ("string",  "*")
      ) {
        withTestExternalContext { baseEc =>
          val ex = intercept[HttpStatusCodeException] {
            invokeDatabaseRoute(baseEc, validSqliteBody)
          }
          assert(ex.code == StatusCode.Forbidden)
        }
      }
    }

    it("must return 403 Forbidden when disabled or datasource is disallowed, and 400 Bad Request for malformed XML") {
      DynamicTestPropertyProvider.withOverrides(
        "oxf.fr.service.database.enable.acme.order"      -> ("boolean", "true"),
        "oxf.fr.service.database.datasources.acme.order" -> ("string",  "hr")
      ) {
        withTestExternalContext { baseEc =>
          // Disabled form -> 403
          val disabledEx = intercept[HttpStatusCodeException] {
            FormRunnerConnectionContextProvider.withAppForm(AppForm("other", "form")) {
              invokeDatabaseRoute(baseEc, validSqliteBody)
            }
          }
          assert(disabledEx.code == StatusCode.Forbidden)

          // Enabled form, disallowed datasource (`sqlite` vs `hr`) -> 403
          val disallowedDsEx = intercept[HttpStatusCodeException] {
            FormRunnerConnectionContextProvider.withAppForm(AppForm("acme", "order")) {
              invokeDatabaseRoute(baseEc, validSqliteBody)
            }
          }
          assert(disallowedDsEx.code == StatusCode.Forbidden)

          // Malformed XML -> 400
          val malformedEx = intercept[HttpStatusCodeException] {
            FormRunnerConnectionContextProvider.withAppForm(AppForm("acme", "order")) {
              invokeDatabaseRoute(baseEc, "<sql:config><broken")
            }
          }
          assert(malformedEx.code == StatusCode.BadRequest)

          // Duplicate <sql:datasource> -> 400
          val dupDsEx = intercept[HttpStatusCodeException] {
            FormRunnerConnectionContextProvider.withAppForm(AppForm("acme", "order")) {
              invokeDatabaseRoute(
                baseEc,
                """<sql:config xmlns:sql="http://orbeon.org/oxf/xml/sql">
                  |  <sql:datasource>hr</sql:datasource>
                  |  <sql:datasource>sqlite</sql:datasource>
                  |  <sql:query>SELECT 1</sql:query>
                  |</sql:config>""".stripMargin
              )
            }
          }
          assert(dupDsEx.code == StatusCode.BadRequest)

          // Injected <sql:update> inside <sql:query> -> 403
          val injectedEx = intercept[HttpStatusCodeException] {
            FormRunnerConnectionContextProvider.withAppForm(AppForm("acme", "order")) {
              invokeDatabaseRoute(
                baseEc,
                """<sql:config xmlns:sql="http://orbeon.org/oxf/xml/sql">
                  |  <sql:datasource>hr</sql:datasource>
                  |  <sql:query>SELECT 1<sql:update>DROP TABLE t</sql:update></sql:query>
                  |</sql:config>""".stripMargin
              )
            }
          }
          assert(injectedEx.code == StatusCode.Forbidden)
        }
      }
    }

    it("must execute an allowed parameterized SQLite query and return XML rows") {
      withTempSQLite { _ =>
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.service.database.enable.acme.lookup"      -> ("boolean", "true"),
          "oxf.fr.service.database.datasources.acme.lookup" -> ("string",  "sqlite")
        ) {
          withTestExternalContext { baseEc =>
            val parameterizedBody =
              """<sql:config xmlns:sql="http://orbeon.org/oxf/xml/sql">
                |  <sql:datasource>sqlite</sql:datasource>
                |  <sql:query xmlns:xs="http://www.w3.org/2001/XMLSchema">
                |    SELECT 'hello' AS greeting, <sql:param type="xs:string" select="'world'"/> AS target_name
                |  </sql:query>
                |</sql:config>""".stripMargin

            val responseXml =
              FormRunnerConnectionContextProvider.withAppForm(AppForm("acme", "lookup")) {
                invokeDatabaseRoute(baseEc, parameterizedBody)
              }

            val responseDoc = IOSupport.readOrbeonDom(responseXml)
            val row         = responseDoc.getRootElement.element("row")
            assert(responseDoc.getRootElement.getName == "response")
            assert(row != null)
            assert(row.element("greeting").getStringValue == "hello")
            assert(row.element("target-name").getStringValue == "world")
          }
        }
      }
    }
  }

  private object Private {

    def invokeDatabaseRoute(baseEc: ExternalContext, bodyXml: String): String = {
      val safeReqCtx = SafeRequestContext(baseEc)
      val content    = StreamedContent.fromBytes(bodyXml.getBytes(CharsetNames.Utf8), Some("application/xml"))
      val localReq   = LocalRequest(
        safeRequestCtx          = safeReqCtx,
        pathQuery               = "/fr/service/custom/orbeon/database",
        method                  = POST,
        headersMaybeCapitalized = Map("Content-Type" -> List("application/xml")),
        content                 = Some(content)
      )
      val localResp  = new LocalResponse(new ServletURLRewriter(localReq))
      val localEc    = new LocalExternalContext(baseEc.getWebAppContext, localReq, localResp)
      val pc         = new PipelineContext("DatabaseServiceAccessTest")
      var success    = false
      try {
        DatabaseServiceRoute.process()(pc, localEc)
        success = true
        val bytes = localResp.streamedContent.stream.readAllBytes()
        new String(bytes, CharsetNames.Utf8)
      } finally {
        pc.destroy(success)
        localResp.close()
      }
    }
  }
}
