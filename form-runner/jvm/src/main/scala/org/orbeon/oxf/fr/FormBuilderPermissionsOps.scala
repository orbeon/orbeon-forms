/**
 * Copyright (C) 2013 Orbeon, Inc.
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

import org.orbeon.dom.saxon.DocumentWrapper
import org.orbeon.oxf.fr.FormRunner.orbeonRolesFromCurrentRequest
import org.orbeon.oxf.fr.permission.Operation
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, XPath}
import org.orbeon.saxon.om.{DocumentInfo, NodeInfo}
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*


trait FormBuilderPermissionsOps {

  val AdminRolesPropertyName   = "oxf.fr.admin.roles"
  val ConsoleRolesPropertyName = "oxf.fr.console.roles"

  private val SupportedFormBuilderPermissionsPaths = List(
    "/config/form-builder-permissions.xml",
    "/config/form-runner-roles.xml"
  )

  def isForbiddenDatabaseAdminProperty(propertyName: String): Boolean = {
    val trimmed = Option(propertyName).map(_.trimAllToEmpty).getOrElse("")
    trimmed == AdminRolesPropertyName || trimmed.startsWith(AdminRolesPropertyName + ".")
  }

  def parseRoleTokens(raw: String): Set[String] =
    Option(raw)
      .getOrElse("")
      .replace(',', ' ')
      .splitTo[Set]()

  def matchesConfiguredRoles(configuredRoles: Set[String], incomingRoleNames: Set[String]): Boolean =
    configuredRoles.nonEmpty && (configuredRoles.contains("*") || (configuredRoles & incomingRoleNames).nonEmpty)

  def currentRequestRolesSafe: Set[String] =
    if (Option(CoreCrossPlatformSupport.externalContext).flatMap(ec => Option(ec.getRequest)).isDefined)
      orbeonRolesFromCurrentRequest
    else
      Set.empty

  // Load form-builder-permissions.xml. For code called from XForms, that instance is loaded in permissions-model.xml.
  //@XPathFunction
  def formBuilderPermissionsConfiguration: Option[DocumentInfo] = {

    val resourceManager = ResourceManagerWrapper.instance

    SupportedFormBuilderPermissionsPaths collectFirst { case key if resourceManager.exists(key) =>
      new DocumentWrapper(resourceManager.getContentAsOrbeonDom(key), null, XPath.GlobalConfiguration)
    }
  }

  //@XPathFunction
  def formBuilderPermissionsForCurrentUserXPath(configurationOpt: Option[NodeInfo]): NodeInfo =
    formBuilderPermissionsForCurrentUserAsXML(configurationOpt, orbeonRolesFromCurrentRequest)

  // Result document contains a tree structure of apps and forms if roles are configured
  // NOTE: The result is sorted by app name first, then form name.
  def formBuilderPermissionsForCurrentUserAsXML(configurationOpt: Option[NodeInfo], incomingRoleNames: Set[String]): NodeInfo =
    if (findConfiguredRoles(configurationOpt).isEmpty) {
      <apps has-roles="false"/>
    } else {
      <apps has-roles="true">{
        formBuilderPermissions(configurationOpt, incomingRoleNames).toList.sortBy(_._1) map { case (app, forms) =>
          <app name={app}>{ forms.toList.sorted map { form => <form name={form}/> } }</app>
        }
      }</apps>
    }

  def formBuilderPermissions(configurationOpt: Option[NodeInfo], incomingRoleNames: Set[String]): Map[String, Set[String]] =
    findConfiguredRoles(configurationOpt) match {
      case Nil =>
        // No role configured
        Map.empty
      case configuredRoles =>
        // Roles configured
        val allConfiguredRoleNames = configuredRoles map (_.attValue("name")) toSet
        val applicableRoleNames    = allConfiguredRoleNames & incomingRoleNames
        val applicableRoles        = configuredRoles filter (e => (applicableRoleNames + "*")(e.attValue("name")))
        val applicableAppNames     = applicableRoles map (_.attValue("app")) toSet

        if (applicableAppNames("*")) {
          // User has access to all apps (and therefore all forms)
          Map("*" -> Set("*"))
        } else {
          // User has access to certain apps only
          (for {
            app <- applicableAppNames
            forms = {
              val applicableFormsForApp = applicableRoles filter (_.attValue("app") == app) map (_.attValue("form")) toSet

              if (applicableFormsForApp("*")) Set("*") else applicableFormsForApp
            }
          } yield
            app -> forms) toMap
        }
    }

  def hasFormBuilderPermissionForAppForm(fbPermissions: Map[String, Set[String]], appForm: AppForm): Boolean = {
    def canAccessEverything = fbPermissions.contains("*")
    def canAccessAppForm = {
      val formsUserCanAccess = fbPermissions.getOrElse(appForm.app, Set.empty)
      formsUserCanAccess.contains("*") || formsUserCanAccess.contains(appForm.form)
    }
    canAccessEverything || canAccessAppForm
  }

  // Memoize packaged feature availability once per JVM instead of calling runtime XPath `doc-available('oxf:...')`,
  // which scans classpath JARs and parses the entire XHTML resource into a Saxon `TinyTree` on every evaluation.
  private lazy val FormBuilderAvailable   = ResourceManagerWrapper.instance.exists("/forms/orbeon/builder/form/form.xhtml")
  private lazy val ConfigurationAvailable = ResourceManagerWrapper.instance.exists("/forms/orbeon/configuration/form/form.xhtml")
  private lazy val AdminConsoleAvailable  = ResourceManagerWrapper.instance.exists("/apps/fr/console/console.xhtml")
  private lazy val AnalyticsAvailable     = ResourceManagerWrapper.instance.exists("/apps/fr/analytics/analytics.xhtml")

  //@XPathFunction
  def isFormBuilderAvailable: Boolean = FormBuilderAvailable

  //@XPathFunction
  def isConfigurationAvailable: Boolean = ConfigurationAvailable

  //@XPathFunction
  def isAdminConsoleAvailable: Boolean = AdminConsoleAvailable

  //@XPathFunction
  def isAnalyticsAvailable: Boolean = AnalyticsAvailable

  def hasAnyConfiguredAdminOrFormBuilderRoles(
    fbConfigurationOpt: Option[NodeInfo] = formBuilderPermissionsConfiguration,
    propertySet       : PropertySet      = CoreCrossPlatformSupport.properties
  ): Boolean =
    parseRoleTokens(propertySet.getPropertyOpt(AdminRolesPropertyName).map(_.stringValue).getOrElse("")).nonEmpty ||
      findConfiguredRoles(fbConfigurationOpt).nonEmpty

  def isSystemAdminFor(
    fbConfigurationOpt: Option[NodeInfo],
    propertySet       : PropertySet,
    incomingRoleNames : Set[String]
  ): Boolean = {
    val configuredAdminRoles =
      parseRoleTokens(propertySet.getPropertyOpt(AdminRolesPropertyName).map(_.stringValue).getOrElse(""))
    if (configuredAdminRoles.nonEmpty)
      matchesConfiguredRoles(configuredAdminRoles, incomingRoleNames)
    else
      formBuilderPermissions(fbConfigurationOpt, incomingRoleNames).get("*").exists(_.contains("*"))
  }

  def isConsoleAuthorizedFor(
    fbConfigurationOpt: Option[NodeInfo],
    propertySet       : PropertySet,
    incomingRoleNames : Set[String]
  ): Boolean =
    isSystemAdminFor(fbConfigurationOpt, propertySet, incomingRoleNames) || {
      val configuredConsoleRoles =
        parseRoleTokens(propertySet.getPropertyOpt(ConsoleRolesPropertyName).map(_.stringValue).getOrElse(""))
      matchesConfiguredRoles(configuredConsoleRoles, incomingRoleNames)
    }

  def formsAdminPermissionsFor(
    fbConfigurationOpt: Option[NodeInfo],
    propertySet       : PropertySet,
    incomingRoleNames : Set[String]
  ): Map[String, Set[String]] =
    if (isSystemAdminFor(fbConfigurationOpt, propertySet, incomingRoleNames))
      Map("*" -> Set("*"))
    else
      formBuilderPermissions(fbConfigurationOpt, incomingRoleNames)

  def formsAdminPermissions: Map[String, Set[String]] =
    formsAdminPermissionsFor(
      fbConfigurationOpt = formBuilderPermissionsConfiguration,
      propertySet        = CoreCrossPlatformSupport.properties,
      incomingRoleNames  = currentRequestRolesSafe
    )

  //@XPathFunction
  def isSystemAdmin: Boolean =
    isSystemAdminFor(
      fbConfigurationOpt = formBuilderPermissionsConfiguration,
      propertySet        = CoreCrossPlatformSupport.properties,
      incomingRoleNames  = currentRequestRolesSafe
    )

  //@XPathFunction
  def isConfigurationAuthorized: Boolean =
    isSystemAdmin

  //@XPathFunction
  def isGlobalReindexAuthorized: Boolean =
    isSystemAdmin

  //@XPathFunction
  def isConsoleAuthorized: Boolean =
    isConsoleAuthorizedFor(
      fbConfigurationOpt = formBuilderPermissionsConfiguration,
      propertySet        = CoreCrossPlatformSupport.properties,
      incomingRoleNames  = currentRequestRolesSafe
    )

  //@XPathFunction
  def isFormsAdminAuthorized: Boolean =
    formsAdminPermissions.nonEmpty

  //@XPathFunction
  def hasFormsAdminPermissionForAppForm(app: String, form: String): Boolean =
    hasFormBuilderPermissionForAppForm(formsAdminPermissions, AppForm(app, form))

  //@XPathFunction
  def isAdminAuthorized: Boolean =
    isFormsAdminAuthorized || isConfigurationAuthorized || isConsoleAuthorized

  //@XPathFunction
  def isFormBuilderAuthorized: Boolean = {
    val configurationOpt = formBuilderPermissionsConfiguration
    findConfiguredRoles(configurationOpt).isEmpty ||
      formBuilderPermissions(configurationOpt, currentRequestRolesSafe).nonEmpty
  }

  //@XPathFunction
  def isFormBuilderPublishAuthorized(app: String, form: String): Boolean = {
    val configurationOpt = formBuilderPermissionsConfiguration
    findConfiguredRoles(configurationOpt).isEmpty ||
      hasFormBuilderPermissionForAppForm(formBuilderPermissions(configurationOpt, currentRequestRolesSafe), AppForm(app, form))
  }

  //@XPathFunction
  def createMcpToken(
    readwrite: Boolean
  ): String = {
    val validityMinutes = CoreCrossPlatformSupport.properties.getIntOpt("oxf.fb.mcp.token.validity").getOrElse(0)
    FormRunnerMcpToken.encryptToken(
      validity    = java.time.Duration.ofMinutes(validityMinutes),
      operations  = if (readwrite) Set(Operation.Read, Operation.Update) else Set(Operation.Read),
      credentials = CoreCrossPlatformSupport.externalContext.getRequest.credentials
    ).getOrElse(throw new IllegalStateException("could not create MCP token"))
  }

  private def findConfiguredRoles(configurationOpt: Option[NodeInfo]) = configurationOpt match {
    case Some(configuration) => configuration.root / * / "role" toList
    case None                => Nil
  }
}

object FormBuilderPermissionsOps extends FormBuilderPermissionsOps