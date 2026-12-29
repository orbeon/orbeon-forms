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

import org.log4s.Logger
import org.orbeon.dom.Element
import org.orbeon.oxf.fr.FormRunnerCommon.frc
import org.orbeon.oxf.processor.sql.SQLProcessor
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, LoggerFactory}

import scala.collection.mutable.ListBuffer


object FormRunnerDatabaseServiceAccess {

  import Private.*

  val EnablePropertyPrefix      : String = "oxf.fr.service.database.enable"
  val DatasourcesPropertyPrefix : String = "oxf.fr.service.database.datasources"
  val WildcardToken             : String = "*"

  sealed trait AllowedDatasources
  object AllowedDatasources {
    case object None                          extends AllowedDatasources
    case object Any                           extends AllowedDatasources
    case class  Specific(names: List[String]) extends AllowedDatasources
  }

  sealed trait AuthoringMode {
    def entryName: String
  }
  object AuthoringMode {
    case object Disabled extends AuthoringMode { val entryName = "disabled" }
    case object Any      extends AuthoringMode { val entryName = "any"      }
    case object Single   extends AuthoringMode { val entryName = "single"   }
    case object Multiple extends AuthoringMode { val entryName = "multiple" }
  }

  case class DatabaseServicePolicy(
    enabled           : Boolean,
    allowedDatasources: AllowedDatasources
  ) {
    def isAllowed: Boolean =
      enabled && allowedDatasources != AllowedDatasources.None

    def authoringMode: AuthoringMode =
      if (! enabled)
        AuthoringMode.Disabled
      else
        allowedDatasources match {
          case AllowedDatasources.None             => AuthoringMode.Disabled
          case AllowedDatasources.Any              => AuthoringMode.Any
          case AllowedDatasources.Specific(Nil)    => AuthoringMode.Disabled
          case AllowedDatasources.Specific(_ :: Nil) => AuthoringMode.Single
          case AllowedDatasources.Specific(_)      => AuthoringMode.Multiple
        }

    def specificDatasourceNames: List[String] =
      if (! enabled)
        Nil
      else
        allowedDatasources match {
          case AllowedDatasources.Specific(names) => names
          case _                                  => Nil
        }

    def allowsDatasource(datasource: String): Boolean = {
      val trimmed = Option(datasource).map(_.trimAllToEmpty).getOrElse("")
      enabled && isValidDatasourceName(trimmed) && (
        allowedDatasources match {
          case AllowedDatasources.None            => false
          case AllowedDatasources.Any             => true
          case AllowedDatasources.Specific(names) => names.contains(trimmed)
        }
      )
    }
  }

  sealed trait DenialReason {
    def logMessage: String
  }
  object DenialReason {
    case object MissingCallerContext extends DenialReason {
      val logMessage = "missing verified Form Runner caller context"
    }
    case class DisabledForForm(appForm: AppForm) extends DenialReason {
      def logMessage: String = s"database services are disabled for `${appForm.app}/${appForm.form}`"
    }
    case class InvalidDatasourceName(raw: String) extends DenialReason {
      def logMessage: String = s"invalid datasource name `$raw`"
    }
    case class DisallowedDatasource(appForm: AppForm, datasource: String) extends DenialReason {
      def logMessage: String = s"datasource `$datasource` is not allowed for `${appForm.app}/${appForm.form}`"
    }
  }

  // Validate a single JNDI datasource name (relative to `jdbc/`).
  // Rejects blank values, wildcards, whitespace/control chars, JNDI URL schemes (`:`),
  // backslashes, path traversal (`..`), and leading/trailing/repeated slashes.
  def isValidDatasourceName(name: String): Boolean = {
    val s = Option(name).getOrElse("")
    s.nonEmpty                                         &&
      s != WildcardToken                               &&
      ! s.startsWith("/")                              &&
      ! s.endsWith("/")                                &&
      ! s.contains("//")                               &&
      ! s.contains("..")                               &&
      s.forall(c =>
        c > ' ' && c < 0x7f && c != ':' && c != '\\' && c != '*' && c != ',' && c != ';' && c != '\'' && c != '"' && c != '+' && c != '%'
      )
  }

  // Validate raw value of `oxf.fr.service.database.datasources.*.*` (for Configuration UI).
  // Blank is valid (means no datasources allowed); otherwise every whitespace/comma-separated
  // token must be `*` or a valid datasource name.
  def isValidDatasourcesPropertyValue(raw: String): Boolean = {
    val tokens = splitTokens(raw)
    tokens.forall(t => t == WildcardToken || isValidDatasourceName(t))
  }

