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

import org.orbeon.oxf.controller.XmlNativeRoute
import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.persistence.relational.RelationalUtils
import org.orbeon.oxf.fr.persistence.relational.form.adt.FormRequest
import org.orbeon.oxf.http.{HttpStatusCodeException, StatusCode}
import org.orbeon.oxf.pipeline.api.PipelineContext
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger}
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*

import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration.Duration
import scala.util.control.NonFatal


/**
 * Internal Form Runner service returning the union of authorized published forms and (optionally)
 * authorized in-progress authoring forms for Landing page tiles.
 */
object LandingFormsRoute extends XmlNativeRoute {

  def process()(implicit pc: PipelineContext, ec: ExternalContext): Unit = {

    implicit val indentedLogger: IndentedLogger = RelationalUtils.newIndentedLogger
    implicit val propertySet   : PropertySet    = CoreCrossPlatformSupport.properties

    try {
      val httpRequest = ec.getRequest
      val bodyDoc     = readRequestBodyAsTinyTree
      val rootElem    = bodyDoc.rootElement

      val includeInProgress =
        rootElem.attValueOpt("include-in-progress").contains("true")
      val includeAuthoringLinks =
        rootElem.attValueOpt("include-authoring-links") match {
          case Some("true")  => true
          case Some("false") => false
          case _             => includeInProgress
        }
      val includeLibraries =
        rootElem.attValueOpt("include-libraries").contains("true")

      val formRequest = FormRequest.parseOrThrowBadRequest(
        FormRequest(
          request             = httpRequest,
          bodyFromPipelineOpt = Some(bodyDoc),
          appFormFromUrlOpt   = None
        )
      )

      // Fetch all matching published forms without premature query filtering or pagination so provenance
      // matching against in-progress forms is exact before sorting and slicing.
      val unpaginatedPublishedRequest =
        formRequest.copy(
          paginationOpt = None,
          queryOpt      = None
        )

      val lang =
        formRequest.languageOpt.flatMap(_.trimAllToOpt).getOrElse("en")

      // Run in-progress forms lookup concurrently with published forms lookup when authorized
      val inProgressFutureOpt: Option[Future[List[InProgressFormSummary]]] =
        if (includeInProgress || includeAuthoringLinks) {
          InProgressFormsProvider.providerOpt match {
            case Some(provider) if provider.isAuthorized =>
              implicit val execCtx: ExecutionContext = CoreCrossPlatformSupport.executionContext
              Some(
                Future {
                  CoreCrossPlatformSupport.withExternalContext(ec) {
                    try {
                      provider.listInProgressForms(
                        appOpt           = formRequest.exactAppOpt,
                        excludeApps      = formRequest.excludedExactApps.toSet,
                        includeLibraries = includeLibraries,
                        lang             = lang
                      )
                    } catch {
                      case NonFatal(t) =>
                        warn(s"error reading in-progress forms for landing page: ${t.getMessage}")
                        Nil
                    }
                  }
                }
              )
            case _ =>
              None
          }
        } else {
          None
        }

      val publishedResponse =
        PersistenceApi.localAndRemoteFormsResponse(httpRequest, unpaginatedPublishedRequest)

      val inProgressForms: List[InProgressFormSummary] =
        inProgressFutureOpt.map(Await.result(_, Duration.Inf)).getOrElse(Nil)

      val unifiedResponse =
        LandingFormsUnion.mergeAndPaginate(
          publishedForms        = publishedResponse.forms,
          inProgressForms       = inProgressForms,
          includeInProgress     = includeInProgress,
          includeAuthoringLinks = includeAuthoringLinks,
          queryOpt              = formRequest.queryOpt,
          sortQuery             = formRequest.sortQuery,
          languageOpt           = formRequest.languageOpt,
          paginationOpt         = formRequest.paginationOpt
        )

      NodeConversions.elemToSAX(
        unifiedResponse.toElem(lang, includeAuthoringLinks),
        getResponseXmlReceiverSetContentType
      )
    } catch {
      case e: IllegalArgumentException =>
        throw HttpStatusCodeException(StatusCode.BadRequest, throwable = Some(e))
    }
  }
}
