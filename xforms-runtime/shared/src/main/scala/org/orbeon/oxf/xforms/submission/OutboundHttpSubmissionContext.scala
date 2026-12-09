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

import org.orbeon.oxf.util.DynamicVariable
import org.orbeon.oxf.util.StringUtils.*

import java.net.URI
import scala.util.Try


/**
 * Layer-agnostic dynamic context active strictly while evaluating credentials (`xxf:username`, `xxf:password`, etc.)
 * and `<xf:header>` values for server-side outbound `http:` / `https:` submissions.
 *
 * Never active for `echo:`, `test:`, `oxf:`, `<xf:output>` headers, or client-side browser redirects.
 */
object OutboundHttpSubmissionContext {

  final case class Info(targetUri: URI)

  private val currentDyn = new DynamicVariable[Info](initial = None, isInheritable = false)

  def currentOpt: Option[Info] =
    currentDyn.value

  def isHttpOrHttpsWithHost(uri: URI): Boolean =
    (uri ne null) && {
      val scheme = Option(uri.getScheme).map(_.toLowerCase).getOrElse("")
      (scheme == "http" || scheme == "https") && Option(uri.getHost).exists(_.trimAllToOpt.isDefined)
    }

  def withoutContext[T](body: => T): T = {
    val previousOpt = currentDyn.value
    currentDyn.clear()
    try
      body
    finally
      previousOpt.foreach(currentDyn.value = _)
  }

  def withTargetUriIfHttp[T](targetUri: URI)(body: => T): T =
    if (isHttpOrHttpsWithHost(targetUri))
      currentDyn.withValue(Info(targetUri))(body)
    else
      withoutContext(body)

  def withTargetUrlStringIfHttp[T](targetUrlStr: String)(body: => T): T =
    Option(targetUrlStr)
      .flatMap(_.trimAllToOpt)
      .flatMap(s => Try(URI.create(s)).toOption)
      .filter(isHttpOrHttpsWithHost) match {
        case Some(uri) => currentDyn.withValue(Info(uri))(body)
        case None      => withoutContext(body)
      }
}
