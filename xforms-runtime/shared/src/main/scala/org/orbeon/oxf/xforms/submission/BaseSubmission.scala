/**
 * Copyright (C) 2010 Orbeon, Inc.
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

import org.orbeon.oxf.externalcontext.UrlRewriteMode
import org.orbeon.oxf.http.StatusCode
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.{AllowedInternalPaths, Connection, IndentedLogger, PathUtils}
import org.orbeon.oxf.xforms.analysis.ElementAnalysis
import org.orbeon.oxf.xforms.event.events.{ErrorType, XFormsSubmitErrorEvent}
import org.orbeon.oxf.xforms.{Loggers, XFormsContainingDocument}
import org.orbeon.xforms.{UrlType, XFormsCrossPlatformSupport}

import java.net.URI


// TODO: Consider making subclasses objects and not holding on to `XFormsModelSubmission`.
abstract class BaseSubmission(val submission: XFormsModelSubmission) extends Submission {

  protected def getAbsoluteSubmissionURL(
    resolvedActionOrResource : String,
    queryString              : String,
    isNorewrite              : Boolean,
    urlType                  : UrlType
  ): String =
    BaseSubmission.resolveAbsoluteSubmissionURL(
      containingDocument       = submission.containingDocument,
      staticSubmission         = submission.staticSubmission,
      resolvedActionOrResource = resolvedActionOrResource,
      queryString              = queryString,
      isNorewrite              = isNorewrite,
      urlType                  = urlType
    )
}

object BaseSubmission {
  def isLogBody: Boolean =
    Loggers.isDebugEnabled("submission-body")

  def effectiveAllowedInternalPathsOpt(submission: XFormsModelSubmission): Option[AllowedInternalPaths] =
    InternalServiceRestrictionContext.currentOverrideOpt match {
      case Some(InternalServiceRestrictionContext.PolicyOverride.Unrestricted) =>
        None
      case Some(InternalServiceRestrictionContext.PolicyOverride.RestrictedWith(paths)) =>
        Some(paths)
      case Some(InternalServiceRestrictionContext.PolicyOverride.DefaultRestricted) | None =>
        if (submission.staticSubmission.isInternalServicesRestricted)
          Some(submission.model.container.partAnalysis.allowedInternalPaths)
        else
          None
    }

  def isInternalServicesRestricted(submission: XFormsModelSubmission): Boolean =
    effectiveAllowedInternalPathsOpt(submission).isDefined

  def checkInternalServiceUrlAllowed(
    submission          : XFormsModelSubmission,
    submissionParameters: SubmissionParameters,
    absoluteResolvedURL : URI,
    servicePrefix       : String
  )(implicit
    indentedLogger      : IndentedLogger
  ): Unit =
    effectiveAllowedInternalPathsOpt(submission).foreach { allowedInternalPaths =>
      if (! allowedInternalPaths.isUrlAllowed(absoluteResolvedURL, servicePrefix, Connection.findInternalUrl)) {
        warn(
          "blocking restricted submission to disallowed internal service or URI scheme",
          List(
            "submission id" -> submission.effectiveId,
            "url"           -> absoluteResolvedURL.toString
          )
        )
        throw new XFormsSubmissionException(
          submission       = submission,
          message          = s"Submission to `$absoluteResolvedURL` is not allowed by internal services policy",
          description      = "checking internal services policy",
          throwable        = null,
          submitErrorEvent = new XFormsSubmitErrorEvent(
            target           = submission,
            resourceURI      = Some(absoluteResolvedURL.toString),
            errorType        = ErrorType.ResourceError,
            statusCode       = StatusCode.Forbidden,
            tunnelProperties = submissionParameters.tunnelProperties
          )
        )
      }
    }

  def resolveAbsoluteSubmissionURL(
    containingDocument       : XFormsContainingDocument,
    staticSubmission         : ElementAnalysis,
    resolvedActionOrResource : String,
    queryString              : String,
    isNorewrite              : Boolean,
    urlType                  : UrlType
  ): String = {

    // NOTE: For resolveServiceURL: If the resource or service URL does not start with a protocol or with '/', the
    // URL is resolved against  the request path, then against the service base. Example in servlet environment:
    //
    // - action path: my/service
    // - request URL: http://orbeon.com/orbeon/myapp/mypage
    // - request path: /myapp/mypage
    // - service base: http://services.com/myservices/
    // - resulting service URL: http://services.com/myservices/myapp/my/service

    val resolve =
      if (urlType == UrlType.Resource)
        XFormsCrossPlatformSupport.resolveResourceURL _
      else
        XFormsCrossPlatformSupport.resolveServiceURL _

    resolve(
      containingDocument,
      staticSubmission,
      PathUtils.appendQueryString(resolvedActionOrResource, queryString),
      if (isNorewrite) UrlRewriteMode.AbsoluteNoContext else UrlRewriteMode.Absolute
    )
  }
}
