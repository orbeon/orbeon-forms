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
package org.orbeon.oxf.xforms.submission

import org.orbeon.oxf.util.{AllowedExternalUrls, AllowedInternalPaths, DynamicVariable}


/**
 * Layer-agnostic dynamic context for overriding internal service restriction on a submission:
 * - `Unrestricted`: trusted server-side callers (e.g. unrestricted processes, mode changes)
 *   may opt out of `xxf:internal-services="restricted"` on a shared submission element.
 * - `DefaultRestricted`: enforces the submission's static `xxf:internal-services` setting
 *   (shadowing any outer `Unrestricted` override).
 * - `RestrictedWith(paths)`: enforces a specific `AllowedInternalPaths` policy (e.g. when
 *   testing a form's HTTP service from an otherwise unrestricted authoring environment).
 */
object InternalServiceRestrictionContext {

  sealed trait PolicyOverride
  object PolicyOverride {
    case object Unrestricted extends PolicyOverride
    case object DefaultRestricted extends PolicyOverride
    case class  RestrictedWith(
      paths       : AllowedInternalPaths,
      externalUrls: AllowedExternalUrls = AllowedExternalUrls.DenyAll
    ) extends PolicyOverride
  }

  private val overrideDyn = new DynamicVariable[PolicyOverride](initial = None, isInheritable = false)

  def currentOverrideOpt: Option[PolicyOverride] =
    overrideDyn.value

  def withUnrestrictedIf[T](unrestricted: Boolean)(body: => T): T =
    overrideDyn.withValue(
      if (unrestricted) PolicyOverride.Unrestricted
      else              PolicyOverride.DefaultRestricted
    )(body)

  def withRestrictedPolicy[T](
    allowedInternalPaths: AllowedInternalPaths,
    allowedExternalUrls : AllowedExternalUrls = AllowedExternalUrls.DenyAll
  )(body: => T): T =
    overrideDyn.withValue(PolicyOverride.RestrictedWith(allowedInternalPaths, allowedExternalUrls))(body)

  def withPolicyOverrideOpt[T](overrideOpt: Option[PolicyOverride])(body: => T): T =
    overrideOpt match {
      case Some(policyOverride) => overrideDyn.withValue(policyOverride)(body)
      case None                 => body
    }
}
