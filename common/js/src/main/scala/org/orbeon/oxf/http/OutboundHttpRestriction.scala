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
package org.orbeon.oxf.http

import java.net.URI


object OutboundHttpRestriction {

  case class Policy(
    isUriAllowed   : URI => Boolean,
    allowPrivateIps: Boolean
  )

  private var currentPolicyVar: Option[Policy] = None

  def currentPolicyOpt: Option[Policy] =
    currentPolicyVar

  def withPolicy[T](policy: Policy)(body: => T): T = {
    val prev = currentPolicyVar
    currentPolicyVar = Some(policy)
    try
      body
    finally
      currentPolicyVar = prev
  }

  def withPolicyOpt[T](policyOpt: Option[Policy])(body: => T): T =
    policyOpt match {
      case Some(policy) => withPolicy(policy)(body)
      case None         => body
    }

  def withoutRestriction[T](body: => T): T = {
    val prev = currentPolicyVar
    currentPolicyVar = None
    try
      body
    finally
      currentPolicyVar = prev
  }
}
