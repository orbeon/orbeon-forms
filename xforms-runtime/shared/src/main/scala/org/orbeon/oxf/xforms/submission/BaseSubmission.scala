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
import org.orbeon.oxf.http.{OutboundHttpBlockedException, OutboundHttpRestriction, StatusCode}
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.{AllowedExternalUrls, AllowedInternalPaths, Connection, Exceptions, IndentedLogger, PathUtils}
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

  case class EffectiveServicePolicy(
    allowedInternalPaths: AllowedInternalPaths,
    allowedExternalUrls : AllowedExternalUrls
  ) {
    def isUriAllowed(uri: URI, servicePrefix: String): Boolean =
      allowedExternalUrls.isUrlAllowed(uri, servicePrefix, Connection.findInternalUrl, allowedInternalPaths)

    def toOutboundHttpPolicy(servicePrefix: String): OutboundHttpRestriction.Policy =
      OutboundHttpRestriction.Policy(
        isUriAllowed    = isUriAllowed(_, servicePrefix),
        allowPrivateIps = allowedExternalUrls.allowPrivateIps
      )
  }

  def effectiveServicePolicyOpt(submission: XFormsModelSubmission): Option[EffectiveServicePolicy] =
    InternalServiceRestrictionContext.currentOverrideOpt match {
      case Some(InternalServiceRestrictionContext.PolicyOverride.Unrestricted) =>
        None
      case Some(InternalServiceRestrictionContext.PolicyOverride.RestrictedWith(paths, externalUrls)) =>
        Some(EffectiveServicePolicy(paths, externalUrls))
      case Some(InternalServiceRestrictionContext.PolicyOverride.DefaultRestricted) | None =>
        if (submission.staticSubmission.isInternalServicesRestricted) {
          val partAnalysis = submission.model.container.partAnalysis
          Some(EffectiveServicePolicy(partAnalysis.allowedInternalPaths, partAnalysis.allowedExternalUrls))
        } else {
          None
        }
    }

  def effectiveAllowedInternalPathsOpt(submission: XFormsModelSubmission): Option[AllowedInternalPaths] =
    effectiveServicePolicyOpt(submission).map(_.allowedInternalPaths)

  def isInternalServicesRestricted(submission: XFormsModelSubmission): Boolean =
    effectiveServicePolicyOpt(submission).isDefined

  def forbiddenSubmissionException(
    submission          : XFormsModelSubmission,
    submissionParameters: SubmissionParameters,
    targetUri           : URI,
    message             : String,
    throwable           : Throwable = null
  ): XFormsSubmissionException =
    new XFormsSubmissionException(
      submission       = submission,
      message          = message,
      description      = "checking HTTP services policy",
      throwable        = throwable,
      submitErrorEvent = new XFormsSubmitErrorEvent(
        target           = submission,
        resourceURI      = Some(targetUri.toString),
        errorType        = ErrorType.ResourceError,
        statusCode       = StatusCode.Forbidden,
        tunnelProperties = submissionParameters.tunnelProperties
      )
    )

  def mapOutboundBlockedException(
    submission          : XFormsModelSubmission,
    submissionParameters: SubmissionParameters,
    fallbackUri         : URI,
    throwable           : Throwable
  )(implicit
    indentedLogger      : IndentedLogger
  ): Throwable =
    Exceptions.getRootThrowable(throwable) match {
      case blocked: OutboundHttpBlockedException =>
        val blockedUri = blocked.uriOpt.getOrElse(fallbackUri)
        warn(
          "blocking restricted outbound HTTP connection or redirect",
          List(
            "submission id" -> submission.effectiveId,
            "url"           -> blockedUri.toString,
            "reason"        -> blocked.getMessage
          )
        )
        forbiddenSubmissionException(
          submission           = submission,
          submissionParameters = submissionParameters,
          targetUri            = blockedUri,
          message              = blocked.getMessage,
          throwable            = blocked
        )
      case _ =>
        throwable
    }

  def checkServiceUrlAllowed(
    submission          : XFormsModelSubmission,
    submissionParameters: SubmissionParameters,
    absoluteResolvedURL : URI,
    servicePrefix       : String,
    policyOpt           : Option[EffectiveServicePolicy]
  )(implicit
    indentedLogger      : IndentedLogger
  ): Unit =
    policyOpt.foreach { policy =>
      if (! policy.isUriAllowed(absoluteResolvedURL, servicePrefix)) {
        warn(
          "blocking restricted submission to disallowed service URL or URI scheme",
          List(
            "submission id" -> submission.effectiveId,
            "url"           -> absoluteResolvedURL.toString
          )
        )
        throw forbiddenSubmissionException(
          submission           = submission,
          submissionParameters = submissionParameters,
          targetUri            = absoluteResolvedURL,
          message              = s"Submission to `$absoluteResolvedURL` is not allowed by HTTP services policy"
        )
      }
    }

  def checkInternalServiceUrlAllowed(
    submission          : XFormsModelSubmission,
    submissionParameters: SubmissionParameters,
    absoluteResolvedURL : URI,
    servicePrefix       : String
  )(implicit
    indentedLogger      : IndentedLogger
  ): Unit =
    checkServiceUrlAllowed(
      submission           = submission,
      submissionParameters = submissionParameters,
      absoluteResolvedURL  = absoluteResolvedURL,
      servicePrefix        = servicePrefix,
      policyOpt            = effectiveServicePolicyOpt(submission)
    )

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