  def parseAllowedDatasources(raw: String): AllowedDatasources = {
    val tokens = splitTokens(raw)
    if (tokens.isEmpty) {
      AllowedDatasources.None
    } else if (tokens.contains(WildcardToken)) {
      AllowedDatasources.Any
    } else {
      val seen = ListBuffer.empty[String]
      tokens.foreach { token =>
        if (isValidDatasourceName(token)) {
          if (! seen.contains(token))
            seen += token
        } else {
          logger.warn(s"Ignoring invalid configured database service datasource token `$token`")
        }
      }
      if (seen.isEmpty)
        AllowedDatasources.None
      else
        AllowedDatasources.Specific(seen.toList)
    }
  }

  // Runtime policy evaluation: requires a specific `app`/`form`.
  def policyForAppForm(
    appForm    : AppForm,
    propertySet: PropertySet = CoreCrossPlatformSupport.properties
  ): DatabaseServicePolicy =
    if (! appForm.isSpecificAppForm)
      DatabaseServicePolicy(enabled = false, allowedDatasources = AllowedDatasources.None)
    else
      evaluatePolicyForLookup(appForm, propertySet)

  // Authoring policy evaluation (Form Builder): supports wildcard fallback when app/form is not yet set.
  def policyForAuthoring(
    appForm    : AppForm,
    propertySet: PropertySet = CoreCrossPlatformSupport.properties
  ): DatabaseServicePolicy = {
    val lookupAppForm =
      AppForm(
        app  = Option(appForm.app).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken),
        form = Option(appForm.form).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken)
      )
    evaluatePolicyForLookup(lookupAppForm, propertySet)
  }

  def authorize(
    appFormOpt    : Option[AppForm],
    rawDatasource : String,
    propertySet   : PropertySet = CoreCrossPlatformSupport.properties
  ): Either[DenialReason, String] =
    appFormOpt match {
      case None =>
        Left(DenialReason.MissingCallerContext)
      case Some(appForm) if ! appForm.isSpecificAppForm =>
        Left(DenialReason.MissingCallerContext)
      case Some(appForm) =>
        val policy = policyForAppForm(appForm, propertySet)
        if (! policy.enabled) {
          Left(DenialReason.DisabledForForm(appForm))
        } else {
          val trimmed = Option(rawDatasource).map(_.trimAllToEmpty).getOrElse("")
          if (! isValidDatasourceName(trimmed))
            Left(DenialReason.InvalidDatasourceName(trimmed))
          else if (! policy.allowsDatasource(trimmed))
            Left(DenialReason.DisallowedDatasource(appForm, trimmed))
          else
            Right(trimmed)
        }
    }

  // Structural validation hook for `<sql:query>` (and extension point for Phase 2 SQL/table-level access control).
  def validateSqlQuery(
    appForm    : AppForm,
    datasource : String,
    queryElem  : Element,
    propertySet: PropertySet = CoreCrossPlatformSupport.properties
  ): Either[String, Unit] = {
    val disallowedChildOpt = findDisallowedSqlDescendant(queryElem)
    disallowedChildOpt match {
      case Some(elemName) =>
        Left(s"disallowed SQL element `$elemName` in query for `${appForm.app}/${appForm.form}` on datasource `$datasource`")
      case None =>
        Right(())
    }
  }

  private object Private {

    val logger: Logger = LoggerFactory.createLogger("org.orbeon.fr.database-service")

    val AllowedSqlQueryChildLocalNames: Set[String] = Set("param", "parameter")

    def splitTokens(raw: String): List[String] =
      Option(raw)
        .getOrElse("")
        .replace(',', ' ')
        .splitTo[List]()

    def evaluatePolicyForLookup(
      lookupAppForm: AppForm,
      propertySet  : PropertySet
    ): DatabaseServicePolicy = {
      val enabled =
        frc.formRunnerRawProperty(EnablePropertyPrefix, lookupAppForm, propertySet = propertySet)
          .exists { prop =>
            prop.value match {
              case b: java.lang.Boolean => b.booleanValue()
              case other                => Option(other).exists(_.toString.trimAllToEmpty.equalsIgnoreCase("true"))
            }
          }

      if (! enabled) {
        DatabaseServicePolicy(enabled = false, allowedDatasources = AllowedDatasources.None)
      } else {
        val rawDatasources =
          frc.formRunnerRawProperty(DatasourcesPropertyPrefix, lookupAppForm, propertySet = propertySet)
            .map(_.stringValue)
            .getOrElse("")
        DatabaseServicePolicy(
          enabled            = true,
          allowedDatasources = parseAllowedDatasources(rawDatasources)
        )
      }
    }

    def findDisallowedSqlDescendant(elem: Element): Option[String] =
      elem.elements.iterator.flatMap { child =>
        val nsUri = child.getNamespaceURI
        if (nsUri == SQLProcessor.SQL_NAMESPACE_URI && ! AllowedSqlQueryChildLocalNames.contains(child.getName))
          Iterator.single(child.getQualifiedName)
        else
          findDisallowedSqlDescendant(child).iterator
      }.nextOption()
  }
}
