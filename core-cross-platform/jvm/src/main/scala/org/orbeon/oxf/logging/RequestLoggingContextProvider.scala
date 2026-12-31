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

import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{LoggerFactory, ServiceProviderSupport}
import org.slf4j

import scala.util.control.NonFatal


trait RequestLoggingContextProvider {
  def requestContextValues(request: ExternalContext.Request): (List[(String, String)], List[String])
}

object RequestLoggingContextSupport {

  import Private.*

  def withRequest[T](
    req                     : ExternalContext.Request,
    cachePropertiesOnRequest: Boolean = true
  )(
    body                    : => T
  ): T =
    if (req eq null) {
      body
    } else {
      val propertySetOpt = LoggingContextConfig.findPropertySet(Some(req), cacheOnRequest = cachePropertiesOnRequest)
      if (! LoggingContextConfig.isContextEnabled(propertySetOpt)) {
        body
      } else {
        val (pairs, removeNames) = buildRequestContext(req, LoggingContextConfig.isSensitiveEnabled(propertySetOpt))
        LoggingContextSupport.withOrbeonContext(pairs, removeNames)(body)
      }
    }

  private object Private {

    implicit val logger: slf4j.Logger = LoggerFactory.createLogger("org.orbeon.logging.context").logger

    lazy val providers: List[RequestLoggingContextProvider] =
      ServiceProviderSupport.loadProviders[RequestLoggingContextProvider]("request logging context")

    def buildRequestContext(
      req             : ExternalContext.Request,
      includeSensitive: Boolean
    ): (List[(String, String)], List[String]) = {

      val requestIdPairOpt =
        Option(req.getAttributesMap).map(_ => "request" -> LifecycleLogger.getOrSetRequestId(req))

      val pathPairOpt =
        Option(req.getRequestPath).flatMap(_.trimAllToOpt).map("path" -> _)

      val methodPairOpt =
        Option(req.getMethod).map(m => "method" -> m.entryName)

      val (sensitivePairs, sensitiveRemoves) =
        if (includeSensitive) {
          val sessionOpt  = try Option(req.sessionOpt).flatten.flatMap(s => Option(s.getId)).flatMap(_.trimAllToOpt) catch { case NonFatal(_) => None }
          val usernameOpt = try Option(req.credentials).flatten.map(_.userAndGroup.username).flatMap(_.trimAllToOpt) catch { case NonFatal(_) => None }

          val pairs =
            sessionOpt.map("session" -> _).toList :::
            usernameOpt.map("username" -> _).toList

          val removes =
            (if (sessionOpt.isEmpty)  List("session")  else Nil) :::
            (if (usernameOpt.isEmpty) List("username") else Nil)

          (pairs, removes)
        } else {
          (Nil, Nil)
        }

      val (providerPairs, providerRemoves) =
        providers.foldLeft((List.empty[(String, String)], List.empty[String])) {
          case ((accPairs, accRemoves), provider) =>
            try {
              val (p, r) = provider.requestContextValues(req)
              (accPairs ::: p, accRemoves ::: r)
            } catch {
              case NonFatal(_) =>
                (accPairs, accRemoves)
            }
        }

      val basePairs =
        requestIdPairOpt.toList :::
        pathPairOpt.toList      :::
        methodPairOpt.toList    :::
        sensitivePairs

      (basePairs ::: providerPairs, sensitiveRemoves ::: providerRemoves)
    }
  }
}
