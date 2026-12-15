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

import org.jsoup.Jsoup
import org.jsoup.nodes.Document as JsoupDocument
import org.orbeon.connection.StreamedContent
import org.orbeon.io.IOUtils
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.externalcontext.{Credentials, SimpleRole, UserAndGroup}
import org.orbeon.oxf.fr.analytics.{AnalyticsQuery, AnalyticsScope, AnalyticsWindow, FormSessionOpenEvent, InMemoryFormSessionAnalyticsStore}
import org.orbeon.oxf.fr.persistence.PersistencePropertyProvider
import org.orbeon.oxf.fr.persistence.relational.form.adt.{FilterQuery, Form, FormMetadata, FormRequest, OperationsList}
import org.orbeon.oxf.http.HttpMethod
import org.orbeon.oxf.http.HttpMethod.{GET, POST}
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory, XPath}
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.xforms.XFormsCrossPlatformSupport
import org.scalatest.funspec.AnyFunSpecLike

import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.time.Instant
import scala.collection.immutable.ListMap
import scala.jdk.CollectionConverters.*


class AdminAuthorizationTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  import Private.*

  describe("Admin role resolution, fallback, orthogonality, and boot-only guardrails (#2905)") {

    it("must deny System Admin, Console, Forms Admin, and Analytics by default when neither roles XML nor properties are configured") {
      val emptyFbOpt = Some(parseRolesXml("<roles/>"))
      val defaultProps = PropertySet.forTests(List(
        PropertyParams(Map.empty, FormBuilderPermissionsOps.AdminRolesPropertyName,   XS_STRING_QNAME, ""),
        PropertyParams(Map.empty, FormBuilderPermissionsOps.ConsoleRolesPropertyName, XS_STRING_QNAME, "")
      ))

      assert(! FormRunner.isSystemAdminFor(emptyFbOpt, defaultProps, Set.empty))
      assert(! FormRunner.isSystemAdminFor(emptyFbOpt, defaultProps, Set("orbeon-admin")))
      assert(! FormRunner.isConsoleAuthorizedFor(emptyFbOpt, defaultProps, Set("orbeon-admin")))
      assert(FormRunner.formsAdminPermissionsFor(emptyFbOpt, defaultProps, Set("orbeon-admin")).isEmpty)
      assert(! AnalyticsScope.fromPermissionsAndProperties(emptyFbOpt, defaultProps, Set("orbeon-admin")).isAuthorized)
    }

    it("must keep scoped Form Authors restricted to their apps/forms and deny System Admin & Console when oxf.fr.admin.roles is unset") {
      val scopedFbOpt = Some(parseRolesXml(
        """<roles>
          |  <role name="acme-author" app="acme" form="*"/>
          |  <role name="hr-leave"    app="hr"   form="leave"/>
          |</roles>""".stripMargin
      ))
      val emptyProps = PropertySet.forTests(Nil)

      assert(! FormRunner.isSystemAdminFor(scopedFbOpt, emptyProps, Set("acme-author")))
      assert(! FormRunner.isSystemAdminFor(scopedFbOpt, emptyProps, Set("hr-leave")))
      assert(! FormRunner.isConsoleAuthorizedFor(scopedFbOpt, emptyProps, Set("acme-author")))

      val acmeAdminPerms = FormRunner.formsAdminPermissionsFor(scopedFbOpt, emptyProps, Set("acme-author"))
      assert(acmeAdminPerms == Map("acme" -> Set("*")))
      assert(FormRunner.hasFormBuilderPermissionForAppForm(acmeAdminPerms, AppForm("acme", "order")))
      assert(! FormRunner.hasFormBuilderPermissionForAppForm(acmeAdminPerms, AppForm("hr", "leave")))

      val hrScope = AnalyticsScope.fromPermissionsAndProperties(scopedFbOpt, emptyProps, Set("hr-leave"))
      assert(hrScope.isAuthorized)
      assert(! hrScope.hasGlobalAccess)
      assert(hrScope.allowsAppForm(AppForm("hr", "leave")))
      assert(! hrScope.allowsAppForm(AppForm("hr", "payroll")))
      assert(! hrScope.allowsAppForm(AppForm("acme", "order")))
    }

    it("must fall back to app='*' form='*' in form-builder-permissions.xml only when oxf.fr.admin.roles is blank") {
      val globalFbOpt = Some(parseRolesXml(
        """<roles>
          |  <role name="legacy-global" app="*"    form="*"/>
          |  <role name="acme-only"     app="acme" form="*"/>
          |</roles>""".stripMargin
      ))
      val blankAdminProps = PropertySet.forTests(List(
        PropertyParams(Map.empty, FormBuilderPermissionsOps.AdminRolesPropertyName, XS_STRING_QNAME, "  ")
      ))

      assert(FormRunner.isSystemAdminFor(globalFbOpt, blankAdminProps, Set("legacy-global")))
      assert(FormRunner.isConsoleAuthorizedFor(globalFbOpt, blankAdminProps, Set("legacy-global")))
      assert(AnalyticsScope.fromPermissionsAndProperties(globalFbOpt, blankAdminProps, Set("legacy-global")).hasGlobalAccess)

      assert(! FormRunner.isSystemAdminFor(globalFbOpt, blankAdminProps, Set("acme-only")))
      assert(! FormRunner.isConsoleAuthorizedFor(globalFbOpt, blankAdminProps, Set("acme-only")))
    }

    it("must enforce oxf.fr.admin.roles orthogonally from form-builder-permissions.xml once configured") {
      val fbOpt = Some(parseRolesXml(
        """<roles>
          |  <role name="fb-super-author" app="*" form="*"/>
          |</roles>""".stripMargin
      ))
      val explicitAdminProps = PropertySet.forTests(List(
        PropertyParams(Map.empty, FormBuilderPermissionsOps.AdminRolesPropertyName, XS_STRING_QNAME, "sys-admin, platform-ops")
      ))

      // 1. `sys-admin` gets System Admin, Console, `*/*` Forms Admin, and `*/*` Analytics, but NO Form Builder permission
      assert(FormRunner.isSystemAdminFor(fbOpt, explicitAdminProps, Set("sys-admin")))
      assert(FormRunner.isConsoleAuthorizedFor(fbOpt, explicitAdminProps, Set("sys-admin")))
      assert(FormRunner.formsAdminPermissionsFor(fbOpt, explicitAdminProps, Set("sys-admin")) == Map("*" -> Set("*")))
      assert(AnalyticsScope.fromPermissionsAndProperties(fbOpt, explicitAdminProps, Set("sys-admin")).hasGlobalAccess)
      assert(FormRunner.formBuilderPermissions(fbOpt, Set("sys-admin")).isEmpty)

      // 2. `fb-super-author` keeps `*/*` Form Builder & `*/*` Forms Admin & Analytics, but is NOT System Admin or Console user
      assert(! FormRunner.isSystemAdminFor(fbOpt, explicitAdminProps, Set("fb-super-author")))
      assert(! FormRunner.isConsoleAuthorizedFor(fbOpt, explicitAdminProps, Set("fb-super-author")))
      assert(FormRunner.formBuilderPermissions(fbOpt, Set("fb-super-author")) == Map("*" -> Set("*")))
      assert(FormRunner.formsAdminPermissionsFor(fbOpt, explicitAdminProps, Set("fb-super-author")) == Map("*" -> Set("*")))
    }

    it("must grant Admin Console access via oxf.fr.console.roles without granting System Admin, Forms Admin, or Analytics") {
      val emptyFbOpt = Some(parseRolesXml("<roles/>"))
      val consoleProps = PropertySet.forTests(List(
        PropertyParams(Map.empty, FormBuilderPermissionsOps.ConsoleRolesPropertyName, XS_STRING_QNAME, "sre-ops, jvm-monitor")
      ))

      assert(! FormRunner.isSystemAdminFor(emptyFbOpt, consoleProps, Set("sre-ops")))
      assert(FormRunner.isConsoleAuthorizedFor(emptyFbOpt, consoleProps, Set("sre-ops")))
      assert(FormRunner.formsAdminPermissionsFor(emptyFbOpt, consoleProps, Set("sre-ops")).isEmpty)
      assert(! AnalyticsScope.fromPermissionsAndProperties(emptyFbOpt, consoleProps, Set("sre-ops")).isAuthorized)
    }

    it("must reject oxf.fr.admin.roles from database configuration, custom properties, and encrypted secrets") {
      for (name <- List("oxf.fr.admin.roles", "oxf.fr.admin.roles.*.*", "oxf.fr.admin.roles.acme.order")) {
        assert(FormBuilderPermissionsOps.isForbiddenDatabaseAdminProperty(name))
        assert(! FormRunnerConfiguration.checkAllowedPlaintextCustomPropertyName(name))
        assert(FormRunnerSecretAccess.isHardLockedServerOnlyProperty(name))
        assert(! FormRunnerSecretAccess.isAllowedEncryptedDatabaseProperty(name))

        val processed =
          PersistencePropertyProvider.processDatabasePropertyDefinitions(
            List(
              DynamicTestPropertyProvider.PropertyDef(
                getName  = name,
                getValue = "*",
                getType  = "xs:string"
              ): org.orbeon.properties.api.PropertyDefinition
            ).asJava
          )
        assert(processed.isEmpty, s"Expected `$name` to be rejected by PersistencePropertyProvider")
      }
    }

    it("must isolate HTTP session visibility in InMemoryFormSessionAnalyticsStore by (app, form), not just app") {
      val store = new InMemoryFormSessionAnalyticsStore
      val nowMs = 1_700_000_000_000L

      // Session 1 touches `acme/form-a` and closes the form while the HTTP session remains alive
      store.recordFormSessionOpened(
        FormSessionOpenEvent(
          uuid               = "uuid-a",
          sessionIdOpt       = Some("http-session-form-a"),
          appForm            = AppForm("acme", "form-a"),
          version            = 1,
          mode               = "new",
          isInteractiveEntry = true,
          usernameOpt        = Some("alice"),
          openedAtMs         = nowMs - 5000L,
          maxInactiveSec     = 1800,
          initDurationMs     = 25L
        )
      )
      store.recordFormSessionClosed("uuid-a", org.orbeon.oxf.fr.analytics.SessionCloseReason.SessionExpired, nowMs - 1000L)

      // Session 2 touches `acme/form-b` and closes the form while its HTTP session also remains alive
      store.recordFormSessionOpened(
        FormSessionOpenEvent(
          uuid               = "uuid-b",
          sessionIdOpt       = Some("http-session-form-b"),
          appForm            = AppForm("acme", "form-b"),
          version            = 1,
          mode               = "new",
          isInteractiveEntry = true,
          usernameOpt        = Some("bob"),
          openedAtMs         = nowMs - 4000L,
          maxInactiveSec     = 1800,
          initDurationMs     = 30L
        )
      )
      store.recordFormSessionClosed("uuid-b", org.orbeon.oxf.fr.analytics.SessionCloseReason.SessionExpired, nowMs - 1000L)

      val formAOnlyQuery =
        AnalyticsQuery(
          scope         = AnalyticsScope(Map("acme" -> Set("form-a"))),
          appFilterOpt  = None,
          formFilterOpt = None,
          window        = AnalyticsWindow.Window1h,
          showUsernames = true
        )

      val snap = store.snapshot(formAOnlyQuery, nowMs)
      assert(snap.connectedHttpSessionsCount == 1)
      assert(snap.activeUserSessions.map(_.userDisplay) == List("alice"))
    }

    it("must filter forms by operations=admin according to scoped form-builder-permissions.xml") {
      implicit val logger: IndentedLogger = new IndentedLogger(LoggerFactory.createLogger(classOf[AdminAuthorizationTest]), false)

      val now = Instant.parse("2026-04-01T12:00:00Z")

      def mkForm(app: String, form: String, available: Boolean = true): Form =
        Form(
          appForm          = AppForm(app, form),
          version          = FormDefinitionVersion.Specific(1),
          localMetadataOpt = Some(
            FormMetadata(
              lastModifiedTime    = now,
              lastModifiedByOpt   = None,
              created             = Some(now),
              title               = ListMap("en" -> s"$app/$form"),
              available           = available,
              permissionsOpt      = None, // public form: grants `*` to anyone
              operations          = OperationsList(Nil),
              sourceDocumentIdOpt = None,
              contentHashOpt      = None,
              libraryVersions     = ListMap.empty
            )
          ),
          remoteMetadata   = Map.empty
        )

      val allForms = List(
        mkForm("orbeon-demos", "w9"),
        mkForm("orbeon-demos", "w4", available = false),
        mkForm("orbeon-demos", "library"),
        mkForm("acme",         "order"),
        mkForm("alessa",       "survey")
      )

      val adminOpsQuery = FilterQuery.operationsQuery(OperationsList(List("admin")))
      val adminReq = FormRequest(
        compatibilityMode       = true,
        allForms                = false,
        ignoreAdminPermissions  = false,
        languageOpt             = None,
        remoteServerCredentials = Map.empty,
        filterQueries           = Seq(adminOpsQuery),
        sortQuery               = org.orbeon.oxf.fr.persistence.relational.form.adt.SortQuery.defaultSortQuery,
        paginationOpt           = None,
        appForms                = Nil
      )

      def filterWithPermissions(fbPerms: Map[String, Set[String]]): List[AppForm] =
        allForms
          .flatMap(_.withOperationsFromPermissions(fbPerms, allForms = false, ignoreAdminPermissions = false, credentialsOpt = None))
          .filter(adminOpsQuery.satisfies(_, adminReq))
          .map(_.appForm)

      // Scoped to single app `orbeon-demos`: excludes public forms in `acme` and `alessa`, keeps unavailable & library forms in `orbeon-demos`
      assert(
        filterWithPermissions(Map("orbeon-demos" -> Set("*"))) == List(
          AppForm("orbeon-demos", "w9"),
          AppForm("orbeon-demos", "w4"),
          AppForm("orbeon-demos", "library")
        )
      )

      // Scoped to single form `orbeon-demos/w9`
      assert(
        filterWithPermissions(Map("orbeon-demos" -> Set("w9"))) == List(
          AppForm("orbeon-demos", "w9")
        )
      )

      // System Admin (`*/*`) sees all apps and forms
      assert(
        filterWithPermissions(Map("*" -> Set("*"))) == allForms.map(_.appForm)
      )

      // No admin permissions sees nothing
      assert(filterWithPermissions(Map.empty).isEmpty)
    }
  }

  describe("End-to-end HTTP page, navbar, and PersistenceProxy enforcement (#2905)") {

    it("must deny unconfigured/unauthorized access to admin pages and protected persistence services") {
      val protectedEndpoints = List(
        GET  -> "/fr/orbeon/configuration/new",
        GET  -> "/fr/orbeon/theme-preview/new",
        GET  -> "/fr/admin",
        GET  -> "/fr/service/persistence/crud/orbeon/configuration/data/_/data.xml",
        GET  -> "/fr/service/persistence/reindex",
        GET  -> "/fr/service/persistence/verify-encryption",
        POST -> "/fr/service/persistence/verify-encryption"
      ) ++ (if (Version.isPE) List(GET -> "/fr/console", GET -> "/fr/analytics") else Nil)

      for ((method, url) <- protectedEndpoints) {
        val status = connectStatus(url, method, credentials = None)
        assert(status == 403, s"Expected 403 for unconfigured $method $url, got $status")
      }
    }

    it("must authorize System Admin via oxf.fr.admin.roles across Configuration, Console, Forms Admin (with Reindex), and Analytics") {
      val sysAdminCreds = creds("alice", "sys-admin")
      val guestCreds    = creds("mallory", "guest")

      DynamicTestPropertyProvider.withOverrides(
        FormBuilderPermissionsOps.AdminRolesPropertyName -> ("string", "sys-admin")
      ) {
        // Unauthorized role still gets 403 everywhere
        assert(connectStatus("/fr/orbeon/configuration/new", GET, Some(guestCreds)) == 403)
        assert(connectStatus("/fr/admin",                    GET, Some(guestCreds)) == 403)
        assert(connectStatus("/fr/service/persistence/reindex", GET, Some(guestCreds)) == 403)
        if (Version.isPE) {
          assert(connectStatus("/fr/analytics", GET, Some(guestCreds)) == 403)
          assert(connectStatus("/fr/console",   GET, Some(guestCreds)) == 403)
        }

        // System Admin gets 200 on Configuration, Theme Preview, Console, Analytics, and Forms Admin (with Reindex visible)
        assert(connectStatus("/fr/orbeon/configuration/new", GET, Some(sysAdminCreds)) == 200)
        assert(connectStatus("/fr/orbeon/theme-preview/new", GET, Some(sysAdminCreds)) == 200)
        if (Version.isPE) {
          assert(connectStatus("/fr/analytics", GET, Some(sysAdminCreds)) == 200)
          assert(connectStatus("/fr/console",   GET, Some(sysAdminCreds)) == 200)
        }

        val (adminStatus, adminDoc) = connectHtml("/fr/admin", Some(sysAdminCreds))
        assert(adminStatus == 200)
        // Global Reindex trigger and Reload Properties trigger are active (not xforms-disabled) for System Admin
        val actionsEnd = adminDoc.selectFirst(".fr-admin-actions-end")
        assert(actionsEnd != null)
        val visibleTriggerLabels =
          actionsEnd.select("button:not(.xforms-disabled)").eachText().asScala.mkString(" | ")
        assert(visibleTriggerLabels.contains("Reindex"), s"Expected Reindex button for System Admin, got: $visibleTriggerLabels")
        assert(visibleTriggerLabels.contains("Reload"),  s"Expected Reload Properties button for System Admin, got: $visibleTriggerLabels")

        // Navbar Admin menu on `/fr/forms` exposes all available admin items
        val (_, formsDoc) = connectHtml("/fr/forms", Some(sysAdminCreds))
        val adminNav      = formsDoc.selectFirst(".fr-admin-nav")
        assert(adminNav != null && ! adminNav.hasClass("xforms-disabled"))
        assert(! adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/admin\"]").parent().hasClass("xforms-hidden"))
        assert(! adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/orbeon/configuration/new\"]").parent().hasClass("xforms-hidden"))
        if (Version.isPE) {
          assert(! adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/analytics\"]").parent().hasClass("xforms-hidden"))
          assert(! adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/console\"]").parent().hasClass("xforms-hidden"))
        }
      }
    }

    it("must expose only Admin Console in navbar and pages when authorized solely via oxf.fr.console.roles") {
      assume(Version.isPE)

      val sreCreds = creds("ops-user", "sre-ops")

      DynamicTestPropertyProvider.withOverrides(
        FormBuilderPermissionsOps.ConsoleRolesPropertyName -> ("string", "sre-ops")
      ) {
        assert(connectStatus("/fr/console",                  GET, Some(sreCreds)) == 200)
        assert(connectStatus("/fr/orbeon/configuration/new", GET, Some(sreCreds)) == 403)
        assert(connectStatus("/fr/admin",                    GET, Some(sreCreds)) == 403)
        assert(connectStatus("/fr/analytics",                GET, Some(sreCreds)) == 403)

        val (_, formsDoc) = connectHtml("/fr/forms", Some(sreCreds))
        val adminNav      = formsDoc.selectFirst(".fr-admin-nav")
        assert(adminNav != null && ! adminNav.hasClass("xforms-disabled"))
        assert(! adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/console\"]").parent().hasClass("xforms-hidden"))
        assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/admin\"]").parent().hasClass("xforms-hidden"))
        assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/orbeon/configuration/new\"]").parent().hasClass("xforms-hidden"))
        assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/analytics\"]").parent().hasClass("xforms-hidden"))
      }
    }
  }

  private object Private {

    def parseRolesXml(xml: String): NodeInfo =
      XFormsCrossPlatformSupport.stringToTinyTree(
        configuration  = XPath.GlobalConfiguration,
        string         = xml,
        handleXInclude = false,
        handleLexical  = false
      )

    def creds(username: String, roles: String*): Credentials =
      Credentials(UserAndGroup(username, None), roles.map(SimpleRole.apply).toList, Nil)

    def connectStatus(url: String, method: HttpMethod, credentials: Option[Credentials]): Int = {
      val (_, resp, _, _) =
        TestHttpClient.connect(
          url         = url,
          method      = method,
          headers     = Map.empty,
          content     = if (method == POST) Some(StreamedContent.Empty) else None,
          credentials = credentials
        )
      try resp.statusCode
      finally resp.disconnect()
    }

    def connectHtml(url: String, credentials: Option[Credentials]): (Int, JsoupDocument) = {
      val (_, resp, _, _) =
        TestHttpClient.connect(
          url         = url,
          method      = GET,
          headers     = Map.empty,
          content     = None,
          credentials = credentials
        )
      val html =
        try {
          IOUtils.useAndClose(resp.content.stream) { is =>
            IOUtils.readStreamAsStringAndClose(new InputStreamReader(is, StandardCharsets.UTF_8))
          }
        } finally {
          resp.disconnect()
        }
      (resp.statusCode, Jsoup.parse(html))
    }
  }
}
