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
package org.orbeon.oxf.logging

import org.orbeon.oxf.externalcontext.ExternalContext.Request
import org.orbeon.oxf.properties.{PropertyLoader, PropertySet}

import scala.util.Try


object LoggingContextConfig {

  val EnableProperty            = "oxf.logging.context.enable"
  val SensitiveProperty         = "oxf.logging.context.sensitive"
  val HttpHeadersProperty       = "oxf.logging.context.http-headers"
  val LegacyHttpHeadersProperty = "oxf.log4j.thread-context.http-headers"

  val DefaultEnable             = true
  val DefaultSensitive          = false
  val DefaultHttpHeaders        = false

  def findPropertySet(
    requestOpt    : Option[Request] = None,
    cacheOnRequest: Boolean         = true
  ): Option[PropertySet] =
    Try {
      val effectiveReqOpt = if (cacheOnRequest) requestOpt else None
      Option(PropertyLoader.getPropertyStore(effectiveReqOpt)).flatMap(ps => Option(ps.globalPropertySet))
    }.toOption.flatten

  def isContextEnabled(propertySetOpt: Option[PropertySet]): Boolean =
    propertySetOpt.fold(DefaultEnable)(_.getBoolean(EnableProperty, default = DefaultEnable))

  def isContextEnabled(requestOpt: Option[Request], cacheOnRequest: Boolean): Boolean =
    isContextEnabled(findPropertySet(requestOpt, cacheOnRequest))

  def isSensitiveEnabled(propertySetOpt: Option[PropertySet]): Boolean =
    propertySetOpt.fold(DefaultSensitive)(_.getBoolean(SensitiveProperty, default = DefaultSensitive))

  def isHttpHeadersEnabled(propertySet: PropertySet): Boolean =
    propertySet.getBoolean(HttpHeadersProperty, default = DefaultHttpHeaders) ||
      propertySet.getBoolean(LegacyHttpHeadersProperty, default = DefaultHttpHeaders)
}
