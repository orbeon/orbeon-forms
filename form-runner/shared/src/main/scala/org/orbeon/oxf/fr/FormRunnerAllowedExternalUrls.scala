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

import org.orbeon.oxf.fr.FormRunnerCommon.*
import org.orbeon.oxf.properties.{Property, PropertySet}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{AllowedExternalUrls, CoreCrossPlatformSupport, LoggerFactory}


object FormRunnerAllowedExternalUrls {

  import Private.*

  val AllowedExternalUrlsPropertyName = "oxf.fr.service.http.allowed-urls"
  val AllowPrivateIpsPropertyName     = "oxf.fr.service.http.allow-private-ips"

  def allowPrivateIps(
    app               : String,
    form              : String,
    propertyProfileOpt: Option[String] = None,
    propertySet       : PropertySet    = CoreCrossPlatformSupport.properties
  ): Boolean =
    resolveAllowPrivateIpsForLookup(AppForm(app, form), propertyProfileOpt, propertySet)

  def allowedExternalUrls(
    app               : String,
    form              : String,
    propertyProfileOpt: Option[String] = None,
    propertySet       : PropertySet    = CoreCrossPlatformSupport.properties
  ): AllowedExternalUrls =
    resolvePolicyForLookup(AppForm(app, form), propertyProfileOpt, propertySet)

  def allowedExternalUrls(implicit p: FormRunnerParams): AllowedExternalUrls =
    allowedExternalUrls(p.app, p.form)

  // Authoring policy evaluation (Form Builder & FormDefinitionValidator): falls back to `*` when app/form is blank.
  def allowedExternalUrlsForAuthoring(
    appForm           : AppForm,
    propertyProfileOpt: Option[String] = None,
    propertySet       : PropertySet    = CoreCrossPlatformSupport.properties
  ): AllowedExternalUrls = {
    val lookupAppForm =
      AppForm(
        app  = Option(appForm.app).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken),
        form = Option(appForm.form).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken)
      )
    resolvePolicyForLookup(lookupAppForm, propertyProfileOpt, propertySet)
  }

  def allowedExternalUrlsPropertyAsSpec(
    app               : String,
    form              : String,
    propertyProfileOpt: Option[String],
    propertySet       : PropertySet = CoreCrossPlatformSupport.properties
  ): String =
    allowedExternalUrls(app, form, propertyProfileOpt, propertySet).toSpecString

  private object Private {

    val Logger = LoggerFactory.createLogger(FormRunnerAllowedExternalUrls.getClass)

    def rawPropertyOpt(
      name              : String,
      appForm           : AppForm,
      propertyProfileOpt: Option[String],
      propertySet       : PropertySet
    ): Option[Property] =
      frc.formRunnerRawProperty(name, appForm, propertyProfileOpt, propertySet)
        .orElse(propertySet.getPropertyOpt(name, propertyProfileOpt))

    def resolveAllowPrivateIpsForLookup(
      lookupAppForm     : AppForm,
      propertyProfileOpt: Option[String],
      propertySet       : PropertySet
    ): Boolean =
      rawPropertyOpt(AllowPrivateIpsPropertyName, lookupAppForm, propertyProfileOpt, propertySet) match {
        case Some(prop: Property) if prop.fromBootProvider =>
          prop.value match {
            case b: java.lang.Boolean => b.booleanValue()
            case other                => Option(other).exists(_.toString.trimAllToEmpty.equalsIgnoreCase("true"))
          }
        case Some(prop: Property) =>
          Logger.warn(s"Ignoring non-boot property `${prop.name}`; `${AllowPrivateIpsPropertyName}` is boot-only")
          false
        case None =>
          false
      }

    def resolvePolicyForLookup(
      lookupAppForm     : AppForm,
      propertyProfileOpt: Option[String],
      propertySet       : PropertySet
    ): AllowedExternalUrls = {
      val privateIpsAllowed = resolveAllowPrivateIpsForLookup(lookupAppForm, propertyProfileOpt, propertySet)
      rawPropertyOpt(AllowedExternalUrlsPropertyName, lookupAppForm, propertyProfileOpt, propertySet) match {
        case Some(prop: Property) if prop.stringValue.nonAllBlank =>
          AllowedExternalUrls.parse(prop.stringValue, allowPrivateIps = privateIpsAllowed)
        case _ =>
          AllowedExternalUrls.DenyAll.withAllowPrivateIps(privateIpsAllowed)
      }
    }
  }
}
