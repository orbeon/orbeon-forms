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
package org.orbeon.oxf.fb

import org.orbeon.oxf.controller.XmlNativeRoute
import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fr.FormBuilderPermissionsOps
import org.orbeon.oxf.fr.persistence.relational.RelationalUtils
import org.orbeon.oxf.http.{HttpMethod, HttpStatusCodeException, StatusCode}
import org.orbeon.oxf.pipeline.api.PipelineContext
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger}
import org.orbeon.scaxon.NodeConversions

import scala.annotation.unused


@unused // Used by `fr/page-flow.xml`
object PullPublishedFormRoute extends XmlNativeRoute {

  private val ListPathR = """/fr/service/orbeon/builder/pull/?""".r
  private val FormPathR = """/fr/service/orbeon/builder/pull/([^/]+)/([^/]+)""".r

  def process()(implicit pc: PipelineContext, ec: ExternalContext): Unit = {

    if (! FormBuilderPermissionsOps.isFormBuilderAvailable || ! FormBuilderPermissionsOps.isFormBuilderAuthorized)
      throw HttpStatusCodeException(StatusCode.Forbidden)

    implicit val indentedLogger: IndentedLogger = RelationalUtils.newIndentedLogger
    implicit val propertySet   : PropertySet    = CoreCrossPlatformSupport.properties

    val request = ec.getRequest
    val lang    = request.getFirstParamAsString("lang").flatMap(_.trimAllToOpt).getOrElse("en")

    (request.getMethod, request.getRequestPath) match {
      case (HttpMethod.GET, ListPathR()) =>
        val forms = FormBuilderPullSupport.listPullablePublishedForms(lang)
        NodeConversions.elemToSAX(
          FormBuilderPullSupport.pullableFormsToElem(forms),
          getResponseXmlReceiverSetContentType
        )

      case (HttpMethod.GET, FormPathR(app, form)) =>
        if (! FormBuilderPermissionsOps.isFormBuilderPublishAuthorized(app, form))
          throw HttpStatusCodeException(StatusCode.Forbidden)

        val versionOpt = parseVersionParamOpt(request.getFirstParamAsString("form-version"))
        val checkResult =
          FormBuilderPullSupport.checkPull(
            app        = app,
            form       = form,
            versionOpt = versionOpt,
            lang       = lang
          )

        NodeConversions.elemToSAX(
          FormBuilderPullSupport.pullCheckToElem(checkResult),
          getResponseXmlReceiverSetContentType
        )

      case (HttpMethod.POST, FormPathR(app, form)) =>
        if (! FormBuilderPermissionsOps.isFormBuilderPublishAuthorized(app, form))
          throw HttpStatusCodeException(StatusCode.Forbidden)

        val versionOpt          = parseVersionParamOpt(request.getFirstParamAsString("form-version"))
        val targetDocumentIdOpt = request.getFirstParamAsString("document-id").flatMap(_.trimAllToOpt)

        val pullResult =
          FormBuilderPullSupport.executePull(
            app                 = app,
            form                = form,
            versionOpt          = versionOpt,
            targetDocumentIdOpt = targetDocumentIdOpt
          )

        NodeConversions.elemToSAX(
          FormBuilderPullSupport.pullResultToElem(pullResult),
          getResponseXmlReceiverSetContentType
        )

      case _ =>
        throw HttpStatusCodeException(StatusCode.MethodNotAllowed)
    }
  }

  private def parseVersionParamOpt(rawOpt: Option[String]): Option[Int] =
    rawOpt.flatMap(_.trimAllToOpt).map { v =>
      v.toIntOption.filter(_ > 0).getOrElse(throw HttpStatusCodeException(StatusCode.BadRequest))
    }
}
