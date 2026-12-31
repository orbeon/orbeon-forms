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
package org.orbeon.oxf.xforms.logging

import org.orbeon.oxf.logging.{LoggingContextConfig, LoggingContextSupport}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, LoggerFactory, ServiceProviderSupport}
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.slf4j

import scala.util.control.NonFatal


trait DocumentLoggingContextProvider {
  def documentContextValues(containingDocument: XFormsContainingDocument): (List[(String, String)], List[String])
}

trait XFormsLoggingContextSupportPlatform extends XFormsLoggingContextSupportTrait {

  def withUuid[T](uuid: String)(body: => T): T =
    Option(uuid).flatMap(_.trimAllToOpt) match {
      case Some(nonBlankUuid) if isEnabled =>
        LoggingContextSupport.withOrbeonContext(List("uuid" -> nonBlankUuid))(body)
      case _ =>
        body
    }

  def withDocument[T](containingDocument: XFormsContainingDocument)(body: => T): T =
    if ((containingDocument eq null) || ! isEnabled) {
      body
    } else {
      val (pairs, removeNames) = buildDocumentContext(containingDocument)
      LoggingContextSupport.withOrbeonContext(pairs, removeNames)(body)
    }

  def refreshDocumentContext(containingDocument: XFormsContainingDocument): Unit =
    if ((containingDocument ne null) && isEnabled) {
      val (pairs, removeNames) = buildDocumentContext(containingDocument)
      LoggingContextSupport.putOrbeonContext(pairs, removeNames)
    }

  private def isEnabled: Boolean =
    LoggingContextConfig.isContextEnabled(
      LoggingContextConfig.findPropertySet(
        Option(CoreCrossPlatformSupport.externalContext).flatMap(ec => Option(ec.getRequest))
      )
    )

  private implicit val logger: slf4j.Logger = LoggerFactory.createLogger("org.orbeon.xforms.logging.context").logger

  private lazy val providers: List[DocumentLoggingContextProvider] =
    ServiceProviderSupport.loadProviders[DocumentLoggingContextProvider]("XForms document logging context")

  private def buildDocumentContext(containingDocument: XFormsContainingDocument): (List[(String, String)], List[String]) = {
    val uuidPair = Option(containingDocument.uuid).flatMap(_.trimAllToOpt).map("uuid" -> _).toList

    val (providerPairs, providerRemoves) =
      providers.foldLeft((List.empty[(String, String)], List.empty[String])) {
        case ((accPairs, accRemoves), provider) =>
          try {
            val (p, r) = provider.documentContextValues(containingDocument)
            (accPairs ::: p, accRemoves ::: r)
          } catch {
            case NonFatal(_) =>
              (accPairs, accRemoves)
          }
      }

    (uuidPair ::: providerPairs, providerRemoves)
  }
}
