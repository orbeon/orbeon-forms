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

  describe("Orthogonal per-page admin role resolution, Forms Admin scoping, and boot-only guardrails (#2905)") {

    it("must deny Configuration, Console, Forms Admin, Reindex, and Analytics by default when neither roles XML nor properties are configured") {
      val emptyFbOpt = Some(parseRolesXml("<roles/>"))
      val defaultProps = PropertySet.forTests(List(
        PropertyParams(Map.empty, FormBuilderPermissionsOps.ConfigurationRolesPropertyName, XS_STRING_QNAME, ""),
        PropertyParams(Map.empty, FormBuilderPermissionsOps.ConsoleRolesPropertyName,       XS_STRING_QNAME, ""),
        PropertyParams(Map.empty, FormBuilderPermissionsOps.FormsAdminRolesPropertyName,    XS_STRING_QNAME, "")
      ))

      assert(! FormRunner.isConfigurationAuthorizedFor(defaultProps, Set.empty))
      assert(! FormRunner.isConfigurationAuthorizedFor(defaultProps, Set("orbeon-admin")))
      assert(! FormRunner.isConsoleAuthorizedFor(defaultProps, Set("orbeon-admin")))
      assert(FormRunner.formsAdminPermissionsFor(emptyFbOpt, defaultProps, Set("orbeon-admin")).isEmpty)
      assert(! FormRunner.isGlobalReindexAuthorizedFor(emptyFbOpt, defaultProps, Set("orbeon-admin")))
      assert(! AnalyticsScope.fromPropertySet(defaultProps, Set("orbeon-admin")).isAuthorized)
    }

    it("must preserve 2025.1 form-builder-permissions.xml behavior on Forms Admin when oxf.fr.forms-admin.roles is blank, without granting Configuration, Console, or Analytics") {
      val fbOpt = Some(parseRolesXml(
        """<roles>
          |  <role name="legacy-global" app="*"    form="*"/>
          |  <role name="acme-author"   app="acme" form="*"/>
          |  <role name="hr-leave"      app="hr"   form="leave"/>
          |</roles>""".stripMargin
      ))
      val blankProps = PropertySet.forTests(List(
        PropertyParams(Map.empty, FormBuilderPermissionsOps.FormsAdminRolesPropertyName, XS_STRING_QNAME, "  ")
      ))

      // 1. Scoped roles get scoped Forms Admin, NO global Reindex, and NO Configuration / Console / Analytics
      val acmeAdminPerms = FormRunner.formsAdminPermissionsFor(fbOpt, blankProps, Set("acme-author"))
      assert(acmeAdminPerms == Map("acme" -> Set("*")))
      assert(FormRunner.hasFormBuilderPermissionForAppForm(acmeAdminPerms, AppForm("acme", "order")))
      assert(! FormRunner.hasFormBuilderPermissionForAppForm(acmeAdminPerms, AppForm("hr", "leave")))
      assert(! FormRunner.isGlobalReindexAuthorizedFor(fbOpt, blankProps, Set("acme-author")))
      assert(! FormRunner.isConfigurationAuthorizedFor(blankProps, Set("acme-author")))
      assert(! FormRunner.isConsoleAuthorizedFor(blankProps, Set("acme-author")))
      assert(! AnalyticsScope.fromPropertySet(blankProps, Set("acme-author")).isAuthorized)

      val hrAdminPerms = FormRunner.formsAdminPermissionsFor(fbOpt, blankProps, Set("hr-leave"))
      assert(hrAdminPerms == Map("hr" -> Set("leave")))
      assert(! FormRunner.isGlobalReindexAuthorizedFor(fbOpt, blankProps, Set("hr-leave")))
      assert(! AnalyticsScope.fromPropertySet(blankProps, Set("hr-leave")).isAuthorized)

      // 2. Global `app="*" form="*"` role gets `*/*` Forms Admin and global Reindex when `oxf.fr.forms-admin.roles` is blank,
      //    but does NOT get Configuration, Console, or Analytics
      assert(FormRunner.formsAdminPermissionsFor(fbOpt, blankProps, Set("legacy-global")) == Map("*" -> Set("*")))
      assert(FormRunner.isGlobalReindexAuthorizedFor(fbOpt, blankProps, Set("legacy-global")))
      assert(! FormRunner.isConfigurationAuthorizedFor(blankProps, Set("legacy-global")))
      assert(! FormRunner.isConsoleAuthorizedFor(blankProps, Set("legacy-global")))
      assert(! AnalyticsScope.fromPropertySet(blankProps, Set("legacy-global")).isAuthorized)
    }

    it("must gate Forms Admin by oxf.fr.forms-admin.roles when configured, and filter scope by form-builder-permissions.xml when roles XML is non-empty") {
      val emptyFbOpt = Some(parseRolesXml("<roles/>"))
      val scopedFbOpt = Some(parseRolesXml(
        """<roles>
          |  <role name="fb-super-author" app="*"    form="*"/>
          |  <role name="acme-author"     app="acme" form="*"/>
          |</roles>""".stripMargin
      ))
      val formsAdminProps = PropertySet.forTests(List(
        PropertyParams(Map.empty, FormBuilderPermissionsOps.FormsAdminRolesPropertyName, XS_STRING_QNAME, "forms-admin, release-mgr")
      ))

      // 1. When `form-builder-permissions.xml` has empty `<roles/>`, `forms-admin` alone grants `*/*` + global Reindex
      assert(FormRunner.formsAdminPermissionsFor(emptyFbOpt, formsAdminProps, Set("forms-admin")) == Map("*" -> Set("*")))
      assert(FormRunner.isGlobalReindexAuthorizedFor(emptyFbOpt, formsAdminProps, Set("forms-admin")))
      assert(FormRunner.formsAdminPermissionsFor(emptyFbOpt, formsAdminProps, Set("other-role")).isEmpty)
      assert(! FormRunner.isGlobalReindexAuthorizedFor(emptyFbOpt, formsAdminProps, Set("other-role")))

      // 2. Pure Form Builder authors lacking `oxf.fr.forms-admin.roles` keep Form Builder access but are denied Forms Admin
      assert(FormRunner.formBuilderPermissions(scopedFbOpt, Set("fb-super-author")) == Map("*" -> Set("*")))
      assert(FormRunner.formsAdminPermissionsFor(scopedFbOpt, formsAdminProps, Set("fb-super-author")).isEmpty)
      assert(! FormRunner.isGlobalReindexAuthorizedFor(scopedFbOpt, formsAdminProps, Set("fb-super-author")))

      assert(FormRunner.formBuilderPermissions(scopedFbOpt, Set("acme-author")) == Map("acme" -> Set("*")))
      assert(FormRunner.formsAdminPermissionsFor(scopedFbOpt, formsAdminProps, Set("acme-author")).isEmpty)

      // 3. Users holding `forms-admin` are filtered by non-empty `form-builder-permissions.xml`
      assert(FormRunner.formsAdminPermissionsFor(scopedFbOpt, formsAdminProps, Set("forms-admin", "acme-author")) == Map("acme" -> Set("*")))
      assert(! FormRunner.isGlobalReindexAuthorizedFor(scopedFbOpt, formsAdminProps, Set("forms-admin", "acme-author")))

      assert(FormRunner.formsAdminPermissionsFor(scopedFbOpt, formsAdminProps, Set("release-mgr", "fb-super-author")) == Map("*" -> Set("*")))
      assert(FormRunner.isGlobalReindexAuthorizedFor(scopedFbOpt, formsAdminProps, Set("release-mgr", "fb-super-author")))

      assert(FormRunner.formsAdminPermissionsFor(scopedFbOpt, formsAdminProps, Set("forms-admin")).isEmpty)
    }

    it("must isolate Configuration, Console, Forms Admin, and Analytics roles orthogonally from one another") {
      val emptyFbOpt = Some(parseRolesXml("<roles/>"))
      val allRoleProps = PropertySet.forTests(List(
        PropertyParams(Map.empty, FormBuilderPermissionsOps.ConfigurationRolesPropertyName, XS_STRING_QNAME, "config-admin"),
        PropertyParams(Map.empty, FormBuilderPermissionsOps.ConsoleRolesPropertyName,       XS_STRING_QNAME, "sre-ops"),
        PropertyParams(Map.empty, FormBuilderPermissionsOps.FormsAdminRolesPropertyName,    XS_STRING_QNAME, "forms-admin"),
        PropertyParams(Map.empty, "oxf.fr.analytics.roles.*.*",                             XS_STRING_QNAME, "data-analyst")
      ))

      // Configuration admin only gets Configuration
      assert(FormRunner.isConfigurationAuthorizedFor(allRoleProps, Set("config-admin")))
      assert(! FormRunner.isConsoleAuthorizedFor(allRoleProps, Set("config-admin")))
      assert(FormRunner.formsAdminPermissionsFor(emptyFbOpt, allRoleProps, Set("config-admin")).isEmpty)
      assert(! AnalyticsScope.fromPropertySet(allRoleProps, Set("config-admin")).isAuthorized)

      // Console operator only gets Console
      assert(! FormRunner.isConfigurationAuthorizedFor(allRoleProps, Set("sre-ops")))
      assert(FormRunner.isConsoleAuthorizedFor(allRoleProps, Set("sre-ops")))
      assert(FormRunner.formsAdminPermissionsFor(emptyFbOpt, allRoleProps, Set("sre-ops")).isEmpty)
      assert(! AnalyticsScope.fromPropertySet(allRoleProps, Set("sre-ops")).isAuthorized)

      // Forms Admin only gets Forms Admin (+ global Reindex when `<roles/>` is empty)
      assert(! FormRunner.isConfigurationAuthorizedFor(allRoleProps, Set("forms-admin")))
      assert(! FormRunner.isConsoleAuthorizedFor(allRoleProps, Set("forms-admin")))
      assert(FormRunner.formsAdminPermissionsFor(emptyFbOpt, allRoleProps, Set("forms-admin")) == Map("*" -> Set("*")))
      assert(! AnalyticsScope.fromPropertySet(allRoleProps, Set("forms-admin")).isAuthorized)

      // Data analyst only gets Analytics
      assert(! FormRunner.isConfigurationAuthorizedFor(allRoleProps, Set("data-analyst")))
      assert(! FormRunner.isConsoleAuthorizedFor(allRoleProps, Set("data-analyst")))
      assert(FormRunner.formsAdminPermissionsFor(emptyFbOpt, allRoleProps, Set("data-analyst")).isEmpty)
      assert(AnalyticsScope.fromPropertySet(allRoleProps, Set("data-analyst")).hasGlobalAccess)
    }

    it("must reject oxf.fr.configuration.roles from database configuration, custom properties, and encrypted secrets while allowing oxf.fr.forms-admin.roles and oxf.fr.console.roles") {
      for (name <- List("oxf.fr.configuration.roles", "oxf.fr.configuration.roles.*.*", "oxf.fr.configuration.roles.acme.order")) {
        assert(FormBuilderPermissionsOps.isForbiddenDatabaseConfigurationProperty(name))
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

      for (allowedName <- List("oxf.fr.forms-admin.roles", "oxf.fr.console.roles", "oxf.fr.analytics.roles.*.*")) {
        assert(! FormBuilderPermissionsOps.isForbiddenDatabaseConfigurationProperty(allowedName))
        val processed =
          PersistencePropertyProvider.processDatabasePropertyDefinitions(
            List(
              DynamicTestPropertyProvider.PropertyDef(
                getName  = allowedName,
                getValue = "ops-role",
                getType  = "xs:string"
              ): org.orbeon.properties.api.PropertyDefinition
            ).asJava
          )
        assert(processed.size == 1, s"Expected `$allowedName` to be accepted by PersistencePropertyProvider")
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

    it("must filter forms by operations=admin according to scoped Forms Admin permissions") {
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

      // Global Forms Admin (`*/*`) sees all apps and forms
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

    it("must expose only Configuration and Theme Preview when authorized solely via oxf.fr.configuration.roles") {
      val configCreds = creds("alice", "config-admin")
      val guestCreds  = creds("mallory", "guest")

      DynamicTestPropertyProvider.withOverrides(
        FormBuilderPermissionsOps.ConfigurationRolesPropertyName -> ("string", "config-admin")
      ) {
        assert(connectStatus("/fr/orbeon/configuration/new", GET, Some(guestCreds))  == 403)
        assert(connectStatus("/fr/orbeon/configuration/new", GET, Some(configCreds)) == 200)
        assert(connectStatus("/fr/orbeon/theme-preview/new", GET, Some(configCreds)) == 200)

        // Configuration role must NOT grant Forms Admin, Reindex, Console, or Analytics
        assert(connectStatus("/fr/admin",                       GET, Some(configCreds)) == 403)
        assert(connectStatus("/fr/service/persistence/reindex", GET, Some(configCreds)) == 403)
        if (Version.isPE) {
          assert(connectStatus("/fr/analytics", GET, Some(configCreds)) == 403)
          assert(connectStatus("/fr/console",   GET, Some(configCreds)) == 403)
        }

        // Navbar Admin menu on `/fr/forms` exposes Configuration only
        val (_, formsDoc) = connectHtml("/fr/forms", Some(configCreds))
        val adminNav      = formsDoc.selectFirst(".fr-admin-nav")
        assert(adminNav != null && ! adminNav.hasClass("xforms-disabled"))
        assert(! adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/orbeon/configuration/new\"]").parent().hasClass("xforms-hidden"))
        assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/admin\"]").parent().hasClass("xforms-hidden"))
        if (Version.isPE) {
          assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/analytics\"]").parent().hasClass("xforms-hidden"))
          assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/console\"]").parent().hasClass("xforms-hidden"))
        }
      }
    }

    it("must expose only Forms Admin (with global Reindex and Reload Properties) when authorized solely via oxf.fr.forms-admin.roles") {
      val formsAdminCreds = creds("bob", "forms-admin")
      val guestCreds      = creds("mallory", "guest")

      DynamicTestPropertyProvider.withOverrides(
        FormBuilderPermissionsOps.FormsAdminRolesPropertyName -> ("string", "forms-admin")
      ) {
        assert(connectStatus("/fr/admin",                       GET, Some(guestCreds))      == 403)
        assert(connectStatus("/fr/service/persistence/reindex", GET, Some(guestCreds))      == 403)
        assert(connectStatus("/fr/orbeon/configuration/new",    GET, Some(formsAdminCreds)) == 403)
        if (Version.isPE) {
          assert(connectStatus("/fr/analytics", GET, Some(formsAdminCreds)) == 403)
          assert(connectStatus("/fr/console",   GET, Some(formsAdminCreds)) == 403)
        }

        val (adminStatus, adminDoc) = connectHtml("/fr/admin", Some(formsAdminCreds))
        assert(adminStatus == 200)
        // Global Reindex trigger and Reload Properties trigger are active for global Forms Admin
        val actionsEnd = adminDoc.selectFirst(".fr-admin-actions-end")
        assert(actionsEnd != null)
        val visibleTriggerLabels =
          actionsEnd.select("button:not(.xforms-disabled)").eachText().asScala.mkString(" | ")
        assert(visibleTriggerLabels.contains("Reindex"), s"Expected Reindex button for global Forms Admin, got: $visibleTriggerLabels")
        assert(visibleTriggerLabels.contains("Reload"),  s"Expected Reload Properties button for global Forms Admin, got: $visibleTriggerLabels")

        // Navbar Admin menu on `/fr/forms` exposes Forms Admin only
        val (_, formsDoc) = connectHtml("/fr/forms", Some(formsAdminCreds))
        val adminNav      = formsDoc.selectFirst(".fr-admin-nav")
        assert(adminNav != null && ! adminNav.hasClass("xforms-disabled"))
        assert(! adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/admin\"]").parent().hasClass("xforms-hidden"))
        assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/orbeon/configuration/new\"]").parent().hasClass("xforms-hidden"))
        if (Version.isPE) {
          assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/analytics\"]").parent().hasClass("xforms-hidden"))
          assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/console\"]").parent().hasClass("xforms-hidden"))
        }
      }
    }

    it("must expose only System Console in navbar and pages when authorized solely via oxf.fr.console.roles") {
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
