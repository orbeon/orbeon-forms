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

import org.orbeon.oxf.fr.analytics.{AnalyticsQuery, AnalyticsScope, AnalyticsWindow, FormSessionOpenEvent, InMemoryFormSessionAnalyticsStore}
import org.orbeon.oxf.fr.persistence.PersistencePropertyProvider
import org.orbeon.oxf.fr.persistence.relational.form.adt.{FilterQuery, Form, FormMetadata, FormRequest, OperationsList}
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory, XPath}
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.xforms.XFormsCrossPlatformSupport
import org.scalatest.funspec.AnyFunSpecLike

import java.time.Instant
import scala.collection.immutable.ListMap
import scala.jdk.CollectionConverters.*


class AdminAuthorizationTest
  extends ResourceManagerSupport
     with AnyFunSpecLike {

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

  private object Private {

    def parseRolesXml(xml: String): NodeInfo =
      XFormsCrossPlatformSupport.stringToTinyTree(
        configuration  = XPath.GlobalConfiguration,
        string         = xml,
        handleXInclude = false,
        handleLexical  = false
      )
  }
}
