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
import org.orbeon.oxf.util.{AllowedInternalPaths, CoreCrossPlatformSupport, LoggerFactory}


object FormRunnerAllowedInternalPaths {

  import Private.*

  val AllowedInternalPathsPrivatePropertyName = "oxf.fr.detail.service.allowed-internal-paths.private"
  val AllowedInternalPathsPropertyName        = "oxf.fr.detail.service.allowed-internal-paths"

  val DefaultSpec: String =
    """/fr/service/custom/**
      |-/fr/service/custom/orbeon/builder/**
      |-/fr/service/custom/*/crud/**""".stripMargin

  lazy val Default: AllowedInternalPaths = AllowedInternalPaths.parse(DefaultSpec)

  def allowedInternalPaths(
    app               : String,
    form              : String,
    propertyProfileOpt: Option[String] = None,
    propertySet       : PropertySet    = CoreCrossPlatformSupport.properties
  ): AllowedInternalPaths = {
    val appForm = AppForm(app, form)

    val base =
      rawPropertyOpt(AllowedInternalPathsPrivatePropertyName, appForm, propertyProfileOpt, propertySet) match {
        case Some(prop: Property) if prop.fromBootProvider =>
          prop.associatedValue { _ =>
            AllowedInternalPaths.parse(prop.stringValue)
          }
        case Some(prop: Property) =>
          Logger.warn(s"Ignoring non-boot property `${prop.name}`; internal path allowlist is boot-only")
          Default
        case None =>
          Default
      }

    rawPropertyOpt(AllowedInternalPathsPropertyName, appForm, propertyProfileOpt, propertySet) match {
      case Some(prop: Property) if prop.stringValue.nonAllBlank =>
        if (prop.fromBootProvider) {
          AllowedInternalPaths.parse(prop.stringValue, base = Some(base))
        } else {
          Logger.warn(s"Ignoring non-boot property `${prop.name}`; internal path allowlist is boot-only")
          base
        }
      case _ =>
        base
    }
  }

  def allowedInternalPaths(implicit p: FormRunnerParams): AllowedInternalPaths =
    allowedInternalPaths(p.app, p.form)

  def allowedInternalPathsPropertyAsSpec(
    app               : String,
    form              : String,
    propertyProfileOpt: Option[String],
    propertySet       : PropertySet = CoreCrossPlatformSupport.properties
  ): String =
    allowedInternalPaths(app, form, propertyProfileOpt, propertySet).toSpecString

  private object Private {

    val Logger = LoggerFactory.createLogger(FormRunnerAllowedInternalPaths.getClass)

    def rawPropertyOpt(
      name              : String,
      appForm           : AppForm,
      propertyProfileOpt: Option[String],
      propertySet       : PropertySet
    ): Option[Property] =
      frc.formRunnerRawProperty(name, appForm, propertyProfileOpt, propertySet)
        .orElse(propertySet.getPropertyOpt(name, propertyProfileOpt))
  }
}
