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
import org.orbeon.oxf.util.CoreCrossPlatformSupport
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xml.AllowedFunctions


object FormRunnerAllowedFunctions {

  val AllowedFunctionsPrivatePropertyName = "oxf.fr.detail.formula.allowed-functions.private"
  val AllowedFunctionsPropertyName        = "oxf.fr.detail.formula.allowed-functions"

  private def rawPropertyOpt(
    name              : String,
    appForm           : AppForm,
    propertyProfileOpt: Option[String],
    useInScopeProfile : Boolean,
    propertySet       : PropertySet
  ): Option[Property] =
    if (useInScopeProfile)
      frc.formRunnerRawProperty(name, appForm, propertyProfileOpt, propertySet)
        .orElse(propertySet.getPropertyOpt(name, propertyProfileOpt))
    else
      propertySet.getPropertyOpt(frc.buildPropertyName(name, appForm), propertyProfileOpt)
        .orElse(propertySet.getPropertyOpt(name, propertyProfileOpt))

  private def resolveAllowedFunctions(
    appForm           : AppForm,
    propertyProfileOpt: Option[String],
    useInScopeProfile : Boolean,
    propertySet       : PropertySet
  ): AllowedFunctions = {
    val base =
      rawPropertyOpt(AllowedFunctionsPrivatePropertyName, appForm, propertyProfileOpt, useInScopeProfile, propertySet) match {
        case Some(prop: Property) =>
          prop.associatedValue { _ =>
            AllowedFunctions.parse(prop.stringValue, prop.namespaceMapping)
          }
        case None =>
          AllowedFunctions.Default
      }

    rawPropertyOpt(AllowedFunctionsPropertyName, appForm, propertyProfileOpt, useInScopeProfile, propertySet) match {
      case Some(prop: Property) if prop.stringValue.nonAllBlank =>
        val parsed = AllowedFunctions.parse(prop.stringValue, prop.namespaceMapping, base = Some(base))
        if (prop.fromBootProvider)
          parsed
        else {
          // Trigger warning logging for any positive host-escape tokens in non-boot configuration
          AllowedFunctions.sanitizeNonBootUriQualifiedNames(
            AllowedFunctions.convertToUriQualifiedNames(prop.stringValue, prop.namespaceMapping),
            prop.name
          )
          parsed.withoutNonBootHostFunctions
        }
      case _ =>
        base
    }
  }

  def allowedFunctions(
    app               : String,
    form              : String,
    propertyProfileOpt: Option[String] = None,
    propertySet       : PropertySet    = CoreCrossPlatformSupport.properties
  ): AllowedFunctions =
    resolveAllowedFunctions(
      appForm            = AppForm(app, form),
      propertyProfileOpt = propertyProfileOpt,
      useInScopeProfile  = true,
      propertySet        = propertySet
    )

  def allowedFunctions(implicit p: FormRunnerParams): AllowedFunctions =
    allowedFunctions(p.app, p.form)

  def allowedFunctionsForAuthoring(
    appForm           : AppForm,
    propertyProfileOpt: Option[String] = None,
    propertySet       : PropertySet    = CoreCrossPlatformSupport.properties
  ): AllowedFunctions = {
    val lookupAppForm =
      AppForm(
        app  = Option(appForm.app).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken),
        form = Option(appForm.form).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken)
      )
    resolveAllowedFunctions(
      appForm            = lookupAppForm,
      propertyProfileOpt = propertyProfileOpt,
      useInScopeProfile  = false,
      propertySet        = propertySet
    )
  }

  def allowedFunctionsPropertyAsUriQualifiedNames(
    app               : String,
    form              : String,
    propertyProfileOpt: Option[String],
    propertySet       : PropertySet = CoreCrossPlatformSupport.properties
  ): Option[String] = {
    val appForm = AppForm(app, form)

    val convertedParts =
      List(AllowedFunctionsPrivatePropertyName, AllowedFunctionsPropertyName).flatMap { propName =>
        rawPropertyOpt(propName, appForm, propertyProfileOpt, useInScopeProfile = true, propertySet).flatMap { property =>
          property.stringValue.trimAllToOpt.map { spec =>
            val converted = AllowedFunctions.convertToUriQualifiedNames(spec, property.namespaceMapping)
            if (propName == AllowedFunctionsPropertyName && ! property.fromBootProvider)
              AllowedFunctions.sanitizeNonBootUriQualifiedNames(converted, property.name)
            else
              converted
          }
        }
      }

    if (convertedParts.nonEmpty)
      Some(convertedParts.mkString(" "))
    else
      None
  }
}
